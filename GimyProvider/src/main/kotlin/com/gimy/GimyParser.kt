package com.gimy

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal object GimyParser {
    const val MAIN_URL = "https://gimyai.tw"

    private val mapper = jacksonObjectMapper().apply {
        configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
    }

    private val yearRegex = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val epNumberRegex = Regex("""(?:第\s*|EP\s*)(\d+)(?:\s*[集話回期])?""", RegexOption.IGNORE_CASE)
    private val plainDigitsRegex = Regex("""^0*(\d+)$""")
    private val statusTotalRegex = Regex("""[全共]\s*(\d+)\s*[集話回]""")
    private val statusUpdateRegex = Regex("""(?:更新至|至)\s*第?\s*(\d+)\s*[集話回]""")
    private val playerAaaaRegex = Regex("""var\s+player_aaaa\s*=\s*(\{.*?\})\s*;""", setOf(RegexOption.DOT_MATCHES_ALL))

    private val NON_DIRECT_PARSE_HOSTS = setOf(
        "iqiyi.com",
        "bilibili.com",
        "v.qq.com",
        "sohu.com",
        "pptv.com",
        "letv.com",
        "xigua.com",
        "mgtv.com",
        "v.youku.com",
        "youku.com",
    )

    private val PROPRIETARY_ROUTE_MARKERS = listOf(
        "藍光線路",
        "超清線路",
        "高清線路",
        "4K線路",
        "特清線路",
        "qsvip",
    )

    data class ListingItem(
        val title: String,
        val url: String,
        val posterUrl: String?,
        val status: String,
        val meta: String,
    )

    data class ListingPage(
        val items: List<ListingItem>,
        val hasNext: Boolean,
    )

    data class RouteEpisode(
        val label: String,
        val playUrl: String,
        val episodeNumber: Int,
    )

    data class PlayRoute(
        val sid: String,
        val name: String,
        val episodes: List<RouteEpisode>,
    )

    data class DetailData(
        val title: String,
        val url: String,
        val posterUrl: String?,
        val status: String,
        val category: String,
        val breadcrumbs: List<String>,
        val year: Int?,
        val area: String,
        val language: String,
        val actors: List<String>,
        val directors: List<String>,
        val plot: String?,
        val routes: List<PlayRoute>,
        val recommendations: List<ListingItem>,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RawGpeLine(
        val sid: Int? = null,
        val nid: Int? = null,
        val from: String? = null,
        val name: String? = null,
        val ep: String? = null,
        val url: String? = null,
        val href: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RawPlayerAaaa(
        val url: String? = null,
        val from: String? = null,
        val encrypt: Int? = 0,
    )

    data class StreamLink(
        val routeName: String,
        val epLabel: String,
        val url: String,
        val from: String,
    )

    fun resolveUrl(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "$MAIN_URL$trimmed"
            else -> "$MAIN_URL/$trimmed"
        }
    }

    fun encodeUrlSegment(value: String): String {
        if (value.isEmpty()) return ""
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }

    /**
     * Builds a Gimy listing URL from a compact spec:
     * - `genre:<id>` -> `/genre/<id>.html` (page 1) or `/genre/<id>-<page>.html` (page > 1)
     * - `explore:<typeId>[:<area>[:<sortBy>[:<year>]]]` -> `/explore/<12 dash-separated slots>.html`
     */
    fun buildListingUrl(spec: String, page: Int): String {
        val safePage = page.coerceAtLeast(1)
        val parts = spec.split(':')
        return when (parts.firstOrNull()) {
            "genre" -> {
                val genreId = parts.getOrNull(1).orEmpty()
                if (safePage <= 1) "$MAIN_URL/genre/$genreId.html"
                else "$MAIN_URL/genre/$genreId-$safePage.html"
            }
            "explore" -> {
                val typeId = parts.getOrNull(1).orEmpty()
                val area = encodeUrlSegment(parts.getOrNull(2).orEmpty())
                val sortBy = parts.getOrNull(3).orEmpty()
                val year = parts.getOrNull(4).orEmpty()
                val pageSlot = if (safePage > 1) safePage.toString() else ""
                val slots = arrayOf(
                    typeId,
                    area,
                    sortBy,
                    "",
                    "",
                    "",
                    "",
                    "",
                    pageSlot,
                    "",
                    "",
                    year,
                )
                "$MAIN_URL/explore/${slots.joinToString("-")}.html"
            }
            else -> resolveUrl(spec)
        }
    }

    fun buildSearchUrl(query: String, page: Int = 1): String {
        val encoded = encodeUrlSegment(query.trim())
        return if (page <= 1) {
            "$MAIN_URL/find/-------------.html?wd=$encoded"
        } else {
            "$MAIN_URL/find/-------------.html?wd=$encoded&page=$page"
        }
    }

    fun parseListingPage(html: String, page: Int = 1): ListingPage {
        val doc = Jsoup.parse(html, MAIN_URL)
        val grids = doc.select("main div.grid")
        val targetGrids = when {
            grids.isEmpty() -> doc.select("div.grid")
            page > 1 && grids.size > 1 -> listOf(grids.last()!!)
            else -> grids
        }

        val cards = if (targetGrids.isNotEmpty()) {
            targetGrids.flatMap { it.select(".poster") }
        } else {
            doc.select("main .poster").ifEmpty { doc.select(".poster") }
        }

        val items = mutableListOf<ListingItem>()
        val seenUrls = HashSet<String>()
        for (card in cards) {
            val item = parsePosterCard(card) ?: continue
            if (seenUrls.add(item.url)) {
                items.add(item)
            }
        }

        val hasNext = doc.selectFirst("nav.pager a[rel=next]") != null ||
            doc.select("nav.pager a").any { it.text().contains("下一頁") }

        return ListingPage(items = items, hasNext = hasNext)
    }

    private fun parsePosterCard(card: Element): ListingItem? {
        val rawHref = card.attr("href").takeIf { it.isNotBlank() }
            ?: card.selectFirst("h3.poster__title a[href]")?.attr("href")?.takeIf { it.isNotBlank() }
            ?: card.selectFirst("a[href*=/detail/]")?.attr("href")?.takeIf { it.isNotBlank() }
            ?: card.selectFirst("a[href]")?.attr("href")
        val url = resolveUrl(rawHref)
        if (url.isBlank() || !url.contains("/detail/")) return null

        val img = card.selectFirst("img")
        val title = card.selectFirst("h3.poster__title")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: img?.attr("alt")?.trim().orEmpty()
        if (title.isBlank()) return null

        val rawPoster = img?.attr("data-original")?.takeIf { it.isNotBlank() }
            ?: img?.attr("data-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("src")?.takeIf { it.isNotBlank() }
        val posterUrl = rawPoster?.let { resolveUrl(it) }?.takeIf { it.isNotBlank() }

        val status = card.selectFirst("span.poster__status")?.text()?.trim().orEmpty()
        val meta = card.selectFirst("p.poster__meta")?.text()?.trim().orEmpty()

        return ListingItem(
            title = title,
            url = url,
            posterUrl = posterUrl,
            status = status,
            meta = meta,
        )
    }

    fun parseDetailPage(html: String, pageUrl: String): DetailData {
        val doc = Jsoup.parse(html, MAIN_URL)
        val title = doc.selectFirst("h1.detail__title")?.text()?.trim().orEmpty()
        val img = doc.selectFirst(".detail__poster img")
        val posterUrl = (img?.attr("data-original")?.takeIf { it.isNotBlank() }
            ?: img?.attr("src")?.takeIf { it.isNotBlank() })
            ?.let { resolveUrl(it) }
            ?.takeIf { it.isNotBlank() }

        val breadcrumbs = doc.select("nav.crumb a")
            .map { it.text().trim() }
            .filter { it.isNotEmpty() && it != "首頁" }

        var status = ""
        var category = ""
        var year: Int? = null
        var area = ""
        var language = ""
        val actors = mutableListOf<String>()
        val directors = mutableListOf<String>()

        for (metaDiv in doc.select(".detail__meta > div")) {
            val label = metaDiv.selectFirst("dt, span.k")?.text()?.trim().orEmpty()
            val valueEl = metaDiv.selectFirst("dd") ?: metaDiv
            val fullText = if (valueEl !== metaDiv) {
                valueEl.text().trim()
            } else {
                metaDiv.text().removePrefix(label).trim()
            }
            when {
                label.startsWith("狀態") -> status = fullText
                label.startsWith("類別") -> {
                    category = valueEl.selectFirst("a")?.text()?.trim().orEmpty()
                        .ifEmpty { fullText.substringBefore("·").trim() }
                    year = yearRegex.find(fullText)?.groupValues?.getOrNull(1)?.toIntOrNull()
                }
                label.startsWith("地區") -> area = fullText
                label.startsWith("語言") -> language = fullText
                label.startsWith("主演") -> {
                    val links = valueEl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() }
                    if (links.isNotEmpty()) {
                        actors.addAll(links)
                    } else if (fullText.isNotEmpty()) {
                        actors.addAll(fullText.split("、", ",").map { it.trim() }.filter { it.isNotEmpty() })
                    }
                }
                label.startsWith("導演") -> {
                    val links = valueEl.select("a").map { it.text().trim() }.filter { it.isNotEmpty() }
                    if (links.isNotEmpty()) {
                        directors.addAll(links)
                    } else if (fullText.isNotEmpty()) {
                        directors.addAll(fullText.split("、", ",").map { it.trim() }.filter { it.isNotEmpty() })
                    }
                }
            }
        }

        val plot = doc.selectFirst("[data-desc]")?.text()
            ?.replace("\u00A0", " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val routes = parseRoutes(doc)

        val recommendations = mutableListOf<ListingItem>()
        val seenRecUrls = HashSet<String>()
        for (block in doc.select(".block")) {
            val blockTitle = block.selectFirst("h2.block__title")?.text()?.trim().orEmpty()
            if (blockTitle.contains("推薦") || blockTitle.contains("猜你喜歡")) {
                for (card in block.select(".poster")) {
                    val item = parsePosterCard(card) ?: continue
                    if (seenRecUrls.add(item.url)) {
                        recommendations.add(item)
                    }
                }
            }
        }

        return DetailData(
            title = title,
            url = resolveUrl(pageUrl),
            posterUrl = posterUrl,
            status = status,
            category = category,
            breadcrumbs = breadcrumbs,
            year = year,
            area = area,
            language = language,
            actors = actors,
            directors = directors,
            plot = plot,
            routes = routes,
            recommendations = recommendations,
        )
    }

    private fun parseRoutes(doc: org.jsoup.nodes.Document): List<PlayRoute> {
        val container = doc.selectFirst("div.eps-all") ?: doc
        val routeDivs = container.select("div.episodes-route[data-route-sid]")
        val routes = mutableListOf<PlayRoute>()
        val seenSids = HashSet<String>()

        for (routeDiv in routeDivs) {
            // Skip .eps-auto duplicates if we fell back to full doc
            if (routeDiv.parents().any { it.hasClass("eps-auto") }) continue
            val sid = routeDiv.attr("data-route-sid").trim()
            if (sid.isNotEmpty() && !seenSids.add(sid)) continue

            val prevTitleEl = routeDiv.previousElementSibling()
                ?.takeIf { it.hasClass("route-title") }
            val routeName = prevTitleEl?.ownText()?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: prevTitleEl?.text()?.trim().orEmpty()
                    .ifEmpty { "線路 $sid" }

            val eps = routeDiv.select("a.ep[href]").mapIndexedNotNull { idx, a ->
                val playUrl = resolveUrl(a.attr("href"))
                if (playUrl.isBlank()) return@mapIndexedNotNull null
                val label = a.text().trim().ifEmpty { "第${idx + 1}集" }
                RouteEpisode(
                    label = label,
                    playUrl = playUrl,
                    episodeNumber = parseEpisodeNumber(label, idx + 1),
                )
            }
            if (eps.isNotEmpty()) {
                routes.add(PlayRoute(sid = sid, name = routeName, episodes = eps))
            }
        }

        // Fallback: if no episodes found in .eps-all / regular blocks, try .eps-auto
        if (routes.isEmpty()) {
            doc.selectFirst(".eps-auto div.episodes-route")?.let { autoDiv ->
                val sid = autoDiv.attr("data-route-sid").trim().ifEmpty { "1" }
                val eps = autoDiv.select("a.ep[href]").mapIndexedNotNull { idx, a ->
                    val playUrl = resolveUrl(a.attr("href"))
                    if (playUrl.isBlank()) return@mapIndexedNotNull null
                    val label = a.text().trim().ifEmpty { "第${idx + 1}集" }
                    RouteEpisode(
                        label = label,
                        playUrl = playUrl,
                        episodeNumber = parseEpisodeNumber(label, idx + 1),
                    )
                }
                if (eps.isNotEmpty()) {
                    routes.add(PlayRoute(sid = sid, name = "預設線路", episodes = eps))
                }
            }
        }
        return routes
    }

    fun selectPrimaryRoute(routes: List<PlayRoute>): PlayRoute? {
        if (routes.isEmpty()) return null
        val directRoutes = routes.filterNot { isProprietaryRoute(it.name) }
        val pool = directRoutes.ifEmpty { routes }
        return pool.maxByOrNull { it.episodes.size }
    }

    private fun isProprietaryRoute(name: String): Boolean {
        return PROPRIETARY_ROUTE_MARKERS.any { marker ->
            name.contains(marker, ignoreCase = true)
        }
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

    fun isMovieContent(detail: DetailData, primaryRoute: PlayRoute?): Boolean {
        val epCount = primaryRoute?.episodes?.size ?: 0
        if (epCount > 1) return false
        val isMovieBreadcrumb = detail.breadcrumbs.any { it.contains("電影") } ||
            detail.category.contains("電影") ||
            detail.category.endsWith("片")
        if (isMovieBreadcrumb) return true
        if (epCount == 1) {
            val epLabel = primaryRoute?.episodes?.firstOrNull()?.label.orEmpty()
            val statusText = detail.status
            if (epLabel.contains("正片") || epLabel.contains("HD", ignoreCase = true) ||
                statusText.contains("正片") || statusText.contains("HD", ignoreCase = true) ||
                statusText.contains("TC", ignoreCase = true) || statusText.contains("TS", ignoreCase = true) ||
                statusText.contains("劇場版")
            ) {
                return true
            }
        }
        return false
    }

    fun parsePlayPageStreams(html: String): List<StreamLink> {
        val doc = Jsoup.parse(html, MAIN_URL)
        val result = mutableListOf<StreamLink>()
        val seenUrls = HashSet<String>()

        // Primary: <script id="gpe-lines" type="application/json">[...]</script>
        val gpeJson = doc.selectFirst("script#gpe-lines")?.data()?.trim().orEmpty()
        if (gpeJson.startsWith("[")) {
            runCatching {
                val lines: List<RawGpeLine> = mapper.readValue(gpeJson)
                for (line in lines) {
                    val rawUrl = line.url?.trim().orEmpty()
                    if (!isDirectPlayableUrl(rawUrl)) continue
                    if (!seenUrls.add(rawUrl)) continue
                    val routeName = line.name?.trim()
                        ?.ifEmpty { line.from?.trim().orEmpty() }
                        ?.ifEmpty { "線路 ${line.sid ?: ""}".trim() }
                        .orEmpty()
                    result.add(
                        StreamLink(
                            routeName = routeName,
                            epLabel = line.ep?.trim().orEmpty(),
                            url = rawUrl,
                            from = line.from?.trim().orEmpty(),
                        )
                    )
                }
            }
        }

        // Fallback: var player_aaaa = {...};
        if (result.isEmpty()) {
            playerAaaaRegex.find(html)?.groupValues?.getOrNull(1)?.let { json ->
                runCatching {
                    val data: RawPlayerAaaa = mapper.readValue(json)
                    val decodedUrl = decodePlayerUrl(data.url.orEmpty(), data.encrypt ?: 0)
                    if (isDirectPlayableUrl(decodedUrl) && seenUrls.add(decodedUrl)) {
                        result.add(
                            StreamLink(
                                routeName = data.from?.trim().orEmpty().ifEmpty { "Gimy" },
                                epLabel = "",
                                url = decodedUrl,
                                from = data.from?.trim().orEmpty(),
                            )
                        )
                    }
                }
            }
        }

        return result
    }

    private fun decodePlayerUrl(raw: String, encrypt: Int): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            when (encrypt) {
                1 -> URLDecoder.decode(trimmed, StandardCharsets.UTF_8.name())
                2 -> {
                    val b64Decoded = String(decodeBase64(trimmed), StandardCharsets.UTF_8)
                    URLDecoder.decode(b64Decoded, StandardCharsets.UTF_8.name())
                }
                else -> trimmed
            }
        }.getOrDefault(trimmed)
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

    fun isDirectPlayableUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val lower = trimmed.lowercase()
        if (NON_DIRECT_PARSE_HOSTS.any { lower.contains(it) }) return false
        return true
    }

    fun parseCookieHeader(rawCookie: String?): Map<String, String> {
        if (rawCookie.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (part in rawCookie.split(';')) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    fun parseQualityHint(vararg labels: String?): Int? {
        val combined = labels.filterNotNull().joinToString(" ").uppercase()
        return when {
            combined.contains("2160") || combined.contains("4K") -> 2160
            combined.contains("1440") || combined.contains("2K") -> 1440
            combined.contains("1080") -> 1080
            combined.contains("720") -> 720
            combined.contains("576") -> 576
            combined.contains("480") -> 480
            combined.contains("360") -> 360
            else -> null
        }
    }
}
