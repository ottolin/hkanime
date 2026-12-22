package com.mvffm

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

abstract class MvffmBaseProvider : MainAPI() {
    override var mainUrl = MvffmParser.MAIN_URL
    override var lang = "zh"
    override val hasMainPage = true
    override val hasQuickSearch = false

    protected abstract val defaultTvType: TvType
    protected abstract val defaultItemKind: MvffmParser.ItemKind

    private data class CachedTracks(
        val tracks: List<MvffmParser.DramaSourceTrack>,
        val expiresAtMs: Long,
    )

    protected companion object {
        val REQUEST_HEADERS = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Referer" to "${MvffmParser.MAIN_URL}/",
        )

        private const val TRACK_CACHE_TTL_MS = 10L * 60L * 1000L // 10 min
        private const val MAX_TRACK_CACHE_ENTRIES = 32
        private val trackCacheLock = Any()
        private val dramaTrackCache = LinkedHashMap<String, CachedTracks>(16, 0.75f, true)

        fun getCachedTracks(pageUrl: String): List<MvffmParser.DramaSourceTrack>? = synchronized(trackCacheLock) {
            val entry = dramaTrackCache[pageUrl] ?: return null
            if (System.currentTimeMillis() > entry.expiresAtMs) {
                dramaTrackCache.remove(pageUrl)
                return null
            }
            entry.tracks
        }

        fun putCachedTracks(pageUrl: String, tracks: List<MvffmParser.DramaSourceTrack>) = synchronized(trackCacheLock) {
            dramaTrackCache[pageUrl] = CachedTracks(tracks, System.currentTimeMillis() + TRACK_CACHE_TTL_MS)
            while (dramaTrackCache.size > MAX_TRACK_CACHE_ENTRIES) {
                val eldest = dramaTrackCache.keys.firstOrNull() ?: break
                dramaTrackCache.remove(eldest)
            }
        }
    }

    protected suspend fun mvffmGet(url: String) = app.get(url, headers = REQUEST_HEADERS)

    protected fun MvffmParser.ListingItem.toSearchResponse(
        overrideType: TvType? = null,
    ): SearchResponse {
        val tvType = overrideType ?: when (kind) {
            MvffmParser.ItemKind.MOVIE -> {
                if (defaultTvType == TvType.Anime) TvType.AnimeMovie else TvType.Movie
            }
            MvffmParser.ItemKind.ANIME -> TvType.Anime
            MvffmParser.ItemKind.DRAMA, MvffmParser.ItemKind.TVSHOW -> {
                if (defaultTvType == TvType.Anime) TvType.Anime else TvType.TvSeries
            }
        }
        val epCount = MvffmParser.extractEpisodeCount(status)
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

    protected open suspend fun fetchListingForSpec(
        spec: String,
        page: Int,
    ): MvffmParser.ListingPage {
        val url = MvffmParser.buildListingUrl(spec, page)
        val resp = runCatching { mvffmGet(url) }.getOrNull()
            ?: return MvffmParser.ListingPage(emptyList(), false)
        if (resp.code >= 400) return MvffmParser.ListingPage(emptyList(), false)
        val specKind = when {
            spec.startsWith("movies:") -> MvffmParser.ItemKind.MOVIE
            spec.startsWith("tvshows:") -> MvffmParser.ItemKind.TVSHOW
            spec.contains("tvtype=anime") -> MvffmParser.ItemKind.ANIME
            else -> defaultItemKind
        }
        return MvffmParser.parseListingPage(resp.text, defaultKind = specKind, page = page)
    }

    /**
     * Fetches multiple listing specs in parallel, round-robin interleaving items so no single
     * source dominates the front of the row, and deduplicates by URL.
     */
    protected suspend fun fetchMergedListings(
        specs: List<String>,
        page: Int,
    ): MvffmParser.ListingPage = coroutineScope {
        val pages = specs.map { spec ->
            async {
                runCatching { fetchListingForSpec(spec, page) }
                    .getOrElse { MvffmParser.ListingPage(emptyList(), false) }
            }
        }.awaitAll()

        val merged = mutableListOf<MvffmParser.ListingItem>()
        val seenUrls = HashSet<String>()
        val maxLen = pages.maxOfOrNull { it.items.size } ?: 0
        for (i in 0 until maxLen) {
            for (p in pages) {
                val item = p.items.getOrNull(i) ?: continue
                if (seenUrls.add(item.url)) {
                    merged.add(item)
                }
            }
        }
        MvffmParser.ListingPage(
            items = merged,
            hasNext = pages.any { it.hasNext },
        )
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest,
    ): HomePageResponse {
        val parsed = fetchListingForSpec(request.data, page)
        val items = parsed.items.map { it.toSearchResponse() }
        return newHomePageResponse(
            HomePageList(request.name, items, isHorizontalImages = false),
            hasNext = parsed.hasNext && items.isNotEmpty(),
        )
    }

    protected open fun filterSearchItems(items: List<MvffmParser.ListingItem>): List<MvffmParser.ListingItem> = items

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return newSearchResponseList(emptyList(), hasNext = false)
        val url = MvffmParser.buildSearchUrl(trimmed, page)
        val response = runCatching { mvffmGet(url) }.getOrNull()
            ?: return newSearchResponseList(emptyList(), hasNext = false)
        if (response.code >= 400) {
            return newSearchResponseList(emptyList(), hasNext = false)
        }
        val parsed = MvffmParser.parseSearchPage(response.text, page)
        val filtered = filterSearchItems(parsed.items)
        val items = filtered.map { it.toSearchResponse() }
        return newSearchResponseList(items, hasNext = parsed.hasNext && parsed.items.isNotEmpty())
    }

    override suspend fun load(url: String): LoadResponse {
        val resolvedUrl = MvffmParser.resolveUrl(url)
        val html = mvffmGet(resolvedUrl).text
        val detail = MvffmParser.parseDetailPage(html, resolvedUrl)
        if (detail.title.isBlank()) {
            throw ErrorLoadingException("無法載入影片資訊: $resolvedUrl")
        }

        val isAnime = defaultTvType == TvType.Anime ||
            detail.kind == MvffmParser.ItemKind.ANIME ||
            detail.genres.any { it.contains("動漫") || it.contains("動畫") }

        val tags = (detail.genres + detail.regions).distinct().takeIf { it.isNotEmpty() }
        val plotParts = buildList {
            if (!detail.plot.isNullOrBlank()) add(detail.plot)
            if (detail.status.isNotBlank()) add("狀態：${detail.status}")
            if (detail.regions.isNotEmpty()) add("地區：${detail.regions.joinToString(" / ")}")
            if (detail.directors.isNotEmpty()) add("導演：${detail.directors.joinToString("、")}")
        }
        val plotText = plotParts.joinToString("\n").ifBlank { null }
        val recommendations = detail.recommendations.map { it.toSearchResponse() }

        // 1. Movie page (/movies/...)
        if (detail.kind == MvffmParser.ItemKind.MOVIE || detail.movieStreams.isNotEmpty()) {
            if (detail.movieStreams.isEmpty()) {
                throw ErrorLoadingException("找不到可用播放線路: ${detail.title}")
            }
            val movieType = if (isAnime) TvType.AnimeMovie else TvType.Movie
            return newMovieLoadResponse(
                name = detail.title,
                url = detail.url,
                type = movieType,
                dataUrl = detail.url,
            ) {
                this.posterUrl = detail.posterUrl
                this.backgroundPosterUrl = detail.posterUrl
                this.year = detail.year
                this.plot = plotText
                this.tags = tags
                this.recommendations = recommendations
                if (detail.actors.isNotEmpty()) addActors(detail.actors)
            }
        }

        // 2. Multi-season TVShow wrapper (/tvshows/...) -> load all linked /drama/ season pages in parallel
        val episodes: List<Episode> = if (detail.seasons.isNotEmpty()) {
            coroutineScope {
                detail.seasons.map { seasonRef ->
                    async {
                        val seasonHtml = runCatching { mvffmGet(seasonRef.url).text }.getOrNull()
                            ?: return@async emptyList<Episode>()
                        val tracks = MvffmParser.parseDramaSources(seasonHtml)
                        if (tracks.isEmpty()) return@async emptyList<Episode>()
                        putCachedTracks(seasonRef.url, tracks)
                        val primaryTrack = tracks.maxByOrNull { it.episodes.size } ?: return@async emptyList<Episode>()
                        primaryTrack.episodes.map { ep ->
                            val payload = MvffmParser.encodeEpisodePayload(seasonRef.url, ep.index, ep.name)
                            newEpisode(payload) {
                                this.name = ep.name
                                this.season = seasonRef.seasonNumber
                                this.episode = ep.episodeNumber
                                this.posterUrl = detail.posterUrl
                            }
                        }
                    }
                }.awaitAll().flatten()
            }
        } else {
            // 3. Single-season Drama / Anime page (/drama/...)
            if (detail.dramaSources.isEmpty()) {
                throw ErrorLoadingException("找不到可用集數: ${detail.title}")
            }
            putCachedTracks(detail.url, detail.dramaSources)
            val primaryTrack = detail.dramaSources.maxByOrNull { it.episodes.size }!!
            primaryTrack.episodes.map { ep ->
                val payload = MvffmParser.encodeEpisodePayload(detail.url, ep.index, ep.name)
                newEpisode(payload) {
                    this.name = ep.name
                    this.episode = ep.episodeNumber
                    this.posterUrl = detail.posterUrl
                }
            }
        }

        if (episodes.isEmpty()) {
            throw ErrorLoadingException("找不到可用集數: ${detail.title}")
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
                if (detail.actors.isNotEmpty()) addActors(detail.actors)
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
            if (detail.actors.isNotEmpty()) addActors(detail.actors)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val epPayload = MvffmParser.decodeEpisodePayload(data)
        val streams: List<MvffmParser.StreamSource> = if (epPayload != null) {
            val tracks = getCachedTracks(epPayload.pageUrl) ?: run {
                val html = runCatching { mvffmGet(epPayload.pageUrl).text }.getOrNull() ?: return false
                MvffmParser.parseDramaSources(html).also {
                    if (it.isNotEmpty()) putCachedTracks(epPayload.pageUrl, it)
                }
            }
            MvffmParser.resolveEpisodeStreams(tracks, epPayload.epIndex, epPayload.epName)
        } else {
            val movieUrl = MvffmParser.resolveUrl(data)
            if (movieUrl.isBlank()) return false
            val html = runCatching { mvffmGet(movieUrl).text }.getOrNull() ?: return false
            MvffmParser.parseMovieStreams(html)
        }

        if (streams.isEmpty()) return false

        var emitted = false
        for (stream in streams) {
            val isM3u8 = stream.url.contains(".m3u8", ignoreCase = true) ||
                stream.type.equals("hls", ignoreCase = true)
            val linkType = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            val quality = MvffmParser.parseQualityHint(stream.qualityHint, stream.name)
                ?: Qualities.Unknown.value

            try {
                callback(
                    newExtractorLink(
                        source = this.name,
                        name = stream.name,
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
