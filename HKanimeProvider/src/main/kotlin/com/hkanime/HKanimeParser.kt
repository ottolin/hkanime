package com.hkanime

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.jsoup.Jsoup
import java.nio.charset.StandardCharsets

internal object HKanimeParser {
    const val MAIN_URL = "https://www.hkanime.com"
    const val FALLBACK_POSTER = "https://www.hkanime.com/img/Gemini_Generated_Image_32izcd32izcd32iz4.png"

    private val mapper = jacksonObjectMapper().apply {
        configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
    }

    private val seriesIdXRegex = Regex("""(\d+)x\d+x\d+""", RegexOption.IGNORE_CASE)
    private val digitsOnlyRegex = Regex("""^\d+$""")
    private val epPrefixRegex = Regex("""^EP([0-9.]+(?:-[0-9.]+)?)\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val zhEpPrefixRegex = Regex("""^第\s*(\d+)\s*[集話回]\s*(.*)$""")
    private val remarksTotalRegex = Regex("""共\s*(\d+)\s*集""")
    private val remarksEpRegex = Regex("""(?:第\s*|EP\s*)(\d+)""", RegexOption.IGNORE_CASE)
    private val documentWriteRegex = Regex("""document\.write\(\s*([`"' ])(.*?)\1\s*\)""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val m3u8ResolutionRegex = Regex("""RESOLUTION\s*=\s*(\d+)x(\d+)""", RegexOption.IGNORE_CASE)

    // Common Simplified -> Traditional Chinese character pairs for anime search on Android TV IMEs
    private val s2tMap: Map<Char, Char> = mapOf(
        '龙' to '龍', '猫' to '貓', '兽' to '獸', '传' to '傳', '战' to '戰',
        '机' to '機', '动' to '動', '画' to '畫', '剧' to '劇', '场' to '場',
        '梦' to '夢', '蜡' to '蠟', '笔' to '筆', '侦' to '偵', '探' to '探',
        '爱' to '愛', '国' to '國', '学' to '學', '园' to '園', '剑' to '劍',
        '风' to '風', '云' to '雲', '电' to '電', '飞' to '飛', '车' to '車',
        '马' to '馬', '鸟' to '鳥', '鱼' to '魚', '龟' to '龜', '黑' to '黑',
        '红' to '紅', '蓝' to '藍', '绿' to '綠', '黄' to '黃', '银' to '銀',
        '铁' to '鐵', '钢' to '鋼', '灵' to '靈', '魂' to '魂', '圣' to '聖',
        '魔' to '魔', '鬼' to '鬼', '灭' to '滅', '刃' to '刃', '进' to '進',
        '击' to '擊', '巨' to '巨', '无' to '無', '双' to '雙', '连' to '連',
        '载' to '載', '粤' to '粵', '语' to '語', '配' to '配', '音' to '音',
        '乐' to '樂', '团' to '團', '队' to '隊', '长' to '長', '门' to '門',
        '开' to '開', '关' to '關', '东' to '東', '亚' to '亞', '华' to '華',
        '岛' to '島', '时' to '時', '间' to '間', '书' to '書', '记' to '記',
        '录' to '錄', '话' to '話', '说' to '說', '请' to '請', '让' to '讓',
        '变' to '變', '异' to '異', '界' to '界', '转' to '轉', '轮' to '輪',
        '旋' to '旋', '爆' to '爆', '陀' to '陀', '螺' to '螺', '宝' to '寶',
        '贝' to '貝', '数' to '數', '码' to '碼', '宠' to '寵', '物' to '物',
        '精' to '精', '弹' to '彈', '珠' to '珠', '超' to '超', '级' to '級',
        '极' to '極', '终' to '終', '结' to '結', '续' to '續', '编' to '編',
        '总' to '總', '集' to '集', '满' to '滿', '头' to '頭', '发' to '發',
        '现' to '現', '实' to '實', '验' to '驗', '险' to '險', '历' to '歷',
        '史' to '史', '纪' to '紀', '元' to '元', '响' to '響', '声' to '聲',
        '优' to '優', '选' to '選', '决' to '決', '斗' to '鬥', '胜' to '勝',
        '负' to '負', '强' to '強', '弱' to '弱', '恶' to '惡', '义' to '義',
        '侠' to '俠', '盗' to '盜', '贼' to '賊', '猎' to '獵', '杀' to '殺',
        '护' to '護', '卫' to '衛', '师' to '師', '徒' to '徒', '众' to '眾',
        '万' to '萬', '亿' to '億', '号' to '號', '个' to '個', '们' to '們',
        '这' to '這', '里' to '裡', '边' to '邊', '来' to '來', '过' to '過',
        '还' to '還', '进' to '進', '远' to '遠', '近' to '近', '达' to '達',
        '运' to '運', '游' to '遊', '戏' to '戲', '王' to '王', '后' to '後',
        '与' to '與', '为' to '為', '从' to '從', '对' to '對', '于' to '於',
        '将' to '將', '会' to '會', '点' to '點', '热' to '熱', '樱' to '櫻',
        '兰' to '蘭', '叶' to '葉', '梦' to '夢', '幻' to '幻', '星' to '星',
        '际' to '際', '宇' to '宇', '宙' to '宙', '银' to '銀', '河' to '河',
        '猫' to '貓', '狗' to '狗', '狼' to '狼', '狮' to '獅', '虎' to '虎',
        '熊' to '熊', '兔' to '兔', '鸡' to '雞', '鸭' to '鴨', '猪' to '豬',
        '鼠' to '鼠', '蛇' to '蛇', '虫' to '蟲', '蝶' to '蝶', '蜂' to '蜂',
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class RawCatalogItem(
        val name: String? = null,
        val tag: String? = null,
        val remarks: String? = null,
        val update: String? = null,
        val url: String? = null,
        val type: String? = null,
        val dayhits: String? = null,
        val picslide: String? = null,
    )

    data class CatalogEntry(
        val id: String,
        val url: String,
        val name: String,
        val rawTag: String,
        val tags: List<String>,
        val remarks: String,
        val update: String,
        val updateSortKey: Long,
        val year: Int?,
        val typeCode: Int,
        val dayHits: Int,
        val posterUrl: String,
    ) {
        val isMovie: Boolean get() = typeCode == 16
        val isOngoing: Boolean get() = remarks.contains("更新")
        val isCompleted: Boolean get() = remarks.contains("全集完")
    }

    data class PlayEpisodeEntry(
        val rawKey: String,
        val displayName: String,
        val episodeNumber: Int,
        val streamUrl: String,
    )

    data class RelatedAnimeEntry(
        val id: String,
        val name: String,
        val remarks: String,
        val posterUrl: String,
        val url: String,
    )

    data class PlayApiData(
        val name: String,
        val remarks: String,
        val time: String,
        val posterUrl: String,
        val episodes: List<PlayEpisodeEntry>,
        val related: List<RelatedAnimeEntry>,
    )

    @JsonIgnoreProperties(ignoreUnknown = true)
    data class StreamSource(
        val label: String,
        val url: String,
    )

    fun extractSeriesId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val cleaned = url.trim().substringBefore("?").substringBefore("#")
        seriesIdXRegex.find(cleaned)?.let { return it.groupValues[1] }
        val lastPart = cleaned.split('/').lastOrNull { it.isNotBlank() } ?: return null
        return if (digitsOnlyRegex.matches(lastPart)) lastPart else null
    }

    fun parseUpdateDate(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val parts = raw.trim().replace('/', '-').split('-').filter { it.isNotBlank() }
        if (parts.size < 3) return 0L
        val rawYear = parts[0].toIntOrNull() ?: return 0L
        val year = when {
            parts[0].length == 2 -> if (rawYear < 70) 2000 + rawYear else 1900 + rawYear
            else -> rawYear
        }
        val month = parts[1].toIntOrNull()?.coerceIn(1, 12) ?: return 0L
        val day = parts[2].toIntOrNull()?.coerceIn(1, 31) ?: return 0L
        return year * 10000L + month * 100L + day
    }

    fun extractYear(rawDate: String?): Int? {
        val sortKey = parseUpdateDate(rawDate)
        if (sortKey <= 0L) return null
        return (sortKey / 10000L).toInt()
    }

    fun extractEpisodeCount(remarks: String?): Int? {
        if (remarks.isNullOrBlank()) return null
        remarksTotalRegex.find(remarks)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        val match = remarksEpRegex.find(remarks)?.groupValues?.getOrNull(1)?.toIntOrNull()
        // Exclude YYYYMMDD date numbers like 20260517
        return match?.takeIf { it in 1..9999 }
    }

    fun looksLikeEpisodeKey(key: String): Boolean {
        val trimmed = key.trim()
        return epPrefixRegex.matches(trimmed) || zhEpPrefixRegex.matches(trimmed)
    }

    fun parseEpisodeTitle(rawKey: String, index: Int): Pair<Int, String> {
        val trimmed = rawKey.trim()
        epPrefixRegex.matchEntire(trimmed)?.let { match ->
            val rawNum = match.groupValues[1]
            val rest = match.groupValues[2].trim()
            val primaryNum = rawNum.substringBefore('-').substringBefore('.').toIntOrNull() ?: (index + 1)
            val displayName = when {
                rawNum.contains('-') || rawNum.contains('.') -> trimmed
                rest.isNotEmpty() -> rest
                else -> "EP$rawNum"
            }
            return primaryNum to displayName
        }
        zhEpPrefixRegex.matchEntire(trimmed)?.let { match ->
            val num = match.groupValues[1].toIntOrNull() ?: (index + 1)
            val rest = match.groupValues[2].trim()
            return num to (rest.ifEmpty { trimmed })
        }
        return (index + 1) to trimmed
    }

    /**
     * Safely percent-encodes spaces and non-ASCII characters in URL paths while preserving
     * structural delimiters (/, :, ,, ., etc.) required by nginx-vod-module and ptoho-cache.
     */
    fun encodeUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        val trimmed = rawUrl.trim()
        // Fix stray spaces directly before '?' (seen in live json-api poster URLs like "...7KVs4Q.png ?v1")
        val normalized = trimmed.replace(Regex("""\s+\?"""), "?")

        val schemeEnd = normalized.indexOf("://")
        if (schemeEnd < 0) return percentEncodeSegment(normalized)

        val authorityStart = schemeEnd + 3
        val pathStart = normalized.indexOf('/', authorityStart)
        if (pathStart < 0) return normalized

        val prefix = normalized.substring(0, pathStart)
        val rest = normalized.substring(pathStart)

        val queryIdx = rest.indexOf('?')
        val pathPart = if (queryIdx >= 0) rest.substring(0, queryIdx) else rest
        val queryPart = if (queryIdx >= 0) rest.substring(queryIdx) else ""

        return prefix + percentEncodeSegment(pathPart) + queryPart.replace(" ", "%20")
    }

    private fun percentEncodeSegment(input: String): String {
        val sb = StringBuilder(input.length + 16)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length &&
                input[i + 1].isHexDigit() && input[i + 2].isHexDigit()
            ) {
                sb.append(ch).append(input[i + 1]).append(input[i + 2])
                i += 3
                continue
            }
            if (isAllowedPathChar(ch)) {
                sb.append(ch)
                i++
            } else {
                val cp = input.codePointAt(i)
                val charCount = Character.charCount(cp)
                val bytes = String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8)
                for (b in bytes) {
                    sb.append('%')
                    val v = b.toInt() and 0xFF
                    sb.append(HEX_CHARS[v ushr 4])
                    sb.append(HEX_CHARS[v and 0x0F])
                }
                i += charCount
            }
        }
        return sb.toString()
    }

    private val HEX_CHARS = "0123456789ABCDEF".toCharArray()

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    private fun isAllowedPathChar(ch: Char): Boolean {
        return (ch in 'a'..'z') ||
            (ch in 'A'..'Z') ||
            (ch in '0'..'9') ||
            ch == '-' || ch == '.' || ch == '_' || ch == '~' ||
            ch == '/' || ch == ',' || ch == ':' || ch == '@' ||
            ch == '!' || ch == '$' || ch == '&' || ch == '\'' ||
            ch == '(' || ch == ')' || ch == '*' || ch == '+' ||
            ch == ';' || ch == '='
    }

    fun normalizeForSearch(text: String): String {
        val lower = text.trim().lowercase()
        val sb = StringBuilder(lower.length)
        for (ch in lower) {
            sb.append(s2tMap[ch] ?: ch)
        }
        return sb.toString()
    }

    fun matchesQuery(entry: CatalogEntry, query: String): Boolean {
        val normalizedQuery = normalizeForSearch(query)
        if (normalizedQuery.isEmpty()) return true
        val haystackName = normalizeForSearch(entry.name)
        val haystackTag = normalizeForSearch(entry.rawTag)
        val terms = normalizedQuery.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return terms.all { term -> haystackName.contains(term) || haystackTag.contains(term) }
    }

    fun parseCatalog(jsonText: String): List<CatalogEntry> {
        val root: Map<String, List<RawCatalogItem>> = mapper.readValue(jsonText)
        val result = ArrayList<CatalogEntry>(root.size)
        val seenIds = HashSet<String>(root.size)

        for ((rawUrl, items) in root) {
            if (rawUrl.contains("/end") || items.isEmpty()) continue
            val item = items.firstOrNull() ?: continue
            val name = item.name?.trim().orEmpty()
            if (name.isEmpty()) continue

            val id = extractSeriesId(rawUrl) ?: extractSeriesId(item.url) ?: continue
            if (!seenIds.add(id)) continue

            val rawTag = item.tag?.trim().orEmpty()
            val tags = rawTag.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals("homepage", ignoreCase = true) && it != name }
                .distinct()

            val update = item.update?.trim().orEmpty()
            val poster = encodeUrl(item.picslide).ifBlank { FALLBACK_POSTER }

            result.add(
                CatalogEntry(
                    id = id,
                    url = "$MAIN_URL/play/$id",
                    name = name,
                    rawTag = rawTag,
                    tags = tags,
                    remarks = item.remarks?.trim().orEmpty(),
                    update = update,
                    updateSortKey = parseUpdateDate(update),
                    year = extractYear(update),
                    typeCode = item.type?.trim()?.toIntOrNull() ?: 4,
                    dayHits = item.dayhits?.trim()?.toIntOrNull() ?: 0,
                    posterUrl = poster,
                )
            )
        }
        return result
    }

    fun parsePlayApi(jsonText: String): PlayApiData {
        val root: JsonNode = mapper.readTree(jsonText)
        val infoNode = root.path("info").firstOrNull()
        val name = infoNode?.path("name")?.asText("")?.trim().orEmpty()
        val remarks = infoNode?.path("remarks")?.asText("")?.trim().orEmpty()
        val time = infoNode?.path("time")?.asText("")?.trim().orEmpty()
        val rawPoster = infoNode?.path("picslide")?.asText("")?.trim().orEmpty()
        val posterUrl = encodeUrl(rawPoster).ifBlank { FALLBACK_POSTER }

        val episodes = mutableListOf<PlayEpisodeEntry>()
        val playUrlNode = root.path("playurl").firstOrNull()
        if (playUrlNode != null && playUrlNode.isObject) {
            var idx = 0
            val fields = playUrlNode.fields()
            while (fields.hasNext()) {
                val (key, valueNode) = fields.next()
                val rawStream = valueNode.asText("").trim()
                if (key.isBlank() || rawStream.isBlank()) continue
                val (epNum, displayName) = parseEpisodeTitle(key, idx)
                episodes.add(
                    PlayEpisodeEntry(
                        rawKey = key.trim(),
                        displayName = displayName,
                        episodeNumber = epNum,
                        streamUrl = encodeUrl(rawStream),
                    )
                )
                idx++
            }
        }

        val related = mutableListOf<RelatedAnimeEntry>()
        val seriesNode = root.path("series")
        if (seriesNode.isArray) {
            for (node in seriesNode) {
                val relName = node.path("name").asText("").trim()
                if (relName.isEmpty()) continue
                val relUrl = node.path("url").asText("").trim()
                val relId = node.path("id").asText("").trim().ifEmpty { extractSeriesId(relUrl).orEmpty() }
                if (relId.isEmpty()) continue
                val relPoster = encodeUrl(node.path("picslide").asText("")).ifBlank { FALLBACK_POSTER }
                val relRemarks = node.path("remarks").asText("").trim()
                related.add(
                    RelatedAnimeEntry(
                        id = relId,
                        name = relName,
                        remarks = relRemarks,
                        posterUrl = relPoster,
                        url = "$MAIN_URL/play/$relId",
                    )
                )
            }
        }

        return PlayApiData(
            name = name,
            remarks = remarks,
            time = time,
            posterUrl = posterUrl,
            episodes = episodes,
            related = related,
        )
    }

    fun isMovieContent(
        isMovieFromCatalog: Boolean,
        remarks: String,
        episodes: List<PlayEpisodeEntry>,
    ): Boolean {
        if (episodes.isEmpty()) return false
        val movieFlag = isMovieFromCatalog || remarks.contains("劇場版")
        if (!movieFlag) return false
        return episodes.none { looksLikeEpisodeKey(it.rawKey) }
    }

    fun parsePlayApiInfo(jsText: String?): String? {
        if (jsText.isNullOrBlank()) return null
        val match = documentWriteRegex.find(jsText) ?: return null
        val inner = match.groupValues[2]
        val plain = Jsoup.parse(inner).text().trim()
        // Filter out short placeholders like "X"
        return plain.takeIf { it.length > 3 }
    }

    /**
     * Extracts the highest video height (e.g. 480, 720, 1080) declared in an HLS master manifest's
     * `#EXT-X-STREAM-INF` `RESOLUTION=<W>x<H>` attributes, or null if unavailable.
     */
    fun parseM3u8Height(manifestText: String?): Int? {
        if (manifestText.isNullOrBlank()) return null
        return m3u8ResolutionRegex.findAll(manifestText)
            .mapNotNull { it.groupValues.getOrNull(2)?.toIntOrNull() }
            .filter { it > 0 }
            .maxOrNull()
    }

    fun encodeSources(sources: List<StreamSource>): String = mapper.writeValueAsString(sources)

    fun decodeSources(data: String): List<StreamSource> {
        val trimmed = data.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            if (trimmed.startsWith("[")) {
                mapper.readValue<List<StreamSource>>(trimmed)
            } else if (trimmed.startsWith("{")) {
                listOf(mapper.readValue<StreamSource>(trimmed))
            } else {
                listOf(StreamSource("HLS", trimmed))
            }
        }.getOrElse {
            listOf(StreamSource("HLS", trimmed))
        }
    }

    fun filterAndSortCatalog(
        entries: List<CatalogEntry>,
        categoryKey: String,
    ): List<CatalogEntry> {
        return when (categoryKey) {
            "latest" -> entries.sortedWith(
                compareByDescending<CatalogEntry> { it.updateSortKey }
                    .thenByDescending { it.dayHits }
            )
            "popular" -> entries.sortedWith(
                compareByDescending<CatalogEntry> { it.dayHits }
                    .thenByDescending { it.updateSortKey }
            )
            "ongoing" -> entries.filter { !it.isMovie && it.isOngoing }
                .sortedWith(
                    compareByDescending<CatalogEntry> { it.updateSortKey }
                        .thenByDescending { it.dayHits }
                )
            "completed" -> entries.filter { !it.isMovie && it.isCompleted }
                .sortedWith(
                    compareByDescending<CatalogEntry> { it.dayHits }
                        .thenByDescending { it.updateSortKey }
                )
            "movie" -> entries.filter { it.isMovie }
                .sortedWith(
                    compareByDescending<CatalogEntry> { it.dayHits }
                        .thenByDescending { it.updateSortKey }
                )
            else -> entries
        }
    }
}
