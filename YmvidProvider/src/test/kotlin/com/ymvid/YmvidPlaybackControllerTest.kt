package com.ymvid

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class YmvidPlaybackControllerTest {

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    @Test
    fun interceptor_mimicsWebPlayerLifecycle_pausesAndResumesHeartbeat_andStripsCrossOriginCookies() {
        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        val playlistHits = AtomicInteger(0)
        val heartbeatHits = AtomicInteger(0)
        val heartbeatStatusCode = AtomicInteger(200)
        val heartbeatResponseBody = AtomicReference("""{"msg":"success","code":0,"data":1}""")

        val upstreamServer = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val upstreamPort = upstreamServer.localPort
        val running = AtomicBoolean(true)

        val serverThread = Thread {
            while (running.get() && !upstreamServer.isClosed) {
                val client = try {
                    upstreamServer.accept()
                } catch (_: Exception) {
                    break
                }
                Thread {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                        val reqLine = reader.readLine() ?: return@use
                        val parts = reqLine.split(' ')
                        val method = parts[0]
                        val path = parts[1]
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                            }
                        }
                        val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                        val body = if (contentLen > 0) {
                            val chars = CharArray(contentLen)
                            var read = 0
                            while (read < contentLen) {
                                val n = reader.read(chars, read, contentLen - read)
                                if (n <= 0) break
                                read += n
                            }
                            String(chars, 0, read)
                        } else {
                            ""
                        }
                        recorded.add(RecordedRequest(method, path, headers, body))

                        val out = sock.getOutputStream()
                        when {
                            path.startsWith("/allocate/playlist/") -> {
                                playlistHits.incrementAndGet()
                                val m3u8 = """
                                    #EXTM3U
                                    #EXT-X-VERSION:6
                                    #EXTINF:0.1,
                                    http://127.0.0.1:$upstreamPort/cdn/seg0.ts
                                    #EXTINF:0.1,
                                    http://127.0.0.1:$upstreamPort/cdn/seg1.ts
                                    #EXT-X-ENDLIST
                                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                                val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nSet-Cookie: JSESSIONID=ROTATED123; Path=/\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n"
                                out.write(resp.toByteArray(StandardCharsets.US_ASCII))
                                out.write(m3u8)
                            }
                            path.startsWith("/subtitles/") -> {
                                val vtt = "WEBVTT\n\n00:00.000 --> 00:01.000\nHi\n".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/vtt\r\nContent-Length: ${vtt.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(vtt)
                            }
                            path.startsWith("/cdn/") -> {
                                val tsBytes = "TSDATA-$path".toByteArray(StandardCharsets.UTF_8)
                                val resp = "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${tsBytes.size}\r\nConnection: close\r\n\r\n"
                                out.write(resp.toByteArray(StandardCharsets.US_ASCII))
                                out.write(tsBytes)
                            }
                            path == "/video/check_play_status" -> {
                                heartbeatHits.incrementAndGet()
                                val code = heartbeatStatusCode.get()
                                val payload = heartbeatResponseBody.get().toByteArray(StandardCharsets.UTF_8)
                                val resp = "HTTP/1.1 $code OK\r\nContent-Type: application/json\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n"
                                out.write(resp.toByteArray(StandardCharsets.US_ASCII))
                                out.write(payload)
                            }
                            else -> {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                            }
                        }
                        out.flush()
                    }
                }.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        val baseClient = OkHttpClient()
        val updatedCookies = CopyOnWriteArrayList<Map<String, String>>()
        val rateLimited = AtomicBoolean(false)

        val mainUrl = "http://localhost:$upstreamPort"
        val controller = YmvidPlaybackController(
            httpClientProvider = { baseClient },
            heartbeatIntervalMs = 80L,
            minHeartbeatSpacingMs = 20L,
            idlePauseThresholdMs = 220L,
        )

        try {
            val auth = YmvidPlaybackController.SessionAuth(
                userAgent = "TestUA/1.0",
                cookieHeader = "browser-code-v1=bc123; JSESSIONID=ORIG; X-AUTH-TOKEN=secret-tok",
                browserCode = "bc123",
                isLoggedIn = true,
                authToken = "secret-tok",
            )
            val lazyUrl = controller.prepareSession(
                YmvidPlaybackController.PlaybackConfig(
                    mainUrl = mainUrl,
                    playUrl = "$mainUrl/play/7066/119232",
                    videoId = "7066",
                    seriesId = "119232",
                    encryptedPlayUrl = YmvidParser.xxteaEncrypt("/allocate/playlist/test?t=old"),
                    preResolvedPlaylistUrl = "$mainUrl/allocate/playlist/test?t=sk1&vId=7066",
                    preResolvedSessionId = "sk1",
                    initialAuth = auth,
                    resolveCurrentAuth = { auth },
                    isRateLimited = { rateLimited.get() },
                    onCookiesUpdated = { updatedCookies.add(it) },
                    onRateLimited = { rateLimited.set(true) },
                )
            )
            val interceptor = controller.createInterceptor(lazyUrl)
            assertNotNull(interceptor)

            // Matches CS3IPlayer.kt: app.baseClient.newBuilder().addInterceptor(interceptor).build()
            val playerClient = baseClient.newBuilder().addInterceptor(interceptor!!).build()

            // 1. Subtitle request passes through without starting heartbeat
            playerClient.newCall(Request.Builder().url("$mainUrl/subtitles/119232.vtt").build()).execute().use {
                assertEquals(200, it.code)
                assertTrue(it.body.string().contains("WEBVTT"))
            }
            assertEquals(0, heartbeatHits.get())

            // 2. Fetch manifest twice -> single-use upstream playlist hit only ONCE
            val m3u81 = playerClient.newCall(Request.Builder().url(lazyUrl).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            val m3u82 = playerClient.newCall(Request.Builder().url(lazyUrl).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals(m3u81, m3u82)
            assertEquals(1, playlistHits.get())
            assertTrue(updatedCookies.any { it["JSESSIONID"] == "ROTATED123" })
            assertEquals(0, heartbeatHits.get())

            val playlistReq = recorded.first { it.path.startsWith("/allocate/playlist/") }
            assertEquals("browser-code-v1=bc123; JSESSIONID=ORIG; X-AUTH-TOKEN=secret-tok", playlistReq.headers["cookie"])
            assertEquals("$mainUrl/play/7066/119232", playlistReq.headers["referer"])

            // 3. Fetch first .ts segment (even if caller attached Cookie, interceptor must strip it cross-origin!)
            val segUrls = m3u81.lineSequence().filter { it.startsWith("http://") }.toList()
            assertEquals(2, segUrls.size)

            val seg0Body = playerClient.newCall(
                Request.Builder().url(segUrls[0]).header("Cookie", "SHOULD_BE_STRIPPED=1").build()
            ).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals("TSDATA-/cdn/seg0.ts", seg0Body)

            val cdnReq = recorded.first { it.path == "/cdn/seg0.ts" }
            assertNull("Cross-origin .ts must not leak ymvid Cookie", cdnReq.headers["cookie"])
            assertEquals(mainUrl, cdnReq.headers["origin"])
            assertEquals("$mainUrl/", cdnReq.headers["referer"])

            assertTrue("Expected heartbeat to fire on playback start", heartbeatHits.get() >= 1)
            val hbReq = recorded.first { it.path == "/video/check_play_status" }
            assertEquals("bc123", hbReq.headers["browser-code"])
            assertEquals("web", hbReq.headers["x-client-type"])
            assertTrue(hbReq.body.contains("\"videoId\":\"7066\""))
            assertTrue(hbReq.body.contains("\"id\":\"119232\""))
            assertTrue(hbReq.body.contains("\"sessionId\":\"sk1\""))

            // 4. Pause/stop/exit: no segments -> heartbeat pauses automatically
            Thread.sleep(420L)
            val countAfterIdle = heartbeatHits.get()
            Thread.sleep(280L)
            assertEquals(countAfterIdle, heartbeatHits.get())

            // 5. Resume: fetch seg1 -> heartbeat resumes immediately
            playerClient.newCall(Request.Builder().url(segUrls[1]).build()).execute().use {
                assertEquals(200, it.code)
            }
            assertTrue(heartbeatHits.get() > countAfterIdle)

            // 6. Rate-limit 429 -> heartbeat stops immediately
            heartbeatStatusCode.set(429)
            heartbeatResponseBody.set("Too Many Requests")
            Thread.sleep(200L)
            assertTrue(rateLimited.get())
            val countAfter429 = heartbeatHits.get()
            Thread.sleep(240L)
            assertEquals(countAfter429, heartbeatHits.get())

            // 7. Stopping active session invalidates manifest URL
            controller.stopActiveSession()
            playerClient.newCall(Request.Builder().url(lazyUrl).build()).execute().use {
                assertEquals(404, it.code)
            }
        } finally {
            controller.stopActiveSession()
            running.set(false)
            runCatching { upstreamServer.close() }
            serverThread.join(1000L)
        }
    }

    @Test
    fun interceptor_anime1ExitThenAnime2_preloadSafe_previousEpisode_andTokenRotation() {
        val secureKeySeq = AtomicInteger(0)
        val heartbeats = CopyOnWriteArrayList<Pair<String, String>>() // cookie -> body

        val upstreamServer = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val upstreamPort = upstreamServer.localPort
        val running = AtomicBoolean(true)

        val serverThread = Thread {
            while (running.get() && !upstreamServer.isClosed) {
                val client = try {
                    upstreamServer.accept()
                } catch (_: Exception) {
                    break
                }
                Thread {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                        val reqLine = reader.readLine() ?: return@use
                        val path = reqLine.split(' ')[1]
                        val headers = linkedMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                            }
                        }
                        val contentLen = headers["content-length"]?.toIntOrNull() ?: 0
                        val body = if (contentLen > 0) {
                            val chars = CharArray(contentLen)
                            var read = 0
                            while (read < contentLen) {
                                val n = reader.read(chars, read, contentLen - read)
                                if (n <= 0) break
                                read += n
                            }
                            String(chars, 0, read)
                        } else {
                            ""
                        }

                        val out = sock.getOutputStream()
                        when {
                            path == "/allocate/secure_key" -> {
                                val n = secureKeySeq.incrementAndGet()
                                val enc = YmvidParser.xxteaEncrypt("sess-key-$n")
                                val json = """{"msg":"success","code":0,"data":"$enc"}""".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(json)
                            }
                            path.startsWith("/allocate/playlist/anime1") -> {
                                val m3u8 = "#EXTM3U\n#EXTINF:0.1,\nhttp://127.0.0.1:$upstreamPort/cdn/a1-0.ts\n".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nSet-Cookie: X-AUTH-TOKEN=tok-rotated; Path=/\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(m3u8)
                            }
                            path.startsWith("/allocate/playlist/anime2ep1") -> {
                                val m3u8 = "#EXTM3U\n#EXTINF:0.1,\nhttp://127.0.0.1:$upstreamPort/cdn/a2e1-0.ts\n#EXTINF:0.1,\nhttp://127.0.0.1:$upstreamPort/cdn/a2e1-1.ts\n".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(m3u8)
                            }
                            path.startsWith("/allocate/playlist/anime2ep2") -> {
                                val m3u8 = "#EXTM3U\n#EXTINF:0.1,\nhttp://127.0.0.1:$upstreamPort/cdn/a2e2-0.ts\n".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(m3u8)
                            }
                            path.startsWith("/cdn/") -> {
                                val ts = "OK-$path".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${ts.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(ts)
                            }
                            path == "/video/check_play_status" -> {
                                heartbeats.add((headers["cookie"] ?: "") to body)
                                val json = """{"msg":"success","code":0,"data":1}""".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(json)
                            }
                            else -> {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                            }
                        }
                        out.flush()
                    }
                }.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        val baseClient = OkHttpClient()
        val mainUrl = "http://localhost:$upstreamPort"
        val currentToken = AtomicReference("tok-initial")
        val controller = YmvidPlaybackController(
            httpClientProvider = { baseClient },
            heartbeatIntervalMs = 70L,
            minHeartbeatSpacingMs = 15L,
            idlePauseThresholdMs = 300L,
        )

        fun resolveAuth(): YmvidPlaybackController.SessionAuth {
            val tok = currentToken.get()
            return YmvidPlaybackController.SessionAuth(
                userAgent = "TestUA/1.0",
                cookieHeader = "browser-code-v1=bc123; X-AUTH-TOKEN=$tok",
                browserCode = "bc123",
                isLoggedIn = true,
                authToken = tok,
            )
        }

        fun prepare(vid: String, sid: String, path: String): Pair<String, OkHttpClient> {
            val url = controller.prepareSession(
                YmvidPlaybackController.PlaybackConfig(
                    mainUrl = mainUrl,
                    playUrl = "$mainUrl/play/$vid/$sid",
                    videoId = vid,
                    seriesId = sid,
                    encryptedPlayUrl = YmvidParser.xxteaEncrypt("$path?t=old"),
                    initialAuth = resolveAuth(),
                    resolveCurrentAuth = { resolveAuth() },
                    isRateLimited = { false },
                    onCookiesUpdated = { map -> map["X-AUTH-TOKEN"]?.let { currentToken.set(it) } },
                    onRateLimited = {},
                )
            )
            val client = baseClient.newBuilder().addInterceptor(controller.createInterceptor(url)!!).build()
            return url to client
        }

        try {
            // Step 1: Clean start -> load and play anime1
            val (a1Url, a1Client) = prepare("7066", "101", "/allocate/playlist/anime1")
            val a1M3u8 = a1Client.newCall(Request.Builder().url(a1Url).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals(1, secureKeySeq.get())
            assertEquals("tok-rotated", currentToken.get())

            val a1Seg = a1M3u8.lineSequence().first { it.startsWith("http://") }
            a1Client.newCall(Request.Builder().url(a1Seg).build()).execute().use {
                assertEquals(200, it.code)
            }
            Thread.sleep(120L)
            assertTrue(heartbeats.any { it.second.contains("\"videoId\":\"7066\"") && it.first.contains("X-AUTH-TOKEN=tok-rotated") })

            // Step 2: Press Back to exit anime1, then load anime2's page -> immediately stops anime1's heartbeat!
            controller.stopIfDifferentVideo("7062")
            val a1CountAfterStop = heartbeats.count { it.second.contains("\"videoId\":\"7066\"") }
            Thread.sleep(160L)
            assertEquals(
                "anime1 heartbeat must stop immediately when user loads anime2",
                a1CountAfterStop,
                heartbeats.count { it.second.contains("\"videoId\":\"7066\"") },
            )

            // Step 3: Play anime2 Ep 1 (must play cleanly without restarting CloudStream!)
            val (a2e1Url, a2e1Client) = prepare("7062", "201", "/allocate/playlist/anime2ep1")
            val a2e1M3u8 = a2e1Client.newCall(Request.Builder().url(a2e1Url).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals(2, secureKeySeq.get())
            val a2e1Segs = a2e1M3u8.lineSequence().filter { it.startsWith("http://") }.toList()
            a2e1Client.newCall(Request.Builder().url(a2e1Segs[0]).build()).execute().use {
                assertEquals(200, it.code)
                assertEquals("OK-/cdn/a2e1-0.ts", it.body.string())
            }

            // Step 4: CloudStream preloads anime2 Ep 2 at 80% -> MUST NOT fetch secure_key yet or break Ep 1
            val (a2e2Url, a2e2Client) = prepare("7062", "202", "/allocate/playlist/anime2ep2")
            assertEquals(2, secureKeySeq.get())
            a2e1Client.newCall(Request.Builder().url(a2e1Segs[1]).build()).execute().use {
                assertEquals(200, it.code)
                assertEquals("OK-/cdn/a2e1-1.ts", it.body.string())
            }
            Thread.sleep(120L)
            assertTrue(heartbeats.count { it.second.contains("\"id\":\"201\"") && it.second.contains("\"sessionId\":\"sess-key-2\"") } >= 2)

            // Step 5: Switch to anime2 Ep 2 -> lazy secure_key #3 + Ep 2 heartbeat
            val a2e2M3u8 = a2e2Client.newCall(Request.Builder().url(a2e2Url).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals(3, secureKeySeq.get())
            val a2e2Seg = a2e2M3u8.lineSequence().first { it.startsWith("http://") }
            a2e2Client.newCall(Request.Builder().url(a2e2Seg).build()).execute().use {
                assertEquals(200, it.code)
            }
            Thread.sleep(140L)
            assertTrue(heartbeats.count { it.second.contains("\"id\":\"202\"") && it.second.contains("\"sessionId\":\"sess-key-3\"") } >= 2)

            // Step 6: Click Previous Episode (reuse cached a2e1Url) -> fresh secure_key #4 + Ep 1 heartbeat!
            val a2e1ReplayM3u8 = a2e1Client.newCall(Request.Builder().url(a2e1Url).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals(4, secureKeySeq.get())
            val a2e1ReplaySeg = a2e1ReplayM3u8.lineSequence().first { it.startsWith("http://") }
            a2e1Client.newCall(Request.Builder().url(a2e1ReplaySeg).build()).execute().use {
                assertEquals(200, it.code)
            }
            Thread.sleep(140L)
            assertTrue(heartbeats.count { it.second.contains("\"id\":\"201\"") && it.second.contains("\"sessionId\":\"sess-key-4\"") } >= 2)
        } finally {
            controller.stopActiveSession()
            running.set(false)
            runCatching { upstreamServer.close() }
            serverThread.join(1000L)
        }
    }

    @Test
    fun interceptor_recoversFromStaleNonM3u8Response_andAbsolutizesRelativeUris() {
        val secureKeySeq = AtomicInteger(0)
        val refreshCalls = AtomicInteger(0)
        val upstreamServer = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val upstreamPort = upstreamServer.localPort
        val running = AtomicBoolean(true)

        val serverThread = Thread {
            while (running.get() && !upstreamServer.isClosed) {
                val client = try {
                    upstreamServer.accept()
                } catch (_: Exception) {
                    break
                }
                Thread {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
                        val reqLine = reader.readLine() ?: return@use
                        val path = reqLine.split(' ')[1]
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = sock.getOutputStream()
                        when {
                            path == "/allocate/secure_key" -> {
                                val n = secureKeySeq.incrementAndGet()
                                val enc = YmvidParser.xxteaEncrypt("sk-retry-$n")
                                val json = """{"msg":"success","code":0,"data":"$enc"}""".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(json)
                            }
                            path.startsWith("/allocate/playlist/stale") -> {
                                // Simulate expired encryptedPlayUrl returning JSON error instead of M3U8
                                val err = """{"code":500,"msg":"expired"}""".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${err.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(err)
                            }
                            path.startsWith("/allocate/playlist/fresh") -> {
                                val m3u8 = """
                                    #EXTM3U
                                    #EXTINF:4.0,
                                    /cdn/relative-seg0.ts
                                    #EXT-X-ENDLIST
                                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: invalid-type\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(m3u8)
                            }
                            path == "/cdn/relative-seg0.ts" -> {
                                val ts = "REL-TS-OK".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${ts.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(ts)
                            }
                            path == "/video/check_play_status" -> {
                                val json = """{"msg":"success","code":0,"data":1}""".toByteArray(StandardCharsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                                out.write(json)
                            }
                            else -> {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                            }
                        }
                        out.flush()
                    }
                }.start()
            }
        }.apply {
            isDaemon = true
            start()
        }

        val baseClient = OkHttpClient()
        val mainUrl = "http://localhost:$upstreamPort"
        val controller = YmvidPlaybackController(httpClientProvider = { baseClient })
        val auth = YmvidPlaybackController.SessionAuth(
            userAgent = "TestUA/1.0",
            cookieHeader = "browser-code-v1=bc123; X-AUTH-TOKEN=tok1",
            browserCode = "bc123",
            isLoggedIn = true,
            authToken = "tok1",
        )

        try {
            val lazyUrl = controller.prepareSession(
                YmvidPlaybackController.PlaybackConfig(
                    mainUrl = mainUrl,
                    playUrl = "$mainUrl/play/7062/202",
                    videoId = "7062",
                    seriesId = "202",
                    encryptedPlayUrl = YmvidParser.xxteaEncrypt("/allocate/playlist/stale?t=old"),
                    initialAuth = auth,
                    resolveCurrentAuth = { auth },
                    refreshEncryptedPlayUrl = {
                        refreshCalls.incrementAndGet()
                        YmvidParser.xxteaEncrypt("/allocate/playlist/fresh?t=new")
                    },
                    isRateLimited = { false },
                    onCookiesUpdated = {},
                    onRateLimited = {},
                )
            )
            val playerClient = baseClient.newBuilder().addInterceptor(controller.createInterceptor(lazyUrl)!!).build()

            val m3u8 = playerClient.newCall(Request.Builder().url(lazyUrl).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals(1, refreshCalls.get())
            assertEquals(2, secureKeySeq.get())
            assertTrue(
                "Relative URI must be absolutized against real playlist origin",
                m3u8.contains("$mainUrl/cdn/relative-seg0.ts"),
            )

            // HEAD request on cached manifest succeeds with empty body and Content-Length
            playerClient.newCall(Request.Builder().url(lazyUrl).head().build()).execute().use {
                assertEquals(200, it.code)
                assertEquals("", it.body.string())
                assertTrue((it.header("Content-Length")?.toIntOrNull() ?: 0) > 0)
            }

            // Absolutized segment fetches cleanly
            val segBody = playerClient.newCall(Request.Builder().url("$mainUrl/cdn/relative-seg0.ts").build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals("REL-TS-OK", segBody)
        } finally {
            controller.stopActiveSession()
            running.set(false)
            runCatching { upstreamServer.close() }
            serverThread.join(1000L)
        }
    }
}
