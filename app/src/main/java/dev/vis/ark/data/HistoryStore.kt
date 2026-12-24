package dev.vis.ark.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.runtime.mutableIntStateOf
import dev.vis.ark.sync.LocalSyncMerge
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class HistoryEntry(val url: String, val title: String, val visits: Int, val lastVisit: Long)

/** Simple SQLite browsing history. Writes go to a single background thread. */
object HistoryStore {
    private lateinit var helper: SQLiteOpenHelper
    @Volatile private var ioThread: Thread? = null
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "ark-history-io").also { ioThread = it } }

    private fun <T> onHistoryIo(block: () -> T): T {
        if (Thread.currentThread() === ioThread) return block()
        return io.submit(Callable { block() }).get(10, TimeUnit.SECONDS)
    }

    /** Bumped whenever history changes so Compose screens can refresh. */
    val version = mutableIntStateOf(0)

    fun init(ctx: Context) {
        if (::helper.isInitialized) return
        helper = open(ctx, Profiles.historyDb(Prefs.profile))
    }

    private fun open(ctx: Context, name: String): SQLiteOpenHelper {
        val h = object : SQLiteOpenHelper(ctx.applicationContext, name, null, 1) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL("CREATE TABLE history(url TEXT PRIMARY KEY, title TEXT, visits INTEGER, last INTEGER)")
                db.execSQL("CREATE INDEX idx_last ON history(last)")
            }

            override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}
        }
        // Write-ahead logging: recording a visit never blocks the address bar's history lookups (and vice versa).
        h.setWriteAheadLoggingEnabled(true)
        return h
    }

    /** Switches to another profile's history (after any writes still queued for the old one). */
    fun use(ctx: Context, profile: Int) {
        runCatching { io.submit { }.get() }
        val old = helper
        helper = open(ctx, Profiles.historyDb(profile))
        runCatching { old.close() }
        sites = emptyList()
        bump()
    }

    private fun bump() { sitesStale = true; android.os.Handler(android.os.Looper.getMainLooper()).post { version.intValue++ } }

    // ---------------------------------------------------------------- address completion
    //
    // The sites you actually go to, best first, kept in memory so that finishing an address as it's typed is
    // a scan of a short list and never a database query per keystroke. A site's weight is its visits, fading
    // with a 30-day half-life-ish curve, so last month's habit loses to this week's.

    @Volatile private var sites: List<Pair<String, Double>> = emptyList()
    @Volatile private var sitesStale = true
    @Volatile private var sitesLoading = false

    /** Sites worth offering before there is any history. */
    private val known = listOf(
        "google.com", "youtube.com", "wikipedia.org", "github.com", "reddit.com", "amazon.com", "x.com", "instagram.com", "facebook.com",
        "duckduckgo.com", "netflix.com", "twitch.tv", "stackoverflow.com", "linkedin.com", "whatsapp.com", "openstreetmap.org", "news.ycombinator.com",
    )

    /** Rebuilds the list if history changed since it was built. Cheap to call often. */
    fun warmSites() {
        if (!sitesStale || sitesLoading || !::helper.isInitialized) return
        sitesLoading = true
        io.execute {
            runCatching {
                val now = System.currentTimeMillis()
                val score = HashMap<String, Double>()
                helper.readableDatabase.rawQuery("SELECT url,visits,last FROM history", null).use { c ->
                    while (c.moveToNext()) {
                        val host = hostOf(c.getString(0)) ?: continue
                        val days = (now - c.getLong(2)) / 86_400_000.0
                        val w = c.getInt(1) * Math.exp(-days / 30.0)
                        score[host] = (score[host] ?: 0.0) + w
                        // ...and under its name without the subdomain, a touch lower so the exact host wins a tie.
                        val dot = host.indexOf('.')
                        if (dot > 0 && host.indexOf('.', dot + 1) > 0) host.substring(dot + 1).let { parent -> score[parent] = (score[parent] ?: 0.0) + w * 0.9 }
                    }
                }
                sites = score.entries.sortedByDescending { it.value }.map { it.key to it.value }
                sitesStale = false
            }
            sitesLoading = false
        }
    }

    private fun hostOf(url: String): String? {
        val start = url.indexOf("://").takeIf { it > 0 }?.plus(3) ?: return null
        var end = url.length
        for (i in start until url.length) { val ch = url[i]; if (ch == '/' || ch == '?' || ch == '#' || ch == ':') { end = i; break } }
        return url.substring(start, end).lowercase().removePrefix("www.").takeIf { it.contains('.') }
    }

    /**
     * What [typed] is most likely the start of: the text with the rest of a site's address added
     * ("git" → "github.com"), or null. Only finishes host names, from two characters on.
     */
    fun complete(typed: String, extra: List<String> = emptyList(), includeHistory: Boolean = true): String? {
        if (typed.length < 2 || typed.any { it == ' ' || it == '/' || it == '?' }) return null
        val bare = typed.lowercase().removePrefix("https://").removePrefix("http://").removePrefix("www.")
        if (bare.isEmpty() || bare.contains(':')) return null
        val hit = (if (includeHistory) sites.firstOrNull { it.first.length > bare.length && it.first.startsWith(bare) }?.first else null)
            ?: extra.firstOrNull { it.length > bare.length && it.startsWith(bare) }
            ?: known.firstOrNull { it.length > bare.length && it.startsWith(bare) }
            ?: return null
        return typed + hit.substring(bare.length)
    }

    fun visit(url: String, title: String?) {
        if (!url.startsWith("http")) return
        io.execute {
            // No UPSERT ("ON CONFLICT … DO UPDATE"): it needs SQLite 3.24, and Android 8–10 ship older
            // versions, where it threw on the first page visited and took the whole app down.
            // Update the existing row, or insert a new one; [io] is a single thread, so nothing races.
            runCatching {
                val db = helper.writableDatabase
                val now = System.currentTimeMillis()
                db.beginTransaction()
                try {
                    db.execSQL(
                        "UPDATE history SET visits=visits+1, last=?, title=CASE WHEN ?<>'' THEN ? ELSE title END WHERE url=?",
                        arrayOf<Any>(now, title ?: "", title ?: "", url)
                    )
                    val updated = db.rawQuery("SELECT changes()", null).use { it.moveToFirst() && it.getInt(0) > 0 }
                    if (!updated) db.execSQL("INSERT INTO history(url,title,visits,last) VALUES(?,?,1,?)", arrayOf<Any>(url, title ?: "", now))
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                bump()
                if (!Prefs.forget) dev.vis.ark.sync.LocalSync.historyChanged()
            }.onFailure { android.util.Log.w("Ark", "Couldn't save a history visit", it) }
        }
    }

    fun setTitle(url: String, title: String) {
        if (title.isBlank() || !url.startsWith("http")) return
        io.execute {
            val changed = runCatching {
                helper.writableDatabase.update("history", ContentValues().apply { put("title", title) }, "url=?", arrayOf(url))
            }.getOrDefault(0)
            if (changed > 0 && !Prefs.forget) dev.vis.ark.sync.LocalSync.historyChanged()
        }
    }

    private fun query(sql: String, args: Array<String>): List<HistoryEntry> {
        val out = ArrayList<HistoryEntry>()
        helper.readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out += HistoryEntry(c.getString(0), c.getString(1) ?: "", c.getInt(2), c.getLong(3))
        }
        return out
    }

    fun recent(limit: Int = 50): List<HistoryEntry> =
        query("SELECT url,title,visits,last FROM history ORDER BY last DESC LIMIT $limit", emptyArray())

    fun search(q: String, limit: Int = 6): List<HistoryEntry> {
        val like = "%${q.replace("%", "")}%"
        return query(
            "SELECT url,title,visits,last FROM history WHERE url LIKE ? OR title LIKE ? ORDER BY visits DESC, last DESC LIMIT $limit",
            arrayOf(like, like)
        )
    }

    fun delete(url: String) = io.execute {
        val removed = helper.writableDatabase.delete("history", "url=?", arrayOf(url))
        bump()
        if (removed > 0 && !Prefs.forget) dev.vis.ark.sync.LocalSync.historyRemoved(url)
    }

    fun clear(recordSyncTombstone: Boolean = !Prefs.forget) = io.execute {
        helper.writableDatabase.delete("history", null, null)
        bump()
        if (recordSyncTombstone && !Prefs.forget) {
            dev.vis.ark.sync.LocalSync.historyCleared(0L, emptyList())
        }
    }

    /** Deletes history entries visited at or after [cutoffMs] (or all when [cutoffMs] <= 0). */
    fun deleteSince(cutoffMs: Long, onDone: (() -> Unit)? = null) = io.execute {
        val affected = ArrayList<String>()
        runCatching {
            val db = helper.writableDatabase
            if (cutoffMs <= 0L) {
                db.delete("history", null, null)
            } else {
                db.rawQuery("SELECT url FROM history WHERE last >= ?", arrayOf(cutoffMs.toString())).use { c ->
                    while (c.moveToNext()) affected += c.getString(0)
                }
                db.delete("history", "last >= ?", arrayOf(cutoffMs.toString()))
            }
        }
        bump()
        if (!Prefs.forget) dev.vis.ark.sync.LocalSync.historyCleared(cutoffMs, affected)
        if (onDone != null) android.os.Handler(android.os.Looper.getMainLooper()).post(onDone)
    }

    /** Every row of one profile's history database (blocking; for the backup). */
    fun dump(ctx: Context, profile: Int): org.json.JSONArray = dumpSince(ctx, profile, 0L)

    /** History rows for [profile] visited at or after [sinceMs] (blocking, serialized on history IO). */
    fun dumpSince(ctx: Context, profile: Int, sinceMs: Long = 0L, limit: Int = 20_000): org.json.JSONArray =
        runCatching {
            onHistoryIo {
                val arr = org.json.JSONArray()
                val h = if (profile == Prefs.profile && ::helper.isInitialized) helper else open(ctx, Profiles.historyDb(profile))
                runCatching {
                    val cursor = if (sinceMs > 0L) {
                        h.readableDatabase.rawQuery(
                            "SELECT url,title,visits,last FROM history WHERE last >= ? ORDER BY last DESC LIMIT $limit",
                            arrayOf(sinceMs.toString()),
                        )
                    } else {
                        h.readableDatabase.rawQuery(
                            "SELECT url,title,visits,last FROM history ORDER BY last DESC LIMIT $limit",
                            null,
                        )
                    }
                    cursor.use { c ->
                        while (c.moveToNext()) {
                            arr.put(org.json.JSONArray().put(c.getString(0)).put(c.getString(1) ?: "").put(c.getInt(2)).put(c.getLong(3)))
                        }
                    }
                }
                if (h !== helper) runCatching { h.close() }
                arr
            }
        }.getOrDefault(org.json.JSONArray())

    /** Merges rows from a backup or sync into one profile's history (blocking, serialized on history IO). */
    fun merge(ctx: Context, profile: Int, rows: org.json.JSONArray) {
        if (rows.length() == 0) return
        runCatching {
            onHistoryIo {
                val h = if (profile == Prefs.profile && ::helper.isInitialized) helper else open(ctx, Profiles.historyDb(profile))
                runCatching {
                    val db = h.writableDatabase
                    db.beginTransaction()
                    try {
                        for (i in 0 until rows.length()) {
                            val r = rows.getJSONArray(i)
                            val url = r.getString(0)
                            val title = r.optString(1)
                            val visits = r.optInt(2)
                            val last = r.optLong(3)
                            db.execSQL("INSERT OR IGNORE INTO history(url,title,visits,last) VALUES(?,?,?,?)", arrayOf<Any>(url, title, visits, last))
                            db.execSQL(
                                "UPDATE history SET visits=max(visits,?), last=max(last,?), title=CASE WHEN ?<>'' AND (? > last OR title IS NULL OR title='') THEN ? ELSE title END WHERE url=?",
                                arrayOf<Any>(visits, last, title, last, title, url),
                            )
                        }
                        db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                }
                if (h !== helper) runCatching { h.close() }
                bump()
            }
        }
    }

    /** Applies remote history deletion and clear tombstones to [profile] (blocking, serialized on history IO). */
    fun applyTombstones(
        ctx: Context,
        profile: Int,
        deletedUrlsWithAt: Map<String, Long>,
        clearAt: Long,
    ) {
        if (clearAt <= 0L && deletedUrlsWithAt.isEmpty()) return
        runCatching {
            onHistoryIo {
                val h = if (profile == Prefs.profile && ::helper.isInitialized) helper else open(ctx, Profiles.historyDb(profile))
                var changed = false
                runCatching {
                    val db = h.writableDatabase
                    db.beginTransaction()
                    try {
                        if (clearAt > 0L) {
                            if (db.delete("history", "last <= ?", arrayOf(clearAt.toString())) > 0) {
                                changed = true
                            }
                        }
                        if (deletedUrlsWithAt.isNotEmpty()) {
                            val toDelete = ArrayList<String>()
                            db.rawQuery("SELECT url, last FROM history", null).use { c ->
                                while (c.moveToNext()) {
                                    val u = c.getString(0)
                                    val last = c.getLong(1)
                                    val delAt = deletedUrlsWithAt[LocalSyncMerge.normalizeUrlKey(u)] ?: 0L
                                    if (delAt > last) toDelete += u
                                }
                            }
                            toDelete.forEach { u ->
                                if (db.delete("history", "url=?", arrayOf(u)) > 0) changed = true
                            }
                        }
                        db.setTransactionSuccessful()
                    } finally { db.endTransaction() }
                }
                if (h !== helper) runCatching { h.close() }
                if (changed) bump()
            }
        }
    }

    fun count(): Int = helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM history", null).use { it.moveToFirst(); it.getInt(0) }

    fun countSince(cutoffMs: Long): Int =
        if (cutoffMs <= 0L) count()
        else helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM history WHERE last >= ?", arrayOf(cutoffMs.toString())).use { it.moveToFirst(); it.getInt(0) }
}
