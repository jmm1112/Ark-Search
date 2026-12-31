package dev.vis.ark

import dev.vis.ark.player.LocalMediaEntry
import dev.vis.ark.player.LocalMediaPlaylist
import dev.vis.ark.player.LocalMediaSort
import dev.vis.ark.player.LocalMediaUtils
import dev.vis.ark.player.MediaViewerKind
import dev.vis.ark.player.PlayerItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class LocalMediaUtilsTest {
    private fun entry(
        uri: String,
        name: String,
        size: Long = 100L,
        addedAt: Long = 1000L,
        folderKey: String = "f1",
        folderName: String = "Movies",
        kind: MediaViewerKind = MediaViewerKind.VIDEO,
        isDownload: Boolean = false,
    ) = LocalMediaEntry(
        item = PlayerItem(uri = uri, name = name, mime = "video/mp4", size = size, addedAt = addedAt),
        kind = kind,
        folderKey = folderKey,
        folderName = folderName,
        isDownload = isDownload,
    )

    @Test
    fun filterAndSortHandlesQueriesAndAllSortModes() {
        val list = listOf(
            entry("u1", "Zulu.mp4", size = 300, addedAt = 100),
            entry("u2", "Alpha.mkv", size = 100, addedAt = 300, folderName = "Downloads"),
            entry("u3", "Beta.mp4", size = 500, addedAt = 200),
        )
        assertEquals(listOf("u2", "u3", "u1"), LocalMediaUtils.filterAndSort(list, "", LocalMediaSort.NEWEST).map { it.item.uri })
        assertEquals(listOf("u1", "u3", "u2"), LocalMediaUtils.filterAndSort(list, "", LocalMediaSort.OLDEST).map { it.item.uri })
        assertEquals(listOf("u2", "u3", "u1"), LocalMediaUtils.filterAndSort(list, "", LocalMediaSort.NAME).map { it.item.uri })
        assertEquals(listOf("u3", "u1", "u2"), LocalMediaUtils.filterAndSort(list, "", LocalMediaSort.SIZE).map { it.item.uri })

        assertEquals(listOf("u2"), LocalMediaUtils.filterAndSort(list, "mkv", LocalMediaSort.NEWEST).map { it.item.uri })
        assertEquals(listOf("u2"), LocalMediaUtils.filterAndSort(list, "downloads", LocalMediaSort.NAME).map { it.item.uri })
    }

    @Test
    fun groupByFolderPlacesArkDownloadsFirstAndSumsSizes() {
        val list = listOf(
            entry("u1", "Clip.mp4", size = 150, folderKey = "movies", folderName = "Movies"),
            entry("u2", "Dl1.mp4", size = 200, folderKey = LocalMediaUtils.DOWNLOADS_FOLDER_KEY, folderName = LocalMediaUtils.DOWNLOADS_FOLDER_LABEL, isDownload = true),
            entry("u3", "Dl2.mp4", size = 300, folderKey = LocalMediaUtils.DOWNLOADS_FOLDER_KEY, folderName = LocalMediaUtils.DOWNLOADS_FOLDER_LABEL, isDownload = true),
            entry("u4", "Anime.mp4", size = 400, folderKey = "anime", folderName = "Anime"),
        )
        val groups = LocalMediaUtils.groupByFolder(list)
        assertEquals(3, groups.size)
        assertEquals(LocalMediaUtils.DOWNLOADS_FOLDER_KEY, groups[0].key)
        assertTrue(groups[0].isDownloadGroup)
        assertEquals(500L, groups[0].totalBytes)
        assertEquals(listOf("Anime", "Movies"), groups.drop(1).map { it.name })
    }

    @Test
    fun groupPhotosByDayBucketsChronologicallyDescending() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.MAY, 10, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val day1Afternoon = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, 8)
        val day1Morning = cal.timeInMillis
        cal.set(Calendar.DAY_OF_MONTH, 9)
        val day0 = cal.timeInMillis

        val entries = listOf(
            entry("p1", "a.jpg", addedAt = day1Afternoon, kind = MediaViewerKind.IMAGE),
            entry("p2", "b.jpg", addedAt = day1Morning, kind = MediaViewerKind.IMAGE),
            entry("p3", "c.jpg", addedAt = day0, kind = MediaViewerKind.IMAGE),
        )
        val grouped = LocalMediaUtils.groupPhotosByDay(entries)
        assertEquals(2, grouped.size)
        assertEquals(2, grouped[0].second.size)
        assertEquals(1, grouped[1].second.size)
        assertTrue(grouped[0].first > grouped[1].first)
    }

    @Test
    fun playlistSerializationAndMergeRespectUpdatedAtAndTombstones() {
        val local = listOf(
            LocalMediaPlaylist(id = "1", name = "Roadtrip", uris = listOf("u1", "u2"), updatedAt = 100L),
            LocalMediaPlaylist(id = "2", name = "Workout", uris = listOf("u3"), updatedAt = 200L),
        )
        val encoded = LocalMediaUtils.encodePlaylists(local)
        val decoded = LocalMediaUtils.decodePlaylists(encoded)
        assertEquals(local, decoded)

        val remote = listOf(
            LocalMediaPlaylist(id = "1", name = "Roadtrip Mix", uris = listOf("u1", "u2", "u4"), updatedAt = 150L),
            LocalMediaPlaylist(id = "2", name = "Workout", uris = listOf("u3"), updatedAt = 250L, deleted = true),
            LocalMediaPlaylist(id = "3", name = "Chill", uris = listOf("u5"), updatedAt = 120L),
        )
        val merged = LocalMediaUtils.mergePlaylists(local, remote)
        assertEquals(3, merged.size)
        assertEquals("Chill", merged[0].name)
        assertEquals("Roadtrip Mix", merged[1].name)
        assertEquals(listOf("u1", "u2", "u4"), merged[1].uris)
        assertTrue(merged[2].deleted)
    }

    @Test
    fun shouldSkipDocumentNameSkipsHiddenAndBlankNames() {
        assertTrue(LocalMediaUtils.shouldSkipDocumentName(""))
        assertTrue(LocalMediaUtils.shouldSkipDocumentName(".nomedia"))
        assertTrue(LocalMediaUtils.shouldSkipDocumentName(".thumbnails"))
        assertFalse(LocalMediaUtils.shouldSkipDocumentName("Movies"))
    }

    @Test
    fun resolveRenamedFileNamePreservesExtensionAndSanitizesPathChars() {
        assertEquals(
            "Holiday Clip.mp4",
            LocalMediaUtils.resolveRenamedFileName("Holiday Clip", "VID_001.mp4", "video/mp4"),
        )
        assertEquals(
            "Holiday Clip.mkv",
            LocalMediaUtils.resolveRenamedFileName("Holiday Clip.mkv", "VID_001.mp4", "video/mp4"),
        )
        assertEquals(
            "My_Mix_2026.mp3",
            LocalMediaUtils.resolveRenamedFileName("folder/My:Mix?2026", "track", "audio/mpeg") { "mp3" },
        )
        assertEquals("", LocalMediaUtils.resolveRenamedFileName("   ", "photo.jpg", "image/jpeg"))
        assertEquals("", LocalMediaUtils.resolveRenamedFileName("..", "photo.jpg", "image/jpeg"))
        assertEquals("", LocalMediaUtils.resolveRenamedFileName("...", "photo.jpg", "image/jpeg"))
    }

    @Test
    fun replaceSnapshotEntryUriUpdatesTargetAcrossVideosAudioAndPhotos() {
        val snap = dev.vis.ark.player.LocalMediaSnapshot(
            videos = listOf(entry("u1", "old.mp4", kind = MediaViewerKind.VIDEO), entry("u2", "keep.mp4", kind = MediaViewerKind.VIDEO)),
            audio = listOf(entry("a1", "old.mp3", kind = MediaViewerKind.AUDIO)),
            photos = listOf(entry("p1", "old.jpg", kind = MediaViewerKind.IMAGE)),
        )
        val updatedVideo = LocalMediaUtils.replaceSnapshotEntryUri(snap, "u1", "u1_new", "new.mp4")
        assertEquals("u1_new", updatedVideo.videos[0].item.uri)
        assertEquals("new.mp4", updatedVideo.videos[0].item.name)
        assertEquals("u2", updatedVideo.videos[1].item.uri)
        assertEquals("a1", updatedVideo.audio[0].item.uri)

        val updatedPhoto = LocalMediaUtils.replaceSnapshotEntryUri(updatedVideo, "p1", "p1_new", "new.jpg")
        assertEquals("p1_new", updatedPhoto.photos[0].item.uri)
        assertEquals("new.jpg", updatedPhoto.photos[0].item.name)
    }

    @Test
    fun removeSnapshotEntryUriRemovesTargetAndUpdatesFolderCounts() {
        val snap = dev.vis.ark.player.LocalMediaSnapshot(
            videos = listOf(
                entry("v1", "one.mp4", kind = MediaViewerKind.VIDEO, folderKey = "f_vid"),
                entry("v2", "two.mp4", kind = MediaViewerKind.VIDEO, folderKey = "f_vid"),
            ),
            audio = listOf(entry("a1", "song.mp3", kind = MediaViewerKind.AUDIO, folderKey = "f_aud")),
            photos = listOf(entry("p1", "pic.jpg", kind = MediaViewerKind.IMAGE, folderKey = "f_img")),
            folderCounts = mapOf("f_vid" to 2, "f_aud" to 1, "f_img" to 1),
        )
        val afterVideo = LocalMediaUtils.removeSnapshotEntryUri(snap, "v1")
        assertEquals(listOf("v2"), afterVideo.videos.map { it.item.uri })
        assertEquals(1, afterVideo.folderCounts["f_vid"])
        assertEquals(1, afterVideo.folderCounts["f_aud"])

        val afterAudio = LocalMediaUtils.removeSnapshotEntryUri(afterVideo, "a1")
        assertTrue(afterAudio.audio.isEmpty())
        assertEquals(null, afterAudio.folderCounts["f_aud"])

        val afterPhoto = LocalMediaUtils.removeSnapshotEntryUri(afterAudio, "p1")
        assertTrue(afterPhoto.photos.isEmpty())
        assertEquals(null, afterPhoto.folderCounts["f_img"])
    }
}
