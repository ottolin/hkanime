package com.ymvid

import com.lagradost.cloudstream3.app
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Lightweight loopback HLS proxy for ymvid.com.
 *
 * Strictly mimics the official web player (detail-play.js):
 * 1. Fetches the single-use `/allocate/playlist/...` manifest once with same-origin ymvid cookies
 *    and caches the rewritten M3U8 for the active playback session.
 * 2. Streams `.ts` segments from `v.acvid.top` cross-origin WITHOUT leaking ymvid cookies, using
 *    origin-only `Referer` and `Origin` headers matching `crossOrigin="anonymous"`.
 * 3. Drives `POST /video/check_play_status` at the exact web-player interval (5s) ONLY while
 *    ExoPlayer is actively requesting `.ts` segments — pausing automatically when playback is
 *    paused/stopped/cancelled/ended, and resuming immediately (with a heartbeat before the next
 *    segment fetch) when playback resumes. No hardcoded playback duration cap is needed.
 */
internal class YmvidHlsProxy(
    private val httpClientProvider: () -> OkHttpClient = { app.baseClient },
    private val heartbeatIntervalMs: Long = HEARTBEAT_INTERVAL_MS,
    private val minHeartbeatSpacingMs: Long = MIN_HEARTBEAT_SPACING_MS,
    private val idlePauseThresholdMs: Long = IDLE_PAUSE_THRESHOLD_MS,
    private val maxConsecutiveFailures: Int = MAX_CONSECUTIVE_HEARTBEAT_FAILURES,
    private val maxConsecutiveGuestResponses: Int = MAX_CONSECUTIVE_GUEST_RESPONSES,
) {
    data class SessionAuth(
        val userAgent: String,
        val cookieHeader: String,
        val browserCode: String,
        val isLoggedIn: Boolean,
        val authToken: String?,
    )

    data class PlaybackConfig(
        val mainUrl: String,
        val playlistUrl: String,
        val playUrl: String,
        val videoId: String,
        val seriesId: String,
        val sessionId: String,
        val initialAuth: SessionAuth,
        val resolveCurrentAuth: () -> SessionAuth?,
        val isRateLimited: () -> Boolean,
        val onCookiesUpdated: (Map<String, String>) -> Unit,
        val onRateLimited: () -> Unit,
    )

    private class PlaybackSession(
        val token: String,
        val config: PlaybackConfig,
    ) {
        val playlistLock = Any()
        val heartbeatSendMutex = Mutex()
        val heartbeatStateLock = Any()

        @Volatile
        var rewrittenM3u8: YmvidParser.RewrittenM3u8? = null

        @Volatile
        var active: Boolean = false

        @Volatile
        var terminated: Boolean = false

        @Volatile
        var lastSegmentActivityAtMs: Long = 0L

        @Volatile
        var lastSegmentDurationMs: Long = 0L

        @Volatile
        var lastHeartbeatAtMs: Long = 0L

        @Volatile
        var consecutiveFailures: Int = 0

        @Volatile
        var consecutiveGuestResponses: Int = 0

        @Volatile
        var heartbeatJob: Job? = null
    }

    private val serverLock = Any()
    private val sessionLock = Any()
    private val proxyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var serverPort: Int = -1

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var currentSession: PlaybackSession? = null

    fun startSession(config: PlaybackConfig): String {
        val port = ensureServerStarted()
        val token = UUID.randomUUID().toString().replace("-", "")
        val nextSession = PlaybackSession(token = token, config = config)

        synchronized(sessionLock) {
            cancelSessionLocked(currentSession)
            currentSession = nextSession
        }

        return "http://127.0.0.1:$port/playlist/$token.m3u8"
    }

    fun stopActiveSession() {
        synchronized(sessionLock) {
            cancelSessionLocked(currentSession)
            currentSession = null
        }
    }

    fun shutdown() {
        stopActiveSession()
        synchronized(serverLock) {
            runCatching { serverSocket?.close() }
            serverSocket = null
            serverPort = -1
            acceptThread = null
        }
    }

    private fun cancelSessionLocked(session: PlaybackSession?) {
        if (session == null) return
        session.terminated = true
        session.active = false
        synchronized(session.heartbeatStateLock) {
            session.heartbeatJob?.cancel()
            session.heartbeatJob = null
        }
    }

    private fun ensureServerStarted(): Int = synchronized(serverLock) {
        val existing = serverSocket
        if (existing != null && !existing.isClosed && serverPort > 0) {
            return serverPort
        }
        val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val port = socket.localPort
        serverSocket = socket
        serverPort = port

        val thread = Thread({
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: Exception) {
                    break
                }
                proxyScope.launch {
                    handleClient(client, port)
                }
            }
        }, "ymvid-hls-proxy").apply {
            isDaemon = true
            start()
        }
        acceptThread = thread
        port
    }

    private suspend fun handleClient(socket: Socket, port: Int) {
        socket.use { client ->
            runCatching {
                client.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(client.getInputStream())
                val output = BufferedOutputStream(client.getOutputStream())

                val requestLine = readLineCrlf(input) ?: return
                val parts = requestLine.trim().split(' ')
                if (parts.size < 2) {
                    writeSimpleResponse(output, 400, "Bad Request")
                    return
                }
                val method = parts[0].uppercase(Locale.ROOT)
                val rawTarget = parts[1]
                val path = rawTarget.substringBefore('?')

                val reqHeaders = linkedMapOf<String, String>()
                while (true) {
                    val line = readLineCrlf(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val value = line.substring(colon + 1).trim()
                        reqHeaders[name] = value
                    }
                }

                if (method != "GET" && method != "HEAD") {
                    writeSimpleResponse(output, 405, "Method Not Allowed")
                    return
                }

                val headOnly = method == "HEAD"
                when {
                    path.startsWith("/playlist/") && path.endsWith(".m3u8") -> {
                        val token = path.removePrefix("/playlist/").removeSuffix(".m3u8")
                        handlePlaylistRequest(token, port, headOnly, output)
                    }
                    path.startsWith("/seg/") -> {
                        val rest = path.removePrefix("/seg/")
                        val slash = rest.indexOf('/')
                        if (slash <= 0) {
                            writeSimpleResponse(output, 404, "Not Found")
                            return
                        }
                        val token = rest.substring(0, slash)
                        val idx = rest.substring(slash + 1).removeSuffix(".ts").toIntOrNull()
                        if (idx == null || idx < 0) {
                            writeSimpleResponse(output, 404, "Not Found")
                            return
                        }
                        handleSegmentRequest(token, idx, isAuxiliary = false, rangeHeader = reqHeaders["range"], headOnly = headOnly, output = output)
                    }
                    path.startsWith("/aux/") -> {
                        val rest = path.removePrefix("/aux/")
                        val slash = rest.indexOf('/')
                        if (slash <= 0) {
                            writeSimpleResponse(output, 404, "Not Found")
                            return
                        }
                        val token = rest.substring(0, slash)
                        val idx = rest.substring(slash + 1).toIntOrNull()
                        if (idx == null || idx < 0) {
                            writeSimpleResponse(output, 404, "Not Found")
                            return
                        }
                        handleSegmentRequest(token, idx, isAuxiliary = true, rangeHeader = reqHeaders["range"], headOnly = headOnly, output = output)
                    }
                    else -> writeSimpleResponse(output, 404, "Not Found")
                }
            }
        }
    }

    private fun handlePlaylistRequest(
        token: String,
        port: Int,
        headOnly: Boolean,
        output: BufferedOutputStream,
    ) {
        val session = currentSession?.takeIf { it.token == token && !it.terminated }
        if (session == null) {
            writeSimpleResponse(output, 404, "Not Found")
            return
        }

        val rewritten = synchronized(session.playlistLock) {
            session.rewrittenM3u8 ?: run {
                val auth = session.config.resolveCurrentAuth() ?: session.config.initialAuth
                val reqBuilder = Request.Builder()
                    .url(session.config.playlistUrl)
                    .get()
                    .header("User-Agent", auth.userAgent)
                    .header("Accept", "*/*")
                    .header("Accept-Language", "zh-HK,zh;q=0.9,en;q=0.8")
                    .header("Referer", session.config.playUrl)
                    .header("Cookie", auth.cookieHeader)
                    .header("Sec-Fetch-Dest", "empty")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Site", "same-origin")

                val response = try {
                    httpClientProvider().newCall(reqBuilder.build()).execute()
                } catch (_: Exception) {
                    writeSimpleResponse(output, 502, "Bad Gateway")
                    return
                }

                response.use { resp ->
                    val setCookies = YmvidParser.parseSetCookieHeaders(resp.headers("Set-Cookie"))
                    if (setCookies.isNotEmpty()) {
                        session.config.onCookiesUpdated(setCookies)
                    }
                    val bodyText = resp.body.string()
                    if (YmvidParser.isMaintenanceOrRateLimited(resp.code, bodyText)) {
                        session.terminated = true
                        session.config.onRateLimited()
                        writeSimpleResponse(output, resp.code.coerceAtLeast(429), "Service Unavailable")
                        return
                    }
                    if (!resp.isSuccessful || bodyText.isBlank()) {
                        writeSimpleResponse(output, resp.code, resp.message.ifBlank { "Error" })
                        return
                    }
                    val parsed = YmvidParser.rewriteM3u8ForProxy(
                        m3u8Text = bodyText,
                        baseUrl = session.config.playlistUrl,
                        segmentProxyUrl = { idx -> "http://127.0.0.1:$port/seg/${session.token}/$idx.ts" },
                        auxiliaryProxyUrl = { idx -> "http://127.0.0.1:$port/aux/${session.token}/$idx" },
                    )
                    session.rewrittenM3u8 = parsed
                    parsed
                }
            }
        }

        val bytes = rewritten.playlistText.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (!headOnly) {
            output.write(bytes)
        }
        output.flush()
    }

    private suspend fun handleSegmentRequest(
        token: String,
        index: Int,
        isAuxiliary: Boolean,
        rangeHeader: String?,
        headOnly: Boolean,
        output: BufferedOutputStream,
    ) {
        val session = currentSession?.takeIf { it.token == token && !it.terminated }
        if (session == null) {
            writeSimpleResponse(output, 404, "Not Found")
            return
        }
        val rewritten = session.rewrittenM3u8
        if (rewritten == null) {
            writeSimpleResponse(output, 404, "Not Found")
            return
        }

        val upstreamUrl = if (isAuxiliary) {
            rewritten.auxiliaryUrls.getOrNull(index)
        } else {
            rewritten.segmentUrls.getOrNull(index)
        }
        if (upstreamUrl.isNullOrBlank()) {
            writeSimpleResponse(output, 404, "Not Found")
            return
        }

        val segmentDurationMs = if (!isAuxiliary) {
            rewritten.segmentDurationsMs.getOrElse(index) { 0L }
        } else {
            0L
        }

        if (!isAuxiliary) {
            onSegmentActivity(session, segmentDurationMs)
        }

        val auth = session.config.resolveCurrentAuth() ?: session.config.initialAuth
        val sameOrigin = isSameOrigin(upstreamUrl, session.config.mainUrl)
        val origin = extractOrigin(session.config.mainUrl)

        val reqBuilder = Request.Builder()
            .url(upstreamUrl)
            .method(if (headOnly) "HEAD" else "GET", null)
            .header("User-Agent", auth.userAgent)
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-HK,zh;q=0.9,en;q=0.8")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", if (sameOrigin) "same-origin" else "cross-site")

        if (sameOrigin) {
            reqBuilder.header("Referer", session.config.playUrl)
            reqBuilder.header("Cookie", auth.cookieHeader)
        } else {
            // Match web player's crossOrigin="anonymous" + Referrer-Policy: strict-origin-when-cross-origin:
            // never leak ymvid.com cookies or full play path to v.acvid.top.
            reqBuilder.header("Origin", origin)
            reqBuilder.header("Referer", "$origin/")
        }

        if (!rangeHeader.isNullOrBlank()) {
            reqBuilder.header("Range", rangeHeader)
        }

        val response = try {
            httpClientProvider().newCall(reqBuilder.build()).execute()
        } catch (_: Exception) {
            writeSimpleResponse(output, 502, "Bad Gateway")
            return
        }

        response.use { resp ->
            val body = resp.body
            val contentLength = body.contentLength()
            val contentType = resp.header("Content-Type")
                ?: if (isAuxiliary) "application/octet-stream" else "video/mp2t"

            val respHeaders = buildString {
                append("HTTP/1.1 ").append(resp.code).append(' ')
                append(resp.message.ifBlank { statusReason(resp.code) }).append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                if (contentLength >= 0L) {
                    append("Content-Length: ").append(contentLength).append("\r\n")
                }
                resp.header("Content-Range")?.let {
                    append("Content-Range: ").append(it).append("\r\n")
                }
                resp.header("Accept-Ranges")?.let {
                    append("Accept-Ranges: ").append(it).append("\r\n")
                }
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }

            output.write(respHeaders.toByteArray(StandardCharsets.US_ASCII))
            if (!headOnly) {
                streamCopy(body.byteStream(), output)
            }
            output.flush()
        }

        if (!isAuxiliary && !session.terminated && currentSession === session) {
            session.lastSegmentActivityAtMs = System.currentTimeMillis()
        }
    }

    private suspend fun onSegmentActivity(session: PlaybackSession, segmentDurationMs: Long) {
        val now = System.currentTimeMillis()
        val thresholdMs = effectiveIdleThresholdMs(session)
        val wasInactive = !session.active || (now - session.lastSegmentActivityAtMs) > thresholdMs

        session.lastSegmentActivityAtMs = now
        if (segmentDurationMs > 0L) {
            session.lastSegmentDurationMs = segmentDurationMs
        }
        session.active = true

        if (wasInactive && !session.terminated && currentSession === session) {
            // Immediately send check_play_status (matching web player's play -> playOrPause(1))
            // before forwarding the segment so v.acvid.top sees an active lease even after pause.
            val keepGoing = sendOneHeartbeat(session)
            if (keepGoing && !session.terminated && currentSession === session) {
                ensureHeartbeatLoop(session)
            }
        }
    }

    private fun effectiveIdleThresholdMs(session: PlaybackSession): Long {
        return maxOf(idlePauseThresholdMs, session.lastSegmentDurationMs * 2L)
    }

    private fun ensureHeartbeatLoop(session: PlaybackSession) {
        synchronized(session.heartbeatStateLock) {
            if (session.terminated || currentSession !== session) return
            if (session.heartbeatJob?.isActive == true) return
            session.heartbeatJob = proxyScope.launch {
                while (isActive && !session.terminated && currentSession === session) {
                    delay(heartbeatIntervalMs)
                    if (session.terminated || currentSession !== session) break

                    val idleMs = System.currentTimeMillis() - session.lastSegmentActivityAtMs
                    if (idleMs > effectiveIdleThresholdMs(session)) {
                        // No segment requests -> playback paused, stopped, exited, or ended.
                        // Pause the heartbeat loop until ExoPlayer requests another segment.
                        session.active = false
                        break
                    }

                    val keepGoing = sendOneHeartbeat(session)
                    if (!keepGoing) {
                        session.terminated = true
                        session.active = false
                        break
                    }
                }
            }
        }
    }

    private suspend fun sendOneHeartbeat(session: PlaybackSession): Boolean {
        return session.heartbeatSendMutex.withLock {
            if (session.terminated || currentSession !== session) return@withLock false
            if (session.config.isRateLimited()) return@withLock false

            // Respect the web player's 1-second minimum spacing (detail-play.js: lastSendStatusAt < 1000)
            val now = System.currentTimeMillis()
            if (now - session.lastHeartbeatAtMs < minHeartbeatSpacingMs) {
                return@withLock true
            }

            val currentAuth = session.config.resolveCurrentAuth() ?: return@withLock false
            if (session.config.initialAuth.isLoggedIn &&
                (!currentAuth.isLoggedIn || currentAuth.authToken != session.config.initialAuth.authToken)
            ) {
                return@withLock false
            }

            session.lastHeartbeatAtMs = now
            val jsonPayload = YmvidParser.buildCheckPlayStatusJson(
                videoId = session.config.videoId,
                seriesId = session.config.seriesId,
                sessionId = session.config.sessionId,
            )
            val origin = extractOrigin(session.config.mainUrl)
            val request = Request.Builder()
                .url("${session.config.mainUrl}/video/check_play_status")
                .post(jsonPayload.toRequestBody("application/json;charset=UTF-8".toMediaType()))
                .header("User-Agent", currentAuth.userAgent)
                .header("Accept", "application/json, text/javascript, */*; q=0.01")
                .header("Accept-Language", "zh-HK,zh;q=0.9,en;q=0.8")
                .header("X-Client-Type", "web")
                .header("Browser-Code", currentAuth.browserCode)
                .header("Origin", origin)
                .header("Referer", session.config.playUrl)
                .header("Cookie", currentAuth.cookieHeader)
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "same-origin")
                .build()

            val response = try {
                httpClientProvider().newCall(request).execute()
            } catch (_: Exception) {
                session.consecutiveFailures++
                return@withLock session.consecutiveFailures < maxConsecutiveFailures
            }

            response.use { resp ->
                val setCookies = YmvidParser.parseSetCookieHeaders(resp.headers("Set-Cookie"))
                if (setCookies.isNotEmpty()) {
                    session.config.onCookiesUpdated(setCookies)
                }
                val bodyText = resp.body.string()
                if (resp.code == 401 || resp.code == 403 ||
                    YmvidParser.isMaintenanceOrRateLimited(resp.code, bodyText)
                ) {
                    if (resp.code == 429 || resp.code == 503 ||
                        YmvidParser.isMaintenanceOrRateLimited(resp.code, bodyText)
                    ) {
                        session.config.onRateLimited()
                    }
                    return@withLock false
                }

                if (resp.code !in 200..299) {
                    session.consecutiveFailures++
                    return@withLock session.consecutiveFailures < maxConsecutiveFailures
                }

                when (YmvidParser.parseCheckPlayStatus(bodyText)) {
                    YmvidParser.PlayStatusResult.LOGGED_IN -> {
                        session.consecutiveFailures = 0
                        session.consecutiveGuestResponses = 0
                        true
                    }
                    YmvidParser.PlayStatusResult.GUEST -> {
                        session.consecutiveFailures = 0
                        if (session.config.initialAuth.isLoggedIn) {
                            session.consecutiveGuestResponses++
                            session.consecutiveGuestResponses < maxConsecutiveGuestResponses
                        } else {
                            true
                        }
                    }
                    YmvidParser.PlayStatusResult.ERROR -> {
                        session.consecutiveFailures++
                        session.consecutiveFailures < maxConsecutiveFailures
                    }
                }
            }
        }
    }

    private fun readLineCrlf(input: InputStream): String? {
        val out = ByteArrayOutputStream(128)
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                out.write(b)
                if (out.size() > MAX_HEADER_LINE_BYTES) break
            }
            b = input.read()
        }
        return out.toString(StandardCharsets.US_ASCII.name())
    }

    private fun writeSimpleResponse(output: OutputStream, code: Int, reason: String) {
        val resp = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        output.write(resp.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun streamCopy(input: InputStream, output: OutputStream) {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            output.write(buf, 0, read)
        }
    }

    private fun isSameOrigin(url: String, mainUrl: String): Boolean {
        return runCatching {
            val u = URI(url)
            val m = URI(mainUrl)
            u.host.equals(m.host, ignoreCase = true) && u.scheme.equals(m.scheme, ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun extractOrigin(url: String): String {
        return runCatching {
            val u = URI(url)
            val portPart = if (u.port > 0 && u.port != 80 && u.port != 443) ":${u.port}" else ""
            "${u.scheme}://${u.host}$portPart"
        }.getOrElse { url.trimEnd('/') }
    }

    private fun statusReason(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        403 -> "Forbidden"
        404 -> "Not Found"
        429 -> "Too Many Requests"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> "HTTP $code"
    }

    companion object {
        // Matches official web client (detail-play.js: setInterval(..., 5 * 1000) & throttle 1000ms)
        const val HEARTBEAT_INTERVAL_MS = 5_000L
        const val MIN_HEARTBEAT_SPACING_MS = 1_000L
        // Pause heartbeat if no .ts segment has been requested for 25s (paused, stopped, exited, ended)
        const val IDLE_PAUSE_THRESHOLD_MS = 25_000L
        const val MAX_CONSECUTIVE_HEARTBEAT_FAILURES = 3
        const val MAX_CONSECUTIVE_GUEST_RESPONSES = 2

        private const val SOCKET_TIMEOUT_MS = 15_000
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
        private const val STREAM_BUFFER_BYTES = 16 * 1024

        val shared: YmvidHlsProxy by lazy { YmvidHlsProxy() }
    }
}
