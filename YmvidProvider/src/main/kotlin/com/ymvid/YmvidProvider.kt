package com.ymvid

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.ShowStatus
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDubStatus
import com.lagradost.cloudstream3.addEpisodes
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.nicehttp.NiceResponse
import com.ymvid.settings.Settings
import com.ymvid.settings.SettingsWebView
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Interceptor

class YmvidProvider : MainAPI() {
    override var mainUrl = YmvidParser.MAIN_URL
    override var name = "Ymvid"
    override var lang = "zh"
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
    )

    // Cantonese anime categories from https://www.ymvid.com/list/1/c1-s0-v0-l0-t0-y0/time_desc
    override val mainPage = mainPageOf(
        "c1-s0-v0-l0-t0-y0/time_desc" to "最近更新",
        "c1-s1-v1-l0-t0-y0/time_desc" to "連載中動畫",
        "c1-s2-v1-l0-t0-y0/time_desc" to "已完結動畫",
        "c1-s2-v2-l0-t0-y0/time_desc" to "劇場版",
    )

    private data class SessionConfig(
        val browserCode: String,
        val userAgent: String,
        val cookies: Map<String, String>,
        val cookieHeader: String,
        val isLoggedIn: Boolean,
        val authToken: String?,
    ) {
        fun toPlaybackAuth(): YmvidPlaybackController.SessionAuth = YmvidPlaybackController.SessionAuth(
            userAgent = userAgent,
            cookieHeader = cookieHeader,
            browserCode = browserCode,
            isLoggedIn = isLoggedIn,
            authToken = authToken,
        )
    }

    private data class CachedEntry<T>(
        val value: T,
        val expiresAtMs: Long,
    )

    internal companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        // Matches official web client (detail-play.js: setInterval(..., 5 * 1000))
        const val HEARTBEAT_INTERVAL_MS = YmvidPlaybackController.HEARTBEAT_INTERVAL_MS

        const val MIN_PAGE_REQUEST_INTERVAL_MS = 350L
        const val LISTING_CACHE_TTL_MS = 2L * 60L * 1000L // 2 min
        const val PLAY_PAGE_CACHE_TTL_MS = 20L * 60L * 1000L // 20 min
        const val RATE_LIMIT_COOLDOWN_MS = 30_000L
        const val MAX_CACHE_ENTRIES = 24

        private val cookieLock = Any()
        private val cacheLock = Any()
        private val pageRequestMutex = Mutex()

        @Volatile
        private var lastPageRequestAtMs: Long = 0L

        @Volatile
        private var rateLimitedUntilMs: Long = 0L

        private val listingCache = LinkedHashMap<String, CachedEntry<YmvidParser.ListingPage>>(16, 0.75f, true)
        private val playPageCache = LinkedHashMap<String, CachedEntry<YmvidParser.PlayPageData>>(16, 0.75f, true)

        fun stopPlayStatusHeartbeat() {
            YmvidPlaybackController.shared.stopActiveSession()
        }

        fun onSessionChanged() {
            stopPlayStatusHeartbeat()
            synchronized(cacheLock) {
                listingCache.clear()
                playPageCache.clear()
            }
            rateLimitedUntilMs = 0L
        }
    }

    private fun buildSessionConfig(): SessionConfig = synchronized(cookieLock) {
        val rawSavedCookie = if (Settings.accountCookiesEnabled()) {
            Settings.getSavedCookies()
        } else {
            null
        }
        val persistedBrowserCode = Settings.getBrowserCode()
        val existingInCookie = YmvidParser.extractBrowserCode(rawSavedCookie)

        val stableBrowserCode = when {
            !existingInCookie.isNullOrBlank() -> {
                if (existingInCookie != persistedBrowserCode) {
                    Settings.saveBrowserCode(existingInCookie)
                }
                existingInCookie
            }
            !persistedBrowserCode.isNullOrBlank() -> persistedBrowserCode
            else -> YmvidParser.generateBrowserCode().also { Settings.saveBrowserCode(it) }
        }

        // If account cookies were saved without browser-code-v1, persist the stable code
        // into the saved cookies so every request stays bound to one browser fingerprint.
        val normalizedSavedCookie = if (!rawSavedCookie.isNullOrBlank() && existingInCookie.isNullOrBlank()) {
            YmvidParser.ensureBrowserCodeCookie(rawSavedCookie, stableBrowserCode).also {
                Settings.saveCookies(it)
            }
        } else {
            rawSavedCookie
        }

        val (browserCode, cookies) = YmvidParser.resolveSessionCookies(normalizedSavedCookie) {
            stableBrowserCode
        }
        val authToken = cookies.entries
            .firstOrNull { it.key.equals("X-AUTH-TOKEN", ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
        val userAgent = if (!normalizedSavedCookie.isNullOrBlank()) {
            Settings.getSavedUserAgent() ?: SettingsWebView.LOGIN_USER_AGENT
        } else {
            DEFAULT_USER_AGENT
        }
        SessionConfig(
            browserCode = browserCode,
            userAgent = userAgent,
            cookies = cookies,
            cookieHeader = YmvidParser.formatCookieHeader(cookies),
            isLoggedIn = authToken != null,
            authToken = authToken,
        )
    }

    private fun buildPageHeaders(
        session: SessionConfig,
        referer: String = "$mainUrl/",
    ): Map<String, String> = mapOf(
        "User-Agent" to session.userAgent,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "zh-HK,zh;q=0.9,en;q=0.8",
        "Referer" to referer,
        "Cookie" to session.cookieHeader,
        "Sec-Fetch-Dest" to "document",
        "Sec-Fetch-Mode" to "navigate",
        "Sec-Fetch-Site" to if (referer.startsWith(mainUrl)) "same-origin" else "none",
        "Upgrade-Insecure-Requests" to "1",
    )

    private fun buildApiHeaders(
        session: SessionConfig,
        referer: String,
    ): Map<String, String> = mapOf(
        "User-Agent" to session.userAgent,
        "Accept" to "application/json, text/javascript, */*; q=0.01",
        "Accept-Language" to "zh-HK,zh;q=0.9,en;q=0.8",
        "X-Client-Type" to "web",
        "Browser-Code" to session.browserCode,
        "Referer" to referer,
        "Cookie" to session.cookieHeader,
        "Sec-Fetch-Dest" to "empty",
        "Sec-Fetch-Mode" to "cors",
        "Sec-Fetch-Site" to "same-origin",
    )

    private fun persistUpdatedCookieMap(responseCookies: Map<String, String>) {
        if (!Settings.accountCookiesEnabled() || responseCookies.isEmpty()) return
        synchronized(cookieLock) {
            // Always merge against the latest saved cookies to avoid clobbering concurrent updates
            val latestSaved = Settings.getSavedCookies() ?: return
            val updated = YmvidParser.mergeUpdatedSessionCookies(latestSaved, responseCookies)
            if (!updated.isNullOrBlank()) {
                Settings.saveCookies(updated)
                YmvidParser.extractBrowserCode(updated)?.let { Settings.saveBrowserCode(it) }
            }
        }
    }

    private fun persistUpdatedCookies(response: NiceResponse) {
        persistUpdatedCookieMap(response.cookies)
    }

    private fun onRateLimited() {
        stopPlayStatusHeartbeat()
        rateLimitedUntilMs = System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS
    }

    private fun checkRateLimitCooldown() {
        val remainingMs = rateLimitedUntilMs - System.currentTimeMillis()
        if (remainingMs > 0L) {
            val secs = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
            throw ErrorLoadingException("Ymvid 暫時限流或維護中，請於 $secs 秒後再試")
        }
    }

    private suspend fun pacePageRequest() {
        pageRequestMutex.withLock {
            val now = System.currentTimeMillis()
            val elapsed = now - lastPageRequestAtMs
            if (elapsed in 0 until MIN_PAGE_REQUEST_INTERVAL_MS) {
                delay(MIN_PAGE_REQUEST_INTERVAL_MS - elapsed)
            }
            lastPageRequestAtMs = System.currentTimeMillis()
        }
    }

    private suspend fun ymvidGet(
        url: String,
        referer: String = "$mainUrl/",
        session: SessionConfig = buildSessionConfig(),
    ): NiceResponse {
        checkRateLimitCooldown()
        pacePageRequest()
        // cacheTime = 0 ensures stale unauthenticated 302 -> /login redirects on page 5+
        // are never served from OkHttp's HTTP cache after the user signs in.
        val response = app.get(
            url,
            headers = buildPageHeaders(session, referer),
            cacheTime = 0,
        )
        persistUpdatedCookies(response)
        if (YmvidParser.isMaintenanceOrRateLimited(response.code, response.text)) {
            onRateLimited()
            throw ErrorLoadingException("Ymvid 暫時限流或維護中 (HTTP ${response.code})，請稍後再試")
        }
        return response
    }

    private fun <T> getCached(
        cache: LinkedHashMap<String, CachedEntry<T>>,
        key: String,
    ): T? = synchronized(cacheLock) {
        val entry = cache[key] ?: return null
        if (System.currentTimeMillis() > entry.expiresAtMs) {
            cache.remove(key)
            return null
        }
        entry.value
    }

    private fun <T> putCached(
        cache: LinkedHashMap<String, CachedEntry<T>>,
        key: String,
        value: T,
        ttlMs: Long,
    ) = synchronized(cacheLock) {
        cache[key] = CachedEntry(value, System.currentTimeMillis() + ttlMs)
        while (cache.size > MAX_CACHE_ENTRIES) {
            val eldestKey = cache.keys.firstOrNull() ?: break
            cache.remove(eldestKey)
        }
    }

    private fun YmvidParser.ListingItem.toSearchResponse(
        categoryPath: String = "",
    ): SearchResponse {
        val isMovie = YmvidParser.isMovieListing(this, categoryPath)
        val tvType = if (isMovie) TvType.AnimeMovie else TvType.Anime
        val epCount = if (isMovie) null else YmvidParser.extractEpisodeCount(tips)
        return newAnimeSearchResponse(title, url, tvType, fix = false) {
            this.posterUrl = this@toSearchResponse.posterUrl
            addDubStatus(isDub = true, episodes = epCount)
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest,
    ): HomePageResponse {
        val url = YmvidParser.buildListingUrl(request.data, page)
        val session = buildSessionConfig()
        val cacheKey = "$url|${session.cookieHeader.hashCode()}"

        val parsed = getCached(listingCache, cacheKey) ?: run {
            val referer = if (page > 1) {
                YmvidParser.buildListingUrl(request.data, page - 1)
            } else {
                "$mainUrl/"
            }
            val response = ymvidGet(url, referer = referer, session = session)
            if (response.url.contains("/login", ignoreCase = true)) {
                throw ErrorLoadingException("第 $page 頁需要登入帳號，請在 Ymvid 設定中登入後重試")
            }
            val fresh = YmvidParser.parseListingPage(response.text)
            if (fresh.items.isNotEmpty()) {
                putCached(listingCache, cacheKey, fresh, LISTING_CACHE_TTL_MS)
            }
            fresh
        }

        val items = parsed.items.map { it.toSearchResponse(request.data) }
        return newHomePageResponse(
            HomePageList(request.name, items, isHorizontalImages = false),
            hasNext = parsed.hasNext && items.isNotEmpty(),
        )
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return newSearchResponseList(emptyList(), hasNext = false)
        val url = YmvidParser.buildSearchUrl(trimmed, page)
        val response = runCatching {
            ymvidGet(url)
        }.getOrNull() ?: return newSearchResponseList(emptyList(), hasNext = false)

        if (response.code >= 400 || response.url.contains("/login", ignoreCase = true)) {
            return newSearchResponseList(emptyList(), hasNext = false)
        }
        val parsed = YmvidParser.parseSearchPage(response.text)
        val items = parsed.items.map { it.toSearchResponse() }
        return newSearchResponseList(items, hasNext = parsed.hasNext && items.isNotEmpty())
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor? {
        return YmvidPlaybackController.shared.createInterceptor(extractorLink.url)
    }

    override suspend fun load(url: String): LoadResponse {
        val resolvedUrl = YmvidParser.resolveUrl(url)
        // Exiting a player and opening a different anime's page should immediately stop any
        // lingering heartbeat from the previous anime before loading the new one.
        YmvidPlaybackController.shared.stopIfDifferentVideo(YmvidParser.extractVideoId(resolvedUrl))

        val session = buildSessionConfig()
        val html = ymvidGet(resolvedUrl, session = session).text
        val detail = YmvidParser.parsePlayPage(html, resolvedUrl)
        if (detail.title.isBlank()) {
            throw ErrorLoadingException("無法載入動畫資訊: $resolvedUrl")
        }
        if (detail.episodes.isEmpty()) {
            throw ErrorLoadingException("找不到可用集數: ${detail.title}")
        }

        // Cache PlayPageData so loadLinks() can reuse data-play-url without re-fetching HTML,
        // matching the official web client's client-side switchSeries() behavior.
        if (detail.videoId.isNotEmpty()) {
            val cacheKey = "${detail.videoId}|${session.cookieHeader.hashCode()}"
            putCached(playPageCache, cacheKey, detail, PLAY_PAGE_CACHE_TTL_MS)
        }

        val tags = detail.tags.takeIf { it.isNotEmpty() }
        val plotParts = buildList {
            if (!detail.plot.isNullOrBlank()) add(detail.plot)
            if (detail.status.isNotBlank()) add("狀態：${detail.status}")
            if (!tags.isNullOrEmpty()) add("類型：${tags.joinToString(" / ")}")
        }
        val plotText = plotParts.joinToString("\n").ifBlank { null }

        val recommendations = detail.recommendations.map { it.toSearchResponse() }

        if (YmvidParser.isMovieContent(detail)) {
            val movieEp = detail.episodes.first()
            return newMovieLoadResponse(
                name = detail.title,
                url = detail.url,
                type = TvType.AnimeMovie,
                dataUrl = movieEp.playUrl,
            ) {
                this.posterUrl = detail.posterUrl
                this.backgroundPosterUrl = detail.posterUrl
                this.year = detail.year
                this.plot = plotText
                this.tags = tags
                this.recommendations = recommendations
            }
        }

        val episodes = detail.episodes.map { ep ->
            newEpisode(ep.playUrl) {
                this.name = ep.displayName
                this.episode = ep.episodeNumber
                this.posterUrl = detail.posterUrl
            }
        }

        val showStatus = when {
            detail.status.contains("完结") || detail.status.contains("完結") -> ShowStatus.Completed
            detail.status.contains("连载") || detail.status.contains("連載") -> ShowStatus.Ongoing
            else -> null
        }

        return newAnimeLoadResponse(
            name = detail.title,
            url = detail.url,
            type = TvType.Anime,
        ) {
            this.posterUrl = detail.posterUrl
            this.backgroundPosterUrl = detail.posterUrl
            this.year = detail.year
            this.plot = plotText
            this.tags = tags
            this.showStatus = showStatus
            this.recommendations = recommendations
            addEpisodes(DubStatus.Dubbed, episodes)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val playUrl = YmvidParser.resolveUrl(data)
        if (playUrl.isBlank()) return false
        if (System.currentTimeMillis() < rateLimitedUntilMs) return false

        val session = buildSessionConfig()
        val urlVideoId = YmvidParser.extractVideoId(playUrl)
        val urlSeriesId = YmvidParser.extractSeriesId(playUrl)

        val cachedDetail = urlVideoId?.let { vid ->
            getCached(playPageCache, "$vid|${session.cookieHeader.hashCode()}")
        }?.takeIf { cached ->
            val targetSid = urlSeriesId ?: cached.activeSeriesId
            cached.episodes.any { it.seriesId == targetSid && it.encryptedPlayUrl.isNotBlank() }
        }

        val detail = cachedDetail ?: run {
            val playHtml = runCatching {
                ymvidGet(playUrl, session = session).text
            }.getOrNull() ?: return false
            YmvidParser.parsePlayPage(playHtml, playUrl).also { parsed ->
                if (parsed.videoId.isNotEmpty() && parsed.episodes.isNotEmpty()) {
                    putCached(
                        playPageCache,
                        "${parsed.videoId}|${session.cookieHeader.hashCode()}",
                        parsed,
                        PLAY_PAGE_CACHE_TTL_MS,
                    )
                }
            }
        }

        val targetSeriesId = urlSeriesId ?: detail.activeSeriesId
        val episode = detail.episodes.firstOrNull {
            it.seriesId == targetSeriesId && it.encryptedPlayUrl.isNotBlank()
        } ?: detail.episodes.firstOrNull {
            it.encryptedPlayUrl.isNotBlank()
        } ?: return false

        val videoId = detail.videoId.ifEmpty { urlVideoId.orEmpty() }
        if (videoId.isEmpty()) return false

        // Refresh session after any cookie updates during play page fetch
        val activeSession = buildSessionConfig()
        val apiHeaders = buildApiHeaders(activeSession, referer = playUrl)

        // Load external subtitles if available
        runCatching {
            val subResp = app.get(
                "$mainUrl/allocate/subtitle_list/${episode.seriesId}",
                headers = apiHeaders,
                cacheTime = 0,
            )
            persistUpdatedCookies(subResp)
            for (sub in YmvidParser.parseSubtitleListResponse(subResp.text)) {
                subtitleCallback(
                    newSubtitleFile(
                        lang = sub.name,
                        url = sub.url,
                    )
                )
            }
        }

        val playbackSession = buildSessionConfig()

        // For local playback, use CloudStream's native OkHttpDataSource + getVideoInterceptor so:
        // 1. No loopback ServerSocket or Cronet connection-pool issues when switching streams.
        // 2. Preloading the next episode at 80% does NOT cancel the currently playing episode.
        // 3. /allocate/secure_key is fetched lazily when ExoPlayer actually opens this episode's
        //    manifest (never stale from preloading), and 403 refreshes the play URL automatically.
        // 4. /video/check_play_status runs at 5s intervals ONLY while ExoPlayer is actively
        //    fetching .ts segments (automatically pauses on pause/stop/cancel/end with no
        //    hardcoded duration cap, and resumes immediately on unpause).
        // 5. ymvid cookies are sent ONLY to www.ymvid.com and never leaked to v.acvid.top.
        if (!isCasting) {
            val lazyManifestUrl = YmvidPlaybackController.shared.prepareSession(
                YmvidPlaybackController.PlaybackConfig(
                    mainUrl = mainUrl,
                    playUrl = playUrl,
                    videoId = videoId,
                    seriesId = episode.seriesId,
                    encryptedPlayUrl = episode.encryptedPlayUrl,
                    initialAuth = playbackSession.toPlaybackAuth(),
                    resolveCurrentAuth = { buildSessionConfig().toPlaybackAuth() },
                    refreshEncryptedPlayUrl = {
                        fetchFreshEncryptedPlayUrl(playUrl, episode.seriesId)
                    },
                    isRateLimited = { System.currentTimeMillis() < rateLimitedUntilMs },
                    onCookiesUpdated = { cookies -> persistUpdatedCookieMap(cookies) },
                    onRateLimited = { onRateLimited() },
                )
            )

            return try {
                callback(
                    newExtractorLink(
                        source = this.name,
                        name = "$name HLS",
                        url = lazyManifestUrl,
                        type = ExtractorLinkType.M3U8,
                    ) {
                        this.quality = Qualities.Unknown.value
                    }
                )
                true
            } catch (e: Exception) {
                logError(e)
                false
            }
        }

        // Casting fallback (or if loopback proxy failed to bind): resolve secure_key directly.
        val secureKeyResp = runCatching {
            app.get(
                "$mainUrl/allocate/secure_key",
                headers = apiHeaders,
                cacheTime = 0,
            )
        }.getOrNull() ?: return false
        persistUpdatedCookies(secureKeyResp)
        if (YmvidParser.isMaintenanceOrRateLimited(secureKeyResp.code, secureKeyResp.text)) {
            onRateLimited()
            return false
        }
        val secureKey = YmvidParser.parseSecureKeyResponse(secureKeyResp.text) ?: return false

        val streamUrl = YmvidParser.buildStreamUrl(
            encryptedPlayUrl = episode.encryptedPlayUrl,
            secureKey = secureKey,
            videoId = videoId,
            baseUrl = mainUrl,
        ) ?: return false

        // Do NOT pre-fetch streamUrl here: ymvid's /allocate/playlist token is single-use.
        return try {
            callback(
                newExtractorLink(
                    source = this.name,
                    name = "$name HLS",
                    url = streamUrl,
                    type = ExtractorLinkType.M3U8,
                ) {
                    this.referer = playUrl
                    this.headers = mapOf(
                        "Cookie" to playbackSession.cookieHeader,
                        "User-Agent" to playbackSession.userAgent,
                    )
                    this.quality = Qualities.Unknown.value
                }
            )
            true
        } catch (e: Exception) {
            logError(e)
            false
        }
    }

    private fun fetchFreshEncryptedPlayUrl(playUrl: String, targetSeriesId: String): String? {
        if (System.currentTimeMillis() < rateLimitedUntilMs) return null
        val session = buildSessionConfig()
        val reqBuilder = okhttp3.Request.Builder()
            .url(playUrl)
            .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
            .get()
        for ((k, v) in buildPageHeaders(session, referer = "$mainUrl/")) {
            reqBuilder.header(k, v)
        }
        return runCatching {
            app.baseClient.newCall(reqBuilder.build()).execute().use { resp ->
                val setCookies = YmvidParser.parseSetCookieHeaders(resp.headers("Set-Cookie"))
                if (setCookies.isNotEmpty()) {
                    persistUpdatedCookieMap(setCookies)
                }
                val html = resp.body.string()
                if (YmvidParser.isMaintenanceOrRateLimited(resp.code, html)) {
                    onRateLimited()
                    return null
                }
                if (!resp.isSuccessful || html.isBlank()) return null
                val parsed = YmvidParser.parsePlayPage(html, playUrl)
                if (parsed.videoId.isNotEmpty() && parsed.episodes.isNotEmpty()) {
                    putCached(
                        playPageCache,
                        "${parsed.videoId}|${session.cookieHeader.hashCode()}",
                        parsed,
                        PLAY_PAGE_CACHE_TTL_MS,
                    )
                }
                parsed.episodes.firstOrNull {
                    it.seriesId == targetSeriesId && it.encryptedPlayUrl.isNotBlank()
                }?.encryptedPlayUrl
            }
        }.getOrNull()
    }
}
