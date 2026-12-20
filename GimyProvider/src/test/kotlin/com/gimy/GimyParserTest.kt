package com.gimy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GimyParserTest {

    @Test
    fun buildListingUrl_handlesGenreAndExploreSpecsAcrossPages() {
        assertEquals(
            "https://gimyai.tw/genre/13.html",
            GimyParser.buildListingUrl("genre:13", 1),
        )
        assertEquals(
            "https://gimyai.tw/genre/13-2.html",
            GimyParser.buildListingUrl("genre:13", 2),
        )
        assertEquals(
            "https://gimyai.tw/explore/4-%E6%97%A5%E6%9C%AC----------.html",
            GimyParser.buildListingUrl("explore:4:日本", 1),
        )
        assertEquals(
            "https://gimyai.tw/explore/4-%E6%97%A5%E6%9C%AC-------2---.html",
            GimyParser.buildListingUrl("explore:4:日本", 2),
        )
        assertEquals(
            "https://gimyai.tw/explore/4-%E6%97%A5%E6%9C%AC-hits_week------3---.html",
            GimyParser.buildListingUrl("explore:4:日本:hits_week", 3),
        )
        assertEquals(
            "https://gimyai.tw/explore/4-%E6%97%A5%E6%9C%AC-------2---2026.html",
            GimyParser.buildListingUrl("explore:4:日本::2026", 2),
        )
        assertEquals(
            "https://gimyai.tw/explore/21--time_add---------.html",
            GimyParser.buildListingUrl("explore:21::time_add", 1),
        )
        assertEquals(
            "https://gimyai.tw/explore/21--time_add------2---.html",
            GimyParser.buildListingUrl("explore:21::time_add", 2),
        )
        assertEquals(
            "https://gimyai.tw/explore/1-%E9%A6%99%E6%B8%AF----------.html",
            GimyParser.buildListingUrl("explore:1:香港", 1),
        )
    }

    @Test
    fun parseListingPage_extractsCardsDeduplicatesAndDetectsNextPage() {
        val html = """
            <main>
              <div class="block">
                <div class="block__head"><h2 class="block__title">熱播推薦</h2></div>
                <div class="grid">
                  <a class="poster" href="/detail/932702.html">
                    <span class="poster__thumb">
                      <img src="https://imgs.1777cdn.com/a.webp" alt="繁殖者">
                      <span class="poster__status">正片</span>
                    </span>
                    <h3 class="poster__title">繁殖者</h3>
                    <p class="poster__meta">主演A</p>
                  </a>
                </div>
              </div>
              <div class="grid">
                <a class="poster" href="/detail/932702.html">
                  <span class="poster__thumb">
                    <img src="https://imgs.1777cdn.com/a.webp" alt="繁殖者">
                    <span class="poster__status">正片</span>
                  </span>
                  <h3 class="poster__title">繁殖者</h3>
                </a>
                <a class="poster" href="/detail/932683.html">
                  <span class="poster__thumb">
                    <img data-original="https://imgs.1777cdn.com/b.webp" alt="失樂園2026">
                    <span class="poster__status">HD中字</span>
                  </span>
                  <h3 class="poster__title">失樂園2026</h3>
                  <p class="poster__meta">金賢珠,裴賢聖</p>
                </a>
              </div>
              <nav class="pager" aria-label="分頁">
                <span class="active">1</span>
                <a href="/genre/1-2.html" rel="next">下一頁 ›</a>
              </nav>
            </main>
        """.trimIndent()

        val page1 = GimyParser.parseListingPage(html, page = 1)
        assertEquals(2, page1.items.size)
        assertTrue(page1.hasNext)
        assertEquals("繁殖者", page1.items[0].title)
        assertEquals("https://gimyai.tw/detail/932702.html", page1.items[0].url)
        assertEquals("https://imgs.1777cdn.com/a.webp", page1.items[0].posterUrl)
        assertEquals("失樂園2026", page1.items[1].title)
        assertEquals("https://imgs.1777cdn.com/b.webp", page1.items[1].posterUrl)

        // Page 2 skips the top recommendation grid and only parses the paginated grid
        val page2 = GimyParser.parseListingPage(html, page = 2)
        assertEquals(2, page2.items.size)
        assertEquals("繁殖者", page2.items[0].title)
        assertEquals("失樂園2026", page2.items[1].title)
    }

    @Test
    fun parseDetailPage_parsesMovieMetadataRoutesAndRecommendations() {
        val html = """
            <main>
              <nav class="crumb">
                <a href="/">首頁</a>
                <a href="/genre/1.html">電影</a>
                <a href="/genre/10.html">恐怖片</a>
              </nav>
              <div class="detail">
                <div class="detail__poster">
                  <img src="https://imgs.1777cdn.com/movie.webp" alt="繁殖者">
                </div>
                <div class="detail__info">
                  <h1 class="detail__title">繁殖者</h1>
                  <div class="detail__meta">
                    <div><span class="k">狀態：</span>正片</div>
                    <div><span class="k">類別：</span><a href="/genre/10.html">恐怖片</a> · 2026</div>
                    <div><span class="k">主演：</span><a href="/find/a">丹尼爾·多尼</a>、<a href="/find/b">麥迪·菲利普斯</a></div>
                    <div><span class="k">導演：</span><a href="/find/d">亞歷克斯·戈耶特</a></div>
                    <div><span class="k">地區：</span>美國</div>
                    <div><span class="k">語言：</span>英語</div>
                  </div>
                </div>
              </div>
              <div class="block" id="desc">
                <div class="desc" data-desc><p>&nbsp;一個關於蜜蜂研究者的驚悚故事。</p></div>
              </div>
              <div class="block">
                <div class="block__head"><h2 class="block__title">選集播放</h2></div>
                <div class="route-title">藍光線路 ᴴᴰ<span class="hd">HD</span></div>
                <div class="eps episodes-route is-open" data-route-sid="2">
                  <a class="ep" href="/play/932702-2-1.html">576P</a>
                </div>
                <div class="route-title">曦光雲</div>
                <div class="eps episodes-route is-open" data-route-sid="1">
                  <a class="ep" href="/play/932702-1-1.html">HD中字</a>
                </div>
              </div>
              <div class="block">
                <div class="block__head"><h2 class="block__title">相關推薦</h2></div>
                <div class="grid">
                  <a class="poster" href="/detail/999999.html">
                    <span class="poster__thumb"><img src="https://imgs.1777cdn.com/rec.webp" alt="推薦電影"></span>
                    <h3 class="poster__title">推薦電影</h3>
                  </a>
                </div>
              </div>
            </main>
        """.trimIndent()

        val detail = GimyParser.parseDetailPage(html, "/detail/932702.html")
        assertEquals("繁殖者", detail.title)
        assertEquals("https://gimyai.tw/detail/932702.html", detail.url)
        assertEquals(2026, detail.year)
        assertEquals("恐怖片", detail.category)
        assertEquals("美國", detail.area)
        assertEquals("英語", detail.language)
        assertEquals(listOf("丹尼爾·多尼", "麥迪·菲利普斯"), detail.actors)
        assertEquals(listOf("亞歷克斯·戈耶特"), detail.directors)
        assertEquals("一個關於蜜蜂研究者的驚悚故事。", detail.plot)
        assertEquals(2, detail.routes.size)
        assertEquals(1, detail.recommendations.size)
        assertEquals("推薦電影", detail.recommendations[0].title)

        // Primary route prefers direct HLS route (曦光雲) over proprietary 藍光線路
        val primary = GimyParser.selectPrimaryRoute(detail.routes)
        assertNotNull(primary)
        assertEquals("曦光雲", primary!!.name)
        assertTrue(GimyParser.isMovieContent(detail, primary))
    }

    @Test
    fun parseDetailPage_prefersEpsAllAndLongestDirectRouteForSeries() {
        val html = """
            <main>
              <nav class="crumb">
                <a href="/">首頁</a>
                <a href="/genre/2.html">電視劇</a>
                <a href="/genre/20.html">韓劇</a>
              </nav>
              <h1 class="detail__title">再婚皇后</h1>
              <div class="detail__meta">
                <div><span class="k">狀態：</span>已完結</div>
                <div><span class="k">類別：</span><a href="/genre/20.html">韓劇</a> · 2026</div>
                <div><span class="k">地區：</span>韓國</div>
              </div>
              <div class="block">
                <div class="eps-auto">
                  <div class="eps episodes-route" data-route-sid="9">
                    <a class="ep" href="/play/926776-9-1.html">01</a>
                  </div>
                </div>
                <div class="eps-all">
                  <div class="route-title">藍光線路 ᴴᴰ<span class="hd">HD</span></div>
                  <div class="eps episodes-route" data-route-sid="9">
                    <a class="ep" href="/play/926776-9-1.html">01</a>
                    <a class="ep" href="/play/926776-9-2.html">02</a>
                  </div>
                  <div class="route-title">歐克雲</div>
                  <div class="eps episodes-route" data-route-sid="6">
                    <a class="ep" href="/play/926776-6-1.html">第01集</a>
                    <a class="ep" href="/play/926776-6-2.html">第02集</a>
                  </div>
                  <div class="route-title">曦光雲</div>
                  <div class="eps episodes-route" data-route-sid="1">
                    <a class="ep" href="/play/926776-1-1.html">第01集</a>
                    <a class="ep" href="/play/926776-1-2.html">第02集</a>
                    <a class="ep" href="/play/926776-1-3.html">第03集</a>
                  </div>
                </div>
              </div>
            </main>
        """.trimIndent()

        val detail = GimyParser.parseDetailPage(html, "https://gimyai.tw/detail/926776.html")
        assertEquals(3, detail.routes.size)

        val primary = GimyParser.selectPrimaryRoute(detail.routes)
        assertNotNull(primary)
        assertEquals("曦光雲", primary!!.name)
        assertEquals(3, primary.episodes.size)
        assertEquals(1, primary.episodes[0].episodeNumber)
        assertEquals(3, primary.episodes[2].episodeNumber)
        assertFalse(GimyParser.isMovieContent(detail, primary))
    }

    @Test
    fun parsePlayPageStreams_extractsDirectM3u8LinesAndFiltersProprietaryTokens() {
        val html = """
            <html>
            <body>
              <script id="gpe-lines" type="application/json">
                [
                  {"sid":1,"nid":1,"from":"xiguam3u8","name":"曦光雲","ep":"HD中字","url":"https://svip.xgplay17.com/2026-11-25/index.m3u8","href":"/play/932702-1-1.html"},
                  {"sid":2,"nid":1,"from":"qsvip","name":"藍光線路 ᴴᴰ","ep":"576P","url":"qsvip-FonlAGcmsUqH9P2avdzg","href":"/play/932702-2-1.html"},
                  {"sid":3,"nid":1,"from":"iqiyi","name":"高清線路I","ep":"正片","url":"https://www.iqiyi.com/v_12345.html","href":"/play/932702-3-1.html"},
                  {"sid":5,"nid":1,"from":"modum3u8","name":"墨都雲","ep":"正片","url":"https://play.modujx17.com/20261125/index.m3u8","href":"/play/932702-5-1.html"}
                ]
              </script>
            </body>
            </html>
        """.trimIndent()

        val streams = GimyParser.parsePlayPageStreams(html)
        assertEquals(2, streams.size)
        assertEquals("曦光雲", streams[0].routeName)
        assertEquals("https://svip.xgplay17.com/2026-11-25/index.m3u8", streams[0].url)
        assertEquals("墨都雲", streams[1].routeName)
        assertEquals("https://play.modujx17.com/20261125/index.m3u8", streams[1].url)
    }

    @Test
    fun parsePlayPageStreams_fallsBackToPlayerAaaaWhenGpeLinesMissing() {
        val html = """
            <html>
            <script>
              var player_aaaa={"flag":"play","encrypt":0,"url":"https:\/\/play.modujx17.com\/20261125\/index.m3u8","from":"modum3u8"};
            </script>
            </html>
        """.trimIndent()

        val streams = GimyParser.parsePlayPageStreams(html)
        assertEquals(1, streams.size)
        assertEquals("https://play.modujx17.com/20261125/index.m3u8", streams[0].url)
        assertEquals("modum3u8", streams[0].routeName)
    }

    @Test
    fun helperParsers_extractEpisodesAndQualityHints() {
        assertEquals(8, GimyParser.extractEpisodeCount("更新至第08集"))
        assertEquals(12, GimyParser.extractEpisodeCount("全12集"))
        assertEquals(24, GimyParser.extractEpisodeCount("共24集"))
        assertNull(GimyParser.extractEpisodeCount("HD中字"))

        assertEquals(1, GimyParser.parseEpisodeNumber("第01集", 99))
        assertEquals(12, GimyParser.parseEpisodeNumber("第 12 集", 99))
        assertEquals(5, GimyParser.parseEpisodeNumber("05", 99))
        assertEquals(3, GimyParser.parseEpisodeNumber("正片", 3))

        assertEquals(1080, GimyParser.parseQualityHint("1080P", "曦光雲"))
        assertEquals(2160, GimyParser.parseQualityHint("4K線路"))
        assertNull(GimyParser.parseQualityHint("正片", "墨都雲"))
    }

    @Test
    fun parseCookieHeader_parsesSemicolonSeparatedCookiesPreservingEquals() {
        assertEquals(emptyMap<String, String>(), GimyParser.parseCookieHeader(null))
        assertEquals(emptyMap<String, String>(), GimyParser.parseCookieHeader("   "))
        assertEquals(
            mapOf(
                "cf_clearance" to "abc.def-123==",
                "PHPSESSID" to "xyz987",
            ),
            GimyParser.parseCookieHeader("cf_clearance=abc.def-123==; PHPSESSID=xyz987; invalid_entry"),
        )
    }

    @Test
    fun parseListingPage_parsesArticlePosterCardsAndSectionBlocks() {
        val html = """
            <main class="container page" id="main">
              <section class="block">
                <div class="block__head"><h2 class="block__title">熱播推薦</h2></div>
                <div class="grid">
                  <article class="poster">
                    <div class="poster__thumb">
                      <img src="https://imgs.1777cdn.com/upload/vod/20261004-1/044ddf6204376fa0f06833b8cc894686.webp" alt="青之蘆葦第二季">
                      <span class="poster__status">更新至12集</span>
                    </div>
                    <h3 class="poster__title"><a href="/detail/915274.html">青之蘆葦第二季</a></h3>
                    <p class="poster__meta">大鈴功起,橘龍丸</p>
                  </article>
                </div>
              </section>
              <section class="list">
                <div class="grid">
                  <article class="poster">
                    <div class="poster__thumb">
                      <img src="https://imgs.1777cdn.com/upload/vod/20261004-1/044ddf6204376fa0f06833b8cc894686.webp" alt="青之蘆葦第二季">
                      <span class="poster__status">更新至12集</span>
                    </div>
                    <h3 class="poster__title"><a href="/detail/915274.html">青之蘆葦第二季</a></h3>
                  </article>
                  <article class="poster">
                    <div class="poster__thumb">
                      <img src="https://imgs.1777cdn.com/upload/vod/20261217-1/bd92becc797eb747eb7b2fec3c2d5f4b.webp" alt="港片測試">
                      <span class="poster__status">HD國語</span>
                    </div>
                    <h3 class="poster__title"><a href="/detail/933001.html">港片測試</a></h3>
                    <p class="poster__meta">主演B</p>
                  </article>
                </div>
              </section>
              <nav class="pager" aria-label="分頁">
                <span aria-current="page">1</span>
                <a href="/explore/4-%E6%97%A5%E6%9C%AC-------2---.html" rel="next">下一頁 ›</a>
              </nav>
            </main>
        """.trimIndent()

        val page1 = GimyParser.parseListingPage(html, page = 1)
        assertEquals(2, page1.items.size)
        assertTrue(page1.hasNext)
        assertEquals("青之蘆葦第二季", page1.items[0].title)
        assertEquals("https://gimyai.tw/detail/915274.html", page1.items[0].url)
        assertEquals("更新至12集", page1.items[0].status)
        assertEquals("港片測試", page1.items[1].title)
        assertEquals("https://gimyai.tw/detail/933001.html", page1.items[1].url)
    }

    @Test
    fun parseDetailPage_parsesDlMetaAndSectionRailRecommendations() {
        val html = """
            <main>
              <nav class="crumb">
                <a href="/">首頁</a>
                <a href="/genre/4.html">動漫</a>
              </nav>
              <div class="detail__poster">
                <span class="poster__thumb"><img src="https://imgs.1777cdn.com/a.webp" alt="青之蘆葦第二季"></span>
              </div>
              <div class="detail__info">
                <h1 class="detail__title">青之蘆葦第二季</h1>
                <dl class="detail__meta">
                  <div><dt>狀態：</dt><dd>更新至第12集</dd></div>
                  <div><dt>類別：</dt><dd><a href="/genre/4.html">動漫</a> · 2026</dd></div>
                  <div class="full"><dt>主演：</dt><dd><a href="/find/a">大鈴功起</a>、<a href="/find/b">橘龍丸</a></dd></div>
                  <div><dt>導演：</dt><dd><a href="/find/d">佐藤陽</a></dd></div>
                  <div><dt>地區：</dt><dd>日本</dd></div>
                  <div><dt>語言：</dt><dd>日語</dd></div>
                </dl>
              </div>
              <section class="block">
                <div class="desc" data-desc><p>足球動畫簡介。</p></div>
              </section>
              <section class="block" data-eps-auto>
                <div class="eps-all">
                  <h3 class="route-title">電光雲</h3>
                  <div class="eps episodes-route is-open" data-route-sid="4">
                    <a class="ep" href="/play/915274-4-1.html">第01集</a>
                    <a class="ep" href="/play/915274-4-2.html">第02集</a>
                  </div>
                </div>
              </section>
              <section class="block">
                <div class="block__head"><h2 class="block__title">相關推薦</h2></div>
                <div class="rail" data-rail>
                  <div class="rail__track">
                    <article class="poster">
                      <div class="poster__thumb"><img src="https://img.1777cdn.com/rec.jpg" alt="仙逆"></div>
                      <h3 class="poster__title"><a href="/detail/123456.html">仙逆</a></h3>
                    </article>
                  </div>
                </div>
              </section>
            </main>
        """.trimIndent()

        val detail = GimyParser.parseDetailPage(html, "/detail/915274.html")
        assertEquals("青之蘆葦第二季", detail.title)
        assertEquals("更新至第12集", detail.status)
        assertEquals("動漫", detail.category)
        assertEquals(2026, detail.year)
        assertEquals("日本", detail.area)
        assertEquals("日語", detail.language)
        assertEquals(listOf("大鈴功起", "橘龍丸"), detail.actors)
        assertEquals(listOf("佐藤陽"), detail.directors)
        assertEquals("足球動畫簡介。", detail.plot)
        assertEquals(1, detail.routes.size)
        assertEquals("電光雲", detail.routes[0].name)
        assertEquals(2, detail.routes[0].episodes.size)
        assertEquals(1, detail.recommendations.size)
        assertEquals("仙逆", detail.recommendations[0].title)
        assertEquals("https://gimyai.tw/detail/123456.html", detail.recommendations[0].url)
    }
}
