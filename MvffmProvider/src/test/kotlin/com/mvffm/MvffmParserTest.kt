package com.mvffm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MvffmParserTest {

    @Test
    fun buildListingUrl_andSearchUrl_handlePaginationAndEncoding() {
        assertEquals(
            "https://www.mvffm.net/movies/?region=%E6%AD%90%E7%BE%8E",
            MvffmParser.buildListingUrl("movies:region=歐美", 1),
        )
        assertEquals(
            "https://www.mvffm.net/movies/page/2/?region=%E9%A6%99%E6%B8%AF",
            MvffmParser.buildListingUrl("movies:region=香港", 2),
        )
        assertEquals(
            "https://www.mvffm.net/movies/?genres=science-fiction",
            MvffmParser.buildListingUrl("movies:genres=science-fiction", 1),
        )
        assertEquals(
            "https://www.mvffm.net/drama/?region=%E6%97%A5%E6%9C%AC&tvtype=anime&orderby=modified",
            MvffmParser.buildListingUrl("drama:region=日本&tvtype=anime&orderby=modified", 1),
        )
        assertEquals(
            "https://www.mvffm.net/drama/page/3/?region=%E6%97%A5%E6%9C%AC&tvtype=anime&dtyear=2026",
            MvffmParser.buildListingUrl("drama:region=日本&tvtype=anime&dtyear=2026", 3),
        )
        assertEquals(
            "https://www.mvffm.net/tvshows/page/2/?region=%E6%AD%90%E7%BE%8E",
            MvffmParser.buildListingUrl("tvshows:region=歐美", 2),
        )
        assertEquals(
            "https://www.mvffm.net/xssearch?q=%E7%81%AB%E5%BD%B1",
            MvffmParser.buildSearchUrl("火影", 1),
        )
        assertEquals(
            "https://www.mvffm.net/xssearch?q=%E7%81%AB%E5%BD%B1&f=_all&p=2",
            MvffmParser.buildSearchUrl("火影", 2),
        )
    }

    @Test
    fun parseListingPage_extractsLazyPostersStatusAndPagination() {
        val html = """
            <div class="items">
              <article id="post-431810" class="item tvshows">
                <div class="poster">
                  <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" alt="魔鬼時刻"
                       data-lazy-src="https://www.mvffm.net/wp-content/uploads/na9wvf1.jpg">
                  <div class="rating"><span class="icon-star2"></span> 7.234</div>
                  <div class="update">共三季</div>
                  <a href="https://www.mvffm.net/tvshows/the-devils-hour/"><div class="see"></div></a>
                </div>
                <div class="data">
                  <h3><a href="https://www.mvffm.net/tvshows/the-devils-hour/">魔鬼時刻</a></h3>
                  <span>2022/10/28</span>
                </div>
              </article>
              <article id="post-415189" class="item drama">
                <div class="poster">
                  <img src="data:image/svg+xml,%3Csvg%3E%3C/svg%3E" alt="轉生成哥布林有問題嗎？"
                       data-lazy-src="https://www.mvffm.net/wp-content/uploads/2026/10/goblin.jpg">
                  <div class="update">全12集</div>
                  <a href="https://www.mvffm.net/drama/415189/"><div class="see"></div></a>
                </div>
                <div class="data">
                  <h3><a href="https://www.mvffm.net/drama/415189/">轉生成哥布林有問題嗎？</a></h3>
                  <span>2026</span>
                </div>
                <div class="dtinfo"><div class="genres"><div class="mta"><a href="/tvtype/anime/">動漫</a></div></div></div>
              </article>
            </div>
            <div class="pagination"><span>頁面 1 of 22</span><span class="current">1</span><a href="https://www.mvffm.net/tvshows/page/2/" class="inactive">2</a></div>
        """.trimIndent()

        val parsed = MvffmParser.parseListingPage(html, defaultKind = MvffmParser.ItemKind.TVSHOW, page = 1)
        assertEquals(2, parsed.items.size)
        assertTrue(parsed.hasNext)

        val first = parsed.items[0]
        assertEquals("魔鬼時刻", first.title)
        assertEquals("https://www.mvffm.net/tvshows/the-devils-hour/", first.url)
        assertEquals("https://www.mvffm.net/wp-content/uploads/na9wvf1.jpg", first.posterUrl)
        assertEquals("共三季", first.status)
        assertEquals(2022, first.year)
        assertEquals(MvffmParser.ItemKind.TVSHOW, first.kind)

        val second = parsed.items[1]
        assertEquals("轉生成哥布林有問題嗎？", second.title)
        assertEquals("全12集", second.status)
        assertEquals(MvffmParser.ItemKind.ANIME, second.kind)

        val lastPageHtml = html.replace("頁面 1 of 22", "頁面 22 of 22").replace(">2<", ">1<")
        val lastPage = MvffmParser.parseListingPage(lastPageHtml, page = 22)
        assertFalse(lastPage.hasNext)
    }

    @Test
    fun parseSearchPage_extractsTypesRegionsGenresAndNextPage() {
        val html = """
            <div class="search-page">
              <div class="result-item"><article class="nopostso">
                <div class="image"><div class="thumbnail animation-2">
                  <a href="https://www.mvffm.net/movies/naruto-shippuden-the-movie/">
                    <img src="https://www.mvffm.net/wp-content/uploads/2007/08/naruto.jpg" alt="火影忍者疾風傳劇場版" />
                    <span class="movies">電影</span>
                  </a>
                </div></div>
                <div class="details">
                  <div class="title"><a href="https://www.mvffm.net/movies/naruto-shippuden-the-movie/">火影忍者疾風傳劇場版</a></div>
                  <div class="meta">
                    <div class="dbl rating">IMDb： 6.7</div>
                    <div class="dbl">2007</div>
                    <div class="dbl">類型：<a href="/genre/action/">動作片</a><a href="/genre/animation/">動畫片</a></div>
                    <div class="dbl">地區：<a href="/region/%e6%97%a5%e6%9c%ac/">日本</a></div>
                  </div>
                </div>
              </article></div>
              <div class="result-item"><article class="nopostso">
                <div class="image"><div class="thumbnail animation-2">
                  <a href="https://www.mvffm.net/drama/200077/">
                    <img src="https://www.mvffm.net/wp-content/uploads/2021/10/boruto.jpg" alt="博人傳" />
                    <span class="drama">連續劇</span>
                  </a>
                </div></div>
                <div class="details">
                  <div class="title"><a href="https://www.mvffm.net/drama/200077/">博人傳</a></div>
                  <div class="meta">
                    <div class="dbl">2017</div>
                    <div class="dbl">分類：<a href="/tvtype/anime/">動漫</a></div>
                    <div class="dbl">地區：<a href="/region/%e6%97%a5%e6%9c%ac/">日本</a></div>
                  </div>
                </div>
              </article></div>
            </div>
            <div class="pagination"><span class="current">1</span><a class="inactive" href="//www.mvffm.net/xssearch?q=%E7%81%AB%E5%BD%B1&f=_all&p=2">2</a></div>
        """.trimIndent()

        val parsed = MvffmParser.parseSearchPage(html, page = 1)
        assertEquals(2, parsed.items.size)
        assertTrue(parsed.hasNext)
        assertEquals(MvffmParser.ItemKind.MOVIE, parsed.items[0].kind)
        assertEquals(listOf("動作片", "動畫片"), parsed.items[0].genres)
        assertEquals(listOf("日本"), parsed.items[0].regions)
        assertEquals(2007, parsed.items[0].year)
        assertEquals(MvffmParser.ItemKind.ANIME, parsed.items[1].kind)
        assertEquals(listOf("日本"), parsed.items[1].regions)
    }

    @Test
    fun parseDetailPage_movie_decodesBase64UrlEncodedStreamsAndMetadata() {
        val html = """
            <html>
            <head><meta name="description" content="電影《血食》簡介" /></head>
            <body>
              <div class="sheader">
                <div class="poster">
                  <img src="data:image/svg+xml," data-lazy-src="https://www.mvffm.net/wp-content/uploads/fresh.jpg" alt="血食" />
                </div>
                <div class="data">
                  <h1>血食</h1>
                  <div class="extra"><span class="country">地區：<b>美國</b></span></div>
                  <div class="dramacbox">
                    <div class="dbl">畫質：<span>HD</span></div>
                    <div class="dbl">年份：<span>2026</span></div>
                  </div>
                  <div class="sgeneros">
                    <a href="https://www.mvffm.net/genre/horror/">恐怖片</a>
                    <a href="https://www.mvffm.net/region/%e6%ad%90%e7%be%8e/">歐美</a>
                  </div>
                </div>
              </div>
              <ul id="playeroptionsul">
                <li data-idx="0"><span class="title">HD 片源</span><span class="tuijian">推薦10</span></li>
                <li data-idx="1"><span class="title">720P 片源</span><span class="tuijian">4</span></li>
              </ul>
              <div id="info"><div class="wp-content"><p>一段恐怖電影劇情介紹。</p></div></div>
              <div id="cast">
                <h2>導演</h2>
                <div class="persons"><div class="person"><meta itemprop="name" content="James A. Janisse"></div></div>
                <h2>演員</h2>
                <div class="persons"><div class="person"><meta itemprop="name" content="Actor One"></div></div>
              </div>
              <script>
                new Vue({el:'#playcontainer',data:function(){return {
                  videourls:[
                    {"source":0,"url":"aHR0cHMlM0ElMkYlMkZoZC5rdWt0eHUuY29tJTJGcGxheSUyRmJEa0pQNDZhJTJGaW5kZXgubTN1OA==","type":"hls","ep":0,"qname":"HD"},
                    {"source":1,"url":"aHR0cHMlM0ElMkYlMkZ1a3p5dm9kMy51a3ViZjUuY29tJTJGMjAyNjEyMjElMkZqT0hDMERlYiUyRmluZGV4Lm0zdTg=","type":"hls","ep":0,"qname":"720P"}
                  ]
                };}});
              </script>
            </body>
            </html>
        """.trimIndent()

        val detail = MvffmParser.parseDetailPage(html, "https://www.mvffm.net/movies/fresh-meat/")
        assertEquals("血食", detail.title)
        assertEquals(MvffmParser.ItemKind.MOVIE, detail.kind)
        assertEquals("https://www.mvffm.net/wp-content/uploads/fresh.jpg", detail.posterUrl)
        assertEquals(2026, detail.year)
        assertEquals(listOf("美國", "歐美"), detail.regions)
        assertEquals(listOf("恐怖片"), detail.genres)
        assertEquals(listOf("James A. Janisse"), detail.directors)
        assertEquals(listOf("Actor One"), detail.actors)
        assertEquals("一段恐怖電影劇情介紹。", detail.plot)

        assertEquals(2, detail.movieStreams.size)
        assertEquals("HD 片源 推薦10", detail.movieStreams[0].name)
        assertEquals("https://hd.kuktxu.com/play/bDkJP46a/index.m3u8", detail.movieStreams[0].url)
        assertEquals("720P 片源 4", detail.movieStreams[1].name)
        assertEquals("https://ukzyvod3.ukubf5.com/20261221/jOHC0Deb/index.m3u8", detail.movieStreams[1].url)
    }

    @Test
    fun parseDetailPage_dramaAndAnime_decodes2dTracksAndResolvesMirrors() {
        val html = """
            <html>
            <head>
              <meta name="description" content="動漫 《轉生成哥布林有問題嗎？ 》免費線上看：&nbsp;平凡的上班族轉生為哥布林。" />
            </head>
            <body>
              <div class="sheader">
                <div class="poster">
                  <img src="data:image/svg+xml," data-lazy-src="https://www.mvffm.net/wp-content/uploads/goblin.jpg" alt="轉生成哥布林有問題嗎？" />
                </div>
                <div class="data">
                  <h1>轉生成哥布林有問題嗎？</h1>
                  <div class="dramacbox">
                    <div class="dbl">狀態：<span>全12集</span></div>
                    <div class="dbl">類型：<a href="/tvtype/anime/">動漫</a></div>
                    <div class="dbl">地區：<a href="/region/%e6%97%a5%e6%9c%ac/">日本</a></div>
                    <div class="dbl">上映：<span>2026</span></div>
                    <div class="dbl">主演：<a href="/cast/a/">下野紘</a></div>
                  </div>
                </div>
              </div>
              <script>
                new Vue({el:'#dooplay_player',data:function(){return {
                  tables:[{"ht":"\u7247\u6e90 1 <font>\u63a8\u85a63<\/font>","cl":"ctuijian"},{"ht":"\u7247\u6e90 2 <font>\u63a8\u85a620<\/font>","cl":"ctuijian"}],
                  videourls:[
                    [
                      {"name":"01","url":"aHR0cHM6Ly92MTIucHBxcnJzLmNvbS93anYxMi8yMDI2MTAvMDUvVmFXWVZ1S3c1Wjg2L3ZpZGVvL2luZGV4Lm0zdTg="},
                      {"name":"02","url":"aHR0cHM6Ly92NC5wcHFycnMuY29tL3dqdjQvMjAyNjEwLzA1L21zdHE4MnN6MlE5NC92aWRlby9pbmRleC5tM3U4"}
                    ],
                    [
                      {"name":"第01集","url":"aHR0cHM6Ly92Lmx6Y2RuMzEuY29tLzIwMjYxMDA1LzEyMzg1XzFkMDkyZjFmL2luZGV4Lm0zdTg="},
                      {"name":"第02集","url":"aHR0cHM6Ly92Lmx6Y2RuMzEuY29tLzIwMjYxMDA1LzEyMzg0XzI0YzZlMDk1L2luZGV4Lm0zdTg="}
                    ]
                  ]
                };}});
              </script>
            </body>
            </html>
        """.trimIndent()

        val detail = MvffmParser.parseDetailPage(html, "https://www.mvffm.net/drama/415189/")
        assertEquals("轉生成哥布林有問題嗎？", detail.title)
        assertEquals(MvffmParser.ItemKind.ANIME, detail.kind)
        assertEquals("全12集", detail.status)
        assertEquals(2026, detail.year)
        assertEquals(listOf("日本"), detail.regions)
        assertEquals(listOf("下野紘"), detail.actors)
        assertEquals("平凡的上班族轉生為哥布林。", detail.plot)

        assertEquals(2, detail.dramaSources.size)
        assertEquals("片源 1 推薦3", detail.dramaSources[0].sourceName)
        assertEquals("片源 2 推薦20", detail.dramaSources[1].sourceName)
        assertEquals(2, detail.dramaSources[0].episodes.size)

        val mirrorsEp2 = MvffmParser.resolveEpisodeStreams(detail.dramaSources, 1, "02")
        assertEquals(2, mirrorsEp2.size)
        assertEquals("https://v4.ppqrrs.com/wjv4/202610/05/mstq82sz2Q94/video/index.m3u8", mirrorsEp2[0].url)
        assertEquals("https://v.lzcdn31.com/20261005/12384_24c6e095/index.m3u8", mirrorsEp2[1].url)

        val encoded = MvffmParser.encodeEpisodePayload(detail.url, 1, "02")
        val decoded = MvffmParser.decodeEpisodePayload(encoded)
        assertNotNull(decoded)
        assertEquals("https://www.mvffm.net/drama/415189/", decoded!!.pageUrl)
        assertEquals(1, decoded.epIndex)
        assertEquals("02", decoded.epName)
    }

    @Test
    fun parseDetailPage_tvshow_extractsLinkedDramaSeasons() {
        val html = """
            <html><body>
              <div class="sheader">
                <div class="poster"><img src="https://www.mvffm.net/wp-content/uploads/devils.jpg" alt="魔鬼時刻"></div>
                <div class="data">
                  <h1>魔鬼時刻</h1>
                  <div class="extra"><span class="date">2022/10/28</span></div>
                </div>
              </div>
              <div id="seasons">
                <div class="se-c"><div class="se-q"><a href="https://www.mvffm.net/drama/244702/"><span class="se-t se-o">1</span><span class="title">Season 1 <i>2022</i><i>全6集</i></span></a></div></div>
                <div class="se-c"><div class="se-q"><a href="https://www.mvffm.net/drama/431808/"><span class="se-t">2</span><span class="title">Season 2 <i>2024</i><i>全05集</i></span></a></div></div>
                <div class="se-c"><div class="se-q"><a href="https://www.mvffm.net/drama/430677/"><span class="se-t">3</span><span class="title">Season 3 <i>2026</i><i>全5集</i></span></a></div></div>
              </div>
            </body></html>
        """.trimIndent()

        val detail = MvffmParser.parseDetailPage(html, "https://www.mvffm.net/tvshows/the-devils-hour/")
        assertEquals("魔鬼時刻", detail.title)
        assertEquals(MvffmParser.ItemKind.TVSHOW, detail.kind)
        assertEquals(2022, detail.year)
        assertEquals(3, detail.seasons.size)
        assertEquals(1, detail.seasons[0].seasonNumber)
        assertEquals("https://www.mvffm.net/drama/244702/", detail.seasons[0].url)
        assertEquals(3, detail.seasons[2].seasonNumber)
        assertEquals("https://www.mvffm.net/drama/430677/", detail.seasons[2].url)
    }

    @Test
    fun helperParsers_workForEpisodesQualitiesAndUrls() {
        assertEquals(12, MvffmParser.extractEpisodeCount("全12集"))
        assertEquals(3, MvffmParser.extractEpisodeCount("更新至03集"))
        assertNull(MvffmParser.extractEpisodeCount("HD"))

        assertEquals(1, MvffmParser.parseEpisodeNumber("01", 99))
        assertEquals(12, MvffmParser.parseEpisodeNumber("第12集", 99))
        assertEquals(5, MvffmParser.parseEpisodeNumber("EP05", 99))

        assertEquals(1080, MvffmParser.parseQualityHint("BD藍光"))
        assertEquals(720, MvffmParser.parseQualityHint("720P 片源"))
        assertNull(MvffmParser.parseQualityHint("HD 片源"))

        assertFalse(MvffmParser.isPlayableStreamUrl("https://www.youtube.com/embed/abc"))
        assertTrue(MvffmParser.isPlayableStreamUrl("https://hd.kuktxu.com/play/bDkJP46a/index.m3u8"))
    }
}
