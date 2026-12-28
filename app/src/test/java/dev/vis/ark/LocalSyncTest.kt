package dev.vis.ark

import dev.vis.ark.data.Profiles
import dev.vis.ark.data.Spaces
import dev.vis.ark.data.Vault
import dev.vis.ark.sync.LocalSyncCrypto
import dev.vis.ark.sync.LocalSyncMerge
import dev.vis.ark.sync.SyncPolicy
import dev.vis.ark.ui.QrCodeEncoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class LocalSyncTest {

    @Test
    fun ecdhHkdfAndAesGcmRoundTripBetweenTwoPeers() {
        val kpA = LocalSyncCrypto.generateEcdhKeyPair()
        val kpB = LocalSyncCrypto.generateEcdhKeyPair()
        val nonceA = LocalSyncCrypto.randomBytes(16)
        val nonceB = LocalSyncCrypto.randomBytes(16)
        val transcript = nonceB + nonceA

        val pubA = LocalSyncCrypto.decodePublicKey(LocalSyncCrypto.encodePublicKey(kpA.public))
        val pubB = LocalSyncCrypto.decodePublicKey(LocalSyncCrypto.encodePublicKey(kpB.public))

        val secretA = LocalSyncCrypto.deriveEcdhSecret(kpA.private, pubB)
        val secretB = LocalSyncCrypto.deriveEcdhSecret(kpB.private, pubA)
        assertArrayEquals(secretA, secretB)

        val keyA = LocalSyncCrypto.deriveSyncKey(secretA, transcript)
        val keyB = LocalSyncCrypto.deriveSyncKey(secretB, transcript)
        assertArrayEquals(keyA, keyB)
        assertEquals(32, keyA.size)

        // Matching 4-digit SAS verification code on both devices
        val sasA = LocalSyncCrypto.computeSasCode(secretA, transcript)
        val sasB = LocalSyncCrypto.computeSasCode(secretB, transcript)
        assertEquals(4, sasA.length)
        assertEquals(sasA, sasB)

        // PAKE-like pairing PIN proof succeeds for matching PIN and fails for wrong PIN
        val proofA = LocalSyncCrypto.computePinProof(secretA, "482917", "A", transcript)
        assertTrue(LocalSyncCrypto.verifyPinProof(secretB, "482917", "A", transcript, proofA))
        assertFalse(LocalSyncCrypto.verifyPinProof(secretB, "000000", "A", transcript, proofA))

        // Authenticated AES-256-GCM encryption
        val aad = "peerA|v1".toByteArray()
        val plain = "{\"tabs\":[{\"url\":\"https://example.org\"}]}".toByteArray()
        val encrypted = LocalSyncCrypto.encryptAesGcm(keyA, plain, aad)
        val decrypted = LocalSyncCrypto.decryptAesGcm(keyB, encrypted, aad)
        assertArrayEquals(plain, decrypted)
    }

    @Test(expected = AEADBadTagException::class)
    fun aesGcmRejectsWrongAadOrTamperedCiphertext() {
        val key = LocalSyncCrypto.randomBytes(32)
        val encrypted = LocalSyncCrypto.encryptAesGcm(key, "secret".toByteArray(), "aad-1".toByteArray())
        LocalSyncCrypto.decryptAesGcm(key, encrypted, "aad-2".toByteArray())
    }

    @Test
    fun mergePinsAndVaultRespectsUpdatesAndTombstones() {
        val localPins = listOf(
            LocalSyncMerge.PinRecord("https://github.com/", "GitHub", updatedAt = 100L),
            LocalSyncMerge.PinRecord("https://removed.example", "Old Pin", updatedAt = 50L),
        )
        val remotePins = listOf(
            LocalSyncMerge.PinRecord("https://github.com", "GitHub Starred", updatedAt = 200L),
            LocalSyncMerge.PinRecord("https://wikipedia.org/", "Wikipedia", updatedAt = 150L),
        )
        val pinTombstones = mapOf(LocalSyncMerge.normalizeUrlKey("https://removed.example/") to 120L)
        val mergedPins = LocalSyncMerge.mergePins(localPins, remotePins, pinTombstones)
        assertEquals(2, mergedPins.size)
        assertEquals("GitHub Starred", mergedPins.first { it.url.contains("github") }.title)
        assertFalse(mergedPins.any { it.url.contains("removed") })

        val loginA = Vault.Login("g1", "https://example.com", null, null, "alice", "oldpass", created = 10L, changed = 100L, lastUsed = 50L, timesUsed = 2)
        val loginB = Vault.Login("g2", "https://www.example.com", null, null, "alice", "newpass", created = 20L, changed = 250L, lastUsed = 40L, timesUsed = 5)
        val loginDeleted = Vault.Login("g3", "https://gone.example", null, null, "bob", "1234", created = 10L, changed = 80L)
        val mergedLogins = LocalSyncMerge.mergeLogins(
            local = listOf(loginA, loginDeleted),
            remote = listOf(loginB),
            tombstones = mapOf("g3" to 200L),
        )
        assertEquals(1, mergedLogins.size)
        assertEquals("newpass", mergedLogins.first().password)
        assertEquals(5, mergedLogins.first().timesUsed)
        assertEquals(50L, mergedLogins.first().lastUsed)
    }

    @Test
    fun mergeSpacesAndProfileSelectionRespectLimitsAndCollapseToAll() {
        val all = listOf(0, 1, 2)
        val afterRemove1 = SyncPolicy.toggleProfileId("", profileId = 1, allProfileIds = all, enabled = false)
        assertEquals("0,2", afterRemove1)
        assertTrue(SyncPolicy.isProfileSelected(afterRemove1, 0))
        assertFalse(SyncPolicy.isProfileSelected(afterRemove1, 1))

        val restoredAll = SyncPolicy.toggleProfileId(afterRemove1, profileId = 1, allProfileIds = all, enabled = true)
        assertEquals("", restoredAll)

        val localSpaces = listOf(Spaces.Space(1, "Work", 0xFF112233.toInt(), "💼"))
        val remoteSpaces = listOf(
            Spaces.Space(1, "Work", 0xFF112233.toInt(), "💼"),
            Spaces.Space(1, "Travel", 0xFF445566.toInt(), "✈️"),
        )
        val mergedSpaces = LocalSyncMerge.mergeSpaces(localSpaces, remoteSpaces)
        assertEquals(2, mergedSpaces.size)
        assertEquals(2, mergedSpaces[1].id)
    }

    @Test
    fun qrCodeEncoderGeneratesValidMatrixWithFinderPatterns() {
        val payload = SyncPolicy.encodePairingPayload("482917", "123e4567-e89b-12d3-a456-426614174000", "192.168.1.44", 49152)
        val matrix = QrCodeEncoder.encode(payload)
        assertTrue(matrix.size in 21..45)
        // Top-left 7x7 finder outer corners & center must be black
        assertTrue(matrix.get(0, 0))
        assertTrue(matrix.get(6, 0))
        assertTrue(matrix.get(0, 6))
        assertTrue(matrix.get(3, 3))
        assertFalse(matrix.get(1, 1))
        // Top-right & bottom-left finder centers
        assertTrue(matrix.get(matrix.size - 4, 3))
        assertTrue(matrix.get(3, matrix.size - 4))
    }

    @Test
    fun gzipCompressionRoundTripsLargePayloadsAndSkipsTinyOnes() {
        val tiny = "{\"ok\":true}".toByteArray()
        assertArrayEquals(tiny, LocalSyncCrypto.compressIfSmaller(tiny))
        assertArrayEquals(tiny, LocalSyncCrypto.decompressIfGzip(tiny))

        val largeJson = buildString {
            append("{\"history\":[")
            repeat(200) { i ->
                if (i > 0) append(',')
                append("[\"https://example.org/article/").append(i).append("\",\"Example Article Title\",3,1700000000000]")
            }
            append("]}")
        }.toByteArray()
        val compressed = LocalSyncCrypto.compressIfSmaller(largeJson)
        assertTrue(compressed.size < largeJson.size / 3)
        assertArrayEquals(largeJson, LocalSyncCrypto.decompressIfGzip(compressed))
    }

    @Test
    fun defaultEnginesIncludeHistoryAndAddonsForTwoWaySync() {
        val engines = SyncPolicy.parseEngines(SyncPolicy.DEFAULT_ENGINES)
        assertTrue("history" in engines)
        assertTrue("tabs" in engines)
        assertTrue("bookmarks" in engines)
        assertTrue("settings" in engines)
        assertTrue("profiles" in engines)
        assertTrue("addons" in engines)
    }

    @Test
    fun mergeProfilesRespectsUpdatesSymbolClearingPhotoSyncAndTombstones() {
        val p0 = Profiles.Profile(
            id = 0,
            name = "Personal",
            color = 0xFF112233.toInt(),
            photo = 100L,
            symbol = "🦊",
            uuid = Profiles.DEFAULT_UUID,
            updatedAt = 100L,
            photoUpdatedAt = 100L,
        )
        val pWork = Profiles.Profile(
            id = 1,
            name = "Work",
            color = 0xFF334455.toInt(),
            photo = 200L,
            symbol = "💼",
            uuid = "u-work",
            updatedAt = 200L,
            photoUpdatedAt = 200L,
        )
        val pActive = Profiles.Profile(
            id = 2,
            name = "Active",
            color = 0xFF556677.toInt(),
            uuid = "u-active",
            updatedAt = 200L,
        )
        val pOld = Profiles.Profile(
            id = 3,
            name = "Old",
            color = 0xFF778899.toInt(),
            uuid = "u-old",
            updatedAt = 150L,
        )

        val remote = listOf(
            // Clears symbol back to "" and deletes photo at newer timestamp
            LocalSyncMerge.ProfileSyncRecord(
                uuid = Profiles.DEFAULT_UUID,
                id = 0,
                name = "Main",
                color = 0xFF445566.toInt(),
                symbol = "",
                locked = false,
                updatedAt = 500L,
                photoUpdatedAt = 600L,
                photoB64 = "",
            ),
            // Updates photo at newer timestamp
            LocalSyncMerge.ProfileSyncRecord(
                uuid = "u-work",
                id = 1,
                name = "Work Pro",
                color = 0xFF123456.toInt(),
                symbol = "🚀",
                locked = false,
                updatedAt = 500L,
                photoUpdatedAt = 700L,
                photoB64 = "ZmFrZUJhc2U2NA==",
            ),
        )

        val res = LocalSyncMerge.mergeProfiles(
            local = listOf(p0, pWork, pActive, pOld),
            remote = remote,
            tombstones = mapOf("u-old" to 300L, "u-active" to 300L),
            activeLocalProfileId = 2,
        )

        assertEquals(listOf(3), res.deletedLocalIds)
        assertEquals(3, res.profiles.size)

        val merged0 = res.profiles.first { it.id == 0 }
        assertEquals("Main", merged0.name)
        assertEquals("", merged0.symbol)
        assertEquals(0L, merged0.photo)
        assertEquals(600L, merged0.photoUpdatedAt)

        val mergedWork = res.profiles.first { it.uuid == "u-work" }
        assertEquals("Work Pro", mergedWork.name)
        assertEquals("🚀", mergedWork.symbol)
        assertEquals(700L, mergedWork.photo)

        assertTrue(res.photoActions.any { it is LocalSyncMerge.PhotoSyncAction.Delete && it.targetId == 0 })
        assertTrue(res.photoActions.any { it is LocalSyncMerge.PhotoSyncAction.Write && it.targetId == 1 })
        assertTrue(res.profiles.any { it.id == 2 })
    }

    @Test
    fun mergeSpacesAndSpaceScopedPinsRespectUuidsAndTombstones() {
        val spWork = Spaces.Space(1, "Work", 0xFF111111.toInt(), "💼", uuid = "sp-work", updatedAt = 100L)
        val spGone = Spaces.Space(2, "Temp", 0xFF222222.toInt(), "🧪", uuid = "sp-gone", updatedAt = 100L)

        val remoteSpaces = listOf(
            Spaces.Space(9, "Office", 0xFF333333.toInt(), "🏢", uuid = "sp-work", updatedAt = 300L),
            Spaces.Space(8, "Travel", 0xFF444444.toInt(), "✈️", uuid = "sp-travel", updatedAt = 250L),
        )
        val mergedSpaces = LocalSyncMerge.mergeSpaces(
            local = listOf(spWork, spGone),
            remote = remoteSpaces,
            tombstones = mapOf("sp-gone" to 200L),
        )

        assertEquals(2, mergedSpaces.size)
        val mergedWork = mergedSpaces.first { it.uuid == "sp-work" }
        assertEquals(1, mergedWork.id)
        assertEquals("Office", mergedWork.name)
        assertEquals("🏢", mergedWork.emoji)
        assertFalse(mergedSpaces.any { it.uuid == "sp-gone" })

        val idByUuid = mergedSpaces.associate { it.uuid to it.id }
        val localPins = listOf(
            LocalSyncMerge.PinRecord("https://docs.example", "Docs", updatedAt = 100L, spaceUuid = "sp-work"),
            LocalSyncMerge.PinRecord("https://orphan.example", "Orphan", updatedAt = 100L, spaceUuid = "sp-gone"),
        )
        val remotePins = listOf(
            LocalSyncMerge.PinRecord("https://docs.example", "Work Docs", updatedAt = 200L, spaceUuid = "sp-work"),
            LocalSyncMerge.PinRecord("https://docs.example", "Global Docs", updatedAt = 150L, spaceUuid = ""),
        )
        val mergedPins = LocalSyncMerge.mergePins(
            local = localPins,
            remote = remotePins,
            tombstones = emptyMap(),
            spaceIdForUuid = { idByUuid[it] },
        )
        assertEquals(2, mergedPins.size)
        assertTrue(mergedPins.any { it.space == 1 && it.title == "Work Docs" })
        assertTrue(mergedPins.any { it.space == 0 && it.title == "Global Docs" })
    }

    @Test
    fun mergeDomainRulesAddonsKeyedSettingsAndTransferQrWorkCleanly() {
        val rules = LocalSyncMerge.mergeDomainRules(
            local = listOf(
                LocalSyncMerge.DomainRuleRecord("bank.com", "private", updatedAt = 200L),
                LocalSyncMerge.DomainRuleRecord("old.com", "sp-1", updatedAt = 50L),
            ),
            remote = listOf(
                LocalSyncMerge.DomainRuleRecord("www.bank.com", "sp-1", updatedAt = 100L),
                LocalSyncMerge.DomainRuleRecord("github.com", "sp-1", updatedAt = 150L),
            ),
            tombstones = mapOf("old.com" to 120L),
        )
        assertEquals(2, rules.size)
        assertEquals("private", rules.first { it.host == "bank.com" }.destKey)
        assertEquals("sp-1", rules.first { it.host == "github.com" }.destKey)

        val addons = LocalSyncMerge.mergeAddons(
            local = listOf(
                LocalSyncMerge.AddonRecord("ext-1", "Bitwarden", enabled = true, allowedInPrivate = false, showInMenu = true, updatedAt = 100L),
                LocalSyncMerge.AddonRecord("ext-del", "Removed", enabled = true, allowedInPrivate = false, showInMenu = true, updatedAt = 100L),
            ),
            remote = listOf(
                LocalSyncMerge.AddonRecord("ext-1", "Bitwarden", enabled = false, allowedInPrivate = true, showInMenu = false, updatedAt = 250L),
                LocalSyncMerge.AddonRecord("ext-2", "SponsorBlock", enabled = true, allowedInPrivate = true, showInMenu = true, updatedAt = 300L),
            ),
            tombstones = mapOf("ext-del" to 200L),
        )
        assertEquals(2, addons.size)
        val ext1 = addons.first { it.guid == "ext-1" }
        assertFalse(ext1.enabled)
        assertTrue(ext1.allowedInPrivate)
        assertFalse(ext1.showInMenu)
        assertTrue(addons.any { it.guid == "ext-2" })

        val mergedSettings = LocalSyncMerge.mergeKeyedSettings(
            local = mapOf(
                "themeMode" to LocalSyncMerge.KeyedSettingValue("i", 2, updatedAt = 500L),
                "adBlock" to LocalSyncMerge.KeyedSettingValue("b", false, updatedAt = 100L),
            ),
            remote = mapOf(
                "themeMode" to LocalSyncMerge.KeyedSettingValue("i", 1, updatedAt = 200L),
                "adBlock" to LocalSyncMerge.KeyedSettingValue("b", true, updatedAt = 400L),
            ),
        )
        assertEquals(2, mergedSettings["themeMode"]?.valueJson)
        assertEquals(true, mergedSettings["adBlock"]?.valueJson)

        val xferQr = SyncPolicy.encodeTransferPayload("dev-9", "192.168.1.25", 45678, "Pixel | Phone")
        val parsed = SyncPolicy.parseTransferPayload(xferQr)
        assertEquals("dev-9", parsed?.deviceId)
        assertEquals("192.168.1.25", parsed?.host)
        assertEquals(45678, parsed?.port)
        assertEquals("Pixel   Phone", parsed?.deviceName)
    }

    @Test
    fun shareSheetPolicyAndPeerSortingPrioritizeOnlineAndRecentPeers() {
        assertTrue(SyncPolicy.canOfferShareSheet("https://example.org", isPrivate = false, pairedDeviceCount = 2))
        assertTrue(SyncPolicy.canOfferShareSheet("http://localhost:8080", isPrivate = false, pairedDeviceCount = 1))
        assertFalse(SyncPolicy.canOfferShareSheet("https://example.org", isPrivate = true, pairedDeviceCount = 3))
        assertFalse(SyncPolicy.canOfferShareSheet("https://example.org", isPrivate = false, pairedDeviceCount = 0))
        assertFalse(SyncPolicy.canOfferShareSheet("about:config", isPrivate = false, pairedDeviceCount = 2))

        data class Peer(val name: String, val online: Boolean, val syncedAt: Long)
        val peers = listOf(
            Peer("Tablet", online = false, syncedAt = 500L),
            Peer("Work Phone", online = true, syncedAt = 200L),
            Peer("Desktop", online = false, syncedAt = 900L),
            Peer("Pixel 9", online = true, syncedAt = 800L),
            Peer("Alpha", online = false, syncedAt = 500L),
        )
        val sorted = SyncPolicy.sortPeersForSend(
            peers = peers,
            isOnline = { it.online },
            lastSyncedAt = { it.syncedAt },
            name = { it.name },
        )
        assertEquals(
            listOf("Pixel 9", "Work Phone", "Desktop", "Alpha", "Tablet"),
            sorted.map { it.name },
        )
    }

    @Test
    fun mergeSiteLooksZoomAndHiddenSupportPerHostMergeAndTombstones() {
        // Site looks: editing youtube.com on A and reddit.com on B preserves both; tombstones delete removed host.
        val mergedLooks = LocalSyncMerge.mergeSiteLooks(
            local = listOf(
                LocalSyncMerge.SiteLookRecord("youtube.com", """{"active":true}""", 200L),
                LocalSyncMerge.SiteLookRecord("old.example", """{"active":true}""", 100L),
                LocalSyncMerge.SiteLookRecord("news.com", """{"smartInvert":false}""", 150L),
            ),
            remote = listOf(
                LocalSyncMerge.SiteLookRecord("www.reddit.com", """{"enableColor":true}""", 250L),
                LocalSyncMerge.SiteLookRecord("news.com", """{"smartInvert":true}""", 300L),
            ),
            tombstones = mapOf("old.example" to 180L),
        )
        assertEquals(setOf("youtube.com", "reddit.com", "news.com"), mergedLooks.map { it.host }.toSet())
        assertEquals("""{"smartInvert":true}""", mergedLooks.first { it.host == "news.com" }.lookJson)

        // Site zoom: newer timestamp wins per host; reset-to-1f tombstone deletes host.
        val mergedZoom = LocalSyncMerge.mergeSiteZoom(
            local = listOf(
                LocalSyncMerge.SiteZoomRecord("docs.example", 1.25f, 400L),
                LocalSyncMerge.SiteZoomRecord("gone.example", 1.5f, 100L),
            ),
            remote = listOf(
                LocalSyncMerge.SiteZoomRecord("www.docs.example", 1.1f, 300L),
                LocalSyncMerge.SiteZoomRecord("wiki.example", 0.9f, 200L),
                LocalSyncMerge.SiteZoomRecord("reset.example", 1f, 500L),
            ),
            tombstones = mapOf("gone.example" to 250L),
        )
        assertEquals(setOf("docs.example", "wiki.example"), mergedZoom.map { it.host }.toSet())
        assertEquals(1.25f, mergedZoom.first { it.host == "docs.example" }.zoom, 0.001f)

        // Hidden elements: single-selector removal and host|* clear stay deleted unless re-added later.
        val mergedHidden = LocalSyncMerge.mergeHidden(
            local = listOf(
                LocalSyncMerge.HiddenEntryRecord("blog.com", ".banner", 100L),
                LocalSyncMerge.HiddenEntryRecord("blog.com", ".popup", 200L),
                LocalSyncMerge.HiddenEntryRecord("cleared.com", ".old", 100L),
            ),
            remote = listOf(
                LocalSyncMerge.HiddenEntryRecord("www.blog.com", ".sidebar", 250L),
                LocalSyncMerge.HiddenEntryRecord("cleared.com", ".fresh", 400L),
            ),
            tombstones = mapOf(
                LocalSyncMerge.hiddenEntryKey("blog.com", ".banner") to 150L,
                "cleared.com|*" to 300L,
            ),
        )
        assertEquals(
            setOf("blog.com|.popup", "blog.com|.sidebar", "cleared.com|.fresh"),
            mergedHidden.map { LocalSyncMerge.hiddenEntryKey(it.host, it.selector) }.toSet(),
        )
    }

    @Test
    fun mergeWebAppsSupportsIconsUpdatesAndTombstones() {
        fun app(id: String, name: String, at: Long, icon: String = "") = LocalSyncMerge.WebAppRecord(
            id = id,
            name = name,
            startUrl = "https://$id.example/",
            scope = "https://$id.example/",
            theme = null,
            background = null,
            shareAction = null,
            shareTitle = null,
            shareText = null,
            shareUrl = null,
            adaptive = true,
            iconB64 = icon,
            updatedAt = at,
        )
        val merged = LocalSyncMerge.mergeWebApps(
            local = listOf(
                app("app-a", "Alpha", 100L, icon = "QUJD"),
                app("app-gone", "Gone", 100L, icon = "REVG"),
            ),
            remote = listOf(
                app("app-a", "Alpha Pro", 250L, icon = ""),
                app("app-b", "Beta", 200L, icon = "R0hJ"),
                app("app-reinstalled", "Back", 400L, icon = "SktM"),
            ),
            tombstones = mapOf(
                "app-gone" to 300L,
                "app-reinstalled" to 200L,
            ),
        )
        assertEquals(setOf("app-a", "app-b", "app-reinstalled"), merged.map { it.id }.toSet())
        val alpha = merged.first { it.id == "app-a" }
        assertEquals("Alpha Pro", alpha.name)
        assertEquals("QUJD", alpha.iconB64)
    }

    @Test
    fun aiHistoryTombstonesAndPlayerFavoriteStatesRespectLwwMerge() {
        val aiTombs = mapOf("deleted-query" to 500L, "re-searched" to 200L)
        assertFalse(LocalSyncMerge.shouldKeepAiRecord("deleted-query", 400L, aiTombs, clearAt = 0L))
        assertTrue(LocalSyncMerge.shouldKeepAiRecord("re-searched", 600L, aiTombs, clearAt = 0L))
        assertFalse(LocalSyncMerge.shouldKeepAiRecord("before-clear", 900L, emptyMap(), clearAt = 1_000L))
        assertTrue(LocalSyncMerge.shouldKeepAiRecord("after-clear", 1_100L, emptyMap(), clearAt = 1_000L))

        val mergedFavs = LocalSyncMerge.mergeFavoriteStates(
            local = mapOf(
                "file:///song-a.mp3" to LocalSyncMerge.FavoriteSyncEntry(liked = true, updatedAt = 100L),
                "file:///song-b.mp3" to LocalSyncMerge.FavoriteSyncEntry(liked = false, updatedAt = 400L),
            ),
            remote = mapOf(
                "file:///song-a.mp3" to LocalSyncMerge.FavoriteSyncEntry(liked = false, updatedAt = 300L),
                "file:///song-b.mp3" to LocalSyncMerge.FavoriteSyncEntry(liked = true, updatedAt = 200L),
                "file:///song-c.mp3" to LocalSyncMerge.FavoriteSyncEntry(liked = true, updatedAt = 250L),
            ),
        )
        assertFalse(mergedFavs["file:///song-a.mp3"]!!.liked)
        assertFalse(mergedFavs["file:///song-b.mp3"]!!.liked)
        assertTrue(mergedFavs["file:///song-c.mp3"]!!.liked)
    }

    @Test
    fun mergePlayerScalarsRespectsPerKeyLwwAndDownloadSettingsArePortable() {
        val merged = LocalSyncMerge.mergePlayerScalars(
            localValues = mapOf(
                "videoSpeed" to 1.5f,
                "videoVisibleControls" to "speed,subtitles",
                "videoPrevNextAsSkip" to false,
                "scaleMode" to "FIT",
            ),
            localTimestamps = mapOf(
                "videoSpeed" to 500L,
                "videoVisibleControls" to 200L,
                "videoPrevNextAsSkip" to 600L,
                "scaleMode" to 100L,
            ),
            remoteValues = mapOf(
                "videoSpeed" to 1.25f,
                "videoVisibleControls" to "speed,subtitles,pip",
                "videoPrevNextAsSkip" to true,
                "scaleMode" to "ZOOM",
                "bgVideoAudio" to true,
            ),
            remoteTimestamps = mapOf(
                "videoSpeed" to 300L,
                "videoVisibleControls" to 450L,
                "videoPrevNextAsSkip" to 250L,
                "scaleMode" to 400L,
                "bgVideoAudio" to 350L,
            ),
        )
        assertEquals(1.5f, merged.values["videoSpeed"])
        assertEquals("speed,subtitles,pip", merged.values["videoVisibleControls"])
        assertEquals(false, merged.values["videoPrevNextAsSkip"])
        assertEquals("ZOOM", merged.values["scaleMode"])
        assertEquals(true, merged.values["bgVideoAudio"])
        assertEquals(500L, merged.timestamps["videoSpeed"])
        assertEquals(450L, merged.timestamps["videoVisibleControls"])
        assertEquals(600L, merged.timestamps["videoPrevNextAsSkip"])

        val replaced = LocalSyncMerge.mergePlayerScalars(
            localValues = mapOf("videoSpeed" to 2.0f),
            localTimestamps = mapOf("videoSpeed" to 999L),
            remoteValues = mapOf("videoSpeed" to 1.0f),
            remoteTimestamps = mapOf("videoSpeed" to 100L),
            forceReplace = true,
        )
        assertEquals(1.0f, replaced.values["videoSpeed"])
        assertEquals(100L, replaced.timestamps["videoSpeed"])

        val downloadPrefKeys = listOf(
            "downloadAskBefore",
            "downloadAutoRenameDupes",
            "downloadWifiOnlyLarge",
            "downloadTurbo",
            "downloadExternalByDefault",
            "downloadShowLocalMediaIcon",
            "downloadShowLinkPlaylistIcon",
            "mediaSnifferEnabled",
            "mediaYtdlpEnabled",
            "mediaYtdlpNightly",
            "mediaMseCaptureEnabled",
            "mediaForceH264",
            "mediaEmbedSubtitles",
            "mediaEmbedMetadata",
            "downloadSpeedLimitKbps",
            "downloadMaxConnections",
            "downloadMaxConcurrent",
            "mediaDefaultAudioFormat",
            "mediaDefaultVideoQuality",
        )
        for (key in downloadPrefKeys) {
            assertFalse("Expected $key to be portable for Local Sync", dev.vis.ark.data.Prefs.isNonPortableKey(key))
        }
    }
}
