package dev.vis.ark

import com.sun.net.httpserver.HttpServer
import dev.vis.ark.browser.DownloadEngine
import dev.vis.ark.browser.Downloads
import dev.vis.ark.media.DrmStatus
import dev.vis.ark.media.MediaDownloadRunner
import dev.vis.ark.media.MediaKind
import dev.vis.ark.media.MediaOption
import dev.vis.ark.media.MediaRegistry
import dev.vis.ark.media.NetworkSniffEvent
import dev.vis.ark.media.PlaylistParser
import dev.vis.ark.media.SourceKind
import dev.vis.ark.media.YtdlpEngine
import dev.vis.ark.media.InnerTubeExtractor
import dev.vis.ark.media.NewPipeEngine
import dev.vis.ark.media.formatMediaTimestamp
import dev.vis.ark.media.parseMediaTimestamp
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class MediaEngineDeepTest {

    @Test
    fun playlistParserHandlesInitByteRangeMethodNoneLiveAndFrameRate() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac_hi",NAME="English Stereo",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="aud/en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac_hi",NAME="Commentary",LANGUAGE="en",DEFAULT=NO,AUTOSELECT=NO,URI="aud/comment.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,FRAME-RATE=60.000,NAME="FHD 60fps",AUDIO="aac_hi"
            1080p/index.m3u8
        """.trimIndent()

        val parsedMaster = PlaylistParser.parseHlsMaster("https://cdn.test/v/master.m3u8", master)
        assertEquals(DrmStatus.NONE, parsedMaster.drmStatus)
        assertEquals(1, parsedMaster.variants.size)
        assertEquals(60.0, parsedMaster.variants[0].frameRate, 0.01)
        assertEquals("FHD 60fps", parsedMaster.variants[0].name)
        assertEquals("aac_hi", parsedMaster.variants[0].audioGroupId)
        assertEquals(2, parsedMaster.renditions.size)
        assertTrue(parsedMaster.renditions[0].isDefault)
        assertTrue(parsedMaster.renditions[0].autoSelect)
        assertFalse(parsedMaster.renditions[1].isDefault)

        val liveMixedKeyMedia = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-PLAYLIST-TYPE:EVENT
            #EXT-X-MEDIA-SEQUENCE:100
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:4.0,
            seg_enc.m4s
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:4.0,
            seg_clear.m4s
        """.trimIndent()

        val parsedMedia = PlaylistParser.parseHlsMediaPlaylist("https://cdn.test/v/1080p/index.m3u8", liveMixedKeyMedia)
        assertEquals(DrmStatus.NONE, parsedMedia.drmStatus)
        assertEquals("https://cdn.test/v/1080p/init.mp4", parsedMedia.initMapUrl)
        assertEquals("bytes=0-719", parsedMedia.initMapByteRange)
        assertTrue(parsedMedia.isLive)
        assertFalse(parsedMedia.hasEndList)
        assertEquals(2, parsedMedia.segments.size)
        assertEquals("AES-128", parsedMedia.segments[0].keyMethod)
        assertEquals("https://cdn.test/v/1080p/key.bin", parsedMedia.segments[0].keyUri)
        assertEquals("NONE", parsedMedia.segments[1].keyMethod)
        assertEquals("", parsedMedia.segments[1].keyUri)
    }

    @Test
    fun ytdlpProbeExtractsDirectStreamUrlsHeadersAndUrlHeightHints() {
        val sampleJson = """
            {
              "title": "Sample Video",
              "duration": 180,
              "formats": [
                {
                  "format_id": "v1080",
                  "url": "https://cdn.test/streams/clip_1080.mp4",
                  "protocol": "https",
                  "vcodec": "avc1.640028",
                  "acodec": "none",
                  "tbr": 3500.0,
                  "http_headers": {
                    "X-Custom-Token": "tok-123",
                    "Referer": "https://player.test/embed"
                  }
                },
                {
                  "format_id": "a128",
                  "url": "https://cdn.test/streams/audio.m4a",
                  "protocol": "https",
                  "vcodec": "none",
                  "acodec": "mp4a.40.2",
                  "abr": 128.0
                },
                {
                  "format_id": "hls720",
                  "url": "https://cdn.test/streams/720/playlist.m3u8",
                  "protocol": "m3u8_native",
                  "vcodec": "avc1.4d401f",
                  "acodec": "mp4a.40.2",
                  "tbr": 1800.0
                }
              ]
            }
        """.trimIndent()

        val probe = YtdlpEngine.parseProbeJson("https://player.test/watch", JSONObject(sampleJson))
        val bestDirect = probe.videos.firstOrNull { it.qualityHeight == 1080 }
        assertNotNull(bestDirect)
        assertEquals("https://cdn.test/streams/clip_1080.mp4", bestDirect!!.directVideoUrl)
        assertEquals("https://cdn.test/streams/audio.m4a", bestDirect.directAudioUrl)
        assertEquals("tok-123", bestDirect.httpHeaders["X-Custom-Token"])
        assertEquals("https://player.test/embed", bestDirect.httpHeaders["Referer"])

        val hls720 = probe.videos.firstOrNull { it.qualityHeight == 720 }
        assertNotNull(hls720)
        assertEquals("https://cdn.test/streams/720/playlist.m3u8", hls720!!.manifestUrl)
        assertEquals("m3u8_native", hls720.streamProtocol)
    }

    @Test
    fun mediaRegistryEventsForIsolatesAcrossSpaPageNavigations() {
        MediaRegistry.clearAll()
        val tabId = 9901L
        MediaRegistry.recordSniff(
            tabId,
            NetworkSniffEvent(
                tabUrl = "https://video.test/watch?v=first",
                incognito = false,
                url = "https://cdn.test/first.mp4",
                mime = "video/mp4",
                sizeBytes = 10_000L,
                referer = "https://video.test/watch?v=first",
                reqType = "media",
                dispositionName = "first.mp4",
                acceptRanges = true,
            ),
        )
        MediaRegistry.recordSniff(
            tabId,
            NetworkSniffEvent(
                tabUrl = "https://video.test/watch?v=second",
                incognito = false,
                url = "https://cdn.test/second.mp4",
                mime = "video/mp4",
                sizeBytes = 20_000L,
                referer = "https://video.test/watch?v=second",
                reqType = "media",
                dispositionName = "second.mp4",
                acceptRanges = true,
            ),
        )

        val secondOnly = MediaRegistry.eventsFor(tabId, "https://video.test/watch?v=second")
        assertEquals(1, secondOnly.size)
        assertEquals("https://cdn.test/second.mp4", secondOnly[0].url)
        assertEquals("second.mp4", secondOnly[0].dispositionName)
        assertTrue(secondOnly[0].acceptRanges)
        MediaRegistry.clearAll()
    }

    @Test
    fun mediaJobSpecSerializationPreservesAllStreamFieldsForRestartResume() {
        val original = MediaDownloadRunner.MediaJobSpec(
            option = MediaOption(
                id = "yt_v_137",
                url = "https://www.youtube.com/watch?v=abc",
                kind = MediaKind.VIDEO,
                sourceKind = SourceKind.YTDLP,
                title = "Awesome Clip",
                qualityLabel = "1080p",
                qualityHeight = 1080,
                ext = "mp4",
                mime = "video/mp4",
                sizeBytes = 123_456_789L,
                durationSec = 312,
                fps = 60,
                videoCodec = "H.264",
                audioCodec = "AAC",
                segmentCount = 42,
                needsMux = true,
                ytdlpFormatSpec = "137+140",
                splitAudioUrl = "https://cdn.test/a.m4a",
                initUrl = "https://cdn.test/init.mp4",
                segmentUrls = listOf("https://cdn.test/s1.m4s", "https://cdn.test/s2.m4s"),
                directVideoUrl = "https://cdn.test/v.mp4",
                directAudioUrl = "https://cdn.test/a.m4a",
                manifestUrl = "https://cdn.test/master.m3u8",
                streamProtocol = "https",
                httpHeaders = mapOf("X-Signed" to "xyz987", "Accept" to "*/*"),
                initByteRange = "bytes=0-719",
                isLive = true,
                dispositionName = "Awesome Clip.mp4",
                acceptRanges = true,
                embedSubtitles = true,
                convertToH264 = true,
                trimStartSec = 15,
                trimEndSec = 125,
                embedMetadata = true,
            ),
            tabId = 77L,
            userAgent = "ArkTestUA/1.0",
            notifyEach = true,
        )

        val raw = MediaDownloadRunner.serializeSpec(original)
        val restored = MediaDownloadRunner.deserializeSpec(raw)
        assertNotNull(restored)
        assertEquals(original, restored)
    }

    @Test
    fun chunkedHttpDownloadsWithWorkStealingAndHandlesHttp416AndRefererStrip() = runBlocking {
        val payload = ByteArray(1_572_864) { i -> ((i * 31 + 7) and 0xFF).toByte() } // 1.5 MB deterministic
        val rangeCalls = AtomicInteger(0)
        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool

        server.createContext("/chunked.mp4") { ex ->
            val headers = ex.responseHeaders
            headers.set("Accept-Ranges", "bytes")
            headers.set("ETag", "\"chunk-v1\"")
            val rangeHdr = ex.requestHeaders.getFirst("Range")
            if (ex.requestMethod.equals("HEAD", ignoreCase = true)) {
                headers.set("Content-Length", payload.size.toString())
                ex.sendResponseHeaders(200, -1L)
                ex.close()
                return@createContext
            }
            if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
                rangeCalls.incrementAndGet()
                val spec = rangeHdr.removePrefix("bytes=").split("-")
                val start = spec[0].toInt()
                val end = spec.getOrNull(1)?.takeIf { it.isNotBlank() }?.toInt() ?: (payload.size - 1)
                val safeEnd = minOf(end, payload.size - 1)
                val len = safeEnd - start + 1
                headers.set("Content-Range", "bytes $start-$safeEnd/${payload.size}")
                ex.sendResponseHeaders(206, len.toLong())
                ex.responseBody.use { os ->
                    // Trickle in 32 KB blocks with tiny sleep so idle workers steal tails cleanly
                    var pos = start
                    while (pos <= safeEnd) {
                        val step = minOf(32 * 1024, safeEnd - pos + 1)
                        os.write(payload, pos, step)
                        pos += step
                        if (pos <= safeEnd) Thread.sleep(2)
                    }
                }
            } else {
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }

        val staleTries = AtomicInteger(0)
        server.createContext("/recover416.mp4") { ex ->
            val hasRange = ex.requestHeaders.getFirst("Range") != null
            if (hasRange && staleTries.getAndIncrement() == 0) {
                ex.responseHeaders.set("Content-Range", "bytes */${payload.size}")
                ex.sendResponseHeaders(416, -1L)
                ex.close()
            } else {
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }

        server.createContext("/noref.mp4") { ex ->
            val ref = ex.requestHeaders.getFirst("Referer")
            if (!ref.isNullOrBlank()) {
                ex.sendResponseHeaders(403, -1L)
                ex.close()
            } else {
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }

        server.start()
        val tempDir = Files.createTempDirectory("ark_http_test").toFile()
        try {
            val base = "http://127.0.0.1:${server.address.port}"

            // 1) Multi-connection chunked HTTP + work stealing
            val probe = MediaDownloadRunner.probeHttpRangeMeta(
                downloadId = 5001L,
                url = "$base/chunked.mp4",
                referer = "",
                origin = "",
                ua = "ArkTest/1.0",
                cookieHeader = "",
            )
            assertTrue(probe.acceptRanges)
            assertEquals(payload.size.toLong(), probe.totalBytes)

            val chunkOut = File(tempDir, "chunked.mp4")
            val totalWritten = MediaDownloadRunner.downloadHttpChunked(
                downloadId = 5001L,
                url = "$base/chunked.mp4",
                referer = "",
                origin = "",
                ua = "ArkTest/1.0",
                cookieHeader = "",
                probeMeta = probe,
                outFile = chunkOut,
                minSplitThreshold = 256L * 1024L,
                workStealThreshold = 64L * 1024L,
                onBytes = { _, _, _ -> },
                cancelled = { false },
            )
            assertEquals(payload.size.toLong(), totalWritten)
            assertTrue("Expected >= 4 range requests, saw ${rangeCalls.get()}", rangeCalls.get() >= 4)
            assertArrayEquals(payload, chunkOut.readBytes())
            assertFalse(File(tempDir, "chunked.mp4.chunks").exists())

            // 2) HTTP 416 stale partial file automatic recovery
            val recoverOut = File(tempDir, "recover416.mp4")
            recoverOut.writeBytes(ByteArray(999999) { 0x55 })
            DownloadEngine.DirectMeta.save(
                File(tempDir, "recover416.mp4.meta.json"),
                DownloadEngine.DirectMeta("$base/recover416.mp4", payload.size.toLong(), "\"old\"", ""),
            )
            val recoveredLen = MediaDownloadRunner.downloadHttpToFile(
                downloadId = 5002L,
                url = "$base/recover416.mp4",
                referer = "",
                origin = "",
                ua = "ArkTest/1.0",
                cookieHeader = "",
                outFile = recoverOut,
                allowGeckoFallback = false,
                onBytes = { _, _ -> },
                cancelled = { false },
            )
            assertEquals(payload.size.toLong(), recoveredLen)
            assertArrayEquals(payload, recoverOut.readBytes())

            // 3) Hotlink HTTP 403 -> Referer stripped retry succeeds
            val noRefOut = File(tempDir, "noref.mp4")
            val noRefLen = MediaDownloadRunner.downloadHttpToFile(
                downloadId = 5003L,
                url = "$base/noref.mp4",
                referer = "https://other.site/embed",
                origin = "https://other.site",
                ua = "ArkTest/1.0",
                cookieHeader = "",
                outFile = noRefOut,
                allowGeckoFallback = false,
                onBytes = { _, _ -> },
                cancelled = { false },
            )
            assertEquals(payload.size.toLong(), noRefLen)
            assertArrayEquals(payload, noRefOut.readBytes())
        } finally {
            server.stop(0)
            pool.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun slidingWorkerHlsPoolDecryptsAes128AndResumesFromCheckpoint() = runBlocking {
        val initData = "INIT-FMP4-HDR".encodeToByteArray()
        val keyBytes = ByteArray(16) { (0x10 + it).toByte() }
        val mediaSeq = 100L
        val plainSegs = List(10) { idx ->
            ByteArray(8192) { b -> ((idx * 17 + b) and 0xFF).toByte() }
        }
        val encSegs = plainSegs.mapIndexed { idx, plain ->
            val iv = MediaDownloadRunner.parseHlsIv("", mediaSeq + idx)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
            cipher.doFinal(plain)
        }

        val segHits = ConcurrentHashMap<Int, AtomicInteger>()
        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool

        server.createContext("/init.mp4") { ex ->
            ex.sendResponseHeaders(200, initData.size.toLong())
            ex.responseBody.use { it.write(initData) }
        }
        server.createContext("/key.bin") { ex ->
            ex.sendResponseHeaders(200, keyBytes.size.toLong())
            ex.responseBody.use { it.write(keyBytes) }
        }
        server.createContext("/seg/") { ex ->
            val idx = ex.requestURI.path.substringAfterLast('/').removeSuffix(".m4s").toInt()
            segHits.computeIfAbsent(idx) { AtomicInteger(0) }.incrementAndGet()
            val body = encSegs[idx]
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        val tempDir = Files.createTempDirectory("ark_hls_test").toFile()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val playlistKey = "$base/video.m3u8"
            val outFile = File(tempDir, "hls_video.mp4")
            val active = Downloads.Active(
                id = 6001L,
                name = "hls_video.mp4",
                url = playlistKey,
                mime = "video/mp4",
                private = false,
                referrer = null,
                total = -1L,
                written = 0L,
                uri = null,
                state = Downloads.State.Running,
            )

            val allSegments = encSegs.indices.map { idx ->
                PlaylistParser.HlsSegment(
                    url = "$base/seg/$idx.m4s",
                    durationSec = 2.0,
                    keyUri = "$base/key.bin",
                    keyIv = "",
                    keyMethod = "AES-128",
                )
            }

            // Phase 1: Download first 4 segments + init, creating real SegmentCheckpoint
            MediaDownloadRunner.downloadSegmentsParallel(
                ctx = null,
                d = active,
                playlistKey = playlistKey,
                initUrl = "$base/init.mp4",
                segments = allSegments.take(4),
                mediaSequence = mediaSeq,
                referer = "",
                origin = "",
                ua = "ArkTest/1.0",
                cookieHeader = "",
                outFile = outFile,
                workersCount = 4,
                updateProgressBar = false,
            )

            // Adjust checkpoint totalSegments to 10 (simulating paused mid-stream after 4 of 10 segments)
            val ckptFile = File(tempDir, "hls_video.mp4.ckpt.json")
            val partialCkpt = DownloadEngine.SegmentCheckpoint.load(ckptFile)!!
            DownloadEngine.SegmentCheckpoint.save(
                ckptFile,
                partialCkpt.copy(totalSegments = 10, trackComplete = false),
            )
            segHits.clear()

            // Phase 2: Resume all 10 segments; first 4 must NOT be re-fetched!
            MediaDownloadRunner.downloadSegmentsParallel(
                ctx = null,
                d = active,
                playlistKey = playlistKey,
                initUrl = "$base/init.mp4",
                segments = allSegments,
                mediaSequence = mediaSeq,
                referer = "",
                origin = "",
                ua = "ArkTest/1.0",
                cookieHeader = "",
                outFile = outFile,
                workersCount = 8,
                updateProgressBar = false,
            )

            for (i in 0 until 4) {
                assertEquals("Segment $i should be skipped on resume", 0, segHits[i]?.get() ?: 0)
            }
            for (i in 4 until 10) {
                assertEquals("Segment $i should be fetched once", 1, segHits[i]?.get() ?: 0)
            }

            val expected = java.io.ByteArrayOutputStream().apply {
                write(initData)
                plainSegs.forEach { write(it) }
            }.toByteArray()
            assertArrayEquals(expected, outFile.readBytes())
        } finally {
            server.stop(0)
            pool.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun speedLimiterThrottlesCancelsImmediatelyAndFormatsLabels() {
        assertEquals("Unlimited", DownloadEngine.formatSpeedLimitLabel(0))
        assertEquals("512 KB/s", DownloadEngine.formatSpeedLimitLabel(512))
        assertEquals("1 MB/s", DownloadEngine.formatSpeedLimitLabel(1024))
        assertEquals("1.5 MB/s", DownloadEngine.formatSpeedLimitLabel(1536))
        assertEquals("10 MB/s", DownloadEngine.formatSpeedLimitLabel(10240))

        val unlimited = DownloadEngine.SpeedLimiter(0L)
        assertEquals(0L, unlimited.acquire(512 * 1024))

        val limiter = DownloadEngine.SpeedLimiter()
        limiter.setLimitKbps(100) // 102,400 B/s
        // Bounded burst (~32 KB) means 128 KB cannot finish instantaneously
        val firstWait = limiter.acquire(128 * 1024)
        assertTrue("Expected bounded initial burst to throttle 128 KB (>= 500ms), saw ${firstWait}ms", firstWait >= 500L)
        // Re-applying the same limit must NOT refill the bucket with a fresh burst
        limiter.setLimitKbps(100)
        // Next 25 KB should wait ~200+ ms
        val waited = limiter.acquire(25 * 1024)
        assertTrue("Expected throttling wait >= 150ms, saw ${waited}ms", waited >= 150L)

        // Cancelled acquire exits immediately
        val cancelStart = System.currentTimeMillis()
        limiter.acquire(10 * 1024 * 1024) { true }
        assertTrue(System.currentTimeMillis() - cancelStart < 50L)
    }

    @Test
    fun timestampParsingAndFfmpegTimeFormattingHandleEdgeCases() {
        assertEquals(0, parseMediaTimestamp("0"))
        assertEquals(45, parseMediaTimestamp("0:45"))
        assertEquals(90, parseMediaTimestamp("1:30"))
        assertEquals(3723, parseMediaTimestamp("1:02:03"))
        assertEquals(null, parseMediaTimestamp("1:99"))
        assertEquals(null, parseMediaTimestamp("abc"))
        assertEquals(0, parseMediaTimestamp(""))

        assertEquals("0:45", formatMediaTimestamp(45))
        assertEquals("1:30", formatMediaTimestamp(90))
        assertEquals("1:02:03", formatMediaTimestamp(3723))

        assertEquals("00:00:45", YtdlpEngine.formatFfmpegTime(45))
        assertEquals("00:01:30", YtdlpEngine.formatFfmpegTime(90))
        assertEquals("01:02:03", YtdlpEngine.formatFfmpegTime(3723))
    }

    @Test
    fun playlistParserAndWavPresetWorkCorrectly() {
        assertTrue(YtdlpEngine.isPlaylistUrl("https://www.youtube.com/playlist?list=PL123"))
        assertTrue(YtdlpEngine.isPlaylistUrl("https://www.youtube.com/watch?v=abc&list=PL123"))
        assertFalse(YtdlpEngine.isPlaylistUrl("https://www.youtube.com/watch?v=abc"))

        val playlistJson = """
            {
              "title": "My Mix",
              "entries": [
                {"id": "vid1", "title": "First Track", "duration": 185, "uploader": "Artist A"},
                {"id": "vid2", "title": "[Deleted video]", "duration": 0},
                {"id": "vid3", "title": "[Private video]", "duration": 0},
                {"url": "https://vimeo.com/123456", "title": "Vimeo Clip", "duration": 90}
              ]
            }
        """.trimIndent()
        val parsed = YtdlpEngine.parsePlaylistJson("https://www.youtube.com/playlist?list=PL123", JSONObject(playlistJson))
        assertEquals("My Mix", parsed.title)
        assertEquals(2, parsed.entries.size)
        assertEquals("https://www.youtube.com/watch?v=vid1", parsed.entries[0].url)
        assertEquals(185, parsed.entries[0].durationSec)
        assertEquals("https://vimeo.com/123456", parsed.entries[1].url)

        val probeJson = """
            {
              "title": "Audio Test",
              "duration": 60,
              "formats": [
                {"format_id": "140", "url": "https://cdn.test/a.m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 128}
              ]
            }
        """.trimIndent()
        val probe = YtdlpEngine.parseProbeJson("https://player.test/watch", JSONObject(probeJson))
        assertTrue(
            "Expected WAV audio preset in ${probe.audios.map { it.audioConvertFormat }}",
            probe.audios.any { it.audioConvertFormat == "wav" },
        )
    }

    @Test
    fun customHeadersParsingAndFormattingHandlesEdgeCases() {
        val raw = """
            # comment line
            Authorization: Bearer tok:with:colons
            User-Agent: CustomUA/2.0
            InvalidNoColon
            Bad Key With Space: value
            EmptyVal:
              X-Trace-Id :  abc-123  
        """.trimIndent()
        val parsed = MediaDownloadRunner.parseCustomHeaders(raw)
        assertEquals(3, parsed.size)
        assertEquals("Bearer tok:with:colons", parsed["Authorization"])
        assertEquals("CustomUA/2.0", parsed["User-Agent"])
        assertEquals("abc-123", parsed["X-Trace-Id"])

        val roundTripped = MediaDownloadRunner.parseCustomHeaders(MediaDownloadRunner.formatCustomHeaders(parsed))
        assertEquals(parsed, roundTripped)
    }

    @Test
    fun liveHlsRecordingDeduplicatesRollingWindowAndDecryptsAes128() = runBlocking {
        val keyBytes = ByteArray(16) { (0x21 + it).toByte() }
        val plainSegs = List(4) { idx ->
            ByteArray(2048) { b -> ((idx * 29 + b) and 0xFF).toByte() }
        }
        val encSegs = plainSegs.mapIndexed { idx, plain ->
            val iv = MediaDownloadRunner.parseHlsIv("", idx.toLong())
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(iv))
            cipher.doFinal(plain)
        }
        val playlistPolls = AtomicInteger(0)
        val segHits = ConcurrentHashMap<Int, AtomicInteger>()
        val pool = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool

        server.createContext("/key.bin") { ex ->
            ex.sendResponseHeaders(200, keyBytes.size.toLong())
            ex.responseBody.use { it.write(keyBytes) }
        }
        server.createContext("/seg/") { ex ->
            val idx = ex.requestURI.path.substringAfterLast('/').removeSuffix(".ts").toInt()
            segHits.computeIfAbsent(idx) { AtomicInteger(0) }.incrementAndGet()
            val body = encSegs[idx]
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/live.m3u8") { ex ->
            val poll = playlistPolls.getAndIncrement()
            val body = if (poll == 0) {
                // Overlapping window: seg 1 already seen, seg 2 newly arrived, still live
                """
                    #EXTM3U
                    #EXT-X-VERSION:3
                    #EXT-X-MEDIA-SEQUENCE:1
                    #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
                    #EXTINF:2.0,
                    seg/1.ts
                    #EXTINF:2.0,
                    seg/2.ts
                """.trimIndent()
            } else {
                // Overlapping window: seg 2 already seen, seg 3 final, stream ends
                """
                    #EXTM3U
                    #EXT-X-VERSION:3
                    #EXT-X-MEDIA-SEQUENCE:2
                    #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
                    #EXTINF:2.0,
                    seg/2.ts
                    #EXTINF:2.0,
                    seg/3.ts
                    #EXT-X-ENDLIST
                """.trimIndent()
            }.encodeToByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()

        val tempDir = Files.createTempDirectory("ark_live_hls_test").toFile()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val initialManifest = """
                #EXTM3U
                #EXT-X-VERSION:3
                #EXT-X-MEDIA-SEQUENCE:0
                #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
                #EXTINF:2.0,
                seg/0.ts
                #EXTINF:2.0,
                seg/1.ts
            """.trimIndent()
            val initialParsed = PlaylistParser.parseHlsMediaPlaylist("$base/live.m3u8", initialManifest)
            assertTrue(initialParsed.isLive)
            assertFalse(initialParsed.hasEndList)

            val outFile = File(tempDir, "live_record.ts")
            val active = Downloads.Active(
                id = 7001L,
                name = "live_record.ts",
                url = "$base/live.m3u8",
                mime = "video/mp2t",
                private = false,
                referrer = null,
                total = -1L,
                written = 0L,
                uri = null,
                state = Downloads.State.Running,
            )

            val recordedCount = MediaDownloadRunner.downloadHlsLiveRecording(
                ctx = null,
                d = active,
                playlistUrl = "$base/live.m3u8",
                initialParsed = initialParsed,
                referer = "",
                origin = "",
                ua = "ArkTest/1.0",
                cookieHeader = "",
                outFile = outFile,
                pollIntervalMs = 100L,
            )
            assertEquals(4, recordedCount)
            for (i in 0 until 4) {
                assertEquals("Segment $i should be fetched exactly once", 1, segHits[i]?.get() ?: 0)
            }
            val expected = java.io.ByteArrayOutputStream().apply {
                plainSegs.forEach { write(it) }
            }.toByteArray()
            assertArrayEquals(expected, outFile.readBytes())
        } finally {
            server.stop(0)
            pool.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun innerTubeExtractsVideoIdAndParsesFormatsWithDrmFiltering() {
        assertEquals("dQw4w9WgXcQ", InnerTubeExtractor.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=12s"))
        assertEquals("dQw4w9WgXcQ", InnerTubeExtractor.extractVideoId("https://m.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", InnerTubeExtractor.extractVideoId("https://music.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", InnerTubeExtractor.extractVideoId("https://youtu.be/dQw4w9WgXcQ?si=xyz"))
        assertEquals("dQw4w9WgXcQ", InnerTubeExtractor.extractVideoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", InnerTubeExtractor.extractVideoId("https://www.youtube.com/embed/dQw4w9WgXcQ"))
        assertEquals(null, InnerTubeExtractor.extractVideoId("https://example.com/watch?v=dQw4w9WgXcQ"))

        val sampleJson = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {
                "title": "Sample Song - YouTube",
                "lengthSeconds": "200",
                "thumbnail": {"thumbnails": [
                  {"url": "https://i.ytimg.com/small.jpg", "width": 320, "height": 180},
                  {"url": "https://i.ytimg.com/max.jpg", "width": 1280, "height": 720}
                ]}
              },
              "streamingData": {
                "formats": [
                  {
                    "itag": 18,
                    "url": "https://cdn.yt.test/360.mp4",
                    "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                    "width": 640,
                    "height": 360,
                    "bitrate": 500000,
                    "contentLength": "12500000",
                    "audioQuality": "AUDIO_QUALITY_LOW"
                  }
                ],
                "adaptiveFormats": [
                  {
                    "itag": 137,
                    "url": "https://cdn.yt.test/1080.mp4",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "width": 1920,
                    "height": 1080,
                    "fps": 30,
                    "bitrate": 2400000,
                    "contentLength": "60000000"
                  },
                  {
                    "itag": 999,
                    "url": "https://cdn.yt.test/drm.mp4",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "width": 1920,
                    "height": 1080,
                    "drmFamilies": ["WIDEVINE"]
                  },
                  {
                    "itag": 140,
                    "url": "https://cdn.yt.test/audio.m4a",
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 128000,
                    "contentLength": "3200000"
                  }
                ]
              },
              "captions": {
                "playerCaptionsTracklistRenderer": {
                  "captionTracks": [
                    {"baseUrl": "https://www.youtube.com/api/timedtext?v=dQw4w9WgXcQ", "languageCode": "en"}
                  ]
                }
              }
            }
        """.trimIndent()
        val parsed = InnerTubeExtractor.parsePlayerResponse(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            JSONObject(sampleJson),
            "TestUA/1.0",
            "IOS",
        )
        assertFalse(parsed.drmDetected)
        assertEquals("Sample Song", parsed.title)
        assertEquals("https://i.ytimg.com/max.jpg", parsed.posterUrl)
        assertEquals(200, parsed.durationSec)
        assertEquals(2, parsed.videos.size)
        assertEquals(1080, parsed.videos[0].qualityHeight)
        assertEquals(63_200_000L, parsed.videos[0].sizeBytes)
        assertFalse(parsed.videos[0].sizeIsEstimate)
        assertEquals("https://cdn.yt.test/1080.mp4", parsed.videos[0].directVideoUrl)
        assertEquals("https://cdn.yt.test/audio.m4a", parsed.videos[0].directAudioUrl)
        assertEquals("TestUA/1.0", parsed.videos[0].httpHeaders["User-Agent"])
        assertEquals(1, parsed.subtitles.size)
        assertEquals("en", parsed.subtitles[0].subtitleLang)

        val drmOnlyJson = """
            {
              "playabilityStatus": {"status": "OK"},
              "videoDetails": {"title": "Protected", "lengthSeconds": "100"},
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 137,
                    "url": "https://cdn.yt.test/drm.mp4",
                    "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                    "width": 1920,
                    "height": 1080,
                    "drmFamilies": ["WIDEVINE"]
                  }
                ]
              }
            }
        """.trimIndent()
        val drmParsed = InnerTubeExtractor.parsePlayerResponse(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            JSONObject(drmOnlyJson),
            "TestUA/1.0",
            "IOS",
        )
        assertTrue(drmParsed.drmDetected)
        assertTrue(drmParsed.videos.isEmpty())
    }

    @Test
    fun ytdlpFallbackLadderIncludesDefaultClientAndUltraSafeSelector() {
        assertTrue(YtdlpEngine.isFormatUnavailableError("ERROR: [youtube] xyz: Requested format is not available. Use --list-formats for a list of available formats"))
        assertTrue(YtdlpEngine.isFormatUnavailableError("No video formats found!"))
        assertFalse(YtdlpEngine.isFormatUnavailableError("HTTP Error 429: Too Many Requests"))

        val videoOpt = MediaOption(
            id = "v1",
            url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            kind = MediaKind.VIDEO,
            sourceKind = SourceKind.YTDLP,
            title = "Song",
            qualityHeight = 1080,
        )
        val fallback = YtdlpEngine.buildFallbackFormatSpec(videoOpt)
        assertTrue("Expected /bv*+ba/b fallback in $fallback", fallback.endsWith("/bv*+ba/b"))

        val attempts = YtdlpEngine.buildYouTubeDownloadAttempts(hasCookies = true, fallbackSpec = fallback)
        assertTrue("Expected null default client attempt", attempts.any { it.first == null })
        assertTrue("Expected android_vr client attempt", attempts.any { it.first?.contains("android_vr") == true })
        assertTrue("Expected ultra-safe final format", attempts.last().third?.startsWith("b[ext=mp4]/b/") == true)

        assertTrue(NewPipeEngine.isSupportedUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(NewPipeEngine.isSupportedUrl("https://soundcloud.com/artist/track"))
        assertTrue(NewPipeEngine.isSupportedUrl("https://artist.bandcamp.com/track/song"))
        assertFalse(NewPipeEngine.isSupportedUrl("https://example.com/video.mp4"))
    }

    @Test
    fun isSingleStreamOnlyHostDetectsYouTubeAndStrictCdns() {
        assertTrue(MediaDownloadRunner.isSingleStreamOnlyHost("https://rr1---sn-4g5edn6s.googlevideo.com/videoplayback?expire=123"))
        assertTrue(MediaDownloadRunner.isSingleStreamOnlyHost("https://www.youtube.com/watch?v=12345"))
        assertTrue(MediaDownloadRunner.isSingleStreamOnlyHost("https://youtu.be/12345"))
        assertTrue(MediaDownloadRunner.isSingleStreamOnlyHost("https://v16-webapp-prime.tiktok.com/video/tos/"))
        assertTrue(MediaDownloadRunner.isSingleStreamOnlyHost("https://video.twimg.com/ext_tw_video/123.mp4"))
        assertTrue(MediaDownloadRunner.isSingleStreamOnlyHost("https://scontent.cdninstagram.com/v/t50.2886-16/123.mp4"))

        assertFalse(MediaDownloadRunner.isSingleStreamOnlyHost("https://archive.org/download/video/file.mp4"))
        assertFalse(MediaDownloadRunner.isSingleStreamOnlyHost("https://github.com/user/repo/releases/download/v1/file.zip"))
        assertFalse(MediaDownloadRunner.isSingleStreamOnlyHost("https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4"))
        assertFalse(MediaDownloadRunner.isSingleStreamOnlyHost("https://example.com/media/sample.mp4"))
    }

    @Test
    fun signedStreamUrlExpiryAndLearnedSingleStreamHostCacheWork() {
        val now = 1_700_000_000L
        assertTrue(MediaDownloadRunner.isSignedStreamUrlExpired("https://rr1.googlevideo.com/videoplayback?expire=${now - 10}&itag=22", nowEpochSec = now))
        assertTrue(MediaDownloadRunner.isSignedStreamUrlExpired("https://rr1.googlevideo.com/videoplayback?expire=${now + 30}&itag=22", nowEpochSec = now, bufferSec = 60L))
        assertFalse(MediaDownloadRunner.isSignedStreamUrlExpired("https://rr1.googlevideo.com/videoplayback?expire=${now + 600}&itag=22", nowEpochSec = now, bufferSec = 60L))
        assertFalse(MediaDownloadRunner.isSignedStreamUrlExpired("https://example.com/video.mp4", nowEpochSec = now))

        MediaDownloadRunner.clearLearnedSingleStreamHosts()
        val hostUrl = "https://strict-cdn.example.net/files/big.mp4"
        assertFalse(MediaDownloadRunner.shouldUseSingleStream(hostUrl))
        MediaDownloadRunner.recordSingleStreamHost(hostUrl)
        assertTrue(MediaDownloadRunner.shouldUseSingleStream("https://strict-cdn.example.net/other.mp4"))
        assertFalse(MediaDownloadRunner.shouldUseSingleStream("https://other-cdn.example.net/big.mp4"))
        MediaDownloadRunner.clearLearnedSingleStreamHosts()
        assertFalse(MediaDownloadRunner.shouldUseSingleStream(hostUrl))
    }

    @Test
    fun googlevideoStreamsPreserveExtractorUserAgentAndStripBrowserContext() {
        val gvUrl = "https://rr3---sn-4g5e6ns7.googlevideo.com/videoplayback?expire=9999999999&itag=18"
        assertTrue(MediaDownloadRunner.isGoogleVideoStreamUrl(gvUrl))
        assertFalse(MediaDownloadRunner.isGoogleVideoStreamUrl("https://cdn.example.com/video.mp4"))

        val iosUa = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
        val browserUa = "Mozilla/5.0 (Android 14; Mobile; rv:128.0) Gecko/128.0 Firefox/128.0"
        assertEquals(
            iosUa,
            MediaDownloadRunner.resolveEffectiveUserAgent(browserUa, mapOf("User-Agent" to iosUa)),
        )
        assertEquals(
            iosUa,
            MediaDownloadRunner.resolveEffectiveUserAgent(browserUa, mapOf("user-agent" to iosUa)),
        )
        assertEquals(
            browserUa,
            MediaDownloadRunner.resolveEffectiveUserAgent(browserUa, emptyMap()),
        )

        val fakeConn = (java.net.URL(gvUrl).openConnection() as java.net.HttpURLConnection)
        MediaDownloadRunner.applyRequestHeaders(
            conn = fakeConn,
            url = gvUrl,
            referer = "https://www.youtube.com/watch?v=abc",
            origin = "https://www.youtube.com",
            ua = browserUa,
            cookieHeader = "SID=secret",
            extraHeaders = mapOf("User-Agent" to iosUa),
            sendRefAndOrigin = true,
            includeAcceptEncodingIdentity = true,
        )
        assertEquals(iosUa, fakeConn.getRequestProperty("User-Agent"))
        org.junit.Assert.assertNull(fakeConn.getRequestProperty("Referer"))
        org.junit.Assert.assertNull(fakeConn.getRequestProperty("Origin"))
        org.junit.Assert.assertNull(fakeConn.getRequestProperty("Cookie"))

        assertEquals("ANDROID_VR", InnerTubeExtractor.CLIENT_PROFILES.first().name)
        val attempts = YtdlpEngine.buildYouTubeDownloadAttempts(hasCookies = true, fallbackSpec = "bv*+ba/b")
        assertEquals("youtube:player_client=android_vr", attempts.first().first)
        assertFalse(attempts.first().second)

        assertEquals("", MediaDownloadRunner.clearTransientStatusIfActive("Trying fallback stream…"))
        assertEquals("", MediaDownloadRunner.clearTransientStatusIfActive("Fetching video info…"))
        assertEquals("", MediaDownloadRunner.clearTransientStatusIfActive("Preparing media…"))
        assertEquals("Merging audio & video…", MediaDownloadRunner.clearTransientStatusIfActive("Merging audio & video…"))
    }
}


