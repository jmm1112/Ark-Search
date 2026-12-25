package dev.vis.ark

import dev.vis.ark.browser.AddonImport
import dev.vis.ark.ui.Screen
import dev.vis.ark.ui.buildSettingsSearchIndex
import dev.vis.ark.ui.filterSettingsSearch
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class AddonImportTest {

    private fun zipBytes(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun signedOrGeckoIdPackagePreservesManifestVerbatim() {
        val manifest = """
            {
              "manifest_version": 2,
              "name": "My Signed Addon",
              "version": "1.2.3",
              "browser_specific_settings": {
                "gecko": { "id": "signed@example.org" }
              }
            }
        """.trimIndent()
        val archive = zipBytes(
            mapOf(
                "manifest.json" to manifest,
                "META-INF/mozilla.rsa" to "SIG",
                "background.js" to "console.log('hi');",
            ),
        )
        val cache = Files.createTempDirectory("addon_import_test").toFile()
        try {
            val prepared = AddonImport.preparePackage(
                ByteArrayInputStream(archive),
                "my-addon.xpi",
                cache,
            )
            assertTrue(prepared.file.exists())
            assertEquals("My Signed Addon", prepared.displayName)
            assertFalse(prepared.addedSyntheticGeckoId)

            ZipFile(prepared.file).use { zf ->
                assertEquals(manifest, zf.getInputStream(zf.getEntry("manifest.json")).reader().readText())
                assertEquals("SIG", zf.getInputStream(zf.getEntry("META-INF/mozilla.rsa")).reader().readText())
            }
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun wrappedFolderArchiveWithoutGeckoIdUnwrapsAndSynthesizesId() {
        val manifest = """
            {
              "manifest_version": 3,
              "name": "Custom Helper",
              "version": "0.1"
            }
        """.trimIndent()
        val archive = zipBytes(
            mapOf(
                "my-ext-main/manifest.json" to manifest,
                "my-ext-main/content.js" to "document.title = 'ok';",
            ),
        )
        val cache = Files.createTempDirectory("addon_unwrap_test").toFile()
        try {
            val prepared = AddonImport.preparePackage(
                ByteArrayInputStream(archive),
                "custom-helper.zip",
                cache,
            )
            assertTrue(prepared.file.exists())
            assertEquals("Custom Helper", prepared.displayName)
            assertTrue(prepared.addedSyntheticGeckoId)

            ZipFile(prepared.file).use { zf ->
                val rootManifest = zf.getEntry("manifest.json")
                val contentEntry = zf.getEntry("content.js")
                assertTrue(rootManifest != null)
                assertTrue(contentEntry != null)
                val json = JSONObject(zf.getInputStream(rootManifest).reader().readText())
                val id = AddonImport.extractGeckoId(json)
                assertTrue(id != null && id.startsWith("{") && id.endsWith("}"))
            }
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun invalidOrPathTraversalArchivesAreRejectedAndCleanedUp() {
        val cache = Files.createTempDirectory("addon_invalid_test").toFile()
        try {
            var threwMissingManifest = false
            runCatching {
                AddonImport.preparePackage(
                    ByteArrayInputStream(zipBytes(mapOf("README.txt" to "hello"))),
                    "not-an-addon.zip",
                    cache,
                )
            }.onFailure { threwMissingManifest = true }
            assertTrue(threwMissingManifest)

            var threwTraversal = false
            runCatching {
                AddonImport.preparePackage(
                    ByteArrayInputStream(zipBytes(mapOf("../evil.js" to "x", "manifest.json" to """{"manifest_version":2,"name":"x"}"""))),
                    "evil.xpi",
                    cache,
                )
            }.onFailure { threwTraversal = true }
            assertTrue(threwTraversal)

            assertEquals(0, cache.listFiles()?.size ?: 0)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun settingsSearchAndTranslationsCoverImportFromFile() {
        val index = buildSettingsSearchIndex()
        val hits = filterSettingsSearch(index, "install from file")
        assertTrue(hits.any { it.directScreen == Screen.Extensions })
        assertTrue(filterSettingsSearch(index, "xpi").any { it.directScreen == Screen.Extensions })

        val keys = listOf(
            "Install from file",
            "Import a .xpi or .zip extension from your device",
            "Import",
            "Extension file is too large",
            "Selected file is empty",
            "This file isn't a valid extension package",
            "This file isn't a valid extension package (missing manifest.json)",
            "Extension manifest.json isn't valid JSON",
            "Extension manifest.json is missing manifest_version",
            "Extension manifest.json is too large",
            "The extension file appears to be damaged or incomplete",
            "This extension isn't signed for this build",
            "This extension isn't compatible with this browser version",
            "Only browser extensions are supported",
            "This extension is blocked for security reasons",
            "Couldn't open selected file",
        )
        val missing = mutableListOf<String>()
        for (code in Lang.NAMES.keys - "en") {
            val translations = JSONObject(File("src/main/assets/lang/$code.json").readText())
            for (key in keys) {
                if (translations.optString(key).isBlank()) missing += "$code – $key"
            }
        }
        assertTrue("Missing add-on import translations: $missing", missing.isEmpty())
    }
}
