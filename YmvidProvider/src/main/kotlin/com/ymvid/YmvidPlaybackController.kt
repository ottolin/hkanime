package com.ymvid

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * OkHttp [Interceptor]-based playback controller for ymvid.com.
 *
 * Wired via `MainAPI.getVideoInterceptor(extractorLink)`, which makes CloudStream's
 * `CS3IPlayer` use `OkHttpDataSource` directly (avoiding Cronet / loopback `ServerSocket`
 * connection-pool issues when switching between different anime/streams).
 *
 * Strictly mimics the official web player (`detail-play.js`):
 * 1. Preload-safe: preparing a session in `loadLinks()` (e.g. CloudStream's 80% next-episode
 *    preload) does NOT interrupt the currently playing episode. The previous episode is
 *    deactivated only when ExoPlayer actually requests the new episode's manifest (or when
 *    `load()` opens a different anime).
 * 2. Lazy `secure_key`: fetches `/allocate/secure_key` right when ExoPlayer requests the
 *    manifest, rewrites the virtual lazy URL to `/allocate/playlist/<hash>?t=<key>&vId=<vid>`,
 *    and caches the M3U8 body per active playback so single-use tokens are never consumed twice.
 *    If `/allocate/playlist/` returns 403 due to a stale `encryptedPlayUrl`, refreshes the play
 *    URL + `secure_key` once automatically.
 * 3. Cross-origin segment cleanliness: strips `Cookie` from all cross-origin `.ts` requests
 *    (`v.acvid.top`) and sends `Origin: https://www.ymvid.com` + origin-only `Referer`.
 * 4. Playback-driven 5s heartbeat: starts `POST /video/check_play_status` on the first `.ts`
 *    segment, ticks every 5s while `.ts` requests are active (no hardcoded duration cap),
 *    pauses after 60s idle (pause/stop/exit/end), resumes immediately on unpause, survives
 *    server-side `X-AUTH-TOKEN` rotations and brief Wi-Fi blips, and immediately aborts any
 *    in-flight OkHttp heartbeat call when switching episodes or exiting to another anime.
 */
internal class YmvidPlaybackController(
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
        val playUrl: String,
        val videoId: String,
        val seriesId: String,
        val encryptedPlayUrl: String,
        val preResolvedPlaylistUrl: String? = null,
        val preResolvedSessionId: String? = null,
        val initialAuth: SessionAuth,
        val resolveCurrentAuth: () -> SessionAuth?,
        val refreshEncryptedPlayUrl: (() -> String?)? = null,
        val isRateLimited: () -> Boolean,
        val onCookiesUpdated: (Map<String, String>) -> Unit,
        val onRateLimited: () -> Unit,
    )

    private enum class HeartbeatOutcome {
        CONTINUE,
        PAUSE_TRANSIENT,
        DEACTIVATED,
        STOP_FATAL,
    }

    private class PlaybackSession(
        val token: String,
        val config: PlaybackConfig,
    ) {
        val playlistLock = Any()
        val heartbeatSendLock = ReentrantLock()
        val heartbeatStateLock = Any()
        val inFlightHeartbeatCall = AtomicReference<Call?>(null)

        @Volatile
        var resolvedSessionId: String? = config.preResolvedSessionId

        @Volatile
        var resolvedPlaylistUrl: String? = config.preResolvedPlaylistUrl

        @Volatile
        var cachedPlaylistBytes: ByteArray? = null

        @Volatile
        var cachedPlaylistContentType: String = "text/plain; charset=utf-8"

        @Volatile
        var segmentDurationsByUrl: Map<String, Long> = emptyMap()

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
        var heartbeatFuture: ScheduledFuture<*>? = null
    }

    private val sessionLock = Any()
    private val heartbeatExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "ymvid-heartbeat").apply { isDaemon = true }
    }

    private val sessions = LinkedHashMap<String, PlaybackSession>(16, 0.75f, true)

    @Volatile
    private var activeSession: PlaybackSession? = null

    /**
     * Prepares a lazy playback session and returns the virtual HTTPS M3U8 URL intercepted by
     * [createInterceptor]. Does NOT stop any currently playing episode.
     */
    fun prepareSession(config: PlaybackConfig): String {
        val token = UUID.randomUUID().toString().replace("-", "")
        val prepared = PlaybackSession(token = token, config = config)

        val toCancel = mutableListOf<PlaybackSession>()
        synchronized(sessionLock) {
            sessions[token] = prepared
            val iter = sessions.entries.iterator()
            while (sessions.size > MAX_PREPARED_SESSIONS && iter.hasNext()) {
                val entry = iter.next()
                if (entry.value !== activeSession && entry.value !== prepared) {
                    toCancel.add(entry.value)
                    iter.remove()
                }
            }
        }
        for (old in toCancel) {
            cancelSession(old)
        }

        val base = config.mainUrl.trimEnd('/')
        return "$base$LAZY_MANIFEST_PREFIX$token.m3u8"
    }

    fun extractTokenFromUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val path = runCatching { URI(url).path }.getOrNull() ?: return null
        if (!path.startsWith(LAZY_MANIFEST_PREFIX) || !path.endsWith(".m3u8")) return null
        return path.removePrefix(LAZY_MANIFEST_PREFIX).removeSuffix(".m3u8").takeIf { it.isNotEmpty() }
    }

    /**
     * Stops any lingering playback heartbeat when the user opens a DIFFERENT anime's detail page
     * (after exiting the previous player via Back).
     */
    fun stopIfDifferentVideo(newVideoId: String?) {
        if (newVideoId.isNullOrBlank()) return
        val toDeactivate: PlaybackSession? = synchronized(sessionLock) {
            val current = activeSession
            if (current != null && current.config.videoId != newVideoId) {
                activeSession = null
                current
            } else {
                null
            }
        }
        if (toDeactivate != null) {
            deactivateSession(toDeactivate)
        }
    }

    fun stopActiveSession() {
        val allSessions: List<PlaybackSession> = synchronized(sessionLock) {
            val list = sessions.values.toList()
            sessions.clear()
            activeSession = null
            list
        }
        for (session in allSessions) {
            cancelSession(session)
        }
    }

    /**
     * Returns an OkHttp [Interceptor] bound to [linkUrl]'s prepared session token.
     * CloudStream's `CS3IPlayer` attaches this interceptor to `OkHttpDataSource` for all
     * manifest, segment, and subtitle requests of this playback.
     */
    fun createInterceptor(linkUrl: String): Interceptor? {
        val boundToken = extractTokenFromUrl(linkUrl) ?: return null
        return Interceptor { chain ->
            interceptRequest(chain, boundToken)
        }
    }

    private fun activateSession(session: PlaybackSession) {
        val previous: PlaybackSession? = synchronized(sessionLock) {
            if (session.terminated) return
            val prev = activeSession
            activeSession = session
            if (prev != null && prev !== session) prev else null
        }
        // Always deactivate outside sessionLock to prevent any lock-order inversion
        if (previous != null) {
            deactivateSession(previous)
        }
    }

    private fun deactivateSession(session: PlaybackSession) {
        session.active = false
        synchronized(session.heartbeatStateLock) {
            session.heartbeatFuture?.cancel(true)
            session.heartbeatFuture = null
        }
        session.inFlightHeartbeatCall.getAndSet(null)?.cancel()
        synchronized(session.playlistLock) {
            session.cachedPlaylistBytes = null
            if (session.config.preResolvedPlaylistUrl == null) {
                session.resolvedPlaylistUrl = null
            }
        }
        session.consecutiveFailures = 0
        session.consecutiveGuestResponses = 0
        session.lastHeartbeatAtMs = 0L
    }

    private fun cancelSession(session: PlaybackSession) {
        session.terminated = true
        session.active = false
        synchronized(session.heartbeatStateLock) {
            session.heartbeatFuture?.cancel(true)
            session.heartbeatFuture = null
        }
        session.inFlightHeartbeatCall.getAndSet(null)?.cancel()
    }

    private fun lookupSession(token: String): PlaybackSession? = synchronized(sessionLock) {
        sessions[token]?.takeIf { !it.terminated }
    }

    private fun interceptRequest(chain: Interceptor.Chain, boundToken: String): Response {
        val request = chain.request()
        val urlStr = request.url.toString()

        // 1. Virtual lazy M3U8 manifest request
        val manifestToken = extractTokenFromUrl(urlStr)
        if (manifestToken != null) {
            return handleManifestIntercept(request, manifestToken)
        }

        // 2. Subtitle requests (CS3IPlayer also shares this interceptor with getSubSources)
        if (isSubtitleUrl(urlStr)) {
            return chain.proceed(request)
        }

        // 3. Video segment request (.ts / CDN segment)
        val session = lookupSession(boundToken)
        if (session == null) {
            return syntheticResponse(request, 404, "Not Found", ByteArray(0), "text/plain")
        }

        // Ensure this session is active (handles SimpleCache serving manifest from disk on Previous Episode)
        if (activeSession !== session) {
            activateSession(session)
        }

        val segDurationMs = session.segmentDurationsByUrl[urlStr] ?: 0L
        if (!session.resolvedSessionId.isNullOrBlank()) {
            try {
                onSegmentActivity(session, segDurationMs)
            } catch (e: Exception) {
                logError(e)
            }
        }

        val auth = session.config.resolveCurrentAuth() ?: session.config.initialAuth
        val sameOrigin = isSameOrigin(urlStr, session.config.mainUrl)
        val origin = extractOrigin(session.config.mainUrl)

        val segReqBuilder = request.newBuilder()
            .removeHeader("Cookie")
            .header("User-Agent", auth.userAgent)
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-HK,zh;q=0.9,en;q=0.8")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", if (sameOrigin) "same-origin" else "cross-site")

        if (sameOrigin) {
            segReqBuilder.header("Referer", session.config.playUrl)
            segReqBuilder.header("Cookie", auth.cookieHeader)
        } else {
            // Match web player's crossOrigin="anonymous" + Referrer-Policy: strict-origin-when-cross-origin:
            // never leak ymvid.com cookies or full play path to v.acvid.top.
            segReqBuilder.removeHeader("Referer")
            segReqBuilder.header("Origin", origin)
            segReqBuilder.header("Referer", "$origin/")
        }

        val response = chain.proceed(segReqBuilder.build())
        if (!session.terminated && activeSession === session) {
            session.lastSegmentActivityAtMs = System.currentTimeMillis()
        }
        return response
    }

    private fun handleManifestIntercept(
        originalRequest: Request,
        token: String,
    ): Response {
        val session = lookupSession(token)
            ?: return syntheticResponse(originalRequest, 404, "Not Found", ByteArray(0), "text/plain")

        activateSession(session)

        var rateLimitedDuringFetch = false
        val result: Response = synchronized(session.playlistLock) {
            val cached = session.cachedPlaylistBytes
            if (cached != null) {
                return@synchronized syntheticResponse(
                    originalRequest,
                    200,
                    "OK",
                    cached,
                    session.cachedPlaylistContentType,
                )
            }

            if (session.config.isRateLimited()) {
                return@synchronized syntheticResponse(originalRequest, 429, "Too Many Requests", ByteArray(0), "text/plain")
            }

            var encryptedPlayUrl = session.config.encryptedPlayUrl
            var secureKey = session.config.preResolvedSessionId ?: fetchSecureKey(session).also {
                if (it == null && session.terminated) rateLimitedDuringFetch = true
            }
            if (secureKey.isNullOrBlank()) {
                return@synchronized syntheticResponse(
                    originalRequest,
                    if (session.terminated) 429 else 502,
                    "Secure Key Error",
                    ByteArray(0),
                    "text/plain",
                )
            }

            var playlistUrl = session.resolvedPlaylistUrl ?: YmvidParser.buildStreamUrl(
                encryptedPlayUrl = encryptedPlayUrl,
                secureKey = secureKey,
                videoId = session.config.videoId,
                baseUrl = session.config.mainUrl,
            )
            if (playlistUrl.isNullOrBlank()) {
                return@synchronized syntheticResponse(originalRequest, 502, "Invalid Playlist URL", ByteArray(0), "text/plain")
            }

            var (statusCode, contentType, bodyText) = executePlaylistFetch(session, playlistUrl)
            if (session.terminated) {
                rateLimitedDuringFetch = true
            }

            // If /allocate/playlist/ fails or returns non-M3U8 (e.g. 403/401/404 or JSON error
            // due to a stale cached encryptedPlayUrl or secure_key), refresh once and retry.
            val looksLikeM3u8 = statusCode in 200..299 && bodyText.trimStart().startsWith("#EXTM3U")
            if (!looksLikeM3u8 && statusCode != 429 && statusCode != 503 && !session.terminated) {
                val refreshedEncrypted = runCatching {
                    session.config.refreshEncryptedPlayUrl?.invoke()
                }.getOrNull()
                if (!refreshedEncrypted.isNullOrBlank()) {
                    encryptedPlayUrl = refreshedEncrypted
                }
                val freshKey = fetchSecureKey(session)
                if (freshKey == null && session.terminated) {
                    rateLimitedDuringFetch = true
                } else if (!freshKey.isNullOrBlank()) {
                    val freshUrl = YmvidParser.buildStreamUrl(
                        encryptedPlayUrl = encryptedPlayUrl,
                        secureKey = freshKey,
                        videoId = session.config.videoId,
                        baseUrl = session.config.mainUrl,
                    )
                    if (!freshUrl.isNullOrBlank()) {
                        secureKey = freshKey
                        playlistUrl = freshUrl
                        val retry = executePlaylistFetch(session, freshUrl)
                        statusCode = retry.first
                        contentType = retry.second
                        bodyText = retry.third
                        if (session.terminated) rateLimitedDuringFetch = true
                    }
                }
            }

            if (session.terminated) {
                return@synchronized syntheticResponse(
                    originalRequest,
                    statusCode.coerceAtLeast(429),
                    "Service Unavailable",
                    ByteArray(0),
                    "text/plain",
                )
            }
            if (statusCode !in 200..299 || bodyText.isBlank()) {
                return@synchronized syntheticResponse(
                    originalRequest,
                    if (statusCode in 200..299) 502 else statusCode,
                    "Playlist Error",
                    ByteArray(0),
                    "text/plain",
                )
            }

            // Normalize any relative segment/key URIs against the real playlistUrl so ExoPlayer
            // never resolves them against our virtual /_ymvid_lazy/<token>.m3u8 URL.
            val (normalizedPlaylist, durationMap) = normalizeM3u8AndDurations(bodyText, playlistUrl)
            session.resolvedSessionId = secureKey
            session.resolvedPlaylistUrl = playlistUrl
            session.segmentDurationsByUrl = durationMap
            val bytes = normalizedPlaylist.toByteArray(StandardCharsets.UTF_8)
            session.cachedPlaylistBytes = bytes
            session.cachedPlaylistContentType = contentType.ifBlank { "application/vnd.apple.mpegurl; charset=utf-8" }

            syntheticResponse(originalRequest, 200, "OK", bytes, session.cachedPlaylistContentType)
        }

        // Notify rate-limit callback strictly outside playlistLock to avoid lock-order inversion
        if (rateLimitedDuringFetch) {
            session.config.onRateLimited()
        }
        return result
    }

    private fun fetchSecureKey(session: PlaybackSession): String? {
        val auth = session.config.resolveCurrentAuth() ?: session.config.initialAuth
        val request = Request.Builder()
            .url("${session.config.mainUrl}/allocate/secure_key")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .get()
            .header("User-Agent", auth.userAgent)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("Accept-Language", "zh-HK,zh;q=0.9,en;q=0.8")
            .header("X-Client-Type", "web")
            .header("Browser-Code", auth.browserCode)
            .header("Referer", session.config.playUrl)
            .header("Cookie", auth.cookieHeader)
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .build()

        return try {
            httpClientProvider().newCall(request).execute().use { resp ->
                val setCookies = YmvidParser.parseSetCookieHeaders(resp.headers("Set-Cookie"))
                if (setCookies.isNotEmpty()) {
                    session.config.onCookiesUpdated(setCookies)
                }
                val bodyText = resp.body.string()
                if (YmvidParser.isMaintenanceOrRateLimited(resp.code, bodyText)) {
                    session.terminated = true
                    return null
                }
                if (!resp.isSuccessful) return null
                YmvidParser.parseSecureKeyResponse(bodyText)
            }
        } catch (e: Exception) {
            logError(e)
            null
        }
    }

    private fun executePlaylistFetch(
        session: PlaybackSession,
        playlistUrl: String,
    ): Triple<Int, String, String> {
        val auth = session.config.resolveCurrentAuth() ?: session.config.initialAuth
        val realReq = Request.Builder()
            .url(playlistUrl)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .get()
            .header("User-Agent", auth.userAgent)
            .header("Accept", "*/*")
            .header("Accept-Language", "zh-HK,zh;q=0.9,en;q=0.8")
            .header("Referer", session.config.playUrl)
            .header("Cookie", auth.cookieHeader)
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .build()

        return try {
            httpClientProvider().newCall(realReq).execute().use { resp ->
                val setCookies = YmvidParser.parseSetCookieHeaders(resp.headers("Set-Cookie"))
                if (setCookies.isNotEmpty()) {
                    session.config.onCookiesUpdated(setCookies)
                }
                val contentType = resp.header("Content-Type") ?: "application/vnd.apple.mpegurl; charset=utf-8"
                val bodyText = resp.body.string()
                if (YmvidParser.isMaintenanceOrRateLimited(resp.code, bodyText)) {
                    session.terminated = true
                }
                Triple(resp.code, contentType, bodyText)
            }
        } catch (e: Exception) {
            logError(e)
            Triple(502, "text/plain", "")
        }
    }

    private fun isHeartbeatLoopRunning(session: PlaybackSession): Boolean {
        val future = session.heartbeatFuture ?: return false
        return !future.isCancelled && !future.isDone
    }

    private fun onSegmentActivity(session: PlaybackSession, segmentDurationMs: Long) {
        val now = System.currentTimeMillis()
        val thresholdMs = effectiveIdleThresholdMs(session)
        val loopRunning = isHeartbeatLoopRunning(session)
        val needsStartOrResume = !session.active || !loopRunning || (now - session.lastSegmentActivityAtMs) > thresholdMs

        session.lastSegmentActivityAtMs = now
        if (segmentDurationMs > 0L) {
            session.lastSegmentDurationMs = segmentDurationMs
        }

        if (needsStartOrResume && !session.terminated && activeSession === session) {
            session.active = true
            session.consecutiveFailures = 0
            when (sendOneHeartbeat(session)) {
                HeartbeatOutcome.CONTINUE -> {
                    if (!session.terminated && activeSession === session) {
                        ensureHeartbeatLoop(session)
                    }
                }
                HeartbeatOutcome.PAUSE_TRANSIENT,
                HeartbeatOutcome.DEACTIVATED -> {
                    session.active = false
                }
                HeartbeatOutcome.STOP_FATAL -> {
                    session.terminated = true
                    session.active = false
                }
            }
        }
    }

    private fun effectiveIdleThresholdMs(session: PlaybackSession): Long {
        return maxOf(idlePauseThresholdMs, session.lastSegmentDurationMs * 2L)
    }

    private fun ensureHeartbeatLoop(session: PlaybackSession) {
        synchronized(session.heartbeatStateLock) {
            if (session.terminated || activeSession !== session) return
            if (isHeartbeatLoopRunning(session)) return
            val futureRef = AtomicReference<ScheduledFuture<*>?>(null)
            val future = heartbeatExecutor.scheduleWithFixedDelay(
                {
                    if (session.terminated || activeSession !== session) {
                        stopHeartbeatFuture(session, futureRef)
                        return@scheduleWithFixedDelay
                    }

                    val idleMs = System.currentTimeMillis() - session.lastSegmentActivityAtMs
                    if (idleMs > effectiveIdleThresholdMs(session)) {
                        session.active = false
                        stopHeartbeatFuture(session, futureRef)
                        return@scheduleWithFixedDelay
                    }

                    when (sendOneHeartbeat(session)) {
                        HeartbeatOutcome.CONTINUE -> Unit
                        HeartbeatOutcome.PAUSE_TRANSIENT -> {
                            session.consecutiveFailures = 0
                            session.active = false
                            stopHeartbeatFuture(session, futureRef)
                        }
                        HeartbeatOutcome.DEACTIVATED -> {
                            session.active = false
                            stopHeartbeatFuture(session, futureRef)
                        }
                        HeartbeatOutcome.STOP_FATAL -> {
                            session.terminated = true
                            session.active = false
                            stopHeartbeatFuture(session, futureRef)
                        }
                    }
                },
                heartbeatIntervalMs,
                heartbeatIntervalMs,
                TimeUnit.MILLISECONDS,
            )
            futureRef.set(future)
            session.heartbeatFuture = future
        }
    }

    private fun stopHeartbeatFuture(
        session: PlaybackSession,
        futureRef: AtomicReference<ScheduledFuture<*>?>,
    ) {
        val self = synchronized(session.heartbeatStateLock) {
            val f = futureRef.get()
            if (f != null && session.heartbeatFuture === f) {
                session.heartbeatFuture = null
            }
            f
        }
        self?.cancel(false)
    }

    private fun sendOneHeartbeat(session: PlaybackSession): HeartbeatOutcome {
        var notifyRateLimited = false
        val outcome = session.heartbeatSendLock.withLock {
            if (session.terminated) return@withLock HeartbeatOutcome.STOP_FATAL
            if (activeSession !== session) return@withLock HeartbeatOutcome.DEACTIVATED
            if (session.config.isRateLimited()) return@withLock HeartbeatOutcome.STOP_FATAL

            val sessionId = session.resolvedSessionId ?: return@withLock HeartbeatOutcome.STOP_FATAL

            val now = System.currentTimeMillis()
            if (now - session.lastHeartbeatAtMs < minHeartbeatSpacingMs) {
                return@withLock HeartbeatOutcome.CONTINUE
            }

            val currentAuth = session.config.resolveCurrentAuth() ?: return@withLock HeartbeatOutcome.STOP_FATAL
            if (session.config.initialAuth.isLoggedIn && !currentAuth.isLoggedIn) {
                return@withLock HeartbeatOutcome.STOP_FATAL
            }

            session.lastHeartbeatAtMs = now
            val jsonPayload = YmvidParser.buildCheckPlayStatusJson(
                videoId = session.config.videoId,
                seriesId = session.config.seriesId,
                sessionId = sessionId,
            )
            val origin = extractOrigin(session.config.mainUrl)
            val request = Request.Builder()
                .url("${session.config.mainUrl}/video/check_play_status")
                .cacheControl(CacheControl.FORCE_NETWORK)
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

            val call = httpClientProvider().newCall(request)
            session.inFlightHeartbeatCall.set(call)
            val response = try {
                call.execute()
            } catch (_: Exception) {
                if (session.terminated) return@withLock HeartbeatOutcome.STOP_FATAL
                if (activeSession !== session) return@withLock HeartbeatOutcome.DEACTIVATED
                session.consecutiveFailures++
                return@withLock if (session.consecutiveFailures < maxConsecutiveFailures) {
                    HeartbeatOutcome.CONTINUE
                } else {
                    HeartbeatOutcome.PAUSE_TRANSIENT
                }
            } finally {
                session.inFlightHeartbeatCall.compareAndSet(call, null)
            }

            response.use { resp ->
                val setCookies = YmvidParser.parseSetCookieHeaders(resp.headers("Set-Cookie"))
                if (setCookies.isNotEmpty()) {
                    session.config.onCookiesUpdated(setCookies)
                }
                val bodyText = try {
                    resp.body.string()
                } catch (_: Exception) {
                    if (session.terminated) return@withLock HeartbeatOutcome.STOP_FATAL
                    if (activeSession !== session) return@withLock HeartbeatOutcome.DEACTIVATED
                    session.consecutiveFailures++
                    return@withLock if (session.consecutiveFailures < maxConsecutiveFailures) {
                        HeartbeatOutcome.CONTINUE
                    } else {
                        HeartbeatOutcome.PAUSE_TRANSIENT
                    }
                }
                if (resp.code == 401 || resp.code == 403 ||
                    YmvidParser.isMaintenanceOrRateLimited(resp.code, bodyText)
                ) {
                    if (resp.code == 429 || resp.code == 503 ||
                        YmvidParser.isMaintenanceOrRateLimited(resp.code, bodyText)
                    ) {
                        notifyRateLimited = true
                    }
                    return@withLock HeartbeatOutcome.STOP_FATAL
                }

                if (resp.code !in 200..299) {
                    session.consecutiveFailures++
                    return@withLock if (session.consecutiveFailures < maxConsecutiveFailures) {
                        HeartbeatOutcome.CONTINUE
                    } else {
                        HeartbeatOutcome.PAUSE_TRANSIENT
                    }
                }

                when (YmvidParser.parseCheckPlayStatus(bodyText)) {
                    YmvidParser.PlayStatusResult.LOGGED_IN -> {
                        session.consecutiveFailures = 0
                        session.consecutiveGuestResponses = 0
                        HeartbeatOutcome.CONTINUE
                    }
                    YmvidParser.PlayStatusResult.GUEST -> {
                        session.consecutiveFailures = 0
                        if (session.config.initialAuth.isLoggedIn) {
                            session.consecutiveGuestResponses++
                            if (session.consecutiveGuestResponses < maxConsecutiveGuestResponses) {
                                HeartbeatOutcome.CONTINUE
                            } else {
                                HeartbeatOutcome.STOP_FATAL
                            }
                        } else {
                            HeartbeatOutcome.CONTINUE
                        }
                    }
                    YmvidParser.PlayStatusResult.ERROR -> {
                        session.consecutiveFailures++
                        if (session.consecutiveFailures < maxConsecutiveFailures) {
                            HeartbeatOutcome.CONTINUE
                        } else {
                            HeartbeatOutcome.PAUSE_TRANSIENT
                        }
                    }
                }
            }
        }
        if (notifyRateLimited) {
            session.config.onRateLimited()
        }
        return outcome
    }

    private fun normalizeM3u8AndDurations(
        m3u8Text: String,
        baseUrl: String,
    ): Pair<String, Map<String, Long>> {
        val segmentUrls = mutableListOf<String>()
        val segmentDurations = mutableListOf<Long>()
        val auxiliaryUrls = mutableListOf<String>()

        // Pass 1: resolve all segment & auxiliary URIs against the real playlistUrl
        val resolvedPass = YmvidParser.rewriteM3u8ForProxy(
            m3u8Text = m3u8Text,
            baseUrl = baseUrl,
            segmentProxyUrl = { "" },
            auxiliaryProxyUrl = { "" },
        )
        segmentUrls.addAll(resolvedPass.segmentUrls)
        segmentDurations.addAll(resolvedPass.segmentDurationsMs)
        auxiliaryUrls.addAll(resolvedPass.auxiliaryUrls)

        // Pass 2: emit playlist with absolute resolved URLs
        val absolutized = YmvidParser.rewriteM3u8ForProxy(
            m3u8Text = m3u8Text,
            baseUrl = baseUrl,
            segmentProxyUrl = { idx -> segmentUrls[idx] },
            auxiliaryProxyUrl = { idx -> auxiliaryUrls[idx] },
        )
        val map = HashMap<String, Long>(segmentUrls.size)
        for (i in segmentUrls.indices) {
            map[segmentUrls[i]] = segmentDurations.getOrElse(i) { 0L }
        }
        return absolutized.playlistText to map
    }

    private fun syntheticResponse(
        request: Request,
        code: Int,
        message: String,
        bodyBytes: ByteArray,
        contentType: String,
    ): Response {
        val safeMediaType = contentType.toMediaTypeOrNull()
            ?: "application/vnd.apple.mpegurl; charset=utf-8".toMediaType()
        val responseBytes = if (request.method.equals("HEAD", ignoreCase = true)) ByteArray(0) else bodyBytes
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(message)
            .header("Content-Type", safeMediaType.toString())
            .header("Content-Length", bodyBytes.size.toString())
            .header("Cache-Control", "no-store")
            .body(responseBytes.toResponseBody(safeMediaType))
            .build()
    }

    private fun isSubtitleUrl(url: String): Boolean {
        val lower = url.substringBefore('?').lowercase(Locale.ROOT)
        return lower.endsWith(".vtt") ||
            lower.endsWith(".srt") ||
            lower.endsWith(".ass") ||
            lower.endsWith(".ssa") ||
            lower.contains("/subtitles/")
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

    companion object {
        // Matches official web client (detail-play.js: setInterval(..., 5 * 1000) & throttle 1000ms)
        const val HEARTBEAT_INTERVAL_MS = 5_000L
        const val MIN_HEARTBEAT_SPACING_MS = 1_000L
        // 60s covers CloudStream's 50s ExoPlayer DefaultLoadControl buffer without false pauses
        const val IDLE_PAUSE_THRESHOLD_MS = 60_000L
        const val MAX_CONSECUTIVE_HEARTBEAT_FAILURES = 3
        const val MAX_CONSECUTIVE_GUEST_RESPONSES = 2

        const val LAZY_MANIFEST_PREFIX = "/allocate/playlist/_ymvid_lazy/"
        private const val MAX_PREPARED_SESSIONS = 16

        val shared: YmvidPlaybackController by lazy { YmvidPlaybackController() }
    }
}
