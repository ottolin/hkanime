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

    private companion object {
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        val REQUEST_HEADERS = mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to "${YmvidParser.MAIN_URL}/",
        )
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
        val html = app.get(url, headers = REQUEST_HEADERS).text
        val parsed = YmvidParser.parseListingPage(html)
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
            app.get(url, headers = REQUEST_HEADERS)
        }.getOrNull() ?: return newSearchResponseList(emptyList(), hasNext = false)

        if (response.code >= 400) {
            return newSearchResponseList(emptyList(), hasNext = false)
        }
        val parsed = YmvidParser.parseSearchPage(response.text)
        val items = parsed.items.map { it.toSearchResponse() }
        return newSearchResponseList(items, hasNext = parsed.hasNext && items.isNotEmpty())
    }

    override suspend fun load(url: String): LoadResponse {
        val resolvedUrl = YmvidParser.resolveUrl(url)
        val html = app.get(resolvedUrl, headers = REQUEST_HEADERS).text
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

        val browserCode = YmvidParser.generateBrowserCode()
        val cookies = mapOf(YmvidParser.BROWSER_CODE_COOKIE to browserCode)

        val playHtml = app.get(playUrl, headers = REQUEST_HEADERS, cookies = cookies).text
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
            "User-Agent" to USER_AGENT,
            "Accept" to "application/json, text/javascript, */*; q=0.01",
            "X-Client-Type" to "web",
            "Browser-Code" to browserCode,
            "Referer" to playUrl,
        )

        val secureKeyJson = app.get(
            "$mainUrl/allocate/secure_key",
            headers = apiHeaders,
            cookies = cookies,
        ).text
        val secureKey = YmvidParser.parseSecureKeyResponse(secureKeyJson) ?: return false

        val streamUrl = YmvidParser.buildStreamUrl(
            encryptedPlayUrl = episode.encryptedPlayUrl,
            secureKey = secureKey,
            videoId = videoId,
        ) ?: return false

        // Load external subtitles if available
        runCatching {
            val subJson = app.get(
                "$mainUrl/allocate/subtitle_list/${episode.seriesId}",
                headers = apiHeaders,
                cookies = cookies,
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
        // and requires the matching browser-code-v1 cookie when ExoPlayer fetches the manifest.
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
                        "Cookie" to "${YmvidParser.BROWSER_CODE_COOKIE}=$browserCode",
                        "User-Agent" to USER_AGENT,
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
