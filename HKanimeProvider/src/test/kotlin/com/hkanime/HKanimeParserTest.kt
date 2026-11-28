package com.hkanime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HKanimeParserTest {

    @Test
    fun extractSeriesId_handlesPlayPathAndXFormat() {
        assertEquals("84", HKanimeParser.extractSeriesId("https://www.hkanime.com/play/爆旋陀螺X 第3季/84"))
        assertEquals("269", HKanimeParser.extractSeriesId("/269"))
        assertEquals("384", HKanimeParser.extractSeriesId("/play/蠟筆小新 戰國大合戰/384"))
        assertEquals("568", HKanimeParser.extractSeriesId("https://www.hkanime.com/play/568x0x0"))
        assertNull(HKanimeParser.extractSeriesId("https://www.hkanime.com/end"))
        assertNull(HKanimeParser.extractSeriesId(""))
    }

    @Test
    fun parseUpdateDate_handlesTwoAndFourDigitYears() {
        assertEquals(20260915L, HKanimeParser.parseUpdateDate("26-09-15"))
        assertEquals(20260524L, HKanimeParser.parseUpdateDate("26-05-24 "))
        assertEquals(19980401L, HKanimeParser.parseUpdateDate("98/4/1"))
        assertEquals(20251231L, HKanimeParser.parseUpdateDate("2025-12-31"))
        assertEquals(2026, HKanimeParser.extractYear("26-09-15"))
        assertNull(HKanimeParser.extractYear(""))
    }

    @Test
    fun encodeUrl_encodesSpacesAndCjkWhilePreservingVodDelimiters() {
        val tvStream = "https://cdn.hkanimal.com/animal-steamOK/X/101 滅亡.mp4,.urlset/master.m3u8"
        assertEquals(
            "https://cdn.hkanimal.com/animal-steamOK/X/101%20%E6%BB%85%E4%BA%A1.mp4,.urlset/master.m3u8",
            HKanimeParser.encodeUrl(tvStream),
        )

        val movieStream =
            "https://cdn.hkanimal.com/animal-steamOK/蠟筆小新/劇場版/,lang/yue/幽靈忍者珍風傳.srt,幽靈忍者珍風傳.mp4,.urlset/master.m3u8"
        assertEquals(
            "https://cdn.hkanimal.com/animal-steamOK/%E8%A0%9F%E7%AD%86%E5%B0%8F%E6%96%B0/%E5%8A%87%E5%A0%B4%E7%89%88/,lang/yue/%E5%B9%BD%E9%9D%88%E5%BF%8D%E8%80%85%E7%8F%8D%E9%A2%A8%E5%82%B3.srt,%E5%B9%BD%E9%9D%88%E5%BF%8D%E8%80%85%E7%8F%8D%E9%A2%A8%E5%82%B3.mp4,.urlset/master.m3u8",
            HKanimeParser.encodeUrl(movieStream),
        )

        // Already-encoded URLs must not be double-encoded
        val alreadyEncoded = "https://cdn.hkanimal.com/animal-steamOK/X/101%20%E6%BB%85%E4%BA%A1.mp4,.urlset/master.m3u8"
        assertEquals(alreadyEncoded, HKanimeParser.encodeUrl(alreadyEncoded))

        // Stray space before query string seen in live json-api poster URL
        val brokenPoster = "https://ptoho-cache.hkanime.com/img/https://upload.cc/i1/2018/04/14/7KVs4Q.png ?v1"
        assertEquals(
            "https://ptoho-cache.hkanime.com/img/https://upload.cc/i1/2018/04/14/7KVs4Q.png?v1",
            HKanimeParser.encodeUrl(brokenPoster),
        )
    }

    @Test
    fun parseCatalog_parsesAndFiltersEntriesCorrectly() {
        val sampleJson = """
            {
              "https://www.hkanime.com/play/爆旋陀螺X 第3季/84": [
                {
                  "name": "爆旋陀螺X 第3季",
                  "tag": "爆旋陀螺X 第3季,陀螺,homepage",
                  "remarks": "更新到 第126集",
                  "update": "26-09-15",
                  "url": "/84",
                  "type": "4",
                  "dayhits": "2112",
                  "picslide": "https://ptoho-cache.hkanime.com/img/https://upload.cc/i1/2023/11/25/ilIsmQ.png?v1"
                }
              ],
              "https://www.hkanime.com/play/蠟筆小新 幽靈忍者珍風傳/383": [
                {
                  "name": "蠟筆小新 幽靈忍者珍風傳",
                  "tag": "蠟筆小新,劇場版",
                  "remarks": "劇場版",
                  "update": "26-05-24",
                  "url": "/383",
                  "type": "16",
                  "dayhits": "500",
                  "picslide": "https://ptoho-cache.hkanime.com/img/https://upload.cc/i1/2026/05/24/5BxSOh.png?v1"
                }
              ],
              "https://www.hkanime.com/end": [{}]
            }
        """.trimIndent()

        val entries = HKanimeParser.parseCatalog(sampleJson)
        assertEquals(2, entries.size)

        val tv = entries.first { it.id == "84" }
        assertEquals("爆旋陀螺X 第3季", tv.name)
        assertFalse(tv.isMovie)
        assertTrue(tv.isOngoing)
        assertEquals(2112, tv.dayHits)
        assertEquals(listOf("陀螺"), tv.tags)
        assertEquals(126, HKanimeParser.extractEpisodeCount(tv.remarks))

        val movie = entries.first { it.id == "383" }
        assertTrue(movie.isMovie)
        assertEquals(500, movie.dayHits)

        val moviesOnly = HKanimeParser.filterAndSortCatalog(entries, "movie")
        assertEquals(listOf("383"), moviesOnly.map { it.id })

        val byPopular = HKanimeParser.filterAndSortCatalog(entries, "popular")
        assertEquals(listOf("84", "383"), byPopular.map { it.id })
    }

    @Test
    fun parsePlayApi_handlesTvSeriesAndMovieWithEmptyEntries() {
        val tvJson = """
            {
              "info": [{"name": "多啦A夢 水田版 [單元12]", "remarks": "更新到 EP587 (2026/9/14)", "time": "26-09-15 ", "picslide": "https://ptoho-cache.hkanime.com/img/https://upload.cc/i1/2020/09/30/nPI4Vy.jpg?1?v1"}],
              "playurl": [{
                "EP575 正直太郎／疼痛反射鏡": "https://cdn.hkanimal.com/animal-steamOK/多啦A夢/XII/575.mp4/master.m3u8",
                "EP576 禁止通過裝置 / 漫畫家小珠 (2026/06/29)": "https://cdn.hkanimal.com/animal-steamOK/多啦A夢/XII/576.mp4/master.m3u8",
                "": ""
              }],
              "series": [
                {"name": "爆旋陀螺X 第2季", "picslide": "https://ptoho-cache.hkanime.com/img/a.png", "remarks": "全集完 共49集", "url": "/play/爆旋陀螺X 第2季/23"},
                {"picslide": "/"}
              ]
            }
        """.trimIndent()

        val tv = HKanimeParser.parsePlayApi(tvJson)
        assertEquals(2, tv.episodes.size)
        assertEquals(575, tv.episodes[0].episodeNumber)
        assertEquals("正直太郎／疼痛反射鏡", tv.episodes[0].displayName)
        assertEquals(576, tv.episodes[1].episodeNumber)
        assertEquals(1, tv.related.size)
        assertEquals("23", tv.related[0].id)
        assertFalse(HKanimeParser.isMovieContent(false, tv.remarks, tv.episodes))

        val movieJson = """
            {
              "info": [{"name": "蠟筆小新 幽靈忍者珍風傳", "remarks": "劇場版", "time": "26-05-24 ", "picslide": "https://ptoho-cache.hkanime.com/img/b.png"}],
              "playurl": [{
                "viutv": "https://cdn.hkanimal.com/animal-steamOK/蠟筆小新/劇場版/,lang/yue/幽靈忍者珍風傳.srt,幽靈忍者珍風傳.mp4,.urlset/master.m3u8",
                "": ""
              }],
              "series": [{"picslide": "/"}]
            }
        """.trimIndent()

        val movie = HKanimeParser.parsePlayApi(movieJson)
        assertEquals(1, movie.episodes.size)
        assertEquals("viutv", movie.episodes[0].rawKey)
        assertEquals(0, movie.related.size)
        assertTrue(HKanimeParser.isMovieContent(true, movie.remarks, movie.episodes))
    }

    @Test
    fun matchesQuery_supportsSimplifiedTraditionalAndTags() {
        val entry = HKanimeParser.CatalogEntry(
            id = "383",
            url = "https://www.hkanime.com/play/383",
            name = "蠟筆小新 幽靈忍者珍風傳",
            rawTag = "蠟筆小新,劇場版,Crayon Shin-chan",
            tags = listOf("蠟筆小新", "劇場版", "Crayon Shin-chan"),
            remarks = "劇場版",
            update = "26-05-24",
            updateSortKey = 20260524L,
            year = 2026,
            typeCode = 16,
            dayHits = 500,
            posterUrl = "https://example.com/p.png",
        )
        assertTrue(HKanimeParser.matchesQuery(entry, "蠟筆小新"))
        assertTrue(HKanimeParser.matchesQuery(entry, "蜡笔小新")) // Simplified Chinese
        assertTrue(HKanimeParser.matchesQuery(entry, "crayon shin")) // English tag, case-insensitive
        assertTrue(HKanimeParser.matchesQuery(entry, "小新 剧场版")) // Multi-term simplified
        assertFalse(HKanimeParser.matchesQuery(entry, "多啦A夢"))
    }

    @Test
    fun parsePlayApiInfo_ignoresShortPlaceholders() {
        assertNull(HKanimeParser.parsePlayApiInfo("document.write(`X`);"))
        assertNull(HKanimeParser.parsePlayApiInfo("document.write(``);"))
        assertEquals(
            "這是一部經典粵語配音動畫。",
            HKanimeParser.parsePlayApiInfo("document.write(`<p>這是一部經典粵語配音動畫。</p>`);"),
        )
    }

    @Test
    fun encodeAndDecodeSources_roundTripsCleanly() {
        val sources = listOf(
            HKanimeParser.StreamSource("viutv", "https://cdn.hkanimal.com/a/master.m3u8"),
            HKanimeParser.StreamSource("tvb", "https://cdn.hkanimal.com/b/master.m3u8"),
        )
        val encoded = HKanimeParser.encodeSources(sources)
        assertEquals(sources, HKanimeParser.decodeSources(encoded))
    }

    @Test
    fun parseM3u8Height_extractsActualStreamResolution() {
        val manifest480 = """
            #EXTM3U
            #EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=900000,RESOLUTION=640x480,AUDIO="audio0"
            index-v1.m3u8
        """.trimIndent()
        assertEquals(480, HKanimeParser.parseM3u8Height(manifest480))

        val manifest1080 = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio0",NAME="粵語",LANGUAGE="yue",URI="index-a1.m3u8"
            #EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=2257287,RESOLUTION=1920x1080,FRAME-RATE=25.000,AUDIO="audio0"
            index-v1.m3u8
        """.trimIndent()
        assertEquals(1080, HKanimeParser.parseM3u8Height(manifest1080))

        val multiVariant = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x480
            480.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720
            720.m3u8
        """.trimIndent()
        assertEquals(720, HKanimeParser.parseM3u8Height(multiVariant))

        assertNull(HKanimeParser.parseM3u8Height("#EXTM3U\n#EXTINF:10.0,\nseg1.ts"))
        assertNull(HKanimeParser.parseM3u8Height(""))
    }
}
