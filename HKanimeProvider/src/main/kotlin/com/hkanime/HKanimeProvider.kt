package com.hkanime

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
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class HKanimeProvider : MainAPI() {
    override var mainUrl = HKanimeParser.MAIN_URL
    override var name = "HKanime"
    override var lang = "zh"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
    )

    override val mainPage = mainPageOf(
        "latest" to "最近更新",
        "popular" to "點擊熱度",
        "ongoing" to "連載中動畫",
        "completed" to "已完結動畫",
        "movie" to "劇場版",
    )

    private val catalogMutex = Mutex()
    @Volatile
    private var cachedCatalog: List<HKanimeParser.CatalogEntry> = emptyList()
    @Volatile
    private var cachedAtMs: Long = 0L

    private companion object {
        const val CATALOG_TTL_MS = 5L * 60L * 1000L // 5 minutes
        const val PAGE_SIZE = 24
        const val QUICK_SEARCH_LIMIT = 20
        val REQUEST_HEADERS = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Referer" to "${HKanimeParser.MAIN_URL}/play",
        )
    }

    private suspend fun getCatalog(forceRefresh: Boolean = false): List<HKanimeParser.CatalogEntry> {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedCatalog.isNotEmpty() && (now - cachedAtMs) < CATALOG_TTL_MS) {
            return cachedCatalog
        }
        return catalogMutex.withLock {
            val checkNow = System.currentTimeMillis()
            if (!forceRefresh && cachedCatalog.isNotEmpty() && (checkNow - cachedAtMs) < CATALOG_TTL_MS) {
                return@withLock cachedCatalog
            }
            val jsonText = app.get("$mainUrl/json-api", headers = REQUEST_HEADERS).text
            val parsed = HKanimeParser.parseCatalog(jsonText)
            if (parsed.isNotEmpty()) {
                cachedCatalog = parsed
                cachedAtMs = System.currentTimeMillis()
            }
            cachedCatalog
        }
    }

    private fun HKanimeParser.CatalogEntry.toSearchResponse(): SearchResponse {
        val tvType = if (isMovie) TvType.AnimeMovie else TvType.Anime
        val epCount = HKanimeParser.extractEpisodeCount(remarks)
        return newAnimeSearchResponse(name, url, tvType, fix = false) {
            this.posterUrl = this@toSearchResponse.posterUrl
            addDubStatus(isDub = true, episodes = epCount)
        }
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest,
    ): HomePageResponse {
        val catalog = getCatalog()
        val filtered = HKanimeParser.filterAndSortCatalog(catalog, request.data)
        val safePage = page.coerceAtLeast(1)
        val startIdx = (safePage - 1) * PAGE_SIZE
        if (startIdx >= filtered.size) {
            return newHomePageResponse(
                HomePageList(request.name, emptyList(), isHorizontalImages = true),
                hasNext = false,
            )
        }
        val endIdx = minOf(startIdx + PAGE_SIZE, filtered.size)
        val items = filtered.subList(startIdx, endIdx).map { it.toSearchResponse() }
        val hasNext = endIdx < filtered.size
        return newHomePageResponse(
            HomePageList(request.name, items, isHorizontalImages = true),
            hasNext = hasNext,
        )
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val catalog = getCatalog()
        return catalog
            .asSequence()
            .filter { HKanimeParser.matchesQuery(it, trimmed) }
            .sortedWith(
                compareByDescending<HKanimeParser.CatalogEntry> { it.dayHits }
                    .thenByDescending { it.updateSortKey }
            )
            .take(QUICK_SEARCH_LIMIT)
            .map { it.toSearchResponse() }
            .toList()
    }

    override suspend fun search(query: String, page: Int): SearchResponseList? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return newSearchResponseList(emptyList(), hasNext = false)
        val catalog = getCatalog()
        val matches = catalog
            .filter { HKanimeParser.matchesQuery(it, trimmed) }
            .sortedWith(
                compareByDescending<HKanimeParser.CatalogEntry> { it.dayHits }
                    .thenByDescending { it.updateSortKey }
            )
        val safePage = page.coerceAtLeast(1)
        val startIdx = (safePage - 1) * PAGE_SIZE
        if (startIdx >= matches.size) {
            return newSearchResponseList(emptyList(), hasNext = false)
        }
        val endIdx = minOf(startIdx + PAGE_SIZE, matches.size)
        val pageItems = matches.subList(startIdx, endIdx).map { it.toSearchResponse() }
        return newSearchResponseList(pageItems, hasNext = endIdx < matches.size)
    }

    override suspend fun load(url: String): LoadResponse {
        val seriesId = HKanimeParser.extractSeriesId(url)
            ?: throw ErrorLoadingException("無法解析動畫編號: $url")

        val detailJson = app.get("$mainUrl/play-api/$seriesId", headers = REQUEST_HEADERS).text
        val detail = HKanimeParser.parsePlayApi(detailJson)

        val catalogEntry = runCatching { getCatalog().firstOrNull { it.id == seriesId } }.getOrNull()
        val extraInfo = runCatching {
            val infoJs = app.get("$mainUrl/play-api-info/$seriesId", headers = REQUEST_HEADERS).text
            HKanimeParser.parsePlayApiInfo(infoJs)
        }.getOrNull()

        val title = detail.name.ifBlank { catalogEntry?.name.orEmpty() }
        if (title.isBlank()) {
            throw ErrorLoadingException("找不到動畫資料 (ID: $seriesId)")
        }

        val canonicalUrl = "$mainUrl/play/$seriesId"
        val poster = detail.posterUrl.ifBlank { catalogEntry?.posterUrl ?: HKanimeParser.FALLBACK_POSTER }
        val remarks = detail.remarks.ifBlank { catalogEntry?.remarks.orEmpty() }
        val updateTime = detail.time.ifBlank { catalogEntry?.update.orEmpty() }
        val releaseYear = HKanimeParser.extractYear(updateTime) ?: catalogEntry?.year
        val tags = catalogEntry?.tags?.takeIf { it.isNotEmpty() }

        val plotParts = buildList {
            if (!extraInfo.isNullOrBlank()) add(extraInfo)
            if (remarks.isNotBlank()) add("狀態：$remarks")
            if (updateTime.isNotBlank()) add("更新日期：$updateTime")
            if (!tags.isNullOrEmpty()) add("標籤：${tags.joinToString(" / ")}")
        }
        val plotText = plotParts.joinToString("\n").ifBlank { null }

        val recommendations = detail.related.map { rel ->
            val relType = if (rel.remarks.contains("劇場版")) TvType.AnimeMovie else TvType.Anime
            val relEpCount = HKanimeParser.extractEpisodeCount(rel.remarks)
            newAnimeSearchResponse(rel.name, rel.url, relType, fix = false) {
                this.posterUrl = rel.posterUrl
                addDubStatus(isDub = true, episodes = relEpCount)
            }
        }

        val isMovie = HKanimeParser.isMovieContent(
            isMovieFromCatalog = catalogEntry?.isMovie == true,
            remarks = remarks,
            episodes = detail.episodes,
        )

        if (isMovie) {
            val sources = detail.episodes.map { ep ->
                HKanimeParser.StreamSource(
                    label = ep.rawKey.ifBlank { "粵語" },
                    url = ep.streamUrl,
                )
            }
            return newMovieLoadResponse(
                name = title,
                url = canonicalUrl,
                type = TvType.AnimeMovie,
                dataUrl = HKanimeParser.encodeSources(sources),
            ) {
                this.posterUrl = poster
                this.backgroundPosterUrl = poster
                this.year = releaseYear
                this.plot = plotText
                this.tags = tags
                this.recommendations = recommendations
            }
        }

        val episodeList = detail.episodes.map { ep ->
            val payload = HKanimeParser.encodeSources(
                listOf(
                    HKanimeParser.StreamSource(
                        label = ep.rawKey,
                        url = ep.streamUrl,
                    )
                )
            )
            newEpisode(payload) {
                this.name = ep.displayName
                this.episode = ep.episodeNumber
                this.posterUrl = poster
            }
        }

        val status = when {
            remarks.contains("全集完") -> ShowStatus.Completed
            remarks.contains("更新") -> ShowStatus.Ongoing
            else -> null
        }

        return newAnimeLoadResponse(
            name = title,
            url = canonicalUrl,
            type = TvType.Anime,
        ) {
            this.posterUrl = poster
            this.backgroundPosterUrl = poster
            this.year = releaseYear
            this.plot = plotText
            this.tags = tags
            this.showStatus = status
            this.recommendations = recommendations
            addEpisodes(DubStatus.Dubbed, episodeList)
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val sources = HKanimeParser.decodeSources(data)
        if (sources.isEmpty()) return false

        var emitted = false
        for (source in sources) {
            val encodedUrl = HKanimeParser.encodeUrl(source.url)
            if (encodedUrl.isBlank()) continue
            val isM3u8 = encodedUrl.contains(".m3u8", ignoreCase = true)
            val linkType = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            val displayLabel = if (sources.size > 1 && source.label.isNotBlank()) {
                "$name (${source.label})"
            } else {
                "$name HLS"
            }

            val streamHeaders = mapOf(
                "Referer" to "$mainUrl/",
                "Origin" to mainUrl,
            )
            val detectedQuality = if (isM3u8) {
                runCatching {
                    val manifest = app.get(encodedUrl, headers = streamHeaders).text
                    HKanimeParser.parseM3u8Height(manifest)
                }.getOrNull() ?: Qualities.Unknown.value
            } else {
                Qualities.Unknown.value
            }

            try {
                // Emit master.m3u8 directly so Android TV ExoPlayer preserves
                // #EXT-X-MEDIA dual-audio tracks (粵語 / 日本語) and embedded subtitles.
                callback(
                    newExtractorLink(
                        source = this.name,
                        name = displayLabel,
                        url = encodedUrl,
                        type = linkType,
                    ) {
                        this.referer = "$mainUrl/"
                        this.headers = mapOf("Origin" to mainUrl)
                        this.quality = detectedQuality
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
