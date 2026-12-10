package com.ymvid

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

internal object YmvidParser {
    const val MAIN_URL = "https://www.ymvid.com"
    const val BROWSER_CODE_COOKIE = "browser-code-v1"

    private const val XXTEA_DELTA = 0x9e3779b9.toInt()
    private val XXTEA_DEFAULT_KEY = "RuoYi_XXTEA_Key1".toByteArray(StandardCharsets.UTF_8)
    private val BASE64_URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()

    private val mapper = jacksonObjectMapper().apply {
        configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
    }

    private val playIdRegex = Regex("""/play/(\d+)(?:/(\d+))?""")
    private val yearRegex = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val tipsTotalRegex = Regex("""[全共]\s*(\d+)\s*[集話话回]""")
    private val tipsUpdateRegex = Regex("""(?:更新[到至]|至)\s*第?\s*(\d+)\s*[集話话回]""")
    private val epNumberRegex = Regex("""(?:第\s*|EP\s*)0*(\d+)(?:\s*[集話话回期])?""", RegexOption.IGNORE_CASE)
    private val plainDigitsRegex = Regex("""^0*(\d+)$""")
    private val nonEpisodeLabelRegex = Regex("""集|ova|oad|sp|剧场版|劇場版|电影|電影|正片""", RegexOption.IGNORE_CASE)

    data class ListingItem(
        val title: String,
        val url: String,
        val posterUrl: String?,
        val tag: String,
        val tips: String,
    )

    data class ListingPage(
        val items: List<ListingItem>,
        val hasNext: Boolean,
    )

    data class EpisodeEntry(
        val seriesId: String,
        val rawLabel: String,
        val displayName: String,
        val episodeNumber: Int,
        val playUrl: String,
        val encryptedPlayUrl: String,
    )

    data class PlayPageData(
        val videoId: String,
        val activeSeriesId: String,
        val title: String,
        val url: String,
        val posterUrl: String?,
        val year: Int?,
        val tags: List<String>,
        val status: String,
        val plot: String?,
        val episodes: List<EpisodeEntry>,
        val recommendations: List<ListingItem>,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RawApiStringResponse(
        val code: Int? = null,
        val msg: String? = null,
        val data: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RawApiIntResponse(
        val code: Int? = null,
        val msg: String? = null,
        val data: Int? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RawSubtitleItem(
        val name: String? = null,
        val url: String? = null,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RawSubtitleListResponse(
        val code: Int? = null,
        val data: List<RawSubtitleItem>? = null,
    )

    data class SubtitleEntry(
        val name: String,
        val url: String,
    )

    data class RewrittenM3u8(
        val playlistText: String,
        val segmentUrls: List<String>,
        val segmentDurationsMs: List<Long>,
        val auxiliaryUrls: List<String>,
    )

    private val extInfDurationRegex = Regex("""^#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
    private val tagUriAttrRegex = Regex("""URI="([^"]+)"""")

    fun resolveRelativeUrl(raw: String?, baseUrl: String): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> runCatching {
                java.net.URI(baseUrl).resolve(trimmed).toString()
            }.getOrElse { resolveUrl(trimmed) }
        }
    }

    /**
     * Rewrites an HLS media playlist so every segment URI points to a local proxy URL
     * while recording the upstream segment URLs and `#EXTINF` durations.
     */
    fun rewriteM3u8ForProxy(
        m3u8Text: String,
        baseUrl: String,
        segmentProxyUrl: (index: Int) -> String,
        auxiliaryProxyUrl: (index: Int) -> String = { idx -> segmentProxyUrl(idx) },
    ): RewrittenM3u8 {
        val segmentUrls = mutableListOf<String>()
        val segmentDurationsMs = mutableListOf<Long>()
        val auxiliaryUrls = mutableListOf<String>()
        val outLines = mutableListOf<String>()
        var pendingDurationMs = 0L

        for (rawLine in m3u8Text.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                outLines.add(line)
                continue
            }
            if (trimmed.startsWith("#")) {
                extInfDurationRegex.find(trimmed)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { secs ->
                    pendingDurationMs = (secs * 1000.0).toLong().coerceAtLeast(0L)
                }
                if (trimmed.contains("URI=\"")) {
                    val rewrittenTag = tagUriAttrRegex.replace(line) { match ->
                        val resolved = resolveRelativeUrl(match.groupValues[1], baseUrl)
                        if (resolved.isEmpty()) {
                            match.value
                        } else {
                            val auxIdx = auxiliaryUrls.size
                            auxiliaryUrls.add(resolved)
                            """URI="${auxiliaryProxyUrl(auxIdx)}""""
                        }
                    }
                    outLines.add(rewrittenTag)
                } else {
                    outLines.add(line)
                }
                continue
            }

            val resolvedSeg = resolveRelativeUrl(trimmed, baseUrl)
            if (resolvedSeg.isEmpty()) {
                outLines.add(line)
                continue
            }
            val segIdx = segmentUrls.size
            segmentUrls.add(resolvedSeg)
            segmentDurationsMs.add(pendingDurationMs)
            pendingDurationMs = 0L
            outLines.add(segmentProxyUrl(segIdx))
        }

        return RewrittenM3u8(
            playlistText = outLines.joinToString("\n"),
            segmentUrls = segmentUrls,
            segmentDurationsMs = segmentDurationsMs,
            auxiliaryUrls = auxiliaryUrls,
        )
    }

    fun parseSetCookieHeaders(setCookieHeaders: List<String>): Map<String, String> {
        if (setCookieHeaders.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (header in setCookieHeaders) {
            val firstPair = header.substringBefore(';').trim()
            val eqIdx = firstPair.indexOf('=')
            if (eqIdx <= 0) continue
            val key = firstPair.substring(0, eqIdx).trim()
            val value = firstPair.substring(eqIdx + 1).trim()
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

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

    fun encodeUrlParam(value: String): String {
        if (value.isEmpty()) return ""
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }

    /**
     * Builds a paginated listing URL from a filter path like `c1-s1-v1-l0-t0-y0/time_desc`.
     */
    fun buildListingUrl(categoryPath: String, page: Int): String {
        val safePage = page.coerceAtLeast(1)
        val cleaned = categoryPath.trim().removePrefix("/")
        return "$MAIN_URL/list/$safePage/$cleaned"
    }

    /**
     * Builds a Cantonese (`cat=1`) search URL on ymvid.com.
     */
    fun buildSearchUrl(query: String, page: Int = 1): String {
        val encoded = encodeUrlParam(query.trim())
        return if (page <= 1) {
            "$MAIN_URL/search?cat=1&keyword=$encoded"
        } else {
            "$MAIN_URL/search?cat=1&p=$page&keyword=$encoded"
        }
    }

    fun extractVideoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return playIdRegex.find(url)?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }
    }

    fun extractSeriesId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return playIdRegex.find(url)?.groupValues?.getOrNull(2)?.takeIf { it.isNotEmpty() }
    }

    fun parseListingPage(html: String): ListingPage {
        val doc = Jsoup.parse(html, MAIN_URL)
        val cards = doc.select("div.list-content div.grid-content").ifEmpty {
            doc.select("div.grid-content")
        }

        val items = mutableListOf<ListingItem>()
        val seenUrls = HashSet<String>()
        for (card in cards) {
            val item = parseListingCard(card) ?: continue
            if (seenUrls.add(item.url)) {
                items.add(item)
            }
        }

        val hasNext = hasNextPage(doc)
        return ListingPage(items = items, hasNext = hasNext)
    }

    private fun parseListingCard(card: Element): ListingItem? {
        val titleLink = card.selectFirst("div.title a[href]")
        val imgLink = card.selectFirst("div.img-container a[href]")
        val rawHref = titleLink?.attr("href")?.takeIf { it.isNotBlank() }
            ?: imgLink?.attr("href").orEmpty()
        val url = resolveUrl(rawHref)
        if (url.isBlank() || !url.contains("/play/")) return null

        val img = card.selectFirst("div.img-box img") ?: card.selectFirst("img")
        val title = titleLink?.attr("title")?.trim()?.takeIf { it.isNotEmpty() }
            ?: titleLink?.text()?.trim()?.takeIf { it.isNotEmpty() }
            ?: img?.attr("alt")?.trim().orEmpty()
        if (title.isBlank()) return null

        val rawPoster = img?.attr("data-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("data-original")?.takeIf { it.isNotBlank() }
            ?: img?.attr("src")?.takeIf { it.isNotBlank() }
        val posterUrl = rawPoster?.let { resolveUrl(it) }?.takeIf { it.isNotBlank() }

        val tag = card.selectFirst("span.tag")?.text()?.trim().orEmpty()
        val tips = card.selectFirst("span.tips")?.text()?.trim().orEmpty()

        return ListingItem(
            title = title,
            url = url,
            posterUrl = posterUrl,
            tag = tag,
            tips = tips,
        )
    }

    fun parseSearchPage(html: String): ListingPage {
        val doc = Jsoup.parse(html, MAIN_URL)
        val rows = doc.select("div.search-list div.item-row")

        val items = mutableListOf<ListingItem>()
        val seenUrls = HashSet<String>()
        for (row in rows) {
            val titleLink = row.selectFirst("div.item-title a[href]")
            val thumbLink = row.selectFirst("a.item-thumb[href]")
            val rawHref = titleLink?.attr("href")?.takeIf { it.isNotBlank() }
                ?: thumbLink?.attr("href").orEmpty()
            val url = resolveUrl(rawHref)
            if (url.isBlank() || !url.contains("/play/")) continue

            val title = titleLink?.text()?.trim().orEmpty()
            if (title.isBlank()) continue

            val img = row.selectFirst("a.item-thumb img") ?: row.selectFirst("img")
            val rawPoster = img?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: img?.attr("data-original")?.takeIf { it.isNotBlank() }
                ?: img?.attr("src")?.takeIf { it.isNotBlank() }
            val posterUrl = rawPoster?.let { resolveUrl(it) }?.takeIf { it.isNotBlank() }

            val tag = row.selectFirst("a.item-thumb span")?.text()?.trim().orEmpty()
            val tips = row.selectFirst("div.pic-tag em")?.text()?.trim().orEmpty()

            if (seenUrls.add(url)) {
                items.add(
                    ListingItem(
                        title = title,
                        url = url,
                        posterUrl = posterUrl,
                        tag = tag,
                        tips = tips,
                    )
                )
            }
        }

        val hasNext = hasNextPage(doc)
        return ListingPage(items = items, hasNext = hasNext)
    }

    private fun hasNextPage(doc: org.jsoup.nodes.Document): Boolean {
        return doc.selectFirst("ul.pagination li.next-item:not(.disabled) a[href]") != null
    }

    fun parsePlayPage(html: String, pageUrl: String): PlayPageData {
        val doc = Jsoup.parse(html, MAIN_URL)
        val mainDiv = doc.selectFirst("#main")
        val videoId = mainDiv?.attr("data-id")?.trim().orEmpty()
            .ifEmpty { extractVideoId(pageUrl).orEmpty() }
        val activeSeriesId = mainDiv?.attr("data-series-id")?.trim().orEmpty()
            .ifEmpty { extractSeriesId(pageUrl).orEmpty() }

        val title = doc.selectFirst(".media-info h1")?.text()?.trim().orEmpty()
        val img = doc.selectFirst(".media-thumb img")
        val posterUrl = (img?.attr("data-src")?.takeIf { it.isNotBlank() }
            ?: img?.attr("data-original")?.takeIf { it.isNotBlank() }
            ?: img?.attr("src")?.takeIf { it.isNotBlank() })
            ?.let { resolveUrl(it) }
            ?.takeIf { it.isNotBlank() }

        var year: Int? = null
        val tags = mutableListOf<String>()
        var status = ""

        for (row in doc.select(".media-info .type-row")) {
            val label = row.selectFirst("span.type")?.text()?.trim().orEmpty()
            val value = row.text().removePrefix(label).trim()
            when {
                label.startsWith("播出") -> {
                    year = yearRegex.find(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
                }
                label.startsWith("类型") || label.startsWith("類型") -> {
                    tags.addAll(
                        value.split('/', '、', ',')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                    )
                }
                label.startsWith("状态") || label.startsWith("狀態") -> {
                    status = value
                }
            }
        }

        val plot = doc.selectFirst(".intro-row .intro-detail")?.text()
            ?.replace("\u00A0", " ")
            ?.trim()
            ?.removePrefix("简介：")
            ?.removePrefix("簡介：")
            ?.removePrefix("简介:")
            ?.removePrefix("簡介:")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

        val episodes = mutableListOf<EpisodeEntry>()
        val seenSeriesIds = HashSet<String>()
        doc.select("ul.play-list li.item").forEachIndexed { idx, li ->
            val link = li.selectFirst("a[href]")
            val rawHref = link?.attr("href").orEmpty()
            val seriesId = li.attr("data-series-id").trim()
                .ifEmpty { extractSeriesId(rawHref).orEmpty() }
            if (seriesId.isEmpty() || !seenSeriesIds.add(seriesId)) return@forEachIndexed

            val encryptedPlayUrl = li.attr("data-play-url").trim()
            val playUrl = resolveUrl(rawHref).ifBlank {
                if (videoId.isNotEmpty()) "$MAIN_URL/play/$videoId/$seriesId" else ""
            }
            if (playUrl.isBlank()) return@forEachIndexed

            val rawLabel = link?.selectFirst("em")?.text()?.trim().orEmpty()
                .ifEmpty { link?.text()?.trim().orEmpty() }
                .ifEmpty { (idx + 1).toString() }
            val epNum = parseEpisodeNumber(rawLabel, idx + 1)
            val displayName = formatEpisodeLabel(rawLabel, epNum)

            episodes.add(
                EpisodeEntry(
                    seriesId = seriesId,
                    rawLabel = rawLabel,
                    displayName = displayName,
                    episodeNumber = epNum,
                    playUrl = playUrl,
                    encryptedPlayUrl = encryptedPlayUrl,
                )
            )
        }

        val recommendations = mutableListOf<ListingItem>()
        val seenRecUrls = HashSet<String>()
        for (recLi in doc.select("aside.play-aside .aside-body ul li")) {
            val titleLink = recLi.selectFirst(".title-box a[href]") ?: continue
            val recUrl = resolveUrl(titleLink.attr("href"))
            val recTitle = titleLink.text().trim()
            if (recUrl.isBlank() || !recUrl.contains("/play/") || recTitle.isBlank()) continue
            if (!seenRecUrls.add(recUrl)) continue

            val recImg = recLi.selectFirst("a.thumb img")
            val recPoster = (recImg?.attr("data-src")?.takeIf { it.isNotBlank() }
                ?: recImg?.attr("src")?.takeIf { it.isNotBlank() })
                ?.let { resolveUrl(it) }
                ?.takeIf { it.isNotBlank() }
            val recStatus = recLi.selectFirst(".status-box em.status")?.text()?.trim().orEmpty()

            recommendations.add(
                ListingItem(
                    title = recTitle,
                    url = recUrl,
                    posterUrl = recPoster,
                    tag = "",
                    tips = recStatus,
                )
            )
        }

        val canonicalUrl = if (videoId.isNotEmpty()) "$MAIN_URL/play/$videoId" else resolveUrl(pageUrl)

        return PlayPageData(
            videoId = videoId,
            activeSeriesId = activeSeriesId,
            title = title,
            url = canonicalUrl,
            posterUrl = posterUrl,
            year = year,
            tags = tags.distinct(),
            status = status,
            plot = plot,
            episodes = episodes,
            recommendations = recommendations,
        )
    }

    fun isMovieListing(item: ListingItem, categoryPath: String = ""): Boolean {
        if (categoryPath.contains("-v2-")) return true
        val tips = item.tips.trim()
        return tips == "全1集" || tips == "全一集" || tips.contains("剧场版") || tips.contains("劇場版")
    }

    fun isMovieContent(detail: PlayPageData): Boolean {
        if (detail.episodes.size != 1) return false
        val ep = detail.episodes.first()
        val label = ep.rawLabel.trim()
        if (label == "全1集" || label == "全一集" ||
            label.contains("剧场版") || label.contains("劇場版") ||
            label.contains("电影") || label.contains("電影") ||
            label.contains("正片") || label.contains("BD", ignoreCase = true) ||
            label.contains("HD", ignoreCase = true)
        ) {
            return true
        }
        val completed = detail.status.contains("完结") || detail.status.contains("完結")
        return completed && !plainDigitsRegex.matches(label)
    }

    fun extractEpisodeCount(tips: String?): Int? {
        if (tips.isNullOrBlank()) return null
        tipsTotalRegex.find(tips)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            return it.takeIf { n -> n in 1..9999 }
        }
        tipsUpdateRegex.find(tips)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            return it.takeIf { n -> n in 1..9999 }
        }
        epNumberRegex.find(tips)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
            return it.takeIf { n -> n in 1..9999 }
        }
        return null
    }

    fun parseEpisodeNumber(label: String, fallback: Int): Int {
        val trimmed = label.trim()
        plainDigitsRegex.matchEntire(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        epNumberRegex.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        tipsTotalRegex.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return fallback
    }

    fun formatEpisodeLabel(rawLabel: String, fallbackNumber: Int): String {
        val trimmed = rawLabel.trim()
        if (trimmed.isEmpty()) return "第${fallbackNumber}集"
        if (nonEpisodeLabelRegex.containsMatchIn(trimmed)) return trimmed
        if (plainDigitsRegex.matches(trimmed)) return "第${trimmed}集"
        return trimmed
    }

    fun generateBrowserCode(
        visitorId: String? = null,
        utcDate: String? = null,
    ): String {
        val id = visitorId?.takeIf { it.isNotBlank() }
            ?: UUID.randomUUID().toString().replace("-", "")
        val dateStr = utcDate?.takeIf { it.isNotBlank() } ?: currentUtcDateString()
        return xxteaEncrypt("${id}_$dateStr")
    }

    private fun currentUtcDateString(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    fun parseSecureKeyResponse(jsonText: String): String? {
        if (jsonText.isBlank()) return null
        return runCatching {
            val resp: RawApiStringResponse = mapper.readValue(jsonText)
            if (resp.code != 0 || resp.data.isNullOrBlank()) return null
            xxteaDecrypt(resp.data)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun parseSubtitleListResponse(jsonText: String): List<SubtitleEntry> {
        if (jsonText.isBlank()) return emptyList()
        return runCatching {
            val resp: RawSubtitleListResponse = mapper.readValue(jsonText)
            if (resp.code != 0 || resp.data.isNullOrEmpty()) return emptyList()
            val result = mutableListOf<SubtitleEntry>()
            val seenNames = HashSet<String>()
            for (item in resp.data) {
                val name = item.name?.trim().orEmpty()
                val url = resolveUrl(item.url)
                if (name.isEmpty() || url.isEmpty()) continue
                if (seenNames.add(name)) {
                    result.add(SubtitleEntry(name = name, url = url))
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    fun buildStreamUrl(
        encryptedPlayUrl: String,
        secureKey: String,
        videoId: String,
        baseUrl: String = MAIN_URL,
    ): String? {
        val decrypted = xxteaDecrypt(encryptedPlayUrl)?.trim().orEmpty()
        if (decrypted.isEmpty() || secureKey.isBlank() || videoId.isBlank()) return null
        val basePath = decrypted.substringBefore("?t=").trim()
        if (basePath.isEmpty()) return null
        val resolvedBase = resolveRelativeUrl(basePath, baseUrl)
        return "$resolvedBase?t=${encodeUrlParam(secureKey)}&vId=$videoId"
    }

    fun parseCookieHeader(rawCookie: String?): Map<String, String> {
        if (rawCookie.isNullOrBlank()) return emptyMap()
        val sanitized = rawCookie
            .replace("\r", " ")
            .replace("\n", " ")
            .trim()
            .let { s ->
                if (s.startsWith("cookie:", ignoreCase = true)) s.substring(7).trim() else s
            }
            .let { s ->
                if (s.startsWith("-b ")) s.substring(3).trim() else s
            }
            .trim('\'', '"')
        val result = linkedMapOf<String, String>()
        for (part in sanitized.split(';')) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim().trim('\'', '"')
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    fun formatCookieHeader(cookies: Map<String, String>): String =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    /**
     * Merges updated session cookies returned by the server (e.g. refreshed JSESSIONID or
     * X-AUTH-TOKEN) into an existing saved cookie header. Returns null if nothing changed.
     */
    fun mergeUpdatedSessionCookies(
        rawSavedCookie: String?,
        responseCookies: Map<String, String>,
    ): String? {
        if (rawSavedCookie.isNullOrBlank() || responseCookies.isEmpty()) return null
        val merged = parseCookieHeader(rawSavedCookie).toMutableMap()
        if (merged.isEmpty()) return null
        var changed = false
        for ((key, value) in responseCookies) {
            val trimmedKey = key.trim()
            val trimmedVal = value.trim()
            if (trimmedVal.isEmpty()) continue
            val isSessionCookie = trimmedKey.equals("JSESSIONID", ignoreCase = true) ||
                trimmedKey.equals("X-AUTH-TOKEN", ignoreCase = true) ||
                trimmedKey.equals(BROWSER_CODE_COOKIE, ignoreCase = true)
            if (!isSessionCookie) continue
            val existingKey = merged.keys.firstOrNull { it.equals(trimmedKey, ignoreCase = true) }
            val currentVal = existingKey?.let { merged[it] }
            if (currentVal != trimmedVal) {
                if (existingKey != null && existingKey != trimmedKey) {
                    merged.remove(existingKey)
                }
                merged[trimmedKey] = trimmedVal
                changed = true
            }
        }
        return if (changed) formatCookieHeader(merged) else null
    }

    fun isLoggedInCheckResponse(jsonText: String?): Boolean {
        if (jsonText.isNullOrBlank()) return false
        return runCatching {
            val root = mapper.readTree(jsonText)
            if (root.path("code").asInt(-1) != 0) return false
            val data = root.path("data")
            when {
                data.isBoolean -> data.asBoolean()
                data.isNumber -> data.asInt() == 1
                data.isTextual -> {
                    val text = data.asText("").trim()
                    text == "1" || text.equals("true", ignoreCase = true)
                }
                else -> false
            }
        }.getOrDefault(false)
    }

    fun isAuthenticatedListingResponse(finalUrl: String, html: String): Boolean {
        if (finalUrl.contains("/login", ignoreCase = true)) return false
        return parseListingPage(html).items.isNotEmpty()
    }

    enum class PlayStatusResult {
        LOGGED_IN,
        GUEST,
        ERROR,
    }

    fun extractBrowserCode(rawCookie: String?): String? {
        return parseCookieHeader(rawCookie).entries
            .firstOrNull { it.key.equals(BROWSER_CODE_COOKIE, ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
    }

    fun ensureBrowserCodeCookie(rawCookie: String?, browserCode: String): String {
        val parsed = parseCookieHeader(rawCookie).toMutableMap()
        val hasExisting = parsed.keys.any { it.equals(BROWSER_CODE_COOKIE, ignoreCase = true) }
        if (!hasExisting && browserCode.isNotBlank()) {
            parsed[BROWSER_CODE_COOKIE] = browserCode.trim()
        }
        return formatCookieHeader(parsed)
    }

    /**
     * Merges saved account cookies with a guaranteed `browser-code-v1` entry.
     * Reuses the saved `browser-code-v1` if present so it stays bound to the login session;
     * otherwise uses the provided fallback browser code.
     */
    fun resolveSessionCookies(
        rawSavedCookie: String?,
        fallbackBrowserCode: () -> String = { generateBrowserCode() },
    ): Pair<String, Map<String, String>> {
        val parsed = parseCookieHeader(rawSavedCookie).toMutableMap()
        val existingCode = parsed.entries
            .firstOrNull { it.key.equals(BROWSER_CODE_COOKIE, ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotBlank() }
        val browserCode = existingCode ?: fallbackBrowserCode()
        if (existingCode == null) {
            parsed[BROWSER_CODE_COOKIE] = browserCode
        }
        return browserCode to parsed
    }

    fun buildCheckPlayStatusPayload(
        videoId: String,
        seriesId: String,
        sessionId: String,
    ): Map<String, String> = mapOf(
        "videoId" to videoId,
        "id" to seriesId,
        "sessionId" to sessionId,
    )

    fun buildCheckPlayStatusJson(
        videoId: String,
        seriesId: String,
        sessionId: String,
    ): String = mapper.writeValueAsString(
        buildCheckPlayStatusPayload(videoId, seriesId, sessionId)
    )

    private fun escapeJsString(value: String): String = buildString(value.length + 8) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '\'' -> append("\\'")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '<' -> append("\\u003C")
                '>' -> append("\\u003E")
                else -> append(ch)
            }
        }
    }

    /**
     * Builds a tiny same-origin bootstrap page for WebView.loadDataWithBaseURL("https://www.ymvid.com/", ...)
     * that seeds `localStorage["browser-code-v1"]` and cookie `browser-code-v1` BEFORE `/login` loads,
     * so `script.js`'s `getBrowserCode()` uses the chosen code instead of regenerating the deterministic
     * Android TV FingerprintJS visitorId.
     */
    fun buildWebViewBootstrapHtml(browserCode: String, targetUrl: String): String {
        val safeCode = escapeJsString(browserCode.trim())
        val safeUrl = escapeJsString(targetUrl.trim())
        return """<!DOCTYPE html><html><head><meta charset="utf-8"></head><body><script>
try {
  localStorage.setItem('$BROWSER_CODE_COOKIE', '$safeCode');
  document.cookie = '$BROWSER_CODE_COOKIE=$safeCode; max-age=2592000; Path=/';
} catch (e) {}
window.location.replace('$safeUrl');
</script></body></html>"""
    }

    fun parseCheckPlayStatus(jsonText: String?): PlayStatusResult {
        if (jsonText.isNullOrBlank()) return PlayStatusResult.ERROR
        return runCatching {
            val root = mapper.readTree(jsonText)
            if (root.path("code").asInt(-1) != 0) return PlayStatusResult.ERROR
            val data = root.path("data")
            val loggedIn = when {
                data.isBoolean -> data.asBoolean()
                data.isNumber -> data.asInt() == 1
                data.isTextual -> {
                    val text = data.asText("").trim()
                    text == "1" || text.equals("true", ignoreCase = true)
                }
                else -> false
            }
            if (loggedIn) PlayStatusResult.LOGGED_IN else PlayStatusResult.GUEST
        }.getOrDefault(PlayStatusResult.ERROR)
    }

    fun isCheckPlayStatusOk(jsonText: String?): Boolean {
        return parseCheckPlayStatus(jsonText) != PlayStatusResult.ERROR
    }

    fun isMaintenanceOrRateLimited(statusCode: Int, body: String?): Boolean {
        if (statusCode == 429 || statusCode == 503) return true
        val text = body?.trim().orEmpty()
        if (text.isEmpty()) return statusCode >= 500
        // Normal JSON API responses or rendered listing/search/play pages are not maintenance pages
        if (text.startsWith("{") || text.startsWith("[")) return false
        if (text.contains("grid-content") || text.contains("play-list") || text.contains("search-list")) {
            return false
        }
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("under maintenance") ||
            lower.contains("too many requests") ||
            lower.contains("系统维护") ||
            lower.contains("系統維護") ||
            lower.contains("网站维护") ||
            lower.contains("網站維護") ||
            lower.contains("维护中") ||
            lower.contains("維護中") ||
            lower.contains("访问过于频繁") ||
            lower.contains("訪問過於頻繁") ||
            lower.contains("请求过于频繁") ||
            lower.contains("請求過於頻繁")
    }

    fun xxteaEncrypt(plainText: String, key: ByteArray = XXTEA_DEFAULT_KEY): String {
        if (plainText.isEmpty()) return ""
        val dataBytes = plainText.toByteArray(StandardCharsets.UTF_8)
        val v = toIntArray(dataBytes, includeLength = true)
        val k = toIntArray(fixKey(key), includeLength = false)
        val encrypted = encryptIntArray(v, k)
        val outBytes = toByteArray(encrypted, includeLength = false) ?: return ""
        return encodeBase64Url(outBytes)
    }

    fun xxteaDecrypt(cipherText: String?, key: ByteArray = XXTEA_DEFAULT_KEY): String? {
        if (cipherText.isNullOrEmpty()) return ""
        return runCatching {
            val dataBytes = decodeBase64Url(cipherText)
            if (dataBytes.isEmpty()) return ""
            val v = toIntArray(dataBytes, includeLength = false)
            val k = toIntArray(fixKey(key), includeLength = false)
            val decrypted = decryptIntArray(v, k)
            val plainBytes = toByteArray(decrypted, includeLength = true) ?: return null
            String(plainBytes, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun fixKey(key: ByteArray): ByteArray {
        if (key.isEmpty()) return XXTEA_DEFAULT_KEY
        if (key.size == 16) return key
        val fixed = ByteArray(16)
        System.arraycopy(key, 0, fixed, 0, minOf(key.size, 16))
        return fixed
    }

    private fun toIntArray(data: ByteArray, includeLength: Boolean): IntArray {
        val n = if ((data.size and 3) == 0) data.size ushr 2 else (data.size ushr 2) + 1
        val result = if (includeLength) {
            IntArray(n + 1).also { it[n] = data.size }
        } else {
            IntArray(n)
        }
        for (i in data.indices) {
            result[i ushr 2] = result[i ushr 2] or ((data[i].toInt() and 0xFF) shl ((i and 3) shl 3))
        }
        return result
    }

    private fun toByteArray(data: IntArray, includeLength: Boolean): ByteArray? {
        var n = data.size shl 2
        if (includeLength) {
            val m = data[data.size - 1]
            n -= 4
            if (m < n - 3 || m > n) return null
            n = m
        }
        val result = ByteArray(n)
        for (i in 0 until n) {
            result[i] = ((data[i ushr 2] ushr ((i and 3) shl 3)) and 0xFF).toByte()
        }
        return result
    }

    private fun mx(sum: Int, y: Int, z: Int, p: Int, e: Int, k: IntArray): Int {
        val part1 = ((z ushr 5) xor (y shl 2)) + ((y ushr 3) xor (z shl 4))
        val part2 = (sum xor y) + (k[(p and 3) xor e] xor z)
        return part1 xor part2
    }

    private fun encryptIntArray(v: IntArray, k: IntArray): IntArray {
        val n = v.size - 1
        if (n < 1) return v
        var z = v[n]
        var y: Int
        var sum = 0
        var e: Int
        var q = 6 + 52 / (n + 1)
        while (q-- > 0) {
            sum += XXTEA_DELTA
            e = (sum ushr 2) and 3
            for (p in 0 until n) {
                y = v[p + 1]
                v[p] += mx(sum, y, z, p, e, k)
                z = v[p]
            }
            y = v[0]
            v[n] += mx(sum, y, z, n, e, k)
            z = v[n]
        }
        return v
    }

    private fun decryptIntArray(v: IntArray, k: IntArray): IntArray {
        val n = v.size - 1
        if (n < 1) return v
        var y = v[0]
        var z: Int
        var e: Int
        val q = 6 + 52 / (n + 1)
        var sum = q * XXTEA_DELTA
        while (sum != 0) {
            e = (sum ushr 2) and 3
            for (p in n downTo 1) {
                z = v[p - 1]
                v[p] -= mx(sum, y, z, p, e, k)
                y = v[p]
            }
            z = v[n]
            v[0] -= mx(sum, y, z, 0, e, k)
            y = v[0]
            sum -= XXTEA_DELTA
        }
        return v
    }

    private fun encodeBase64Url(input: ByteArray): String {
        val sb = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i++].toInt() and 0xFF
            val hasB1 = i < input.size
            val b1 = if (hasB1) input[i++].toInt() and 0xFF else 0
            val hasB2 = i < input.size
            val b2 = if (hasB2) input[i++].toInt() and 0xFF else 0

            sb.append(BASE64_URL_ALPHABET[b0 ushr 2])
            sb.append(BASE64_URL_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (hasB1) {
                sb.append(BASE64_URL_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
            }
            if (hasB2) {
                sb.append(BASE64_URL_ALPHABET[b2 and 0x3F])
            }
        }
        return sb.toString()
    }

    private fun decodeBase64Url(input: String): ByteArray {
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
