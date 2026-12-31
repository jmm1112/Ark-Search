package dev.vis.ark.data

import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bookmarks and the reading list. They live on this phone with the settings (so the encrypted backup carries
 * them), are shared by all profiles like pins are, and stay when Ark forgets a session: saving a page is a
 * deliberate act, not a trace of browsing.
 */
object Saved {
    /** [reading]: on the reading list rather than a bookmark; only those can be [read]. [folder] is "" for none. */
    data class Item(
        val url: String,
        val title: String,
        val folder: String = "",
        val at: Long = System.currentTimeMillis(),
        val reading: Boolean = false,
        val read: Boolean = false,
    )

    /** Newest first. */
    val list = mutableStateListOf<Item>()
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        val arr = runCatching { JSONArray(Prefs.getString("saved") ?: "[]") }.getOrDefault(JSONArray())
        val all = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Item(
                url = o.optString("url").ifBlank { return@mapNotNull null },
                title = o.optString("title"),
                folder = o.optString("folder"),
                at = o.optLong("at"),
                reading = o.optBoolean("reading"),
                read = o.optBoolean("read"),
            )
        }
        list.addAll(all)
    }

    /** Re-reads saved bookmarks and reading list from disk after an incoming sync or backup restore. */
    fun reload() {
        loaded = false
        list.clear()
        load()
    }

    private fun save(fromSync: Boolean = false) {
        val arr = JSONArray()
        list.forEach { i ->
            val o = JSONObject().put("url", i.url).put("title", i.title).put("at", i.at)
            if (i.folder.isNotEmpty()) o.put("folder", i.folder)
            if (i.reading) o.put("reading", true)
            if (i.read) o.put("read", true)
            arr.put(o)
        }
        Prefs.putString("saved", arr.toString())
        if (!fromSync && Prefs.isReady) {
            Prefs.lastBackupChanges = Prefs.lastBackupChanges + 1
            dev.vis.ark.sync.LocalSync.bookmarksChanged()
        }
    }

    fun snapshot(): List<Item> {
        load()
        return list.toList()
    }

    /** Applies merged items from Local Sync without marking local changes dirty. */
    fun replaceFromSync(items: List<Item>) {
        load()
        val current = list.toList()
        if (current == items) return
        list.clear()
        list.addAll(items)
        save(fromSync = true)
    }

    fun find(url: String, reading: Boolean): Item? {
        load()
        return list.firstOrNull { it.reading == reading && same(it.url, url) }
    }

    /** Saves the page, or takes it off again. Returns whether it is saved now. */
    fun toggle(url: String, title: String, reading: Boolean): Boolean {
        val old = find(url, reading)
        if (old != null) {
            remove(old)
            return false
        }
        list.add(0, Item(url, title.ifBlank { url }, reading = reading))
        save()
        return true
    }

    fun remove(i: Item) {
        if (list.remove(i)) {
            save()
            dev.vis.ark.sync.LocalSync.bookmarkRemoved(i.url, i.reading)
            if (i.reading && find(i.url, reading = true) == null) {
                OfflineReader.deleteIfUnused(i.url)
            }
        }
    }

    fun restore(i: Item) {
        if (find(i.url, i.reading) == null) {
            list.add(list.indexOfFirst { it.at < i.at }.let { if (it < 0) list.size else it }, i)
            save()
        }
    }

    fun update(old: Item, new: Item) {
        val at = list.indexOf(old)
        if (at >= 0 && old != new) {
            val stamped = new.copy(at = maxOf(System.currentTimeMillis(), new.at, old.at + 1L))
            list[at] = stamped
            save()
            if (old.reading != new.reading || !same(old.url, new.url)) {
                dev.vis.ark.sync.LocalSync.bookmarkRemoved(old.url, old.reading)
            }
        }
    }

    fun folders(): List<String> {
        load()
        return list.filter { !it.reading }.map { it.folder }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }
    }

    /** Bookmarks matching what's being typed in Search. */
    fun search(q: String, limit: Int): List<Item> {
        load()
        return list.asSequence()
            .filter { it.title.contains(q, true) || it.url.contains(q, true) }
            .distinctBy { it.url }
            .take(limit)
            .toList()
    }

    /** Adds imported bookmarks that aren't there yet; returns how many were new. */
    fun import(items: List<Item>): Int = importItems(items, reading = false)

    /** Adds imported items into Bookmarks ([reading]=false) or Reading list ([reading]=true), skipping duplicates. */
    fun importItems(items: List<Item>, reading: Boolean): Int {
        load()
        val have = list.filter { it.reading == reading }.mapTo(HashSet()) { dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(it.url) }
        val fresh = items.mapNotNull { raw ->
            val cleanUrl = raw.url.trim()
            if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) return@mapNotNull null
            if (!have.add(dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(cleanUrl))) return@mapNotNull null
            raw.copy(
                url = cleanUrl,
                title = raw.title.ifBlank { cleanUrl },
                reading = reading,
                read = if (reading) raw.read else false,
            )
        }
        if (fresh.isNotEmpty()) {
            list.addAll(fresh)
            list.sortByDescending { it.at }
            save()
        }
        return fresh.size
    }

    internal fun same(a: String, b: String) =
        dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(a) == dev.vis.ark.sync.LocalSyncMerge.normalizeUrlKey(b)

    // ---------------------------------------------------------------- the bookmarks file every browser reads and writes

    private val token = Regex(
        """<h3[^>]*>(.*?)</h3>|<a\s[^>]*?href\s*=\s*(?:"([^"]*)"|'([^']*)')[^>]*>(.*?)</a>|<dl\b|</dl>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val addDateRegex = Regex("""add_date\s*=\s*["']?(\d{9,13})["']?""", RegexOption.IGNORE_CASE)

    /** Reads a bookmarks.html exported by Chrome, Firefox, Safari, Edge… Nested folders become "Outer / Inner". */
    fun parse(html: String): List<Item> = parseStream(html.byteInputStream(Charsets.UTF_8))

    /**
     * Streaming Netscape bookmark HTML parser using bounded memory so very large files
     * (tens of thousands of bookmarks) import safely without loading the whole file into a String.
     */
    fun parseStream(input: java.io.InputStream, readingDefault: Boolean = false): List<Item> {
        val out = ArrayList<Item>()
        val path = ArrayList<String?>()
        var pending: String? = null
        val now = System.currentTimeMillis()
        val reader = java.io.BufferedReader(java.io.InputStreamReader(input, Charsets.UTF_8), 16 * 1024)
        val buffer = StringBuilder(32 * 1024)
        val chunk = CharArray(16 * 1024)
        val maxWindow = 128 * 1024

        fun consume(eof: Boolean) {
            var pos = 0
            while (pos < buffer.length) {
                val match = token.find(buffer, pos) ?: break
                // Wait for more bytes if an opening tag ends right at chunk boundary.
                if (!eof && match.range.last >= buffer.length - 1 && match.value.startsWith("<dl", true).not() && match.value.startsWith("</dl", true).not()) {
                    break
                }
                val t = match.value
                when {
                    t.startsWith("<h3", true) -> pending = plain(match.groupValues[1])
                    t.startsWith("<dl", true) -> {
                        path += pending
                        pending = null
                    }
                    t.startsWith("</dl", true) -> path.removeLastOrNull()
                    else -> {
                        val rawHref = match.groupValues[2].ifEmpty { match.groupValues[3] }
                        val url = plain(rawHref)
                        if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                            val rawTs = addDateRegex.find(t)?.groupValues?.get(1)?.toLongOrNull()
                            val atMs = when {
                                rawTs == null || rawTs <= 0L -> now
                                rawTs < 10_000_000_000L -> rawTs * 1000L
                                else -> rawTs
                            }
                            out += Item(
                                url = url,
                                title = plain(match.groupValues[4]).ifBlank { url },
                                folder = path.filterNot { it.isNullOrBlank() }.joinToString(" / "),
                                at = atMs,
                                reading = readingDefault,
                            )
                        }
                    }
                }
                pos = match.range.last + 1
            }
            if (pos > 0) {
                buffer.delete(0, pos)
            }
            if (!eof && buffer.length > maxWindow) {
                // Keep tail from the last '<' so malformed huge non-tag blocks never grow unbounded.
                val lastLt = buffer.lastIndexOf('<')
                if (lastLt > 0) buffer.delete(0, lastLt)
                else buffer.clear()
            }
        }

        while (true) {
            val read = reader.read(chunk)
            if (read <= 0) break
            buffer.append(chunk, 0, read)
            consume(eof = false)
        }
        consume(eof = true)
        return out
    }

    /** Exports bookmarks as a Chrome/Firefox/Safari-compatible Netscape HTML file preserving nested folders. */
    fun html(items: List<Item>, title: String = "Bookmarks"): String {
        val out = java.io.ByteArrayOutputStream()
        writeHtml(items, out, title)
        return out.toString(Charsets.UTF_8.name())
    }

    /** Streams a Netscape HTML bookmarks/reading-list file directly to [out] using bounded memory. */
    fun writeHtml(items: List<Item>, out: java.io.OutputStream, title: String = "Bookmarks") {
        val w = java.io.BufferedWriter(java.io.OutputStreamWriter(out, Charsets.UTF_8), 16 * 1024)
        w.write("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n<TITLE>")
        w.write(esc(title))
        w.write("</TITLE>\n<H1>")
        w.write(esc(title))
        w.write("</H1>\n<DL><p>\n")
        class Node {
            val children = sortedMapOf<String, Node>(String.CASE_INSENSITIVE_ORDER)
            val entries = mutableListOf<Item>()
        }
        val root = Node()
        items.forEach { item ->
            val parts = item.folder.split('/').map { it.trim() }.filter { it.isNotEmpty() }
            var cur = root
            parts.forEach { segment -> cur = cur.children.getOrPut(segment) { Node() } }
            cur.entries += item
        }
        fun emit(node: Node, indent: String) {
            node.children.forEach { (name, child) ->
                w.write("$indent<DT><H3>${esc(name)}</H3>\n$indent<DL><p>\n")
                emit(child, "$indent    ")
                w.write("$indent</DL><p>\n")
            }
            node.entries.forEach { i ->
                w.write("$indent<DT><A HREF=\"${esc(i.url)}\" ADD_DATE=\"${i.at / 1000}\">${esc(i.title)}</A>\n")
            }
        }
        emit(root, "    ")
        w.write("</DL><p>\n")
        w.flush()
    }

    /** Renames a bookmark folder across all matching bookmarks. */
    fun renameFolder(oldName: String, newName: String): Int {
        load()
        val target = oldName.trim()
        val cleanNew = newName.trim()
        if (target.isEmpty()) return 0
        var changed = 0
        for (i in list.indices) {
            val it = list[i]
            if (!it.reading && it.folder.equals(target, ignoreCase = true)) {
                list[i] = it.copy(folder = cleanNew)
                changed++
            }
        }
        if (changed > 0) save()
        return changed
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private val number = Regex("&#(x?[0-9a-fA-F]+);")
    private fun plain(s: String) = s.replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace(number) { m ->
            m.groupValues[1].let { if (it.startsWith("x")) it.drop(1).toIntOrNull(16) else it.toIntOrNull() }
                ?.takeIf { it in 1..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: m.value
        }
        .replace("&amp;", "&")
        .trim()
}
