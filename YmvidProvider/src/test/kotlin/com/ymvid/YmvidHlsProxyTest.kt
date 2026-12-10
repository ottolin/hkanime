package com.ymvid

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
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

class YmvidHlsProxyTest {

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    @Test
    fun proxy_mimicsWebPlayerLifecycle_pausesAndResumesHeartbeat_andStripsCrossOriginCookies() {
        val recorded = CopyOnWriteArrayList<RecordedRequest>()
        val playlistHits = AtomicInteger(0)
        val heartbeatHits = AtomicInteger(0)
        val heartbeatStatusCode = AtomicInteger(200)
        val heartbeatResponseBody = java.util.concurrent.atomic.AtomicReference("""{"msg":"success","code":0,"data":1}""")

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
                                    #EXTINF:0.1,
                                    http://127.0.0.1:$upstreamPort/cdn/seg2.ts
                                    #EXT-X-ENDLIST
                                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                                val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nSet-Cookie: JSESSIONID=ROTATED123; Path=/\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n"
                                out.write(resp.toByteArray(StandardCharsets.US_ASCII))
                                out.write(m3u8)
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

        val client = OkHttpClient()
        val updatedCookies = CopyOnWriteArrayList<Map<String, String>>()
        val rateLimited = AtomicBoolean(false)

        // Use localhost for mainUrl and 127.0.0.1 for /cdn/ segments so isSameOrigin() is false,
        // verifying cross-origin cookie stripping (matching www.ymvid.com -> v.acvid.top).
        val mainUrl = "http://localhost:$upstreamPort"
        val proxy = YmvidHlsProxy(
            httpClientProvider = { client },
            heartbeatIntervalMs = 80L,
            minHeartbeatSpacingMs = 20L,
            idlePauseThresholdMs = 220L,
        )

        try {
            val auth = YmvidHlsProxy.SessionAuth(
                userAgent = "TestUA/1.0",
                cookieHeader = "browser-code-v1=bc123; JSESSIONID=ORIG; X-AUTH-TOKEN=secret-tok",
                browserCode = "bc123",
                isLoggedIn = true,
                authToken = "secret-tok",
            )
            val proxyPlaylistUrl = proxy.startSession(
                YmvidHlsProxy.PlaybackConfig(
                    mainUrl = mainUrl,
                    playlistUrl = "$mainUrl/allocate/playlist/test?t=sk1&vId=7066",
                    playUrl = "$mainUrl/play/7066/119232",
                    videoId = "7066",
                    seriesId = "119232",
                    sessionId = "sk1",
                    initialAuth = auth,
                    resolveCurrentAuth = { auth },
                    isRateLimited = { rateLimited.get() },
                    onCookiesUpdated = { updatedCookies.add(it) },
                    onRateLimited = { rateLimited.set(true) },
                )
            )

            // 1. Before playlist or segment fetch: 0 heartbeats
            Thread.sleep(120L)
            assertEquals(0, heartbeatHits.get())

            // 2. Fetch playlist twice -> upstream single-use playlist must be hit only ONCE
            val m3u8Resp1 = client.newCall(Request.Builder().url(proxyPlaylistUrl).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            val m3u8Resp2 = client.newCall(Request.Builder().url(proxyPlaylistUrl).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals(m3u8Resp1, m3u8Resp2)
            assertEquals(1, playlistHits.get())
            assertTrue(updatedCookies.any { it["JSESSIONID"] == "ROTATED123" })

            // Playlist request sent cookies + playUrl referer, and still 0 heartbeats until .ts loads
            val playlistReq = recorded.first { it.path.startsWith("/allocate/playlist/") }
            assertEquals("browser-code-v1=bc123; JSESSIONID=ORIG; X-AUTH-TOKEN=secret-tok", playlistReq.headers["cookie"])
            assertEquals("$mainUrl/play/7066/119232", playlistReq.headers["referer"])
            assertEquals(0, heartbeatHits.get())

            // 3. Extract proxied segment URLs and fetch seg0 -> heartbeat starts immediately!
            val segUrls = m3u8Resp1.lineSequence().filter { it.startsWith("http://127.0.0.1:") }.toList()
            assertEquals(3, segUrls.size)

            val seg0Body = client.newCall(Request.Builder().url(segUrls[0]).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals("TSDATA-/cdn/seg0.ts", seg0Body)

            // Verify cross-origin .ts request stripped Cookie and sent origin-only Referer + Origin
            val cdnReq = recorded.first { it.path == "/cdn/seg0.ts" }
            assertNull("Cross-origin .ts must not leak ymvid Cookie", cdnReq.headers["cookie"])
            assertEquals(mainUrl, cdnReq.headers["origin"])
            assertEquals("$mainUrl/", cdnReq.headers["referer"])

            // Heartbeat fired on segment start and continues while active
            assertTrue("Expected heartbeat to fire on playback start", heartbeatHits.get() >= 1)
            val hbReq = recorded.first { it.path == "/video/check_play_status" }
            assertEquals("bc123", hbReq.headers["browser-code"])
            assertEquals("web", hbReq.headers["x-client-type"])
            assertTrue(hbReq.body.contains("\"videoId\":\"7066\""))
            assertTrue(hbReq.body.contains("\"id\":\"119232\""))
            assertTrue(hbReq.body.contains("\"sessionId\":\"sk1\""))

            // 4. Simulate pause/stop/exit: stop fetching segments -> heartbeat MUST pause automatically!
            Thread.sleep(420L)
            val countAfterIdle = heartbeatHits.get()
            Thread.sleep(300L)
            assertEquals(
                "Heartbeat must stop automatically when playback is paused/stopped/ended",
                countAfterIdle,
                heartbeatHits.get(),
            )

            // 5. Simulate unpause/resume: fetch seg1 -> heartbeat resumes immediately!
            val seg1Body = client.newCall(Request.Builder().url(segUrls[1]).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            assertEquals("TSDATA-/cdn/seg1.ts", seg1Body)
            assertTrue(
                "Heartbeat must resume immediately when next segment is fetched after pause",
                heartbeatHits.get() > countAfterIdle,
            )

            // 6. Simulate 429 rate limit -> heartbeat stops immediately and triggers onRateLimited
            heartbeatStatusCode.set(429)
            heartbeatResponseBody.set("Too Many Requests")
            Thread.sleep(200L)
            assertTrue(rateLimited.get())
            val countAfter429 = heartbeatHits.get()
            Thread.sleep(250L)
            assertEquals(countAfter429, heartbeatHits.get())

            // 7. Stopping active session invalidates playlist token
            proxy.stopActiveSession()
            client.newCall(Request.Builder().url(proxyPlaylistUrl).build()).execute().use {
                assertEquals(404, it.code)
            }
        } finally {
            proxy.shutdown()
            running.set(false)
            runCatching { upstreamServer.close() }
            serverThread.join(1000L)
        }
    }
}
