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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
        val rawSavedCookie: String?,
    )

    private companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        const val HEARTBEAT_INTERVAL_MS = 10_000L
        const val MAX_HEARTBEAT_DURATION_MS = 3L * 60L * 60L * 1000L // 3 hours max per playback
        const val MAX_CONSECUTIVE_HEARTBEAT_FAILURES = 5

        val heartbeatScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val heartbeatLock = Any()
        @Volatile
        var activeHeartbeatJob: Job? = null
    }

    private fun buildSessionConfig(): SessionConfig {
        val rawSavedCookie = if (Settings.accountCookiesEnabled()) {
            Settings.getSavedCookies()
        } else {
            null
        }
        val (browserCode, cookies) = YmvidParser.resolveSessionCookies(rawSavedCookie)
        val userAgent = if (!rawSavedCookie.isNullOrBlank()) {
            SettingsWebView.LOGIN_USER_AGENT
        } else {
            DEFAULT_USER_AGENT
        }
        return SessionConfig(
            browserCode = browserCode,
            userAgent = userAgent,
            cookies = cookies,
            cookieHeader = YmvidParser.formatCookieHeader(cookies),
            rawSavedCookie = rawSavedCookie,
        )
    }

    private fun buildPageHeaders(
        session: SessionConfig,
        referer: String = "$mainUrl/",
    ): Map<String, String> = mapOf(
        "User-Agent" to session.userAgent,
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "zh-HK,zh;q=0.9,en;q=0.8",
        "Referer" to referer,
        "Cookie" to session.cookieHeader,
    )

    private fun persistUpdatedCookies(session: SessionConfig, response: NiceResponse) {
        if (!Settings.accountCookiesEnabled() || session.rawSavedCookie.isNullOrBlank()) return
        val updated = YmvidParser.mergeUpdatedSessionCookies(session.rawSavedCookie, response.cookies)
        if (!updated.isNullOrBlank()) {
            Settings.saveCookies(updated)
        }
    }

    private suspend fun ymvidGet(
        url: String,
        referer: String = "$mainUrl/",
        session: SessionConfig = buildSessionConfig(),
    ): NiceResponse {
        // cacheTime = 0 ensures stale unauthenticated 302 -> /login redirects on page 5+
        // are never served from OkHttp's HTTP cache after the user signs in.
        val response = app.get(
            url,
            headers = buildPageHeaders(session, referer),
            cacheTime = 0,
        )
        persistUpdatedCookies(session, response)
        return response
    }

    private fun startPlayStatusHeartbeat(
        videoId: String,
        seriesId: String,
        sessionId: String,
        playUrl: String,
        session: SessionConfig,
    ) {
        val headers = mapOf(
            "User-Agent" to session.userAgent,
            "Accept" to "application/json, text/javascript, */*; q=0.01",
            "Content-Type" to "application/json;charset=UTF-8",
            "X-Client-Type" to "web",
            "Browser-Code" to session.browserCode,
            "Origin" to mainUrl,
            "Referer" to playUrl,
            "Cookie" to session.cookieHeader,
        )
        val payload = YmvidParser.buildCheckPlayStatusPayload(
            videoId = videoId,
            seriesId = seriesId,
            sessionId = sessionId,
        )

        synchronized(heartbeatLock) {
            activeHeartbeatJob?.cancel()
            activeHeartbeatJob = heartbeatScope.launch {
                val startedAt = System.currentTimeMillis()
                var consecutiveFailures = 0
                while (isActive && (System.currentTimeMillis() - startedAt) < MAX_HEARTBEAT_DURATION_MS) {
                    val ok = runCatching {
                        val response = app.post(
                            "$mainUrl/video/check_play_status",
                            headers = headers,
                            json = payload,
                        )
                        persistUpdatedCookies(session, response)
                        response.code in 200..299 && YmvidParser.isCheckPlayStatusOk(response.text)
                    }.getOrDefault(false)

                    if (ok) {
                        consecutiveFailures = 0
                    } else {
                        consecutiveFailures++
                        if (consecutiveFailures >= MAX_CONSECUTIVE_HEARTBEAT_FAILURES) {
                            break
                        }
                    }
                    delay(HEARTBEAT_INTERVAL_MS)
                }
            }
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
        val referer = if (page > 1) {
            YmvidParser.buildListingUrl(request.data, page - 1)
        } else {
            "$mainUrl/"
        }
        val response = ymvidGet(url, referer = referer)
        if (response.url.contains("/login", ignoreCase = true)) {
            throw ErrorLoadingException("第 $page 頁需要登入帳號，請在 Ymvid 設定中登入後重試")
        }
        val parsed = YmvidParser.parseListingPage(response.text)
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

    override suspend fun load(url: String): LoadResponse {
        val resolvedUrl = YmvidParser.resolveUrl(url)
        val html = ymvidGet(resolvedUrl).text
        val detail = YmvidParser.parsePlayPage(html, resolvedUrl)
        if (detail.title.isBlank()) {
            throw ErrorLoadingException("無法載入動畫資訊: $resolvedUrl")
        }
        if (detail.episodes.isEmpty()) {
            throw ErrorLoadingException("找不到可用集數: ${detail.title}")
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

        val session = buildSessionConfig()

        val playHtml = ymvidGet(playUrl, session = session).text
        val detail = YmvidParser.parsePlayPage(playHtml, playUrl)

        val targetSeriesId = YmvidParser.extractSeriesId(playUrl) ?: detail.activeSeriesId
        val episode = detail.episodes.firstOrNull {
            it.seriesId == targetSeriesId && it.encryptedPlayUrl.isNotBlank()
        } ?: detail.episodes.firstOrNull {
            it.encryptedPlayUrl.isNotBlank()
        } ?: return false

        val videoId = detail.videoId.ifEmpty { YmvidParser.extractVideoId(playUrl).orEmpty() }
        if (videoId.isEmpty()) return false

        val apiHeaders = mapOf(
            "User-Agent" to session.userAgent,
            "Accept" to "application/json, text/javascript, */*; q=0.01",
            "X-Client-Type" to "web",
            "Browser-Code" to session.browserCode,
            "Referer" to playUrl,
            "Cookie" to session.cookieHeader,
        )

        val secureKeyResp = app.get(
            "$mainUrl/allocate/secure_key",
            headers = apiHeaders,
            cacheTime = 0,
        )
        persistUpdatedCookies(session, secureKeyResp)
        val secureKey = YmvidParser.parseSecureKeyResponse(secureKeyResp.text) ?: return false

        val streamUrl = YmvidParser.buildStreamUrl(
            encryptedPlayUrl = episode.encryptedPlayUrl,
            secureKey = secureKey,
            videoId = videoId,
        ) ?: return false

        // Keep the playback session lease alive by posting /video/check_play_status periodically,
        // matching the web player's heartbeat so v.acvid.top does not expire .ts segments mid-episode.
        startPlayStatusHeartbeat(
            videoId = videoId,
            seriesId = episode.seriesId,
            sessionId = secureKey,
            playUrl = playUrl,
            session = session,
        )

        // Load external subtitles if available
        runCatching {
            val subJson = app.get(
                "$mainUrl/allocate/subtitle_list/${episode.seriesId}",
                headers = apiHeaders,
                cacheTime = 0,
            ).text
            for (sub in YmvidParser.parseSubtitleListResponse(subJson)) {
                subtitleCallback(
                    newSubtitleFile(
                        lang = sub.name,
                        url = sub.url,
                    )
                )
            }
        }

        // Do NOT pre-fetch streamUrl here: ymvid's /allocate/playlist token is single-use
        // and requires the matching session cookies when ExoPlayer fetches the manifest.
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
                        "Cookie" to session.cookieHeader,
                        "User-Agent" to session.userAgent,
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
}
