package com.mvffm

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object MvffmParser {
    const val MAIN_URL = "https://www.mvffm.net"

    private val mapper = jacksonObjectMapper().apply {
        configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
    }

    private val yearRegex = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val epNumberRegex = Regex("""(?:第\s*|EP\s*)(\d+)(?:\s*[集話回期])?""", RegexOption.IGNORE_CASE)
    private val plainDigitsRegex = Regex("""^0*(\d+)$""")
    private val statusTotalRegex = Regex("""[全共]\s*(\d+)\s*[集話回]""")
    private val statusUpdateRegex = Regex("""(?:更新至|至)\s*第?\s*(\d+)\s*[集話回]""")
    private val seasonNumberRegex = Regex("""(?:Season\s*|第\s*)(\d+)""", RegexOption.IGNORE_CASE)
    private val pageOfRegex = Regex("""頁面\s*(\d+)\s*of\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val htmlTagRegex = Regex("""<[^>]+>""")
    private val whitespaceRegex = Regex("""\s+""")
    private val multiSpaceRegex = Regex("""[ \t]+""")

    enum class ItemKind {
        MOVIE,
        DRAMA,
        TVSHOW,
        ANIME,
    }

    data class ListingItem(
        val title: String,
        val url: String,
        val posterUrl: String?,
        val status: String = "",
        val year: Int? = null,
        val rating: Double? = null,
        val kind: ItemKind = ItemKind.MOVIE,
        val regions: List<String> = emptyList(),
        val genres: List<String> = emptyList(),
    )

    data class ListingPage(
        val items: List<ListingItem>,
        val hasNext: Boolean,
    )

    data class StreamSource(
        val name: String,
        val url: String,
        val qualityHint: String = "",
        val type: String = "hls",
    )

    data class DramaEpisode(
        val index: Int,
        val name: String,
        val episodeNumber: Int,
        val url: String,
    )

    data class DramaSourceTrack(
        val sourceIndex: Int,
        val sourceName: String,
        val episodes: List<DramaEpisode>,
    )

    data class SeasonRef(
        val seasonNumber: Int,
        val title: String,
        val url: String,
    )

    data class DetailData(
        val title: String,
        val url: String,
        val kind: ItemKind,
        val posterUrl: String?,
        val status: String,
        val year: Int?,
        val rating: Double?,
        val regions: List<String>,
        val genres: List<String>,
        val actors: List<String>,
        val directors: List<String>,
        val plot: String?,
        val movieStreams: List<StreamSource>,
        val dramaSources: List<DramaSourceTrack>,
        val seasons: List<SeasonRef>,
        val recommendations: List<ListingItem>,
    )

    data class EpisodePayload(
        val pageUrl: String,
        val epIndex: Int,
        val epName: String,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class RawMovieVideo(
        val source: Int? = null,
        val url: String? = null,
        val type: String? = null,
        val ep: Int? = null,
        val qname: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class RawDramaEpisode(
        val name: String? = null,
        val url: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    private data class RawDramaTable(
        val ht: String? = null,
        val cl: String? = null,
    )

    fun resolveUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> {
                if (trimmed.startsWith("http://www.mvffm.net", ignoreCase = true)) {
                    "https://" + trimmed.removePrefix("http://")
                } else if (trimmed.startsWith("https://mvffm.net", ignoreCase = true)) {
                    "https://www.mvffm.net" + trimmed.removePrefix("https://mvffm.net")
                } else if (trimmed.startsWith("http://mvffm.net", ignoreCase = true)) {
                    "https://www.mvffm.net" + trimmed.removePrefix("http://mvffm.net")
                } else {
                    trimmed
                }
            }
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$MAIN_URL$trimmed"
            else -> "$MAIN_URL/$trimmed"
        }
    }

    fun encodeUrlParam(value: String): String {
        if (value.isEmpty()) return ""
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }

    /**
     * Builds a paginated mvffm.net listing URL from a compact spec:
     * - `movies:<queryParams>` -> `/movies/[page/<N>/][?<encodedQuery>]`
     * - `drama:<queryParams>` -> `/drama/[page/<N>/][?<encodedQuery>]`
     * - `tvshows:<queryParams>` -> `/tvshows/[page/<N>/][?<encodedQuery>]`
     *
     * Query param values in `<queryParams>` may be raw UTF-8 (e.g. `region=日本&tvtype=anime`)
     * and are automatically URL-encoded.
     */
    fun buildListingUrl(spec: String, page: Int): String {
        val safePage = page.coerceAtLeast(1)
        val colonIdx = spec.indexOf(':')
        if (colonIdx <= 0) return resolveUrl(spec)
        val section = spec.substring(0, colonIdx).trim().lowercase()
        val rawQuery = spec.substring(colonIdx + 1).trim()
        val basePath = when (section) {
            "movies" -> "$MAIN_URL/movies"
            "drama" -> "$MAIN_URL/drama"
            "tvshows" -> "$MAIN_URL/tvshows"
            else -> return resolveUrl(spec)
        }
        val pagePart = if (safePage > 1) "/page/$safePage/" else "/"
        if (rawQuery.isEmpty()) {
            return "$basePath$pagePart"
        }

        val encodedPairs = rawQuery.split('&').mapNotNull { part ->
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return@mapNotNull null
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx < 0) {
                trimmed
            } else {
                val key = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (value.isEmpty()) key else "$key=${encodeUrlParam(value)}"
            }
        }
        return if (encodedPairs.isEmpty()) {
            "$basePath$pagePart"
        } else {
            "$basePath$pagePart?${encodedPairs.joinToString("&")}"
        }
    }

    fun buildSearchUrl(query: String, page: Int = 1): String {
        val encoded = encodeUrlParam(query.trim())
        return if (page <= 1) {
            "$MAIN_URL/xssearch?q=$encoded"
        } else {
            "$MAIN_URL/xssearch?q=$encoded&f=_all&p=$page"
        }
    }

    fun parseListingPage(html: String, defaultKind: ItemKind = ItemKind.MOVIE, page: Int = 1): ListingPage {
        val doc = Jsoup.parse(html, MAIN_URL)
        val articles = doc.select("div.items article.item").ifEmpty {
            doc.select("article.item")
        }

        val items = mutableListOf<ListingItem>()
        val seenUrls = HashSet<String>()
        for (art in articles) {
            val item = parseArticleCard(art, defaultKind) ?: continue
            if (seenUrls.add(item.url)) {
                items.add(item)
            }
        }

        val hasNext = detectHasNextPage(doc, page)
        return ListingPage(items = items, hasNext = hasNext)
    }

    private fun parseArticleCard(art: Element, defaultKind: ItemKind): ListingItem? {
        val linkEl = art.selectFirst(".data h3 a[href]")
            ?: art.selectFirst(".poster a[href]")
            ?: art.selectFirst("a[href]")
            ?: return null
        val url = resolveUrl(linkEl.attr("href"))
        if (url.isBlank()) return null

        val img = art.selectFirst(".poster img") ?: art.selectFirst("img")
        val title = art.selectFirst(".data h3 a")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: img?.attr("alt")?.trim().orEmpty()
        if (title.isBlank()) return null

        val posterUrl = extractImageUrl(art.selectFirst(".poster") ?: art)
        val status = art.selectFirst(".update, .quality")?.text()?.trim().orEmpty()
        val rating = art.selectFirst(".rating")?.text()?.trim()
            ?.replace(Regex("""[^\d.]"""), "")
            ?.toDoubleOrNull()
        val dateText = art.selectFirst(".data > span")?.text()?.trim().orEmpty()
        val year = yearRegex.find(dateText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val genres = art.select(".dtinfo .genres a, .mta a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val kind = classifyKindFromUrl(url, genres, defaultKind)
        return ListingItem(
            title = title,
            url = url,
            posterUrl = posterUrl,
            status = status,
            year = year,
            rating = rating,
            kind = kind,
            genres = genres,
        )
    }

    fun parseSearchPage(html: String, page: Int = 1): ListingPage {
        val doc = Jsoup.parse(html, MAIN_URL)
        val resultItems = doc.select("div.result-item")
        val items = mutableListOf<ListingItem>()
        val seenUrls = HashSet<String>()

        for (itemEl in resultItems) {
            val linkEl = itemEl.selectFirst(".details .title a[href]")
                ?: itemEl.selectFirst(".thumbnail a[href]")
                ?: continue
            val url = resolveUrl(linkEl.attr("href"))
            if (url.isBlank() || !seenUrls.add(url)) continue

            val title = linkEl.text().trim().ifEmpty {
                itemEl.selectFirst("img")?.attr("alt")?.trim().orEmpty()
            }
            if (title.isBlank()) continue

            val posterUrl = extractImageUrl(itemEl.selectFirst(".thumbnail") ?: itemEl)
            var year: Int? = null
            var rating: Double? = null
            val genres = mutableListOf<String>()
            val regions = mutableListOf<String>()

            for (dbl in itemEl.select(".details .meta .dbl")) {
                val txt = dbl.text().trim()
                when {
                    txt.startsWith("IMDb", ignoreCase = true) || dbl.hasClass("rating") -> {
                        rating = Regex("""(\d+(?:\.\d+)?)""").find(txt)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
                    }
                    txt.startsWith("類型") || txt.startsWith("分類") -> {
                        genres.addAll(dbl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() })
                    }
                    txt.startsWith("地區") -> {
                        regions.addAll(dbl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() })
                    }
                    year == null -> {
                        year = yearRegex.find(txt)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    }
                }
            }

            val badge = itemEl.selectFirst(".thumbnail span")?.className().orEmpty()
            val fallbackKind = when {
                badge.contains("movie", ignoreCase = true) -> ItemKind.MOVIE
                badge.contains("tvshow", ignoreCase = true) -> ItemKind.TVSHOW
                else -> ItemKind.DRAMA
            }
            val kind = classifyKindFromUrl(url, genres, fallbackKind)
            items.add(
                ListingItem(
                    title = title,
                    url = url,
                    posterUrl = posterUrl,
                    year = year,
                    rating = rating,
                    kind = kind,
                    regions = regions.distinct(),
                    genres = genres.distinct(),
                )
            )
        }

        val hasNext = detectHasNextPage(doc, page)
        return ListingPage(items = items, hasNext = hasNext)
    }

    fun parseDetailPage(html: String, pageUrl: String): DetailData {
        val doc = Jsoup.parse(html, MAIN_URL)
        val resolvedUrl = resolveUrl(pageUrl)
        val sheader = doc.selectFirst("div.sheader")

        val title = sheader?.selectFirst(".data h1")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("h1")?.text()?.trim().orEmpty()

        val posterUrl = sheader?.selectFirst(".poster")?.let { extractImageUrl(it) }
            ?: doc.selectFirst("meta[property=og:image]")?.attr("content")?.let { resolveUrl(it) }
                ?.takeIf { it.isNotBlank() }

        var status = ""
        var year: Int? = null
        val regions = mutableListOf<String>()
        val genres = mutableListOf<String>()
        val actors = mutableListOf<String>()
        val directors = mutableListOf<String>()

        // Parse .dramacbox .dbl rows (used by both /movies/ and /drama/)
        for (dbl in doc.select(".sheader .dramacbox .dbl")) {
            val txt = dbl.text().trim()
            when {
                txt.startsWith("狀態") -> {
                    status = dbl.selectFirst("span")?.text()?.trim().orEmpty()
                        .ifEmpty { txt.substringAfter("：").trim() }
                }
                txt.startsWith("畫質") && status.isBlank() -> {
                    status = dbl.selectFirst("span")?.text()?.trim().orEmpty()
                        .ifEmpty { txt.substringAfter("：").trim() }
                }
                txt.startsWith("類型") || txt.startsWith("分類") -> {
                    genres.addAll(dbl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() })
                }
                txt.startsWith("地區") -> {
                    val links = dbl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() }
                    if (links.isNotEmpty()) regions.addAll(links)
                    else txt.substringAfter("：").trim().takeIf { it.isNotEmpty() }?.let { regions.add(it) }
                }
                txt.startsWith("年份") || txt.startsWith("上映") -> {
                    year = yearRegex.find(txt)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: year
                }
                txt.startsWith("主演") -> {
                    actors.addAll(dbl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() })
                }
                txt.startsWith("導演") -> {
                    directors.addAll(dbl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() })
                }
            }
        }

        // Parse .sheader .extra (movie country, tvshow date) and .sgeneros (movie/tvshow tags)
        doc.selectFirst(".sheader .extra .country b")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }?.let { regions.add(it) }
        if (year == null) {
            val dateText = doc.selectFirst(".sheader .extra .date")?.text().orEmpty()
            year = yearRegex.find(dateText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
        for (a in doc.select(".sheader .sgeneros a")) {
            val href = a.attr("href")
            val text = a.text().trim()
            if (text.isEmpty()) continue
            if (href.contains("/region/")) regions.add(text) else genres.add(text)
        }

        // Parse cast & directors from #cast .persons (movies / tvshows)
        if (actors.isEmpty() || directors.isEmpty()) {
            val castBox = doc.selectFirst("div#cast")
            if (castBox != null) {
                var currentRole = ""
                for (child in castBox.children()) {
                    if (child.tagName().equals("h2", ignoreCase = true)) {
                        currentRole = child.text().trim()
                    } else if (child.hasClass("persons")) {
                        val names = child.select(".person meta[itemprop=name]")
                            .map { it.attr("content").trim() }
                            .filter { it.isNotEmpty() }
                            .ifEmpty {
                                child.select(".person .name a").map { it.text().trim() }.filter { it.isNotEmpty() }
                            }
                        if (currentRole.contains("導演")) {
                            directors.addAll(names)
                        } else {
                            actors.addAll(names)
                        }
                    }
                }
            }
        }

        val rating = doc.selectFirst(".dt_rating_vgs, span[itemprop=ratingValue]")?.text()?.trim()?.toDoubleOrNull()

        val plot = doc.selectFirst("#info .wp-content p")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("div.wp-content p")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: doc.selectFirst("meta[name=description]")?.attr("content")?.trim()
                ?.replace("\u00A0", " ")
                ?.replace(whitespaceRegex, " ")
                ?.substringAfter("免費線上看：", missingDelimiterValue = "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }

        val movieStreams = parseMovieStreams(html, doc)
        val dramaSources = parseDramaSources(html)
        val seasons = parseSeasons(doc)

        val defaultKind = when {
            resolvedUrl.contains("/movies/") -> ItemKind.MOVIE
            resolvedUrl.contains("/tvshows/") -> ItemKind.TVSHOW
            else -> ItemKind.DRAMA
        }
        val kind = classifyKindFromUrl(resolvedUrl, genres, defaultKind)

        val recommendations = mutableListOf<ListingItem>()
        val seenRecUrls = HashSet<String>()
        for (art in doc.select("#single_relacionados article, .srelacionados article")) {
            val a = art.selectFirst("a[href]") ?: continue
            val recUrl = resolveUrl(a.attr("href"))
            if (recUrl.isBlank() || !seenRecUrls.add(recUrl)) continue
            val img = art.selectFirst("img")
            val recTitle = img?.attr("alt")?.trim()?.takeIf { it.isNotEmpty() }
                ?: a.attr("title").trim().takeIf { it.isNotEmpty() }
                ?: a.text().trim()
            if (recTitle.isBlank()) continue
            val recPoster = extractImageUrl(art)
            recommendations.add(
                ListingItem(
                    title = recTitle,
                    url = recUrl,
                    posterUrl = recPoster,
                    kind = classifyKindFromUrl(recUrl, emptyList(), kind),
                )
            )
        }

        return DetailData(
            title = title,
            url = resolvedUrl,
            kind = kind,
            posterUrl = posterUrl,
            status = status,
            year = year,
            rating = rating,
            regions = regions.distinct(),
            genres = genres.distinct(),
            actors = actors.distinct(),
            directors = directors.distinct(),
            plot = plot,
            movieStreams = movieStreams,
            dramaSources = dramaSources,
            seasons = seasons,
            recommendations = recommendations,
        )
    }

    fun parseMovieStreams(html: String, doc: Document = Jsoup.parse(html, MAIN_URL)): List<StreamSource> {
        val arrayJson = extractJsonArrayAfterKey(html, "videourls") ?: return emptyList()
        if (!arrayJson.trimStart().startsWith("[")) return emptyList()
        // Drama pages use a 2D array `videourls:[[...]]`; movie pages use a 1D array `videourls:[{...}]`
        val afterFirstBracket = arrayJson.drop(1).trimStart()
        if (!afterFirstBracket.startsWith("{")) return emptyList()

        // Optional human-readable tab labels from #playeroptionsul li[data-idx]
        val tabLabels = HashMap<Int, String>()
        for (li in doc.select("#playeroptionsul li[data-idx]")) {
            val idx = li.attr("data-idx").toIntOrNull() ?: continue
            val titlePart = li.selectFirst(".title")?.text()?.trim().orEmpty()
            val badgePart = li.selectFirst(".tuijian")?.text()?.trim().orEmpty()
            val label = listOf(titlePart, badgePart).filter { it.isNotEmpty() }.joinToString(" ")
            if (label.isNotEmpty()) tabLabels[idx] = label
        }

        val rawList: List<RawMovieVideo> = runCatching {
            mapper.readValue<List<RawMovieVideo>>(arrayJson)
        }.getOrNull() ?: return emptyList()

        val result = mutableListOf<StreamSource>()
        val seenUrls = HashSet<String>()
        rawList.forEachIndexed { idx, item ->
            val decoded = decodeEncodedVideoUrl(item.url)
            if (!isPlayableStreamUrl(decoded)) return@forEachIndexed
            if (!seenUrls.add(decoded)) return@forEachIndexed
            val qname = item.qname?.trim().orEmpty()
            val sourceIdx = item.source ?: idx
            val label = tabLabels[sourceIdx]
                ?: if (qname.isNotEmpty()) "$qname 片源 ${sourceIdx + 1}" else "片源 ${sourceIdx + 1}"
            result.add(
                StreamSource(
                    name = label,
                    url = decoded,
                    qualityHint = qname.ifEmpty { label },
                    type = item.type?.trim().orEmpty().ifEmpty { "hls" },
                )
            )
        }
        return result
    }

    fun parseDramaSources(html: String): List<DramaSourceTrack> {
        val arrayJson = extractJsonArrayAfterKey(html, "videourls") ?: return emptyList()
        if (!arrayJson.trimStart().startsWith("[")) return emptyList()
        val afterFirstBracket = arrayJson.drop(1).trimStart()
        if (!afterFirstBracket.startsWith("[")) return emptyList()

        val rawTracks: List<List<RawDramaEpisode>> = runCatching {
            mapper.readValue<List<List<RawDramaEpisode>>>(arrayJson)
        }.getOrNull() ?: return emptyList()

        val tableNames = parseDramaTableNames(html)
        val tracks = mutableListOf<DramaSourceTrack>()
        rawTracks.forEachIndexed { trackIdx, rawEps ->
            val eps = rawEps.mapIndexedNotNull { epIdx, rawEp ->
                val decoded = decodeEncodedVideoUrl(rawEp.url)
                if (!isPlayableStreamUrl(decoded)) return@mapIndexedNotNull null
                val epName = rawEp.name?.trim().orEmpty().ifEmpty { "第${epIdx + 1}集" }
                DramaEpisode(
                    index = epIdx,
                    name = epName,
                    episodeNumber = parseEpisodeNumber(epName, epIdx + 1),
                    url = decoded,
                )
            }
            if (eps.isNotEmpty()) {
                val sourceName = tableNames.getOrNull(trackIdx)
                    ?.takeIf { it.isNotBlank() }
                    ?: "片源 ${trackIdx + 1}"
                tracks.add(
                    DramaSourceTrack(
                        sourceIndex = trackIdx,
                        sourceName = sourceName,
                        episodes = eps,
                    )
                )
            }
        }
        return tracks
    }

    private fun parseDramaTableNames(html: String): List<String> {
        val tablesJson = extractJsonArrayAfterKey(html, "tables") ?: return emptyList()
        val rawTables: List<RawDramaTable> = runCatching {
            mapper.readValue<List<RawDramaTable>>(tablesJson)
        }.getOrNull() ?: return emptyList()

        return rawTables.mapIndexed { idx, table ->
            val stripped = table.ht.orEmpty()
                .replace(htmlTagRegex, " ")
                .replace(multiSpaceRegex, " ")
                .trim()
            stripped.ifEmpty { "片源 ${idx + 1}" }
        }
    }

    private fun parseSeasons(doc: Document): List<SeasonRef> {
        val seasons = mutableListOf<SeasonRef>()
        val seenUrls = HashSet<String>()
        for (el in doc.select("#seasons .se-c .se-q a[href]")) {
            val url = resolveUrl(el.attr("href"))
            if (url.isBlank() || !seenUrls.add(url)) continue
            val numFromBadge = el.selectFirst(".se-t")?.text()?.trim()?.toIntOrNull()
            val titleText = el.selectFirst(".title")?.ownText()?.trim().orEmpty()
                .ifEmpty { el.text().trim() }
            val seasonNum = numFromBadge
                ?: seasonNumberRegex.find(titleText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: (seasons.size + 1)
            seasons.add(
                SeasonRef(
                    seasonNumber = seasonNum,
                    title = titleText.ifEmpty { "Season $seasonNum" },
                    url = url,
                )
            )
        }
        return seasons
    }

    /**
     * Collects all mirror streams for a specific episode across all available drama source tracks.
     * Matches by normalized episode name/number first, falling back to positional index.
     */
    fun resolveEpisodeStreams(
        tracks: List<DramaSourceTrack>,
        epIndex: Int,
        epName: String,
    ): List<StreamSource> {
        val normalizedTarget = normalizeEpisodeKey(epName)
        val targetNumber = parseEpisodeNumber(epName, epIndex + 1)
        val result = mutableListOf<StreamSource>()
        val seenUrls = HashSet<String>()

        for (track in tracks) {
            val matched = track.episodes.firstOrNull {
                normalizedTarget.isNotEmpty() && normalizeEpisodeKey(it.name) == normalizedTarget
            } ?: track.episodes.firstOrNull {
                it.episodeNumber == targetNumber
            } ?: track.episodes.getOrNull(epIndex)
                ?: continue

            if (!isPlayableStreamUrl(matched.url)) continue
            if (!seenUrls.add(matched.url)) continue
            result.add(
                StreamSource(
                    name = track.sourceName,
                    url = matched.url,
                    qualityHint = track.sourceName,
                    type = if (matched.url.contains(".m3u8", ignoreCase = true)) "hls" else "video",
                )
            )
        }
        return result
    }

    fun encodeEpisodePayload(pageUrl: String, epIndex: Int, epName: String): String {
        val cleanName = epName.replace("|", " ").trim()
        return "$pageUrl|$epIndex|$cleanName"
    }

    fun decodeEpisodePayload(data: String): EpisodePayload? {
        val parts = data.split('|', limit = 3)
        if (parts.size < 2) return null
        val url = resolveUrl(parts[0])
        val idx = parts[1].toIntOrNull() ?: return null
        val name = parts.getOrNull(2).orEmpty()
        if (url.isBlank() || idx < 0) return null
        return EpisodePayload(pageUrl = url, epIndex = idx, epName = name)
    }

    /**
     * Decodes mvffm's Vue `videourls` entries:
     * - Movie pages store `base64(encodeURIComponent(url))`
     * - Drama/Anime pages store `base64(url)`
     * - Plain `http(s)://` URLs pass through untouched
     */
    fun decodeEncodedVideoUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val b64Decoded = runCatching {
            String(decodeBase64(trimmed), StandardCharsets.UTF_8).trim()
        }.getOrDefault("")
        if (b64Decoded.isEmpty()) return ""
        if (b64Decoded.startsWith("http%3A", ignoreCase = true) ||
            b64Decoded.startsWith("https%3A", ignoreCase = true)
        ) {
            return runCatching {
                URLDecoder.decode(b64Decoded, StandardCharsets.UTF_8.name()).trim()
            }.getOrDefault(b64Decoded)
        }
        return b64Decoded
    }

    fun isPlayableStreamUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val lower = trimmed.lowercase()
        if (lower.contains("youtube.com/") || lower.contains("youtu.be/")) return false
        return true
    }

    /**
     * Extracts a balanced JSON array (`[...]`) immediately following `key:` in a JS script block.
     */
    internal fun extractJsonArrayAfterKey(html: String, key: String): String? {
        val keyRegex = Regex("""\b${Regex.escape(key)}\s*:\s*\[""")
        val match = keyRegex.find(html) ?: return null
        val start = match.range.last // index of '['
        var depth = 0
        var inString = false
        var escaped = false
        var quoteChar = '"'
        for (i in start until html.length) {
            val ch = html[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quoteChar) {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"', '\'' -> {
                    inString = true
                    quoteChar = ch
                }
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) {
                        return html.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun extractImageUrl(container: Element): String? {
        val img = container.selectFirst("img")
        val raw = img?.attr("data-lazy-src")?.takeIf { isRealImageUrl(it) }
            ?: img?.attr("data-src")?.takeIf { isRealImageUrl(it) }
            ?: img?.attr("data-original")?.takeIf { isRealImageUrl(it) }
            ?: img?.attr("src")?.takeIf { isRealImageUrl(it) }
            ?: container.selectFirst("noscript")?.let { ns ->
                Jsoup.parseBodyFragment(ns.html()).selectFirst("img")?.attr("src")?.takeIf { isRealImageUrl(it) }
            }
        return raw?.let { resolveUrl(it) }?.takeIf { it.isNotBlank() }
    }

    private fun isRealImageUrl(url: String?): Boolean {
        val t = url?.trim().orEmpty()
        return t.isNotEmpty() && !t.startsWith("data:", ignoreCase = true)
    }

    private fun detectHasNextPage(doc: Document, currentPage: Int): Boolean {
        val pag = doc.selectFirst("div.pagination") ?: return false
        val spanText = pag.selectFirst("span")?.text().orEmpty()
        pageOfRegex.find(spanText)?.let { m ->
            val cur = m.groupValues[1].toIntOrNull()
            val total = m.groupValues[2].toIntOrNull()
            if (cur != null && total != null) return cur < total
        }
        if (pag.selectFirst("a#nextpagination, a.arrow_pag[href]") != null) {
            val hasNextLink = pag.select("a[href]").any { a ->
                val text = a.text().trim()
                val num = text.toIntOrNull()
                (num != null && num > currentPage) || text.contains("下一頁") || a.id() == "nextpagination"
            }
            if (hasNextLink) return true
        }
        return pag.select("a.inactive[href], a[href]").any { a ->
            val num = a.text().trim().toIntOrNull()
            num != null && num > currentPage
        }
    }

    private fun classifyKindFromUrl(
        url: String,
        genres: List<String>,
        fallback: ItemKind,
    ): ItemKind {
        val lower = url.lowercase()
        val isAnimeTag = genres.any { it.contains("動漫") || it.contains("動畫") }
        return when {
            lower.contains("/movies/") -> ItemKind.MOVIE
            lower.contains("/tvshows/") -> if (isAnimeTag) ItemKind.ANIME else ItemKind.TVSHOW
            lower.contains("/drama/") -> if (isAnimeTag) ItemKind.ANIME else ItemKind.DRAMA
            else -> if (isAnimeTag) ItemKind.ANIME else fallback
        }
    }

    private fun normalizeEpisodeKey(label: String): String {
        val trimmed = label.trim()
        plainDigitsRegex.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        epNumberRegex.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it.toString() }
        return trimmed.lowercase()
    }

    fun parseEpisodeNumber(label: String, fallback: Int): Int {
        val trimmed = label.trim()
        epNumberRegex.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        plainDigitsRegex.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return fallback
    }

    fun extractEpisodeCount(status: String?): Int? {
        if (status.isNullOrBlank()) return null
        statusTotalRegex.find(status)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        statusUpdateRegex.find(status)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        epNumberRegex.find(status)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            return it.takeIf { n -> n in 1..9999 }
        }
        return null
    }

    fun parseQualityHint(vararg labels: String?): Int? {
        val combined = labels.filterNotNull().joinToString(" ").uppercase()
        return when {
            combined.contains("2160") || combined.contains("4K") -> 2160
            combined.contains("1440") || combined.contains("2K") -> 1440
            combined.contains("1080") || combined.contains("BD") || combined.contains("藍光") -> 1080
            combined.contains("720") -> 720
            combined.contains("576") -> 576
            combined.contains("480") -> 480
            combined.contains("360") -> 360
            else -> null
        }
    }

    private fun decodeBase64(input: String): ByteArray {
        val cleaned = input.filter { !it.isWhitespace() }
        val out = ByteArray((cleaned.length * 3) / 4)
        var outIdx = 0
        var buffer = 0
        var bits = 0
        for (ch in cleaned) {
            if (ch == '=') break
            val value = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> continue
            }
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out[outIdx++] = ((buffer shr bits) and 0xFF).toByte()
            }
        }
        return out.copyOf(outIdx)
    }
}
