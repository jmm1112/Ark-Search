package dev.vis.ark.browser

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.vis.ark.t
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Validates and stages user-selected local WebExtension archives (`.xpi` / `.zip`) for GeckoView.
 *
 * - Accepts standard `.xpi`/`.zip` archives with `manifest.json` at the archive root, as well as `.zip`
 *   packages whose files are nested inside one top-level folder (such as repository downloads).
 * - Leaves signed packages (`META-INF/...`) and manifests with an existing Gecko ID completely intact.
 * - For unsigned custom/Chrome-style packages lacking a Gecko ID, adds a deterministic
 *   `browser_specific_settings.gecko.id` so GeckoView can install them persistently.
 */
object AddonImport {
    private const val MAX_ARCHIVE_BYTES = 150L * 1024L * 1024L
    private const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
    private const val MAX_ENTRIES = 20_000

    data class PreparedPackage(
        val file: File,
        val displayName: String,
        val addedSyntheticGeckoId: Boolean,
    )

    internal class InvalidPackageException(message: String) : IllegalArgumentException(message)

    fun resolveDisplayName(ctx: Context, uri: Uri): String {
        val queried = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.trim().orEmpty()
        if (queried.isNotEmpty()) return queried
        val seg = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
        return seg.ifEmpty { "extension.xpi" }
    }

    fun prepareFromUri(ctx: Context, uri: Uri): PreparedPackage {
        val displayName = resolveDisplayName(ctx, uri)
        val input = ctx.contentResolver.openInputStream(uri)
            ?: throw InvalidPackageException("Couldn't open selected file".t)
        return input.use { stream ->
            preparePackage(stream, displayName, ctx.cacheDir)
        }
    }

    internal fun preparePackage(
        input: InputStream,
        rawDisplayName: String,
        cacheDir: File,
    ): PreparedPackage {
        cacheDir.mkdirs()
        val rawTemp = File(cacheDir, "addon-raw-${UUID.randomUUID()}.xpi")
        val outTemp = File(cacheDir, "addon-import-${UUID.randomUUID()}.xpi")
        try {
            copyBounded(input, rawTemp)

            val scan = inspectZip(rawTemp)
            val fallbackLabel = rawDisplayName
                .substringBeforeLast('.')
                .trim()
                .ifEmpty { "Extension" }
            val resolvedName = scan.manifestName
                ?.takeIf { it.isNotBlank() && !it.startsWith("__MSG_") }
                ?: fallbackLabel

            val needsRewrite = scan.stripPrefix.isNotEmpty() || scan.needsSyntheticGeckoId
            if (!needsRewrite) {
                if (!rawTemp.renameTo(outTemp)) {
                    rawTemp.inputStream().use { src ->
                        FileOutputStream(outTemp).use { dst -> src.copyTo(dst) }
                    }
                    rawTemp.delete()
                }
                return PreparedPackage(
                    file = outTemp,
                    displayName = resolvedName,
                    addedSyntheticGeckoId = false,
                )
            }

            rewriteZip(
                source = rawTemp,
                dest = outTemp,
                stripPrefix = scan.stripPrefix,
                injectGeckoId = if (scan.needsSyntheticGeckoId) {
                    buildSyntheticGeckoId(resolvedName, scan.manifestVersion)
                } else {
                    null
                },
            )
            rawTemp.delete()
            return PreparedPackage(
                file = outTemp,
                displayName = resolvedName,
                addedSyntheticGeckoId = scan.needsSyntheticGeckoId,
            )
        } catch (t: Throwable) {
            rawTemp.delete()
            outTemp.delete()
            throw t
        }
    }

    private fun copyBounded(input: InputStream, dest: File) {
        var total = 0L
        val buf = ByteArray(16 * 1024)
        FileOutputStream(dest).use { out ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_ARCHIVE_BYTES) {
                    throw InvalidPackageException("Extension file is too large".t)
                }
                out.write(buf, 0, n)
            }
        }
        if (total == 0L) {
            throw InvalidPackageException("Selected file is empty".t)
        }
    }

    private data class ZipScan(
        val stripPrefix: String,
        val manifestName: String?,
        val manifestVersion: String?,
        val needsSyntheticGeckoId: Boolean,
    )

    private fun inspectZip(zipFile: File): ZipScan {
        val entries = ArrayList<String>()
        var rootManifestBytes: ByteArray? = null
        val nestedManifests = LinkedHashMap<String, ByteArray>()
        var hasMozillaSignature = false

        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var count = 0
            while (true) {
                val entry = zis.nextEntry ?: break
                count++
                if (count > MAX_ENTRIES) {
                    throw InvalidPackageException("This file isn't a valid extension package".t)
                }
                val cleanName = normalizeEntryName(entry.name)
                if (!entry.isDirectory && cleanName.isNotEmpty()) {
                    entries += cleanName
                    if (cleanName.startsWith("META-INF/", ignoreCase = true) &&
                        (cleanName.endsWith(".rsa", ignoreCase = true) ||
                            cleanName.endsWith(".sf", ignoreCase = true))
                    ) {
                        hasMozillaSignature = true
                    }
                    if (cleanName == "manifest.json") {
                        rootManifestBytes = readManifestBytes(zis)
                    } else if (cleanName.endsWith("/manifest.json") && cleanName.count { it == '/' } == 1) {
                        nestedManifests[cleanName.substringBefore('/') + "/"] = readManifestBytes(zis)
                    }
                }
                zis.closeEntry()
            }
        }

        if (entries.isEmpty()) {
            throw InvalidPackageException("This file isn't a valid extension package".t)
        }

        val stripPrefix: String
        val manifestBytes: ByteArray
        if (rootManifestBytes != null) {
            stripPrefix = ""
            manifestBytes = rootManifestBytes!!
        } else if (nestedManifests.size == 1) {
            val (prefix, bytes) = nestedManifests.entries.first()
            val allInsidePrefix = entries.all { it.startsWith(prefix) }
            if (!allInsidePrefix) {
                throw InvalidPackageException("This file isn't a valid extension package (missing manifest.json)".t)
            }
            stripPrefix = prefix
            manifestBytes = bytes
        } else {
            throw InvalidPackageException("This file isn't a valid extension package (missing manifest.json)".t)
        }

        val manifestJson = runCatching {
            JSONObject(String(manifestBytes, Charsets.UTF_8))
        }.getOrElse {
            throw InvalidPackageException("Extension manifest.json isn't valid JSON".t)
        }

        if (manifestJson.optInt("manifest_version", 0) <= 0) {
            throw InvalidPackageException("Extension manifest.json is missing manifest_version".t)
        }

        val hasGeckoId = !extractGeckoId(manifestJson).isNullOrBlank()
        return ZipScan(
            stripPrefix = stripPrefix,
            manifestName = manifestJson.optString("name").trim().ifEmpty { null },
            manifestVersion = manifestJson.optString("version").trim().ifEmpty { null },
            needsSyntheticGeckoId = !hasMozillaSignature && !hasGeckoId,
        )
    }

    private fun readManifestBytes(zis: ZipInputStream): ByteArray {
        val baos = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = zis.read(buf)
            if (n <= 0) break
            total += n
            if (total > MAX_MANIFEST_BYTES) {
                throw InvalidPackageException("Extension manifest.json is too large".t)
            }
            baos.write(buf, 0, n)
        }
        return baos.toByteArray()
    }

    internal fun extractGeckoId(manifest: JSONObject): String? {
        val bssId = manifest.optJSONObject("browser_specific_settings")
            ?.optJSONObject("gecko")
            ?.optString("id")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        if (bssId != null) return bssId
        return manifest.optJSONObject("applications")
            ?.optJSONObject("gecko")
            ?.optString("id")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    internal fun buildSyntheticGeckoId(name: String, version: String?): String {
        val seed = "ark-local-addon:${name.lowercase()}:${version.orEmpty()}"
        val uuid = UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8))
        return "{$uuid}"
    }

    private fun normalizeEntryName(raw: String): String {
        val normalized = raw.replace('\\', '/').trimStart('/')
        val segments = normalized.split('/')
        if (segments.any { it == ".." }) {
            throw InvalidPackageException("This file isn't a valid extension package".t)
        }
        return normalized
    }

    private fun rewriteZip(
        source: File,
        dest: File,
        stripPrefix: String,
        injectGeckoId: String?,
    ) {
        val buf = ByteArray(16 * 1024)
        ZipInputStream(source.inputStream().buffered()).use { zis ->
            ZipOutputStream(FileOutputStream(dest).buffered()).use { zos ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val clean = normalizeEntryName(entry.name)
                    val targetName = if (stripPrefix.isNotEmpty()) {
                        if (!clean.startsWith(stripPrefix)) {
                            zis.closeEntry()
                            continue
                        }
                        clean.removePrefix(stripPrefix)
                    } else {
                        clean
                    }
                    if (targetName.isEmpty()) {
                        zis.closeEntry()
                        continue
                    }
                    if (entry.isDirectory) {
                        zos.putNextEntry(ZipEntry(targetName))
                        zos.closeEntry()
                    } else if (targetName == "manifest.json" && injectGeckoId != null) {
                        val originalBytes = readManifestBytes(zis)
                        val json = JSONObject(String(originalBytes, Charsets.UTF_8))
                        val bss = json.optJSONObject("browser_specific_settings") ?: JSONObject().also {
                            json.put("browser_specific_settings", it)
                        }
                        val gecko = bss.optJSONObject("gecko") ?: JSONObject().also {
                            bss.put("gecko", it)
                        }
                        gecko.put("id", injectGeckoId)
                        zos.putNextEntry(ZipEntry("manifest.json"))
                        zos.write(json.toString(2).toByteArray(Charsets.UTF_8))
                        zos.closeEntry()
                    } else {
                        zos.putNextEntry(ZipEntry(targetName))
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            zos.write(buf, 0, n)
                        }
                        zos.closeEntry()
                    }
                    zis.closeEntry()
                }
            }
        }
    }

    fun formatInstallError(name: String, err: Throwable): String {
        if (err is InvalidPackageException && !err.message.isNullOrBlank()) {
            return err.message!!
        }
        val code = (err as? WebExtension.InstallException)?.code
        val reason = when (code) {
            WebExtension.InstallException.ErrorCodes.ERROR_CORRUPT_FILE ->
                "The extension file appears to be damaged or incomplete".t
            WebExtension.InstallException.ErrorCodes.ERROR_SIGNEDSTATE_REQUIRED ->
                "This extension isn't signed for this build".t
            WebExtension.InstallException.ErrorCodes.ERROR_INCOMPATIBLE ->
                "This extension isn't compatible with this browser version".t
            WebExtension.InstallException.ErrorCodes.ERROR_UNSUPPORTED_ADDON_TYPE ->
                "Only browser extensions are supported".t
            WebExtension.InstallException.ErrorCodes.ERROR_BLOCKLISTED ->
                "This extension is blocked for security reasons".t
            else -> err.message.orEmpty()
        }
        return "Couldn't add %s: %s".t(name, reason)
    }
}
