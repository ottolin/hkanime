package com.gimy

import com.gimy.settings.Settings
import com.gimy.settings.SettingsWebView
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addActors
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
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

abstract class GimyBaseProvider : MainAPI() {
    override var mainUrl = GimyParser.MAIN_URL
    override var lang = "zh"
    override val hasMainPage = true
    override val hasQuickSearch = false

    protected abstract val defaultTvType: TvType

    protected companion object {
        val REQUEST_HEADERS = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Referer" to "${GimyParser.MAIN_URL}/",
        )
    }

    private fun buildRequestConfig(url: String): Pair<Map<String, String>, Map<String, String>> {
        val savedCookie = if (Settings.cloudflareBypassEnabled()) {
            Settings.getCookieForDomain(url) ?: Settings.getCookieForDomain(mainUrl)
        } else {
            null
        }
        val cookies = GimyParser.parseCookieHeader(savedCookie)
        if (cookies.isEmpty()) {
            return REQUEST_HEADERS to emptyMap()
        }
        val headers = REQUEST_HEADERS.toMutableMap().apply {
            // Cloudflare clearance cookies are bound to the WebView User-Agent used when solving the challenge.
            put("User-Agent", SettingsWebView.CF_BYPASS_USER_AGENT)
        }
        return headers to cookies
    }

    protected suspend fun gimyGet(url: String) =
        buildRequestConfig(url).let { (headers, cookies) ->
            app.get(url, headers = headers, cookies = cookies)
        }

    private fun GimyParser.ListingItem.toSearchResponse(
        tvType: TvType = defaultTvType,
    ): SearchResponse {
        val epCount = GimyParser.extractEpisodeCount(status)
        return when (tvType) {
            TvType.Movie, TvType.AnimeMovie -> newMovieSearchResponse(title, url, tvType, fix = false) {
                this.posterUrl = this@toSearchResponse.posterUrl
            }
            TvType.Anime -> newAnimeSearchResponse(title, url, TvType.Anime, fix = false) {
                this.posterUrl = this@toSearchResponse.posterUrl
                if (epCount != null) {
                    addDubStatus(isDub = false, episodes = epCount)
                }
            }
            else -> newTvSeriesSearchResponse(title, url, TvType.TvSeries, fix = false) {
                this.posterUrl = this@toSearchResponse.posterUrl
            }
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest,
    ): HomePageResponse {
        val url = GimyParser.buildListingUrl(request.data, page)
        val html = gimyGet(url).text
        val parsed = GimyParser.parseListingPage(html, page)
        val items = parsed.items.map { it.toSearchResponse() }
        return newHomePageResponse(
            HomePageList(request.name, items, isHorizontalImages = false),
            hasNext = parsed.hasNext && items.isNotEmpty(),
        )
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return newSearchResponseList(emptyList(), hasNext = false)
        val url = GimyParser.buildSearchUrl(trimmed, page)
        val response = runCatching {
            gimyGet(url)
        }.getOrNull() ?: return newSearchResponseList(emptyList(), hasNext = false)

        if (response.code >= 400) {
            return newSearchResponseList(emptyList(), hasNext = false)
        }
        val parsed = GimyParser.parseListingPage(response.text, page)
        val items = parsed.items.map { it.toSearchResponse() }
        return newSearchResponseList(items, hasNext = parsed.hasNext && items.isNotEmpty())
    }

    override suspend fun load(url: String): LoadResponse {
        val resolvedUrl = GimyParser.resolveUrl(url)
        val html = gimyGet(resolvedUrl).text
        val detail = GimyParser.parseDetailPage(html, resolvedUrl)
        if (detail.title.isBlank()) {
            throw ErrorLoadingException("無法載入影片資訊: $resolvedUrl")
        }

        val primaryRoute = GimyParser.selectPrimaryRoute(detail.routes)
            ?: throw ErrorLoadingException("找不到可用播放線路: ${detail.title}")

        val isAnime = defaultTvType == TvType.Anime ||
            detail.breadcrumbs.any { it.contains("動漫") } ||
            detail.category.contains("動漫") ||
            detail.category.contains("動畫")
        val isMovie = GimyParser.isMovieContent(detail, primaryRoute)

        val tags = buildList {
            if (detail.category.isNotBlank()) add(detail.category)
            if (detail.area.isNotBlank()) add(detail.area)
            if (detail.language.isNotBlank()) add(detail.language)
        }.distinct().takeIf { it.isNotEmpty() }

        val plotParts = buildList {
            if (!detail.plot.isNullOrBlank()) add(detail.plot)
            if (detail.status.isNotBlank()) add("狀態：${detail.status}")
            if (detail.area.isNotBlank()) add("地區：${detail.area}")
            if (detail.directors.isNotEmpty()) add("導演：${detail.directors.joinToString("、")}")
        }
        val plotText = plotParts.joinToString("\n").ifBlank { null }

        val recommendations = detail.recommendations.map { rec ->
            rec.toSearchResponse(
                tvType = when {
                    isAnime && isMovie -> TvType.AnimeMovie
                    isAnime -> TvType.Anime
                    isMovie -> TvType.Movie
                    else -> TvType.TvSeries
                }
            )
        }

        if (isMovie) {
            val movieType = if (isAnime) TvType.AnimeMovie else TvType.Movie
            val playUrl = primaryRoute.episodes.first().playUrl
            return newMovieLoadResponse(
                name = detail.title,
                url = detail.url,
                type = movieType,
                dataUrl = playUrl,
            ) {
                this.posterUrl = detail.posterUrl
                this.backgroundPosterUrl = detail.posterUrl
                this.year = detail.year
                this.plot = plotText
                this.tags = tags
                this.recommendations = recommendations
                if (detail.actors.isNotEmpty()) {
                    addActors(detail.actors)
                }
            }
        }

        val episodes = primaryRoute.episodes.map { ep ->
            newEpisode(ep.playUrl) {
                this.name = ep.label
                this.episode = ep.episodeNumber
                this.posterUrl = detail.posterUrl
            }
        }

        val showStatus = when {
            detail.status.contains("完結") || detail.status.contains("全") -> ShowStatus.Completed
            detail.status.contains("更新") || detail.status.contains("連載") -> ShowStatus.Ongoing
            else -> null
        }

        if (isAnime) {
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
                if (detail.actors.isNotEmpty()) {
                    addActors(detail.actors)
                }
                addEpisodes(DubStatus.Subbed, episodes)
            }
        }

        return newTvSeriesLoadResponse(
            name = detail.title,
            url = detail.url,
            type = TvType.TvSeries,
            episodes = episodes,
        ) {
            this.posterUrl = detail.posterUrl
            this.backgroundPosterUrl = detail.posterUrl
            this.year = detail.year
            this.plot = plotText
            this.tags = tags
            this.showStatus = showStatus
            this.recommendations = recommendations
            if (detail.actors.isNotEmpty()) {
                addActors(detail.actors)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val playUrl = GimyParser.resolveUrl(data)
        if (playUrl.isBlank()) return false

        val html = gimyGet(playUrl).text
        val streams = GimyParser.parsePlayPageStreams(html)
        if (streams.isEmpty()) return false

        var emitted = false
        for (stream in streams) {
            val isM3u8 = stream.url.contains(".m3u8", ignoreCase = true)
            val linkType = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            val displayLabel = buildString {
                append(stream.routeName)
                if (stream.epLabel.isNotBlank() && !stream.epLabel.startsWith("第")) {
                    append(" (${stream.epLabel})")
                }
            }
            val quality = GimyParser.parseQualityHint(stream.epLabel, stream.routeName)
                ?: Qualities.Unknown.value

            try {
                callback(
                    newExtractorLink(
                        source = this.name,
                        name = displayLabel,
                        url = stream.url,
                        type = linkType,
                    ) {
                        this.referer = "$mainUrl/"
                        this.quality = quality
                    }
                )
                emitted = true
            } catch (e: Exception) {
                logError(e)
            }
        }
        return emitted
    }
}
