package dev.vis.ark.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import dev.vis.ark.browser.AgentPolicy
import dev.vis.ark.browser.AgentRunner
import dev.vis.ark.browser.AiSummary
import dev.vis.ark.browser.BrowseForMe
import dev.vis.ark.browser.SummaryChat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Per-profile local SQLite store for non-private AI research & Browser Agent runs:
 * 1) Browse for Me briefs + source citations + multi-turn follow-up Q&A chats.
 * 2) Browser Agent task goals, outcomes, answers, extracted links, and step logs.
 *
 * Uses WAL + a dedicated single-thread writer (no SQLite UPSERT so Android 8–10 remain safe)
 * and never stores anything from Private tabs or while Fire mode ("forget") is active.
 */
object AiHistoryStore {
    data class SavedSource(
        val n: Int,
        val url: String,
        val title: String,
        val snippet: String,
        val text: String,
        val imageUrl: String,
        val statusName: String,
    )

    data class SavedTurn(
        val id: Long,
        val roleName: String,
        val text: String,
        val error: String?,
        val model: String,
        val thinkingText: String,
        val thinkingMs: Long,
    )

    data class SavedBriefEntry(
        val depthName: String,
        val category: String,
        val tldr: String,
        val keyFacts: List<AiSummary.KeyFact>,
        val sections: List<AiSummary.Section>,
        val topics: List<String>,
        val suggestedQuestions: List<String>,
        val rawFallback: String,
        val thinkingText: String,
        val thinkingElapsedSec: Int,
        val model: String,
    )

    data class ParsedBrowsePayload(
        val briefs: List<SavedBriefEntry>,
        val sources: List<SavedSource>,
        val heroImageUrl: String,
        val photos: List<SummaryChat.GalleryPhoto>,
        val turns: List<SavedTurn>,
    )

    data class BrowseRecord(
        val id: String,
        val query: String,
        val engineId: String,
        val activeDepth: String,
        val model: String,
        val sourceCount: Int,
        val turnCount: Int,
        val tldrPreview: String,
        val payloadJson: String,
        val createdAt: Long,
        val updatedAt: Long,
    )

    data class SavedAgentLink(
        val label: String,
        val url: String,
        val kind: String = "open",
    )

    data class SavedAgentLog(
        val step: Int,
        val summary: String,
        val riskLevel: String,
        val requiresConfirm: Boolean,
        val ok: Boolean,
    )

    data class AgentRecord(
        val id: String,
        val goal: String,
        val mode: String,
        val finalState: String,
        val finalAnswer: String,
        val error: String,
        val activeTabLabel: String,
        val resultLinks: List<SavedAgentLink>,
        val logs: List<SavedAgentLog>,
        val startedAt: Long,
        val finishedAt: Long,
    )

    private const val MAX_STORED_SOURCE_TEXT_CHARS = 6_000
    private val WS_RE = Regex("\\s+")

    private lateinit var helper: SQLiteOpenHelper
    @Volatile private var ioThread: Thread? = null
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ark-ai-history-io").also { ioThread = it } }

    /** Bumped whenever AI or Agent history changes so Compose screens refresh cleanly. */
    val version = mutableIntStateOf(0)

    val isReady: Boolean get() = ::helper.isInitialized

    fun init(ctx: Context) {
        if (::helper.isInitialized) return
        helper = open(ctx, Profiles.aiHistoryDb(Prefs.profile))
    }

    private fun open(ctx: Context, name: String): SQLiteOpenHelper {
        val h = object : SQLiteOpenHelper(ctx.applicationContext, name, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE browse_history(
                        id TEXT PRIMARY KEY,
                        query TEXT NOT NULL,
                        engine_id TEXT NOT NULL,
                        active_depth TEXT NOT NULL,
                        model TEXT NOT NULL,
                        source_count INTEGER NOT NULL,
                        turn_count INTEGER NOT NULL,
                        tldr_preview TEXT NOT NULL,
                        payload TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX idx_browse_updated ON browse_history(updated_at DESC)")
                db.execSQL(
                    """
                    CREATE TABLE agent_history(
                        id TEXT PRIMARY KEY,
                        goal TEXT NOT NULL,
                        mode TEXT NOT NULL,
                        final_state TEXT NOT NULL,
                        final_answer TEXT NOT NULL,
                        error TEXT NOT NULL,
                        tab_label TEXT NOT NULL,
                        payload TEXT NOT NULL,
                        started_at INTEGER NOT NULL,
                        finished_at INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX idx_agent_finished ON agent_history(finished_at DESC)")
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
        }
        h.setWriteAheadLoggingEnabled(true)
        return h
    }

    fun use(ctx: Context, profile: Int) {
        if (!::helper.isInitialized) {
            init(ctx)
            return
        }
        runCatching { io.submit {}.get(5, TimeUnit.SECONDS) }
        val old = helper
        helper = open(ctx, Profiles.aiHistoryDb(profile))
        runCatching { old.close() }
        bump()
    }

    private fun <T> onIo(block: () -> T): T {
        if (Thread.currentThread() === ioThread) return block()
        return io.submit(Callable { block() }).get(10, TimeUnit.SECONDS)
    }

    private fun bump() {
        runCatching {
            Handler(Looper.getMainLooper()).post { version.intValue++ }
        }
    }

    internal fun normalizeBrowseId(query: String): String =
        query.trim().lowercase().replace(WS_RE, " ")

    // ---------------------------------------------------------------- Browse for Me persistence

    fun saveBrowseSession(session: BrowseForMe, engineId: String) {
        if (!::helper.isInitialized) return
        if (session.privateMode || (Prefs.isReady && Prefs.forget)) return
        val currentBrief = session.brief.value ?: return
        val cleanQuery = session.query.trim()
        if (cleanQuery.isEmpty()) return
        val id = normalizeBrowseId(cleanQuery)
        if (id.isEmpty()) return

        // Snapshot mutable Compose state safely on caller thread before moving off-thread.
        val depthName = session.activeDepth.name
        val modelName = session.model.value
        val briefsSnap = session.snapshotBriefsForHistory()
        val sourcesSnap = session.sources.map { s ->
            SavedSource(
                n = s.n,
                url = s.url,
                title = s.title,
                snippet = s.snippet,
                text = s.text.take(MAX_STORED_SOURCE_TEXT_CHARS),
                imageUrl = s.imageUrl,
                statusName = s.status.value.name,
            )
        }
        val heroUrl = session.heroImageUrl.value
        val photosSnap = session.photos.toList()
        val turnsSnap = session.turns.filter { !it.streaming }.map { t ->
            SavedTurn(
                id = t.id,
                roleName = t.role.name,
                text = t.text,
                error = t.error,
                model = t.model,
                thinkingText = t.thinkingText,
                thinkingMs = t.thinkingMs,
            )
        }
        val tldrPreview = currentBrief.tldr
            .ifBlank { currentBrief.sections.firstOrNull()?.bullets?.firstOrNull().orEmpty() }
            .ifBlank { currentBrief.rawFallback }
            .replace("**", "")
            .replace("==", "")
            .replace(WS_RE, " ")
            .trim()
            .take(220)
        val sourceCount = sourcesSnap.count { it.statusName == BrowseForMe.Status.Read.name }.let { if (it > 0) it else sourcesSnap.size }
        val turnCount = turnsSnap.size
        val now = System.currentTimeMillis()
        val createdAt = session.createdAtMs

        val payloadJson = encodeBrowsePayload(
            ParsedBrowsePayload(
                briefs = briefsSnap,
                sources = sourcesSnap,
                heroImageUrl = heroUrl,
                photos = photosSnap,
                turns = turnsSnap,
            ),
        )

        io.execute {
            runCatching {
                val db = helper.writableDatabase
                upsertBrowseRow(
                    db = db,
                    record = BrowseRecord(
                        id = id,
                        query = cleanQuery,
                        engineId = engineId,
                        activeDepth = depthName,
                        model = modelName,
                        sourceCount = sourceCount,
                        turnCount = turnCount,
                        tldrPreview = tldrPreview,
                        payloadJson = payloadJson,
                        createdAt = createdAt,
                        updatedAt = now,
                    ),
                )
                bump()
                if (!Prefs.forget) dev.vis.ark.sync.LocalSync.historyChanged()
            }.onFailure {
                android.util.Log.w("Ark", "Couldn't save Browse for Me history", it)
            }
        }
    }

    private fun upsertBrowseRow(db: SQLiteDatabase, record: BrowseRecord) {
        db.beginTransaction()
        try {
            db.execSQL(
                """
                UPDATE browse_history
                SET query=?, engine_id=?, active_depth=?, model=?, source_count=?, turn_count=?,
                    tldr_preview=?, payload=?, updated_at=?
                WHERE id=?
                """.trimIndent(),
                arrayOf<Any>(
                    record.query,
                    record.engineId,
                    record.activeDepth,
                    record.model,
                    record.sourceCount,
                    record.turnCount,
                    record.tldrPreview,
                    record.payloadJson,
                    record.updatedAt,
                    record.id,
                ),
            )
            val updated = db.rawQuery("SELECT changes()", null).use { it.moveToFirst() && it.getInt(0) > 0 }
            if (!updated) {
                db.execSQL(
                    """
                    INSERT INTO browse_history(
                        id, query, engine_id, active_depth, model, source_count, turn_count,
                        tldr_preview, payload, created_at, updated_at
                    ) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """.trimIndent(),
                    arrayOf<Any>(
                        record.id,
                        record.query,
                        record.engineId,
                        record.activeDepth,
                        record.model,
                        record.sourceCount,
                        record.turnCount,
                        record.tldrPreview,
                        record.payloadJson,
                        record.createdAt,
                        record.updatedAt,
                    ),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getBrowseByQuery(query: String): BrowseRecord? {
        if (!::helper.isInitialized) return null
        val id = normalizeBrowseId(query)
        if (id.isEmpty()) return null
        return runCatching {
            queryBrowse(
                "SELECT id,query,engine_id,active_depth,model,source_count,turn_count,tldr_preview,payload,created_at,updated_at FROM browse_history WHERE id=? LIMIT 1",
                arrayOf(id),
            ).firstOrNull()
        }.getOrNull()
    }

    fun recentBrowse(limit: Int = 200): List<BrowseRecord> {
        if (!::helper.isInitialized) return emptyList()
        return runCatching {
            queryBrowse(
                "SELECT id,query,engine_id,active_depth,model,source_count,turn_count,tldr_preview,payload,created_at,updated_at FROM browse_history ORDER BY updated_at DESC LIMIT $limit",
                emptyArray(),
            )
        }.getOrDefault(emptyList())
    }

    fun searchBrowse(q: String, limit: Int = 200): List<BrowseRecord> {
        if (!::helper.isInitialized) return emptyList()
        val like = "%${q.trim().replace("%", "")}%"
        return runCatching {
            queryBrowse(
                "SELECT id,query,engine_id,active_depth,model,source_count,turn_count,tldr_preview,payload,created_at,updated_at FROM browse_history WHERE query LIKE ? OR tldr_preview LIKE ? ORDER BY updated_at DESC LIMIT $limit",
                arrayOf(like, like),
            )
        }.getOrDefault(emptyList())
    }

    private fun queryBrowse(sql: String, args: Array<String>): List<BrowseRecord> {
        val out = ArrayList<BrowseRecord>()
        helper.readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out += BrowseRecord(
                    id = c.getString(0),
                    query = c.getString(1),
                    engineId = c.getString(2),
                    activeDepth = c.getString(3),
                    model = c.getString(4),
                    sourceCount = c.getInt(5),
                    turnCount = c.getInt(6),
                    tldrPreview = c.getString(7),
                    payloadJson = c.getString(8),
                    createdAt = c.getLong(9),
                    updatedAt = c.getLong(10),
                )
            }
        }
        return out
    }

    fun deleteBrowse(id: String) {
        if (!::helper.isInitialized) return
        io.execute {
            runCatching {
                val removed = helper.writableDatabase.delete("browse_history", "id=?", arrayOf(id))
                bump()
                if (removed > 0 && !Prefs.forget) dev.vis.ark.sync.LocalSync.aiBrowseRemoved(id)
            }
        }
    }

    // ---------------------------------------------------------------- Browser Agent persistence

    fun saveAgentRun(
        runId: Long,
        goal: String,
        mode: AgentPolicy.AgentMode,
        finalState: AgentRunner.State,
        finalAnswer: String?,
        error: String?,
        activeTabLabel: String,
        resultLinks: List<AgentPolicy.ResultLink>,
        logs: List<AgentRunner.StepLog>,
        startedAt: Long,
        finishedAt: Long = System.currentTimeMillis(),
        isPrivate: Boolean = false,
    ) {
        if (!::helper.isInitialized) return
        if (isPrivate || (Prefs.isReady && Prefs.forget)) return
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return

        val recordId = "${runId}_${startedAt}"
        val savedLinks = resultLinks.map { SavedAgentLink(it.label, it.url, it.kind) }
        val savedLogs = logs.map {
            SavedAgentLog(
                step = it.step,
                summary = it.summary,
                riskLevel = it.decision.name,
                requiresConfirm = it.decision == AgentPolicy.RiskDecision.CONFIRM ||
                    it.decision == AgentPolicy.RiskDecision.PAUSE_FOR_USER,
                ok = it.ok,
            )
        }
        val payloadJson = encodeAgentPayload(savedLinks, savedLogs)
        val record = AgentRecord(
            id = recordId,
            goal = cleanGoal,
            mode = mode.name,
            finalState = finalState.name,
            finalAnswer = finalAnswer.orEmpty(),
            error = error.orEmpty(),
            activeTabLabel = activeTabLabel,
            resultLinks = savedLinks,
            logs = savedLogs,
            startedAt = startedAt,
            finishedAt = finishedAt,
        )

        io.execute {
            runCatching {
                upsertAgentRow(helper.writableDatabase, record, payloadJson)
                bump()
                if (!Prefs.forget) dev.vis.ark.sync.LocalSync.historyChanged()
            }.onFailure {
                android.util.Log.w("Ark", "Couldn't save Browser Agent history", it)
            }
        }
    }

    private fun upsertAgentRow(db: SQLiteDatabase, r: AgentRecord, payloadJson: String) {
        db.beginTransaction()
        try {
            db.execSQL(
                """
                UPDATE agent_history
                SET goal=?, mode=?, final_state=?, final_answer=?, error=?, tab_label=?, payload=?, started_at=?, finished_at=?
                WHERE id=?
                """.trimIndent(),
                arrayOf<Any>(
                    r.goal,
                    r.mode,
                    r.finalState,
                    r.finalAnswer,
                    r.error,
                    r.activeTabLabel,
                    payloadJson,
                    r.startedAt,
                    r.finishedAt,
                    r.id,
                ),
            )
            val updated = db.rawQuery("SELECT changes()", null).use { it.moveToFirst() && it.getInt(0) > 0 }
            if (!updated) {
                db.execSQL(
                    """
                    INSERT INTO agent_history(
                        id, goal, mode, final_state, final_answer, error, tab_label, payload, started_at, finished_at
                    ) VALUES(?,?,?,?,?,?,?,?,?,?)
                    """.trimIndent(),
                    arrayOf<Any>(
                        r.id,
                        r.goal,
                        r.mode,
                        r.finalState,
                        r.finalAnswer,
                        r.error,
                        r.activeTabLabel,
                        payloadJson,
                        r.startedAt,
                        r.finishedAt,
                    ),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun recentAgent(limit: Int = 200): List<AgentRecord> {
        if (!::helper.isInitialized) return emptyList()
        return runCatching {
            queryAgent(
                "SELECT id,goal,mode,final_state,final_answer,error,tab_label,payload,started_at,finished_at FROM agent_history ORDER BY finished_at DESC LIMIT $limit",
                emptyArray(),
            )
        }.getOrDefault(emptyList())
    }

    fun searchAgent(q: String, limit: Int = 200): List<AgentRecord> {
        if (!::helper.isInitialized) return emptyList()
        val like = "%${q.trim().replace("%", "")}%"
        return runCatching {
            queryAgent(
                "SELECT id,goal,mode,final_state,final_answer,error,tab_label,payload,started_at,finished_at FROM agent_history WHERE goal LIKE ? OR final_answer LIKE ? OR error LIKE ? ORDER BY finished_at DESC LIMIT $limit",
                arrayOf(like, like, like),
            )
        }.getOrDefault(emptyList())
    }

    private fun queryAgent(sql: String, args: Array<String>): List<AgentRecord> {
        val out = ArrayList<AgentRecord>()
        helper.readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val (links, logs) = decodeAgentPayload(c.getString(7))
                out += AgentRecord(
                    id = c.getString(0),
                    goal = c.getString(1),
                    mode = c.getString(2),
                    finalState = c.getString(3),
                    finalAnswer = c.getString(4),
                    error = c.getString(5),
                    activeTabLabel = c.getString(6),
                    resultLinks = links,
                    logs = logs,
                    startedAt = c.getLong(8),
                    finishedAt = c.getLong(9),
                )
            }
        }
        return out
    }

    fun deleteAgent(id: String) {
        if (!::helper.isInitialized) return
        io.execute {
            runCatching {
                val removed = helper.writableDatabase.delete("agent_history", "id=?", arrayOf(id))
                bump()
                if (removed > 0 && !Prefs.forget) dev.vis.ark.sync.LocalSync.aiAgentRemoved(id)
            }
        }
    }

    // ---------------------------------------------------------------- Clear & counts

    fun countTotal(): Int {
        if (!::helper.isInitialized) return 0
        return runCatching {
            val b = helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM browse_history", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            val a = helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM agent_history", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            b + a
        }.getOrDefault(0)
    }

    fun clear(recordSyncTombstone: Boolean = true, onDone: (() -> Unit)? = null) {
        if (!::helper.isInitialized) {
            if (onDone != null) Handler(Looper.getMainLooper()).post(onDone)
            return
        }
        io.execute {
            runCatching {
                val db = helper.writableDatabase
                db.delete("browse_history", null, null)
                db.delete("agent_history", null, null)
            }
            bump()
            if (recordSyncTombstone && !Prefs.forget) dev.vis.ark.sync.LocalSync.aiHistoryCleared()
            if (onDone != null) Handler(Looper.getMainLooper()).post(onDone)
        }
    }

    // ---------------------------------------------------------------- Backup export / restore & Local Sync

    fun dump(ctx: Context, profile: Int): JSONObject = dumpSince(ctx, profile, 0L)

    fun dumpSince(ctx: Context, profile: Int, sinceMs: Long = 0L): JSONObject {
        return runCatching {
            onIo {
                val root = JSONObject()
                val browseArr = JSONArray()
                val agentArr = JSONArray()
                val h = if (profile == Prefs.profile && ::helper.isInitialized) helper else open(ctx, Profiles.aiHistoryDb(profile))
                runCatching {
                    val browseCursor = if (sinceMs > 0L) {
                        h.readableDatabase.rawQuery(
                            "SELECT id,query,engine_id,active_depth,model,source_count,turn_count,tldr_preview,payload,created_at,updated_at FROM browse_history WHERE updated_at >= ? ORDER BY updated_at DESC LIMIT 2000",
                            arrayOf(sinceMs.toString()),
                        )
                    } else {
                        h.readableDatabase.rawQuery(
                            "SELECT id,query,engine_id,active_depth,model,source_count,turn_count,tldr_preview,payload,created_at,updated_at FROM browse_history ORDER BY updated_at DESC LIMIT 2000",
                            null,
                        )
                    }
                    browseCursor.use { c ->
                        while (c.moveToNext()) {
                            browseArr.put(
                                JSONObject()
                                    .put("id", c.getString(0))
                                    .put("query", c.getString(1))
                                    .put("engineId", c.getString(2))
                                    .put("activeDepth", c.getString(3))
                                    .put("model", c.getString(4))
                                    .put("sourceCount", c.getInt(5))
                                    .put("turnCount", c.getInt(6))
                                    .put("tldrPreview", c.getString(7))
                                    .put("payload", c.getString(8))
                                    .put("createdAt", c.getLong(9))
                                    .put("updatedAt", c.getLong(10)),
                            )
                        }
                    }
                    val agentCursor = if (sinceMs > 0L) {
                        h.readableDatabase.rawQuery(
                            "SELECT id,goal,mode,final_state,final_answer,error,tab_label,payload,started_at,finished_at FROM agent_history WHERE finished_at >= ? ORDER BY finished_at DESC LIMIT 2000",
                            arrayOf(sinceMs.toString()),
                        )
                    } else {
                        h.readableDatabase.rawQuery(
                            "SELECT id,goal,mode,final_state,final_answer,error,tab_label,payload,started_at,finished_at FROM agent_history ORDER BY finished_at DESC LIMIT 2000",
                            null,
                        )
                    }
                    agentCursor.use { c ->
                        while (c.moveToNext()) {
                            agentArr.put(
                                JSONObject()
                                    .put("id", c.getString(0))
                                    .put("goal", c.getString(1))
                                    .put("mode", c.getString(2))
                                    .put("finalState", c.getString(3))
                                    .put("finalAnswer", c.getString(4))
                                    .put("error", c.getString(5))
                                    .put("tabLabel", c.getString(6))
                                    .put("payload", c.getString(7))
                                    .put("startedAt", c.getLong(8))
                                    .put("finishedAt", c.getLong(9)),
                            )
                        }
                    }
                }
                if (!::helper.isInitialized || h !== helper) runCatching { h.close() }
                root.put("browse", browseArr).put("agent", agentArr)
            }
        }.getOrDefault(JSONObject())
    }

    fun applyTombstones(
        ctx: Context,
        profile: Int,
        browseTombs: Map<String, Long>,
        agentTombs: Map<String, Long>,
        clearAt: Long,
    ) {
        if (browseTombs.isEmpty() && agentTombs.isEmpty() && clearAt <= 0L) return
        runCatching {
            onIo {
                val h = if (profile == Prefs.profile && ::helper.isInitialized) helper else open(ctx, Profiles.aiHistoryDb(profile))
                var changed = false
                runCatching {
                    val db = h.writableDatabase
                    db.beginTransaction()
                    try {
                        if (clearAt > 0L) {
                            changed = db.delete("browse_history", "updated_at <= ?", arrayOf(clearAt.toString())) > 0 || changed
                            changed = db.delete("agent_history", "finished_at <= ?", arrayOf(clearAt.toString())) > 0 || changed
                        }
                        browseTombs.forEach { (id, at) ->
                            if (at > 0L && id.isNotBlank()) {
                                changed = db.delete("browse_history", "id=? AND updated_at <= ?", arrayOf(id, at.toString())) > 0 || changed
                            }
                        }
                        agentTombs.forEach { (id, at) ->
                            if (at > 0L && id.isNotBlank()) {
                                changed = db.delete("agent_history", "id=? AND finished_at <= ?", arrayOf(id, at.toString())) > 0 || changed
                            }
                        }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }
                if (!::helper.isInitialized || h !== helper) runCatching { h.close() }
                if (changed) bump()
            }
        }
    }

    fun merge(ctx: Context, profile: Int, data: JSONObject) {
        val browseArr = data.optJSONArray("browse") ?: JSONArray()
        val agentArr = data.optJSONArray("agent") ?: JSONArray()
        if (browseArr.length() == 0 && agentArr.length() == 0) return
        runCatching {
            onIo {
                val h = if (profile == Prefs.profile && ::helper.isInitialized) helper else open(ctx, Profiles.aiHistoryDb(profile))
                runCatching {
                    val db = h.writableDatabase
                    for (i in 0 until browseArr.length()) {
                        val o = browseArr.optJSONObject(i) ?: continue
                        val id = o.optString("id").ifBlank { normalizeBrowseId(o.optString("query")) }
                        val query = o.optString("query")
                        if (id.isBlank() || query.isBlank()) continue
                        val incomingUpdated = o.optLong("updatedAt", 0L)
                        val existingUpdated = db.rawQuery(
                            "SELECT updated_at FROM browse_history WHERE id=? LIMIT 1",
                            arrayOf(id),
                        ).use { if (it.moveToFirst()) it.getLong(0) else -1L }
                        if (existingUpdated >= incomingUpdated && existingUpdated > 0L) continue
                        upsertBrowseRow(
                            db,
                            BrowseRecord(
                                id = id,
                                query = query,
                                engineId = o.optString("engineId"),
                                activeDepth = o.optString("activeDepth", AiSummary.SummaryDepth.Balanced.name),
                                model = o.optString("model"),
                                sourceCount = o.optInt("sourceCount"),
                                turnCount = o.optInt("turnCount"),
                                tldrPreview = o.optString("tldrPreview"),
                                payloadJson = o.optString("payload"),
                                createdAt = o.optLong("createdAt", incomingUpdated),
                                updatedAt = incomingUpdated,
                            ),
                        )
                    }
                    for (i in 0 until agentArr.length()) {
                        val o = agentArr.optJSONObject(i) ?: continue
                        val id = o.optString("id")
                        val goal = o.optString("goal")
                        if (id.isBlank() || goal.isBlank()) continue
                        val incomingFinished = o.optLong("finishedAt", 0L)
                        val existingFinished = db.rawQuery(
                            "SELECT finished_at FROM agent_history WHERE id=? LIMIT 1",
                            arrayOf(id),
                        ).use { if (it.moveToFirst()) it.getLong(0) else -1L }
                        if (existingFinished >= incomingFinished && existingFinished > 0L) continue
                        upsertAgentRow(
                            db,
                            AgentRecord(
                                id = id,
                                goal = goal,
                                mode = o.optString("mode", AgentPolicy.AgentMode.Normal.name),
                                finalState = o.optString("finalState", AgentRunner.State.Completed.name),
                                finalAnswer = o.optString("finalAnswer"),
                                error = o.optString("error"),
                                activeTabLabel = o.optString("tabLabel"),
                                resultLinks = emptyList(),
                                logs = emptyList(),
                                startedAt = o.optLong("startedAt", incomingFinished),
                                finishedAt = incomingFinished,
                            ),
                            o.optString("payload"),
                        )
                    }
                }
                if (!::helper.isInitialized || h !== helper) runCatching { h.close() }
                bump()
            }
        }
    }

    // ---------------------------------------------------------------- JSON codecs

    fun encodeBrowsePayload(payload: ParsedBrowsePayload): String {
        val briefsArr = JSONArray()
        payload.briefs.forEach { b ->
            val factsArr = JSONArray()
            b.keyFacts.forEach { f ->
                factsArr.put(JSONObject().put("l", f.label).put("v", f.value))
            }
            val secsArr = JSONArray()
            b.sections.forEach { sec ->
                val bulletsArr = JSONArray()
                sec.bullets.forEach { bulletsArr.put(it) }
                secsArr.put(JSONObject().put("h", sec.heading).put("i", sec.icon).put("b", bulletsArr))
            }
            val topicsArr = JSONArray().apply { b.topics.forEach { put(it) } }
            val qArr = JSONArray().apply { b.suggestedQuestions.forEach { put(it) } }
            briefsArr.put(
                JSONObject()
                    .put("depth", b.depthName)
                    .put("category", b.category)
                    .put("tldr", b.tldr)
                    .put("facts", factsArr)
                    .put("sections", secsArr)
                    .put("topics", topicsArr)
                    .put("questions", qArr)
                    .put("rawFallback", b.rawFallback)
                    .put("thinkingText", b.thinkingText)
                    .put("thinkingSec", b.thinkingElapsedSec)
                    .put("model", b.model),
            )
        }

        val sourcesArr = JSONArray()
        payload.sources.forEach { s ->
            sourcesArr.put(
                JSONObject()
                    .put("n", s.n)
                    .put("url", s.url)
                    .put("title", s.title)
                    .put("snippet", s.snippet)
                    .put("text", s.text)
                    .put("img", s.imageUrl)
                    .put("status", s.statusName),
            )
        }

        val photosArr = JSONArray()
        payload.photos.forEach { p ->
            photosArr.put(JSONObject().put("u", p.url).put("c", p.caption))
        }

        val turnsArr = JSONArray()
        payload.turns.forEach { t ->
            turnsArr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("role", t.roleName)
                    .put("text", t.text)
                    .put("error", t.error ?: JSONObject.NULL)
                    .put("model", t.model)
                    .put("think", t.thinkingText)
                    .put("thinkMs", t.thinkingMs),
            )
        }

        return JSONObject()
            .put("briefs", briefsArr)
            .put("sources", sourcesArr)
            .put("hero", payload.heroImageUrl)
            .put("photos", photosArr)
            .put("turns", turnsArr)
            .toString()
    }

    fun decodeBrowsePayload(raw: String): ParsedBrowsePayload {
        if (raw.isBlank()) return ParsedBrowsePayload(emptyList(), emptyList(), "", emptyList(), emptyList())
        return runCatching {
            val o = JSONObject(raw)
            val briefs = ArrayList<SavedBriefEntry>()
            val briefsArr = o.optJSONArray("briefs") ?: JSONArray()
            for (i in 0 until briefsArr.length()) {
                val bo = briefsArr.optJSONObject(i) ?: continue
                val facts = ArrayList<AiSummary.KeyFact>()
                val fArr = bo.optJSONArray("facts") ?: JSONArray()
                for (j in 0 until fArr.length()) {
                    fArr.optJSONObject(j)?.let { f -> facts += AiSummary.KeyFact(f.optString("l"), f.optString("v")) }
                }
                val secs = ArrayList<AiSummary.Section>()
                val sArr = bo.optJSONArray("sections") ?: JSONArray()
                for (j in 0 until sArr.length()) {
                    val so = sArr.optJSONObject(j) ?: continue
                    val bArr = so.optJSONArray("b") ?: JSONArray()
                    val bullets = ArrayList<String>(bArr.length())
                    for (k in 0 until bArr.length()) bArr.optString(k).takeIf { it.isNotBlank() }?.let { bullets += it }
                    secs += AiSummary.Section(so.optString("h"), so.optString("i", "summary"), bullets)
                }
                val topics = ArrayList<String>()
                (bo.optJSONArray("topics") ?: JSONArray()).let { arr ->
                    for (j in 0 until arr.length()) arr.optString(j).takeIf { it.isNotBlank() }?.let { topics += it }
                }
                val questions = ArrayList<String>()
                (bo.optJSONArray("questions") ?: JSONArray()).let { arr ->
                    for (j in 0 until arr.length()) arr.optString(j).takeIf { it.isNotBlank() }?.let { questions += it }
                }
                briefs += SavedBriefEntry(
                    depthName = bo.optString("depth", AiSummary.SummaryDepth.Balanced.name),
                    category = bo.optString("category"),
                    tldr = bo.optString("tldr"),
                    keyFacts = facts,
                    sections = secs,
                    topics = topics,
                    suggestedQuestions = questions,
                    rawFallback = bo.optString("rawFallback"),
                    thinkingText = bo.optString("thinkingText"),
                    thinkingElapsedSec = bo.optInt("thinkingSec"),
                    model = bo.optString("model"),
                )
            }

            val sources = ArrayList<SavedSource>()
            val sArr = o.optJSONArray("sources") ?: JSONArray()
            for (i in 0 until sArr.length()) {
                val so = sArr.optJSONObject(i) ?: continue
                sources += SavedSource(
                    n = so.optInt("n", i + 1),
                    url = so.optString("url"),
                    title = so.optString("title"),
                    snippet = so.optString("snippet"),
                    text = so.optString("text"),
                    imageUrl = so.optString("img"),
                    statusName = so.optString("status", BrowseForMe.Status.Read.name),
                )
            }

            val photos = ArrayList<SummaryChat.GalleryPhoto>()
            val pArr = o.optJSONArray("photos") ?: JSONArray()
            for (i in 0 until pArr.length()) {
                val po = pArr.optJSONObject(i) ?: continue
                val u = po.optString("u")
                if (u.isNotBlank()) photos += SummaryChat.GalleryPhoto(u, po.optString("c"))
            }

            val turns = ArrayList<SavedTurn>()
            val tArr = o.optJSONArray("turns") ?: JSONArray()
            for (i in 0 until tArr.length()) {
                val to = tArr.optJSONObject(i) ?: continue
                turns += SavedTurn(
                    id = to.optLong("id", (i + 1).toLong()),
                    roleName = to.optString("role", SummaryChat.Role.User.name),
                    text = to.optString("text"),
                    error = to.optString("error").takeIf { it.isNotBlank() && it != "null" },
                    model = to.optString("model"),
                    thinkingText = to.optString("think"),
                    thinkingMs = to.optLong("thinkMs", 0L),
                )
            }

            ParsedBrowsePayload(
                briefs = briefs,
                sources = sources,
                heroImageUrl = o.optString("hero"),
                photos = photos,
                turns = turns,
            )
        }.getOrDefault(ParsedBrowsePayload(emptyList(), emptyList(), "", emptyList(), emptyList()))
    }

    fun encodeAgentPayload(links: List<SavedAgentLink>, logs: List<SavedAgentLog>): String {
        val linksArr = JSONArray()
        links.forEach { l ->
            linksArr.put(JSONObject().put("l", l.label).put("u", l.url).put("k", l.kind))
        }
        val logsArr = JSONArray()
        logs.forEach { log ->
            logsArr.put(
                JSONObject()
                    .put("s", log.step)
                    .put("m", log.summary)
                    .put("r", log.riskLevel)
                    .put("c", log.requiresConfirm)
                    .put("ok", log.ok),
            )
        }
        return JSONObject().put("links", linksArr).put("logs", logsArr).toString()
    }

    fun decodeAgentPayload(raw: String): Pair<List<SavedAgentLink>, List<SavedAgentLog>> {
        if (raw.isBlank()) return emptyList<SavedAgentLink>() to emptyList()
        return runCatching {
            val o = JSONObject(raw)
            val links = ArrayList<SavedAgentLink>()
            val lArr = o.optJSONArray("links") ?: JSONArray()
            for (i in 0 until lArr.length()) {
                val lo = lArr.optJSONObject(i) ?: continue
                val u = lo.optString("u")
                val l = lo.optString("l")
                if (u.isNotBlank() || l.isNotBlank()) links += SavedAgentLink(l, u, lo.optString("k", "open"))
            }
            val logs = ArrayList<SavedAgentLog>()
            val gArr = o.optJSONArray("logs") ?: JSONArray()
            for (i in 0 until gArr.length()) {
                val go = gArr.optJSONObject(i) ?: continue
                logs += SavedAgentLog(
                    step = go.optInt("s"),
                    summary = go.optString("m"),
                    riskLevel = go.optString("r", AgentPolicy.RiskDecision.ALLOW.name),
                    requiresConfirm = go.optBoolean("c", false),
                    ok = go.optBoolean("ok", true),
                )
            }
            links to logs
        }.getOrDefault(emptyList<SavedAgentLink>() to emptyList())
    }
}
