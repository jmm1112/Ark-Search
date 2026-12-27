package dev.vis.ark.sync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import android.util.Base64
import dev.vis.ark.browser.Browser
import dev.vis.ark.browser.Engine
import dev.vis.ark.data.DomainRules
import dev.vis.ark.data.HistoryStore
import dev.vis.ark.data.Pin
import dev.vis.ark.data.Prefs
import dev.vis.ark.data.Profiles
import dev.vis.ark.data.Saved
import dev.vis.ark.data.Spaces
import dev.vis.ark.data.Vault
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Builds and merges encrypted JSON snapshots for both continuous Local Sync
 * and One-Time Transfer bundles.
 */
internal object LocalSyncSnapshot {
    data class MergeSummary(
        val appliedCategories: List<String>,
        val remoteTabs: List<SyncPolicy.SyncedTab>,
        val profilesAdded: Int,
        val tabsImported: Int,
        val vaultImported: Int,
        val bookmarksMerged: Int,
    )

    private fun <T> onMain(block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return runCatching(block).getOrNull()
        }
        var out: T? = null
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            out = runCatching(block).getOrNull()
            latch.countDown()
        }
        latch.await(8, TimeUnit.SECONDS)
        return out
    }

    private fun tabsFile(ctx: Context, profileId: Int): AtomicFile =
        AtomicFile(File(File(ctx.filesDir, Profiles.sessionDir(profileId)), "tabs.json"))

    private fun snapshotProfileTabs(ctx: Context, profileId: Int): List<SyncPolicy.SyncedTab> {
        val profName = Profiles.list.firstOrNull { it.id == profileId }?.name ?: "Personal"
        if (profileId == Prefs.profile) {
            val live = onMain {
                if (Prefs.forget) emptyList()
                else Browser.tabs.filter { !it.private && it.url.isNotBlank() && it.url != "about:blank" }
                    .map {
                        SyncPolicy.SyncedTab(
                            title = it.displayTitle.ifBlank { it.url },
                            url = it.url,
                            profileName = profName,
                            lastUsed = it.lastUsed,
                        )
                    }
            }
            if (live != null) return live
        }
        val out = ArrayList<SyncPolicy.SyncedTab>()
        runCatching {
            val o = JSONObject(String(tabsFile(ctx, profileId).readFully(), Charsets.UTF_8))
            val arr = o.optJSONArray("tabs") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                val url = t.optString("url")
                if (url.isNotBlank() && url != "about:blank") {
                    out += SyncPolicy.SyncedTab(
                        title = t.optString("title").ifBlank { url },
                        url = url,
                        profileName = profName,
                        lastUsed = t.optLong("used"),
                    )
                }
            }
        }
        return out
    }

    private data class TransferTab(
        val url: String,
        val title: String,
        val desktop: Boolean,
        val pinned: Boolean,
        val spaceUuid: String,
        val browseQuery: String? = null,
        val browseEngine: String? = null,
        val browseAi: Boolean = true,
    )

    private fun snapshotProfileTabsForTransfer(ctx: Context, profileId: Int): List<TransferTab> {
        if (profileId == Prefs.profile) {
            val live = onMain {
                if (Prefs.forget) emptyList()
                else Browser.tabs.filter { !it.private && it.url.isNotBlank() && it.url != "about:blank" }
                    .map {
                        TransferTab(
                            url = it.url,
                            title = it.displayTitle.ifBlank { it.url },
                            desktop = it.desktop,
                            pinned = it.pinned,
                            spaceUuid = if (it.space > 0) Spaces.uuidOf(it.space) else "",
                            browseQuery = it.browseQuery?.takeIf { q -> q.isNotBlank() },
                            browseEngine = it.browseEngineId?.takeIf { e -> e.isNotBlank() },
                            browseAi = it.browseShowingAi,
                        )
                    }
            }
            if (live != null) return live
        }
        val out = ArrayList<TransferTab>()
        runCatching {
            val o = JSONObject(String(tabsFile(ctx, profileId).readFully(), Charsets.UTF_8))
            val arr = o.optJSONArray("tabs") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                val url = t.optString("url")
                if (url.isNotBlank() && url != "about:blank") {
                    val spaceId = t.optInt("space")
                    out += TransferTab(
                        url = url,
                        title = t.optString("title").ifBlank { url },
                        desktop = t.optBoolean("desktop"),
                        pinned = t.optBoolean("pinned"),
                        spaceUuid = if (spaceId > 0) onMain { Spaces.uuidOf(spaceId) }.orEmpty() else "",
                        browseQuery = t.optString("browseQuery").takeIf { it.isNotBlank() && it != "null" },
                        browseEngine = t.optString("browseEngine").takeIf { it.isNotBlank() && it != "null" },
                        browseAi = t.optBoolean("browseAi", true),
                    )
                }
            }
        }
        return out
    }

    /** Builds an encrypted payload snapshot for either ongoing sync or one-time transfer. */
    fun buildEnvelope(
        ctx: Context,
        deviceId: String,
        deviceName: String,
        engines: Set<String>,
        profileSelection: String,
        includeHistory: Boolean,
        includeLockedProfiles: Boolean = false,
        explicitProfileIds: Set<Int>? = null,
        historySinceMs: Long = 0L,
    ): JSONObject {
        Profiles.load()
        Spaces.load()
        Saved.load()
        val fireMode = Prefs.isReady && Prefs.forget
        val effectiveHistory = includeHistory && "history" in engines && !fireMode

        val root = JSONObject()
            .put("ver", SyncPolicy.PROTOCOL_VERSION)
            .put("deviceId", deviceId)
            .put("deviceName", deviceName)
            .put("sentAt", System.currentTimeMillis())

        val allowedProfiles = Profiles.list.filter { p ->
            if (!includeLockedProfiles && p.locked) return@filter false
            if (explicitProfileIds != null) p.id in explicitProfileIds
            else SyncPolicy.isProfileSelected(profileSelection, p.id)
        }

        // 1. Tombstones
        val tombsArr = JSONArray()
        LocalSyncStore.tombstones().forEach { t ->
            tombsArr.put(JSONObject().put("k", t.kind).put("key", t.key).put("at", t.deletedAt))
        }
        root.put("tombstones", tombsArr)

        // 2. Open non-private tabs (for Tabs from other devices & One-Time Transfer)
        if ("tabs" in engines) {
            val remoteTabsArr = JSONArray()
            val profilePool = if ("profiles" in engines) allowedProfiles else listOf(Profiles.current).filter { includeLockedProfiles || !it.locked }
            profilePool.forEach { p ->
                snapshotProfileTabs(ctx, p.id).forEach { tab ->
                    remoteTabsArr.put(
                        JSONObject()
                            .put("title", tab.title)
                            .put("url", tab.url)
                            .put("profileName", tab.profileName)
                            .put("lastUsed", tab.lastUsed),
                    )
                }
            }
            root.put("remoteTabs", remoteTabsArr)
        }

        // 3. Pins (global + space-scoped), bookmarks & reading list
        if ("bookmarks" in engines) {
            val pinsArr = JSONArray()
            onMain { Prefs.allPins() }.orEmpty().forEach { pin ->
                val spaceUuid = if (pin.space > 0) Spaces.uuidOf(pin.space) else ""
                if (pin.space > 0 && spaceUuid.isBlank()) return@forEach
                val o = JSONObject()
                    .put("url", pin.url)
                    .put("title", pin.title)
                    .put("at", pin.at)
                if (spaceUuid.isNotBlank()) o.put("spaceUuid", spaceUuid)
                pinsArr.put(o)
            }
            root.put("pins", pinsArr)
            root.put("pinsOrderUpdatedAt", onMain { Prefs.pinsOrderUpdatedAt } ?: 0L)

            val savedArr = JSONArray()
            onMain { Saved.snapshot() }.orEmpty().forEach { item ->
                savedArr.put(
                    JSONObject()
                        .put("url", item.url)
                        .put("title", item.title)
                        .put("folder", item.folder)
                        .put("at", item.at)
                        .put("reading", item.reading)
                        .put("read", item.read),
                )
            }
            root.put("saved", savedArr)
        }

        // 4. Passwords, cards & addresses
        if ("passwords" in engines) {
            val vaultJson = onMain { Vault.toJson() } ?: JSONObject()
            root.put("vault", vaultJson)
        }

        // 5. Portable browser settings, domain rules, hidden elements, and site zoom
        if ("settings" in engines) {
            val settingsObj = onMain { Prefs.exportPortableSettings() } ?: JSONObject()
            root.put("settings", settingsObj)
            root.put("settingsUpdatedAt", Prefs.syncSettingsUpdatedAt)

            val rulesArr = JSONArray()
            onMain {
                DomainRules.all().forEach { (host, code) ->
                    val destKey = when {
                        code == DomainRules.CODE_PRIVATE -> "private"
                        code > 0 -> Spaces.uuidOf(code)
                        else -> ""
                    }
                    if (destKey.isNotBlank()) {
                        rulesArr.put(
                            JSONObject()
                                .put("host", host)
                                .put("dest", destKey)
                                .put("at", Prefs.domainRuleTimestamp(host)),
                        )
                    }
                }
            }
            root.put("domainRules", rulesArr)

            val hiddenObj = JSONObject()
            val hiddenMetaObj = JSONObject()
            onMain {
                Prefs.hiddenAll().forEach { (host, selectors) ->
                    if (selectors.isNotEmpty()) {
                        hiddenObj.put(host, JSONArray(selectors))
                        selectors.forEach { sel ->
                            hiddenMetaObj.put(
                                LocalSyncMerge.hiddenEntryKey(host, sel),
                                Prefs.hiddenTimestamp(host, sel),
                            )
                        }
                    }
                }
            }
            root.put("hidden", hiddenObj)
            root.put("hiddenMeta", hiddenMetaObj)

            val zoomObj = JSONObject()
            val zoomMetaObj = JSONObject()
            onMain {
                Prefs.zoomAll().forEach { (host, z) ->
                    if (z != 1f) {
                        zoomObj.put(host, z.toDouble())
                        zoomMetaObj.put(LocalSyncMerge.normalizeHostKey(host), Prefs.zoomTimestamp(host))
                    }
                }
            }
            root.put("zoom", zoomObj)
            root.put("zoomMeta", zoomMetaObj)

            val looksArr = JSONArray()
            onMain {
                dev.vis.ark.data.Looks.all.forEach { (host, look) ->
                    looksArr.put(
                        JSONObject()
                            .put("host", host)
                            .put("look", look.toJson())
                            .put("at", Prefs.siteLookTimestamp(host)),
                    )
                }
            }
            root.put("siteLooks", looksArr)
            root.put("playerPrefs", dev.vis.ark.player.PlayerPrefs.exportSyncJson(ctx))
        }

        // 6. Profiles (+ optional history & profile tabs) & Spaces
        if ("profiles" in engines || effectiveHistory) {
            val spacesArr = JSONArray()
            onMain { Spaces.list.toList() }.orEmpty().forEach { s ->
                spacesArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("uuid", s.uuid)
                        .put("name", s.name)
                        .put("color", s.color)
                        .put("emoji", s.emoji)
                        .put("updatedAt", s.updatedAt),
                )
            }
            root.put("spaces", spacesArr)

            val profArr = JSONArray()
            allowedProfiles.forEach { p ->
                val photoUpdatedAt = if (p.photo > 0L) maxOf(p.photoUpdatedAt, p.photo) else p.photoUpdatedAt
                val po = JSONObject()
                    .put("id", p.id)
                    .put("uuid", p.uuid)
                    .put("name", p.name)
                    .put("color", p.color)
                    .put("symbol", p.symbol)
                    .put("locked", p.locked)
                    .put("updatedAt", p.updatedAt)
                    .put("photoUpdatedAt", photoUpdatedAt)
                val photo = Profiles.photoFile(ctx, p.id)
                if (p.photo > 0L && photo.exists() && photo.length() in 1..200_000L) {
                    runCatching {
                        po.put("photoB64", Base64.encodeToString(photo.readBytes(), Base64.NO_WRAP))
                    }
                }
                if ("tabs" in engines) {
                    val tabsArr = JSONArray()
                    snapshotProfileTabsForTransfer(ctx, p.id).forEach { tab ->
                        val tabObj = JSONObject()
                            .put("url", tab.url)
                            .put("title", tab.title)
                            .put("desktop", tab.desktop)
                            .put("pinned", tab.pinned)
                        if (tab.spaceUuid.isNotBlank()) tabObj.put("spaceUuid", tab.spaceUuid)
                        tab.browseQuery?.takeIf { it.isNotBlank() }?.let { q ->
                            tabObj.put("browseQuery", q)
                            tab.browseEngine?.takeIf { it.isNotBlank() }?.let { tabObj.put("browseEngine", it) }
                            tabObj.put("browseAi", tab.browseAi)
                        }
                        tabsArr.put(tabObj)
                    }
                    po.put("tabs", tabsArr)
                }
                if (effectiveHistory) {
                    po.put("history", HistoryStore.dumpSince(ctx, p.id, historySinceMs))
                    po.put("aiHistory", dev.vis.ark.data.AiHistoryStore.dumpSince(ctx, p.id, historySinceMs))
                }
                profArr.put(po)
            }
            root.put("profiles", profArr)
        }

        // 7. Installed add-ons (user extensions from AMO / XPI)
        if ("addons" in engines) {
            val addonsArr = JSONArray()
            onMain { Engine.syncableAddonRecords() }.orEmpty().forEach { a ->
                addonsArr.put(
                    JSONObject()
                        .put("guid", a.guid)
                        .put("name", a.name)
                        .put("enabled", a.enabled)
                        .put("allowedInPrivate", a.allowedInPrivate)
                        .put("showInMenu", a.showInMenu)
                        .put("at", a.updatedAt),
                )
            }
            root.put("addons", addonsArr)

            val webAppsArr = JSONArray()
            onMain { dev.vis.ark.browser.WebApps.syncRecords(ctx) }.orEmpty().forEach { w ->
                val wo = JSONObject()
                    .put("id", w.id)
                    .put("name", w.name)
                    .put("start", w.startUrl)
                    .put("scope", w.scope)
                    .put("adaptive", w.adaptive)
                    .put("at", w.updatedAt)
                w.theme?.let { wo.put("theme", it) }
                w.background?.let { wo.put("bg", it) }
                w.shareAction?.let { act ->
                    wo.put(
                        "share",
                        JSONObject()
                            .put("action", act)
                            .put("title", w.shareTitle ?: "")
                            .put("text", w.shareText ?: "")
                            .put("url", w.shareUrl ?: ""),
                    )
                }
                if (w.iconB64.isNotBlank()) wo.put("iconB64", w.iconB64)
                webAppsArr.put(wo)
            }
            root.put("webApps", webAppsArr)
        }

        return root
    }

    /**
     * Merges a received [envelope] into local storage according to [allowedEngines].
     * [importProfileTabs] is true for One-Time Transfers (adds incoming tabs into local profiles)
     * and false for background continuous sync (keeps tabs in remoteTabs viewer without duplicating local tabs).
     */
    fun mergeEnvelope(
        ctx: Context,
        envelope: JSONObject,
        allowedEngines: Set<String>,
        importProfileTabs: Boolean,
        settingsReplaceAllowed: Boolean = true,
    ): MergeSummary {
        val applied = mutableListOf<String>()
        val remoteTombstones = ArrayList<LocalSyncStore.Tombstone>()
        envelope.optJSONArray("tombstones")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                remoteTombstones += LocalSyncStore.Tombstone(
                    kind = o.getString("k"),
                    key = o.getString("key"),
                    deletedAt = o.optLong("at"),
                )
            }
        }
        val allTombstones = LocalSyncStore.mergeTombstones(remoteTombstones)
        fun tombsFor(kind: String): Map<String, Long> =
            allTombstones.filter { it.kind == kind }.associate { it.key to it.deletedAt }

        // 1. Remote tabs list (for Tabs from other devices)
        val remoteTabs = ArrayList<SyncPolicy.SyncedTab>()
        if ("tabs" in allowedEngines && envelope.has("remoteTabs")) {
            val arr = envelope.optJSONArray("remoteTabs") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url")
                if (url.isNotBlank()) {
                    remoteTabs += SyncPolicy.SyncedTab(
                        title = o.optString("title").ifBlank { url },
                        url = url,
                        profileName = o.optString("profileName"),
                        lastUsed = o.optLong("lastUsed"),
                    )
                }
            }
            applied += "tabs"
        }

        // 1b. Merge Spaces first so spaceUuid -> local id mappings exist for pins & domain rules
        var spacesMerged = false
        if ("profiles" in allowedEngines && envelope.has("spaces")) {
            val remoteSpaces = ArrayList<Spaces.Space>()
            val sArr = envelope.optJSONArray("spaces") ?: JSONArray()
            for (i in 0 until sArr.length()) sArr.getJSONObject(i).run {
                val rId = optInt("id")
                val rName = optString("name").ifBlank { "Space" }
                val rUuid = optString("uuid").ifBlank { "legacy-space:${rName.trim().lowercase()}" }
                remoteSpaces += Spaces.Space(
                    id = rId,
                    name = rName,
                    color = optInt("color", 0xFFEF6C00.toInt()),
                    emoji = optString("emoji"),
                    uuid = rUuid,
                    updatedAt = optLong("updatedAt", 1L).coerceAtLeast(1L),
                )
            }
            val spaceTombs = tombsFor(LocalSyncMerge.KIND_SPACE)
            onMain {
                Spaces.load()
                val merged = LocalSyncMerge.mergeSpaces(Spaces.list.toList(), remoteSpaces, spaceTombs)
                Spaces.replaceFromSync(merged)
            }
            spacesMerged = true
        }

        // 2. Bookmarks, reading list, and global + space-scoped pins
        var bookmarksMerged = 0
        if ("bookmarks" in allowedEngines && (envelope.has("pins") || envelope.has("saved"))) {
            if (envelope.has("pins")) {
                val remotePins = ArrayList<LocalSyncMerge.PinRecord>()
                val arr = envelope.optJSONArray("pins") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val url = o.optString("url")
                    if (url.isNotBlank()) {
                        remotePins += LocalSyncMerge.PinRecord(
                            url = url,
                            title = o.optString("title").ifBlank { url },
                            updatedAt = o.optLong("at", 1L),
                            spaceUuid = o.optString("spaceUuid"),
                        )
                    }
                }
                val remoteOrderAt = envelope.optLong("pinsOrderUpdatedAt", 0L)
                val pinTombs = tombsFor(LocalSyncMerge.KIND_PIN)
                onMain {
                    Spaces.load()
                    val localPins = Prefs.allPins().map { p ->
                        val spUuid = if (p.space > 0) Spaces.uuidOf(p.space) else ""
                        LocalSyncMerge.PinRecord(p.url, p.title, p.at, spUuid)
                    }
                    val merged = LocalSyncMerge.mergePinsWithOrder(
                        local = localPins,
                        remote = remotePins,
                        tombstones = pinTombs,
                        localOrderUpdatedAt = Prefs.pinsOrderUpdatedAt,
                        remoteOrderUpdatedAt = remoteOrderAt,
                    ) { spUuid ->
                        if (spUuid.isBlank()) 0 else Spaces.idForUuid(spUuid).takeIf { it > 0 }
                    }
                    Prefs.setPinsFromSync(merged.pins, merged.orderUpdatedAt)
                }
            }
            if (envelope.has("saved")) {
                val remoteSaved = ArrayList<Saved.Item>()
                val arr = envelope.optJSONArray("saved") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val url = o.optString("url")
                    if (url.isNotBlank()) {
                        remoteSaved += Saved.Item(
                            url = url,
                            title = o.optString("title").ifBlank { url },
                            folder = o.optString("folder"),
                            at = o.optLong("at"),
                            reading = o.optBoolean("reading"),
                            read = o.optBoolean("read"),
                        )
                    }
                }
                val savedTombs = tombsFor(LocalSyncMerge.KIND_SAVED)
                onMain {
                    val merged = LocalSyncMerge.mergeSaved(Saved.snapshot(), remoteSaved, savedTombs)
                    bookmarksMerged = merged.size
                    Saved.replaceFromSync(merged)
                }
            }
            applied += "bookmarks"
        }

        // 3. Passwords, cards & addresses
        var vaultImported = 0
        if ("passwords" in allowedEngines && envelope.has("vault")) {
            val vo = envelope.optJSONObject("vault") ?: JSONObject()
            val remoteLogins = ArrayList<Vault.Login>()
            vo.optJSONArray("logins")?.let { arr ->
                for (i in 0 until arr.length()) arr.getJSONObject(i).run {
                    val origin = optString("origin")
                    if (origin.isNotBlank()) {
                        remoteLogins += Vault.Login(
                            guid = optString("guid").ifBlank { java.util.UUID.randomUUID().toString() },
                            origin = origin,
                            formActionOrigin = optString("formActionOrigin").ifBlank { null },
                            httpRealm = optString("httpRealm").ifBlank { null },
                            username = optString("username"),
                            password = optString("password"),
                            created = optLong("created"),
                            changed = optLong("changed"),
                            lastUsed = optLong("lastUsed"),
                            timesUsed = optInt("timesUsed"),
                        )
                    }
                }
            }
            val remoteCards = ArrayList<Vault.Card>()
            vo.optJSONArray("cards")?.let { arr ->
                for (i in 0 until arr.length()) arr.getJSONObject(i).run {
                    val num = optString("number")
                    if (num.isNotBlank()) {
                        remoteCards += Vault.Card(
                            guid = optString("guid").ifBlank { java.util.UUID.randomUUID().toString() },
                            name = optString("name"),
                            number = num,
                            expMonth = optString("expMonth"),
                            expYear = optString("expYear"),
                            created = optLong("created"),
                        )
                    }
                }
            }
            val remoteAddresses = ArrayList<Vault.Address>()
            vo.optJSONArray("addresses")?.let { arr ->
                for (i in 0 until arr.length()) arr.getJSONObject(i).run {
                    val f = optJSONObject("fields") ?: JSONObject()
                    val map = f.keys().asSequence().associateWith { f.optString(it) }
                    if (map.isNotEmpty()) {
                        remoteAddresses += Vault.Address(
                            guid = optString("guid").ifBlank { java.util.UUID.randomUUID().toString() },
                            fields = map,
                            created = optLong("created"),
                        )
                    }
                }
            }

            val loginTombs = tombsFor(LocalSyncMerge.KIND_LOGIN)
            val cardTombs = tombsFor(LocalSyncMerge.KIND_CARD)
            val addrTombs = tombsFor(LocalSyncMerge.KIND_ADDRESS)

            onMain {
                val mergedLogins = LocalSyncMerge.mergeLogins(Vault.loginsSnapshot(), remoteLogins, loginTombs)
                val mergedCards = LocalSyncMerge.mergeCards(Vault.cardsSnapshot(), remoteCards, cardTombs)
                val mergedAddresses = LocalSyncMerge.mergeAddresses(Vault.addressesSnapshot(), remoteAddresses, addrTombs)
                vaultImported = remoteLogins.size + remoteCards.size + remoteAddresses.size
                Vault.replaceFromSync(mergedLogins, mergedCards, mergedAddresses)
            }
            applied += "passwords"
        }

        // 4. Settings, appearance, domain rules, hidden elements & site zoom (per-key live merge)
        if ("settings" in allowedEngines && settingsReplaceAllowed) {
            var didSettings = false
            val remoteUpdatedAt = envelope.optLong("settingsUpdatedAt", 0L)
            if (envelope.has("settings")) {
                val settings = envelope.optJSONObject("settings")
                if (settings != null) {
                    onMain {
                        Prefs.importPortableSettings(settings, remoteUpdatedAt)
                    }
                    didSettings = true
                }
            }
            if (envelope.has("domainRules")) {
                val remoteRules = ArrayList<LocalSyncMerge.DomainRuleRecord>()
                val arr = envelope.optJSONArray("domainRules") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val host = o.optString("host")
                    val dest = o.optString("dest")
                    if (host.isNotBlank() && dest.isNotBlank()) {
                        remoteRules += LocalSyncMerge.DomainRuleRecord(
                            host = host,
                            destKey = dest,
                            updatedAt = o.optLong("at", 1L).coerceAtLeast(1L),
                        )
                    }
                }
                val ruleTombs = tombsFor(LocalSyncMerge.KIND_DOMAIN_RULE)
                onMain {
                    Spaces.load()
                    val localRules = DomainRules.all().mapNotNull { (host, code) ->
                        val destKey = when {
                            code == DomainRules.CODE_PRIVATE -> "private"
                            code > 0 -> Spaces.uuidOf(code)
                            else -> ""
                        }
                        if (destKey.isBlank()) null
                        else LocalSyncMerge.DomainRuleRecord(host, destKey, Prefs.domainRuleTimestamp(host))
                    }
                    val mergedRules = LocalSyncMerge.mergeDomainRules(localRules, remoteRules, ruleTombs)
                    val finalMap = LinkedHashMap<String, Int>()
                    val tsMap = LinkedHashMap<String, Long>()
                    mergedRules.forEach { r ->
                        val code = if (r.destKey == "private") DomainRules.CODE_PRIVATE else Spaces.idForUuid(r.destKey)
                        if (code == DomainRules.CODE_PRIVATE || code > 0) {
                            finalMap[r.host] = code
                            tsMap[r.host] = r.updatedAt
                        }
                    }
                    DomainRules.replaceFromSync(finalMap, tsMap)
                }
                didSettings = true
            }
            if (envelope.has("hidden")) {
                val hObj = envelope.optJSONObject("hidden")
                val hMeta = envelope.optJSONObject("hiddenMeta")
                if (hObj != null) {
                    val fallbackTs = remoteUpdatedAt.coerceAtLeast(1L)
                    val remoteHidden = ArrayList<LocalSyncMerge.HiddenEntryRecord>()
                    hObj.keys().forEach { h ->
                        val arr = hObj.optJSONArray(h) ?: return@forEach
                        for (i in 0 until arr.length()) {
                            val sel = arr.optString(i)
                            if (sel.isNotBlank()) {
                                val key = LocalSyncMerge.hiddenEntryKey(h, sel)
                                val at = hMeta?.optLong(key, fallbackTs)?.coerceAtLeast(1L) ?: fallbackTs
                                remoteHidden += LocalSyncMerge.HiddenEntryRecord(h, sel, at)
                            }
                        }
                    }
                    val hiddenTombs = tombsFor(LocalSyncMerge.KIND_HIDDEN)
                    onMain {
                        val localHidden = ArrayList<LocalSyncMerge.HiddenEntryRecord>()
                        Prefs.hiddenAll().forEach { (h, list) ->
                            list.forEach { sel ->
                                localHidden += LocalSyncMerge.HiddenEntryRecord(h, sel, Prefs.hiddenTimestamp(h, sel))
                            }
                        }
                        val mergedRecords = LocalSyncMerge.mergeHidden(localHidden, remoteHidden, hiddenTombs)
                        val mergedMap = LinkedHashMap<String, MutableList<String>>()
                        val mergedMeta = LinkedHashMap<String, Long>()
                        mergedRecords.forEach { rec ->
                            mergedMap.getOrPut(rec.host) { mutableListOf() }.add(rec.selector)
                            mergedMeta[LocalSyncMerge.hiddenEntryKey(rec.host, rec.selector)] = rec.updatedAt
                        }
                        Prefs.replaceHiddenFromSync(mergedMap, mergedMeta)
                    }
                    didSettings = true
                }
            }
            if (envelope.has("zoom")) {
                val zObj = envelope.optJSONObject("zoom")
                val zMeta = envelope.optJSONObject("zoomMeta")
                if (zObj != null) {
                    val fallbackTs = remoteUpdatedAt.coerceAtLeast(1L)
                    val remoteZoom = ArrayList<LocalSyncMerge.SiteZoomRecord>()
                    zObj.keys().forEach { h ->
                        val v = zObj.optDouble(h, 1.0).toFloat()
                        if (v != 1f) {
                            val norm = LocalSyncMerge.normalizeHostKey(h)
                            val at = zMeta?.optLong(norm, fallbackTs)?.coerceAtLeast(1L) ?: fallbackTs
                            remoteZoom += LocalSyncMerge.SiteZoomRecord(norm, v, at)
                        }
                    }
                    val zoomTombs = tombsFor(LocalSyncMerge.KIND_ZOOM)
                    onMain {
                        val localZoom = Prefs.zoomAll().mapNotNull { (h, v) ->
                            if (v == 1f) null
                            else LocalSyncMerge.SiteZoomRecord(h, v, Prefs.zoomTimestamp(h))
                        }
                        val mergedRecords = LocalSyncMerge.mergeSiteZoom(localZoom, remoteZoom, zoomTombs)
                        val mergedMap = LinkedHashMap<String, Float>()
                        val mergedMeta = LinkedHashMap<String, Long>()
                        mergedRecords.forEach { rec ->
                            mergedMap[rec.host] = rec.zoom
                            mergedMeta[rec.host] = rec.updatedAt
                        }
                        Prefs.replaceZoomFromSync(mergedMap, mergedMeta)
                    }
                    didSettings = true
                }
            }
            // Per-host Customize Site looks (with legacy fallback for older peers sending settings.siteLooks)
            val legacyLooksJson = if (!envelope.has("siteLooks")) {
                envelope.optJSONObject("settings")
                    ?.optJSONObject("siteLooks")
                    ?.optString("v")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { runCatching { JSONObject(it) }.getOrNull() }
            } else null
            if (envelope.has("siteLooks") || legacyLooksJson != null) {
                val fallbackTs = remoteUpdatedAt.coerceAtLeast(1L)
                val remoteLooks = ArrayList<LocalSyncMerge.SiteLookRecord>()
                if (envelope.has("siteLooks")) {
                    val arr = envelope.optJSONArray("siteLooks") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val h = o.optString("host")
                        val lookObj = o.optJSONObject("look") ?: continue
                        if (h.isNotBlank()) {
                            remoteLooks += LocalSyncMerge.SiteLookRecord(
                                host = h,
                                lookJson = lookObj.toString(),
                                updatedAt = o.optLong("at", fallbackTs).coerceAtLeast(1L),
                            )
                        }
                    }
                } else if (legacyLooksJson != null) {
                    legacyLooksJson.keys().forEach { h ->
                        val lookObj = legacyLooksJson.optJSONObject(h) ?: return@forEach
                        remoteLooks += LocalSyncMerge.SiteLookRecord(
                            host = h,
                            lookJson = lookObj.toString(),
                            updatedAt = fallbackTs,
                        )
                    }
                }
                val lookTombs = tombsFor(LocalSyncMerge.KIND_SITE_LOOK)
                onMain {
                    val localLooks = dev.vis.ark.data.Looks.all.map { (h, look) ->
                        LocalSyncMerge.SiteLookRecord(h, look.toJson().toString(), Prefs.siteLookTimestamp(h))
                    }
                    val merged = LocalSyncMerge.mergeSiteLooks(localLooks, remoteLooks, lookTombs)
                    val mergedMap = LinkedHashMap<String, String>()
                    val mergedMeta = LinkedHashMap<String, Long>()
                    merged.forEach { rec ->
                        mergedMap[rec.host] = rec.lookJson
                        mergedMeta[rec.host] = rec.updatedAt
                    }
                    Prefs.replaceSiteLooksFromSync(mergedMap, mergedMeta)
                }
                didSettings = true
            }
            if (envelope.has("playerPrefs")) {
                envelope.optJSONObject("playerPrefs")?.let { remotePlayerPrefs ->
                    onMain {
                        dev.vis.ark.player.PlayerPrefs.importSyncJson(ctx, remotePlayerPrefs)
                    }
                    didSettings = true
                }
            }
            if (didSettings) applied += "settings"
        }

        // 5. Profiles & History (Spaces were already merged in 1b)
        var profilesAdded = 0
        var tabsImported = 0
        val fireMode = Prefs.isReady && Prefs.forget
        val allowHistoryMerge = "history" in allowedEngines && !fireMode
        val historyTombs = if (allowHistoryMerge) tombsFor(LocalSyncMerge.KIND_HISTORY) else emptyMap()
        val historyClearAt = if (allowHistoryMerge) (tombsFor(LocalSyncMerge.KIND_HISTORY_CLEAR)["all"] ?: 0L) else 0L
        val aiBrowseTombs = if (allowHistoryMerge) tombsFor(LocalSyncMerge.KIND_AI_BROWSE) else emptyMap()
        val aiAgentTombs = if (allowHistoryMerge) tombsFor(LocalSyncMerge.KIND_AI_AGENT) else emptyMap()
        val aiClearAt = if (allowHistoryMerge) (tombsFor(LocalSyncMerge.KIND_AI_CLEAR)["all"] ?: 0L) else 0L
        if ("profiles" in allowedEngines && spacesMerged) applied += "profiles"
        if (("profiles" in allowedEngines || allowHistoryMerge) && envelope.has("profiles")) {
            val pArr = envelope.optJSONArray("profiles") ?: JSONArray()
            val remoteList = ArrayList<Pair<JSONObject, LocalSyncMerge.ProfileSyncRecord>>()
            for (i in 0 until pArr.length()) {
                val po = pArr.getJSONObject(i)
                val pId = po.optInt("id")
                val pName = po.optString("name").ifBlank { if (pId == 0) "Personal" else "Profile" }
                val pUuid = po.optString("uuid").ifBlank {
                    if (pId == 0) Profiles.DEFAULT_UUID else "legacy-prof:${pName.trim().lowercase()}"
                }
                remoteList += po to LocalSyncMerge.ProfileSyncRecord(
                    uuid = pUuid,
                    id = pId,
                    name = pName,
                    color = po.optInt("color", 0xFF3F6FD8.toInt()),
                    symbol = po.optString("symbol"),
                    locked = po.optBoolean("locked"),
                    updatedAt = po.optLong("updatedAt", 1L).coerceAtLeast(1L),
                    photoUpdatedAt = po.optLong("photoUpdatedAt", 0L),
                    photoB64 = po.optString("photoB64"),
                )
            }

            val idByUuid = if ("profiles" in allowedEngines) {
                val profileTombs = tombsFor(LocalSyncMerge.KIND_PROFILE)
                val localSnap = onMain {
                    Profiles.load()
                    Profiles.list.map { p ->
                        if (p.photo > 0L && p.photoUpdatedAt == 0L) p.copy(photoUpdatedAt = p.photo) else p
                    }
                }.orEmpty()
                val activeId = onMain { Prefs.profile } ?: 0
                val result = LocalSyncMerge.mergeProfiles(
                    local = localSnap,
                    remote = remoteList.map { it.second },
                    tombstones = profileTombs,
                    activeLocalProfileId = activeId,
                )
                profilesAdded = result.addedCount
                result.photoActions.forEach { act ->
                    when (act) {
                        is LocalSyncMerge.PhotoSyncAction.Write -> runCatching {
                            val bytes = Base64.decode(act.bytesB64, Base64.DEFAULT)
                            val f = Profiles.photoFile(ctx, act.targetId).apply { parentFile?.mkdirs() }
                            val tmp = File(f.path + ".tmp")
                            tmp.writeBytes(bytes)
                            if (!tmp.renameTo(f)) {
                                f.delete()
                                tmp.renameTo(f)
                            }
                        }
                        is LocalSyncMerge.PhotoSyncAction.Delete -> runCatching {
                            Profiles.removePhoto(ctx, act.targetId)
                        }
                    }
                }
                onMain {
                    Profiles.replaceFromSync(ctx, result.profiles, result.deletedLocalIds)
                }
                applied += "profiles"
                result.idByIncomingUuid
            } else {
                onMain {
                    Profiles.load()
                    val map = HashMap<String, Int>()
                    remoteList.forEach { (_, rec) ->
                        val existing = Profiles.list.firstOrNull { it.uuid == rec.uuid }
                            ?: (if (rec.id == 0 || rec.uuid == Profiles.DEFAULT_UUID) Profiles.list.firstOrNull { it.id == 0 } else null)
                            ?: Profiles.list.firstOrNull { it.name.equals(rec.name, ignoreCase = true) }
                        if (existing != null) map[rec.uuid] = existing.id
                    }
                    map
                }.orEmpty()
            }

            for ((po, rec) in remoteList) {
                val targetId = idByUuid[rec.uuid] ?: continue

                // History merge + tombstone enforcement (skipped in Fire mode)
                if (allowHistoryMerge) {
                    HistoryStore.applyTombstones(ctx, targetId, historyTombs, historyClearAt)
                    po.optJSONArray("history")?.let { hArr ->
                        if (hArr.length() > 0) {
                            val filtered = JSONArray()
                            for (j in 0 until hArr.length()) {
                                val r = hArr.getJSONArray(j)
                                val url = r.optString(0)
                                val last = r.optLong(3)
                                val delAt = maxOf(
                                    historyClearAt,
                                    historyTombs[LocalSyncMerge.normalizeUrlKey(url)] ?: 0L,
                                )
                                if (url.isNotBlank() && last > delAt) {
                                    filtered.put(r)
                                }
                            }
                            if (filtered.length() > 0) {
                                HistoryStore.merge(ctx, targetId, filtered)
                            }
                        }
                    }
                    dev.vis.ark.data.AiHistoryStore.applyTombstones(ctx, targetId, aiBrowseTombs, aiAgentTombs, aiClearAt)
                    po.optJSONObject("aiHistory")?.let { aiObj ->
                        val filteredBrowse = JSONArray()
                        val bArr = aiObj.optJSONArray("browse") ?: JSONArray()
                        for (j in 0 until bArr.length()) {
                            val bo = bArr.optJSONObject(j) ?: continue
                            val id = bo.optString("id").ifBlank {
                                dev.vis.ark.data.AiHistoryStore.normalizeBrowseId(bo.optString("query"))
                            }
                            val updatedAt = bo.optLong("updatedAt", 0L)
                            if (LocalSyncMerge.shouldKeepAiRecord(id, updatedAt, aiBrowseTombs, aiClearAt)) {
                                filteredBrowse.put(bo)
                            }
                        }
                        val filteredAgent = JSONArray()
                        val aArr = aiObj.optJSONArray("agent") ?: JSONArray()
                        for (j in 0 until aArr.length()) {
                            val ao = aArr.optJSONObject(j) ?: continue
                            val id = ao.optString("id")
                            val finishedAt = ao.optLong("finishedAt", 0L)
                            if (LocalSyncMerge.shouldKeepAiRecord(id, finishedAt, aiAgentTombs, aiClearAt)) {
                                filteredAgent.put(ao)
                            }
                        }
                        if (filteredBrowse.length() > 0 || filteredAgent.length() > 0) {
                            dev.vis.ark.data.AiHistoryStore.merge(
                                ctx,
                                targetId,
                                JSONObject().put("browse", filteredBrowse).put("agent", filteredAgent),
                            )
                        }
                    }
                }

                // Import tabs into target profile on One-Time Transfer
                if (importProfileTabs && "tabs" in allowedEngines) {
                    val tabs = po.optJSONArray("tabs") ?: JSONArray()
                    if (tabs.length() > 0) {
                        if (targetId == Prefs.profile) {
                            onMain {
                                Spaces.load()
                                val existingUrls = Browser.tabs.mapTo(HashSet()) { LocalSyncMerge.normalizeUrlKey(it.url) }
                                var addedAny = false
                                for (j in 0 until tabs.length()) {
                                    val to = tabs.getJSONObject(j)
                                    val u = to.optString("url")
                                    if (u.isNotBlank() && existingUrls.add(LocalSyncMerge.normalizeUrlKey(u))) {
                                        val spUuid = to.optString("spaceUuid")
                                        val resolvedSpace = if (spUuid.isNotBlank()) Spaces.idForUuid(spUuid) else 0
                                        val created = Browser.newTab(
                                            u,
                                            private = false,
                                            select = false,
                                            spaceOverride = resolvedSpace,
                                        )
                                        if (to.optBoolean("desktop")) created.desktop = true
                                        if (to.optBoolean("pinned")) created.pinned = true
                                        to.optString("browseQuery").takeIf { it.isNotBlank() && it != "null" }?.let { q ->
                                            created.browseQuery = q
                                            created.browseEngineId = to.optString("browseEngine").takeIf { it.isNotBlank() && it != "null" }
                                            created.browseShowingAi = to.optBoolean("browseAi", true)
                                        }
                                        tabsImported++
                                        addedAny = true
                                    }
                                }
                                if (addedAny) Browser.save()
                            }
                        } else {
                            File(ctx.filesDir, Profiles.sessionDir(targetId)).mkdirs()
                            val f = tabsFile(ctx, targetId)
                            val index = runCatching {
                                JSONObject(String(f.readFully(), Charsets.UTF_8))
                            }.getOrNull() ?: JSONObject().put("tabs", JSONArray()).put("current", -1)
                            val list = index.getJSONArray("tabs")
                            val existingUrls = HashSet<String>()
                            for (j in 0 until list.length()) {
                                existingUrls += LocalSyncMerge.normalizeUrlKey(list.getJSONObject(j).optString("url"))
                            }
                            var nextId = System.currentTimeMillis() + 1_000L
                            for (j in 0 until tabs.length()) {
                                val to = tabs.getJSONObject(j)
                                val u = to.optString("url")
                                if (u.isBlank() || !existingUrls.add(LocalSyncMerge.normalizeUrlKey(u))) continue
                                val spUuid = to.optString("spaceUuid")
                                val resolvedSpace = if (spUuid.isNotBlank()) onMain { Spaces.idForUuid(spUuid) } ?: 0 else 0
                                val restoredTab = JSONObject()
                                    .put("id", nextId++)
                                    .put("url", u)
                                    .put("title", to.optString("title").ifBlank { u })
                                    .put("desktop", to.optBoolean("desktop"))
                                    .put("pinned", to.optBoolean("pinned"))
                                    .put("space", resolvedSpace)
                                to.optString("browseQuery").takeIf { it.isNotBlank() && it != "null" }?.let { q ->
                                    restoredTab.put("browseQuery", q)
                                    to.optString("browseEngine").takeIf { it.isNotBlank() && it != "null" }?.let {
                                        restoredTab.put("browseEngine", it)
                                    }
                                    restoredTab.put("browseAi", to.optBoolean("browseAi", true))
                                }
                                list.put(restoredTab)
                                tabsImported++
                            }
                            val out = f.startWrite()
                            runCatching {
                                out.write(index.toString().toByteArray(Charsets.UTF_8))
                                f.finishWrite(out)
                            }.onFailure { f.failWrite(out) }
                        }
                    }
                }
            }
            if ("profiles" in allowedEngines) applied += "profiles"
            if (allowHistoryMerge) applied += "history"
        }

        // 6. Add-ons (syncable extensions, merged by Mozilla GUID with uninstall tombstones)
        if ("addons" in allowedEngines && envelope.has("addons")) {
            val remoteAddons = ArrayList<LocalSyncMerge.AddonRecord>()
            val aArr = envelope.optJSONArray("addons") ?: JSONArray()
            for (i in 0 until aArr.length()) {
                val ao = aArr.getJSONObject(i)
                val guid = ao.optString("guid").trim()
                if (guid.isNotBlank() && Engine.isSyncableAddonGuid(guid)) {
                    remoteAddons += LocalSyncMerge.AddonRecord(
                        guid = guid,
                        name = ao.optString("name").ifBlank { guid },
                        enabled = ao.optBoolean("enabled", true),
                        allowedInPrivate = ao.optBoolean("allowedInPrivate", false),
                        showInMenu = ao.optBoolean("showInMenu", true),
                        updatedAt = ao.optLong("at", 1L).coerceAtLeast(1L),
                    )
                }
            }
            val addonTombs = tombsFor(LocalSyncMerge.KIND_ADDON)
            onMain {
                val localAddons = Engine.syncableAddonRecords()
                val mergedAddons = LocalSyncMerge.mergeAddons(localAddons, remoteAddons, addonTombs)
                Engine.applySyncedAddons(mergedAddons, addonTombs)
            }
            applied += "addons"
        }

        // 7. Installed web apps (PWAs with icon PNGs, adaptive flags, share targets, and removal tombstones)
        if ("addons" in allowedEngines && envelope.has("webApps")) {
            val remoteApps = ArrayList<LocalSyncMerge.WebAppRecord>()
            val wArr = envelope.optJSONArray("webApps") ?: JSONArray()
            for (i in 0 until wArr.length()) {
                val wo = wArr.optJSONObject(i) ?: continue
                val id = wo.optString("id").trim()
                val start = wo.optString("start").trim()
                if (id.isNotBlank() && start.isNotBlank()) {
                    val sh = wo.optJSONObject("share")
                    remoteApps += LocalSyncMerge.WebAppRecord(
                        id = id,
                        name = wo.optString("name").ifBlank { start },
                        startUrl = start,
                        scope = wo.optString("scope").ifBlank { start.substringBeforeLast('/') + "/" },
                        theme = if (wo.has("theme")) wo.optInt("theme") else null,
                        background = if (wo.has("bg")) wo.optInt("bg") else null,
                        shareAction = sh?.optString("action")?.ifBlank { null },
                        shareTitle = sh?.optString("title")?.ifBlank { null },
                        shareText = sh?.optString("text")?.ifBlank { null },
                        shareUrl = sh?.optString("url")?.ifBlank { null },
                        adaptive = wo.optBoolean("adaptive", false),
                        iconB64 = wo.optString("iconB64"),
                        updatedAt = wo.optLong("at", 1L).coerceAtLeast(1L),
                    )
                }
            }
            val webAppTombs = tombsFor(LocalSyncMerge.KIND_WEBAPP)
            onMain {
                val localApps = dev.vis.ark.browser.WebApps.syncRecords(ctx)
                val mergedApps = LocalSyncMerge.mergeWebApps(localApps, remoteApps, webAppTombs)
                dev.vis.ark.browser.WebApps.applyFromSync(ctx, mergedApps, webAppTombs)
            }
            applied += "addons"
        }

        return MergeSummary(
            appliedCategories = applied.distinct(),
            remoteTabs = remoteTabs,
            profilesAdded = profilesAdded,
            tabsImported = tabsImported,
            vaultImported = vaultImported,
            bookmarksMerged = bookmarksMerged,
        )
    }
}
