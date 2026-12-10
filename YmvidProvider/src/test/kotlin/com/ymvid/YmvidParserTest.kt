package com.ymvid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YmvidParserTest {

    @Test
    fun buildListingUrl_buildsAllCategoryUrlsAcrossPages() {
        assertEquals(
            "https://www.ymvid.com/list/1/c1-s0-v0-l0-t0-y0/time_desc",
            YmvidParser.buildListingUrl("c1-s0-v0-l0-t0-y0/time_desc", 1),
        )
        assertEquals(
            "https://www.ymvid.com/list/1/c1-s1-v1-l0-t0-y0/time_desc",
            YmvidParser.buildListingUrl("c1-s1-v1-l0-t0-y0/time_desc", 1),
        )
        assertEquals(
            "https://www.ymvid.com/list/2/c1-s2-v1-l0-t0-y0/time_desc",
            YmvidParser.buildListingUrl("c1-s2-v1-l0-t0-y0/time_desc", 2),
        )
        assertEquals(
            "https://www.ymvid.com/list/3/c1-s2-v2-l0-t0-y0/time_desc",
            YmvidParser.buildListingUrl("c1-s2-v2-l0-t0-y0/time_desc", 3),
        )
        assertEquals(
            "https://www.ymvid.com/list/1/c1-s1-v1-l0-t0-y0/time_desc",
            YmvidParser.buildListingUrl("/c1-s1-v1-l0-t0-y0/time_desc", 0),
        )
    }

    @Test
    fun buildSearchUrl_encodesQueryAndPagination() {
        assertEquals(
            "https://www.ymvid.com/search?cat=1&keyword=%E5%A4%9A%E5%95%A6A%E6%A2%A6",
            YmvidParser.buildSearchUrl("多啦A梦", 1),
        )
        assertEquals(
            "https://www.ymvid.com/search?cat=1&p=2&keyword=%E5%A4%9A%E5%95%A6A%E6%A2%A6",
            YmvidParser.buildSearchUrl("多啦A梦", 2),
        )
    }

    @Test
    fun extractIds_parsesVideoAndSeriesIds() {
        assertEquals("7066", YmvidParser.extractVideoId("https://www.ymvid.com/play/7066"))
        assertNull(YmvidParser.extractSeriesId("https://www.ymvid.com/play/7066"))

        assertEquals("7066", YmvidParser.extractVideoId("https://www.ymvid.com/play/7066/119232"))
        assertEquals("119232", YmvidParser.extractSeriesId("https://www.ymvid.com/play/7066/119232"))

        assertEquals("7062", YmvidParser.extractVideoId("/play/7062/119053"))
        assertEquals("119053", YmvidParser.extractSeriesId("/play/7062/119053"))
        assertNull(YmvidParser.extractVideoId("https://www.ymvid.com/list/1/c1-s0-v0-l0-t0-y0/time_desc"))
    }

    @Test
    fun parseListingPage_extractsCardsDeduplicatesAndDetectsNextPage() {
        val html = """
            <div class="el-row clear list-content">
              <div class="el-col el-col-adapt">
                <div class="grid-content bg-purple">
                  <div class="img-container">
                    <a href="https://www.ymvid.com/play/7066">
                      <div class="img-box">
                        <img src="https://static.ymvid.com/public/thumbs/2026/12/a.webp" alt="蓝色管弦乐">
                      </div>
                      <span class="tag">粤语</span>
                      <span class="tips">更新到04集</span>
                    </a>
                  </div>
                  <div class="title">
                    <a href="https://www.ymvid.com/play/7066" title="蓝色管弦乐">蓝色管弦乐</a>
                  </div>
                </div>
              </div>
              <div class="el-col el-col-adapt">
                <div class="grid-content bg-purple">
                  <div class="img-container">
                    <a href="https://www.ymvid.com/play/7066">
                      <div class="img-box">
                        <img src="https://static.ymvid.com/public/thumbs/2026/12/a.webp" alt="蓝色管弦乐">
                      </div>
                      <span class="tag">粤语</span>
                      <span class="tips">更新到04集</span>
                    </a>
                  </div>
                  <div class="title">
                    <a href="https://www.ymvid.com/play/7066" title="蓝色管弦乐">蓝色管弦乐</a>
                  </div>
                </div>
              </div>
              <div class="el-col el-col-adapt">
                <div class="grid-content bg-purple">
                  <div class="img-container">
                    <a href="/play/7062">
                      <div class="img-box">
                        <img src="https://static.ymvid.com/public/thumbs/2026/10/b.webp" alt="多啦A梦: 新‧大雄之海底鬼岩城">
                      </div>
                      <span class="tag">粤语</span>
                      <span class="tips">全1集</span>
                    </a>
                  </div>
                  <div class="title">
                    <a href="/play/7062" title="多啦A梦: 新‧大雄之海底鬼岩城">多啦A梦: 新‧大雄之海底鬼岩城</a>
                  </div>
                </div>
              </div>
            </div>
            <ul class="pagination justify-content-center clear">
              <li class="page-item active"><a class="page-link" href="/list/1/c1-s0-v0-l0-t0-y0/time_desc">1</a></li>
              <li class="page-item next-item">
                <a class="page-link" href="https://www.ymvid.com/list/2/c1-s0-v0-l0-t0-y0/time_desc" aria-label="Next">
                  <em>下一页</em>
                </a>
              </li>
            </ul>
        """.trimIndent()

        val page = YmvidParser.parseListingPage(html)
        assertEquals(2, page.items.size)
        assertTrue(page.hasNext)

        val tv = page.items[0]
        assertEquals("蓝色管弦乐", tv.title)
        assertEquals("https://www.ymvid.com/play/7066", tv.url)
        assertEquals("https://static.ymvid.com/public/thumbs/2026/12/a.webp", tv.posterUrl)
        assertEquals("更新到04集", tv.tips)
        assertEquals(4, YmvidParser.extractEpisodeCount(tv.tips))
        assertFalse(YmvidParser.isMovieListing(tv, "c1-s1-v1-l0-t0-y0/time_desc"))

        val movie = page.items[1]
        assertEquals("多啦A梦: 新‧大雄之海底鬼岩城", movie.title)
        assertEquals("https://www.ymvid.com/play/7062", movie.url)
        assertTrue(YmvidParser.isMovieListing(movie, "c1-s0-v0-l0-t0-y0/time_desc"))
        assertTrue(YmvidParser.isMovieListing(tv, "c1-s2-v2-l0-t0-y0/time_desc"))
    }

    @Test
    fun parseListingPage_detectsSinglePageWithoutPagination() {
        val html = """
            <div class="el-row clear list-content">
              <div class="grid-content">
                <div class="img-container">
                  <a href="https://www.ymvid.com/play/7066">
                    <div class="img-box"><img src="https://static.ymvid.com/a.webp" alt="蓝色管弦乐"></div>
                    <span class="tips">更新到04集</span>
                  </a>
                </div>
                <div class="title"><a href="https://www.ymvid.com/play/7066" title="蓝色管弦乐">蓝色管弦乐</a></div>
              </div>
            </div>
        """.trimIndent()

        val page = YmvidParser.parseListingPage(html)
        assertEquals(1, page.items.size)
        assertFalse(page.hasNext)
    }

    @Test
    fun parseSearchPage_stripsHighlightMarkupAndDetectsPagination() {
        val html = """
            <div class="search-list">
              <div class="item-row">
                <div class="item-pic">
                  <a class="item-thumb" href="https://www.ymvid.com/play/5192">
                    <img src="https://static.ymvid.com/public/thumbs/canton/5192.webp" alt="&lt;span style='color:red'&gt;多啦&lt;/span&gt;A梦(旧版)">
                    <span class="yue">粤语</span>
                  </a>
                  <div class="pic-tag"><em>全435集</em></div>
                </div>
                <div class="item-content">
                  <div class="item-title">
                    <a href="https://www.ymvid.com/play/5192"><span style='color:red'>多啦</span>A<span style='color:red'>梦</span>(旧版)</a>
                  </div>
                </div>
              </div>
              <div class="item-row">
                <div class="item-pic">
                  <a class="item-thumb" href="https://www.ymvid.com/play/7010">
                    <img src="https://static.ymvid.com/public/thumbs/2025/10/7010.webp" alt="movie">
                    <span class="yue">粤语</span>
                  </a>
                  <div class="pic-tag"><em>全1集</em></div>
                </div>
                <div class="item-content">
                  <div class="item-title">
                    <a href="https://www.ymvid.com/play/7010"><span style='color:red'>多啦</span>A<span style='color:red'>梦</span>：大雄之绘画世界物语</a>
                  </div>
                </div>
              </div>
            </div>
            <ul class="pagination justify-content-center clear">
              <li class="page-item active"><a class="page-link" href="/search?p=1&keyword=a">1</a></li>
              <li class="page-item next-item"><a class="page-link" href="/search?p=2&keyword=a" aria-label="Next"><em>下一页</em></a></li>
            </ul>
        """.trimIndent()

        val result = YmvidParser.parseSearchPage(html)
        assertEquals(2, result.items.size)
        assertTrue(result.hasNext)
        assertEquals("多啦A梦(旧版)", result.items[0].title)
        assertEquals("全435集", result.items[0].tips)
        assertEquals(435, YmvidParser.extractEpisodeCount(result.items[0].tips))
        assertEquals("多啦A梦：大雄之绘画世界物语", result.items[1].title)
        assertTrue(YmvidParser.isMovieListing(result.items[1]))
    }

    @Test
    fun parsePlayPage_parsesTvSeriesAndMovieDetails() {
        val tvHtml = """
            <div id="main" class="main" data-id="7066" data-series-id="119232">
              <article class="section-container">
                <div class="media-thumb">
                  <img src="https://static.ymvid.com/public/thumbs/2026/12/a.webp" alt="蓝色管弦乐">
                </div>
                <div class="media-info">
                  <h1>蓝色管弦乐</h1>
                  <div class="type-row"><span class="type">播出: </span>2026</div>
                  <div class="type-row"><span class="type">类型: </span>校园 / 歌舞</div>
                  <div class="type-row"><span class="type">状态: </span>连载</div>
                </div>
                <div class="intro-row">
                  <span class="intro">
                    <p class="intro-detail limit-height">简介：改编自阿久井真所著漫画作品</p>
                  </span>
                </div>
              </article>
              <aside class="play-aside">
                <div class="right-aside">
                  <ul class="play-list">
                    <li class="item active" data-series-id="119232" data-play-url="enc1">
                      <a href="https://www.ymvid.com/play/7066/119232" data-num="0"><em>01</em></a>
                    </li>
                    <li class="item" data-series-id="119233" data-play-url="enc2">
                      <a href="https://www.ymvid.com/play/7066/119233" data-num="1"><em>02</em></a>
                    </li>
                  </ul>
                </div>
                <div class="right-aside">
                  <div class="aside-body">
                    <ul>
                      <li>
                        <a href="https://www.ymvid.com/play/3430" class="thumb">
                          <img src="https://static.ymvid.com/rec.webp" alt="aside.title">
                        </a>
                        <div class="title-box"><strong class="title"><a href="https://www.ymvid.com/play/3430">蓝精灵</a></strong></div>
                        <div class="status-box"><span>状态: </span><em class="status">完结</em></div>
                      </li>
                    </ul>
                  </div>
                </div>
              </aside>
            </div>
        """.trimIndent()

        val tv = YmvidParser.parsePlayPage(tvHtml, "https://www.ymvid.com/play/7066")
        assertEquals("7066", tv.videoId)
        assertEquals("119232", tv.activeSeriesId)
        assertEquals("蓝色管弦乐", tv.title)
        assertEquals(2026, tv.year)
        assertEquals(listOf("校园", "歌舞"), tv.tags)
        assertEquals("连载", tv.status)
        assertEquals("改编自阿久井真所著漫画作品", tv.plot)
        assertEquals(2, tv.episodes.size)
        assertEquals("第01集", tv.episodes[0].displayName)
        assertEquals(1, tv.episodes[0].episodeNumber)
        assertEquals("enc1", tv.episodes[0].encryptedPlayUrl)
        assertEquals("第02集", tv.episodes[1].displayName)
        assertEquals(2, tv.episodes[1].episodeNumber)
        assertFalse(YmvidParser.isMovieContent(tv))
        assertEquals(1, tv.recommendations.size)
        assertEquals("蓝精灵", tv.recommendations[0].title)
        assertEquals("https://www.ymvid.com/play/3430", tv.recommendations[0].url)

        val movieHtml = """
            <div id="main" class="main" data-id="7062" data-series-id="119053">
              <article class="section-container">
                <div class="media-thumb">
                  <img src="https://static.ymvid.com/movie.webp" alt="多啦A梦">
                </div>
                <div class="media-info">
                  <h1>多啦A梦: 新‧大雄之海底鬼岩城</h1>
                  <div class="type-row"><span class="type">播出: </span>2026</div>
                  <div class="type-row"><span class="type">状态: </span>完结</div>
                </div>
              </article>
              <aside class="play-aside">
                <ul class="play-list">
                  <li class="item active" data-series-id="119053" data-play-url="encMov">
                    <a href="https://www.ymvid.com/play/7062/119053" data-num="0"><em>全1集</em></a>
                  </li>
                </ul>
              </aside>
            </div>
        """.trimIndent()

        val movie = YmvidParser.parsePlayPage(movieHtml, "https://www.ymvid.com/play/7062")
        assertEquals(1, movie.episodes.size)
        assertEquals("全1集", movie.episodes[0].displayName)
        assertTrue(YmvidParser.isMovieContent(movie))
    }

    @Test
    fun xxteaCrypto_matchesLiveYmvidVectorsAndRoundTrips() {
        // Live vector 1: encrypted data-play-url from /play/7066
        val encryptedPlayUrl =
            "fJIifZK9G3K_y0EmJ9Fnmc3HYeAsgamifvgUjI0r-5QP3yff7wKOu12ahaohwIiJyCZ0mhPNxINQh83eDE1HAbR84t_EqwiSytbXXtfYUPjMBxd2lnqd-HNixgc"
        assertEquals(
            "/allocate/playlist/zaxrGE1El3ET0kzcPhqNQ3Ekq8wQS8hN?t=261bf874d2574f7aa69c7972f96790f7",
            YmvidParser.xxteaDecrypt(encryptedPlayUrl),
        )

        // Live vector 2: encrypted secure_key from /allocate/secure_key
        val secureKeyJson =
            """{"msg":"success","code":0,"data":"6oHtvU1l0IGkOZo9xMcr1wqrrqR5M3e9mPnCBKBgiiXlJmxYAzZUCfdawuxeshHuSaKhFokD5YEvueZArvdx6evGnnY"}"""
        val decryptedKey = YmvidParser.parseSecureKeyResponse(secureKeyJson)
        assertEquals(
            "eIJrU8owcAQSZeKCG/fIijmgBFPbK8PoFNaxgOqmgm6SM8hoj94o1PJ0CmKRs5X3",
            decryptedKey,
        )

        // Live vector 3: browserCode encryption matching ymvid xxtea.js
        val browserCode = YmvidParser.generateBrowserCode(
            visitorId = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4",
            utcDate = "2026-12-10",
        )
        assertEquals(
            "6mdoKYRP73S8s7UlAj6DhOjMRwbtfR1n-RgReW_FwwXQkQLMY_ChLiuloV0pyNMv",
            browserCode,
        )
        assertEquals(
            "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4_2026-12-10",
            YmvidParser.xxteaDecrypt(browserCode),
        )

        // Stream URL construction
        assertEquals(
            "https://www.ymvid.com/allocate/playlist/zaxrGE1El3ET0kzcPhqNQ3Ekq8wQS8hN?t=eIJrU8owcAQSZeKCG%2FfIijmgBFPbK8PoFNaxgOqmgm6SM8hoj94o1PJ0CmKRs5X3&vId=7066",
            YmvidParser.buildStreamUrl(encryptedPlayUrl, decryptedKey!!, "7066"),
        )

        // UTF-8 round-trip
        val sample = "粵漫之家 ymvid 2026"
        assertEquals(sample, YmvidParser.xxteaDecrypt(YmvidParser.xxteaEncrypt(sample)))
    }

    @Test
    fun parseSubtitleListResponse_parsesAndDeduplicatesSubtitles() {
        val json = """
            {
              "msg": "操作成功",
              "code": 0,
              "data": [
                {"name": "粵語", "url": "/subtitles/119232.vtt", "default": true},
                {"name": "粵語", "url": "/subtitles/dup.vtt"},
                {"name": "繁中", "url": "https://static.ymvid.com/sub/zh.srt"}
              ]
            }
        """.trimIndent()

        val subs = YmvidParser.parseSubtitleListResponse(json)
        assertEquals(2, subs.size)
        assertEquals("粵語", subs[0].name)
        assertEquals("https://www.ymvid.com/subtitles/119232.vtt", subs[0].url)
        assertEquals("繁中", subs[1].name)
        assertEquals("https://static.ymvid.com/sub/zh.srt", subs[1].url)

        assertTrue(YmvidParser.parseSubtitleListResponse("""{"code":0,"data":[]}""").isEmpty())
        assertTrue(YmvidParser.parseSubtitleListResponse("""{"code":500,"data":[]}""").isEmpty())
    }

    @Test
    fun sessionCookiesAndHeartbeatHelpers_parseFormatAndValidate() {
        val raw = "lang=zh-CN; browser-code-v1=savedCode123; JSESSIONID=ABC; X-AUTH-TOKEN=tok-1"
        val (code1, cookies1) = YmvidParser.resolveSessionCookies(raw) { "fallbackCode" }
        assertEquals("savedCode123", code1)
        assertEquals("ABC", cookies1["JSESSIONID"])
        assertEquals("tok-1", cookies1["X-AUTH-TOKEN"])
        assertEquals(raw, YmvidParser.formatCookieHeader(cookies1))

        // When saved cookies do not contain browser-code-v1, fallback is injected
        val (code2, cookies2) = YmvidParser.resolveSessionCookies("JSESSIONID=XYZ") { "generated999" }
        assertEquals("generated999", code2)
        assertEquals("XYZ", cookies2["JSESSIONID"])
        assertEquals("generated999", cookies2[YmvidParser.BROWSER_CODE_COOKIE])

        // Guest (null cookie) creates a single browser-code-v1 cookie
        val (code3, cookies3) = YmvidParser.resolveSessionCookies(null) { "guestCode" }
        assertEquals("guestCode", code3)
        assertEquals(mapOf(YmvidParser.BROWSER_CODE_COOKIE to "guestCode"), cookies3)

        // Heartbeat payload and status validation
        val payload = YmvidParser.buildCheckPlayStatusPayload("5156", "71083", "sess-abc")
        assertEquals(mapOf("videoId" to "5156", "id" to "71083", "sessionId" to "sess-abc"), payload)
        assertTrue(YmvidParser.isCheckPlayStatusOk("""{"msg":"success","code":0,"data":1}"""))
        assertTrue(YmvidParser.isCheckPlayStatusOk("""{"msg":"success","code":0,"data":0}"""))
        assertFalse(YmvidParser.isCheckPlayStatusOk("""{"msg":"error","code":500}"""))
        assertFalse(YmvidParser.isCheckPlayStatusOk(""))

        // Login status check response (int, string, boolean)
        assertTrue(YmvidParser.isLoggedInCheckResponse("""{"msg":"success","code":0,"data":1}"""))
        assertTrue(YmvidParser.isLoggedInCheckResponse("""{"msg":"success","code":0,"data":"1"}"""))
        assertTrue(YmvidParser.isLoggedInCheckResponse("""{"msg":"success","code":0,"data":true}"""))
        assertTrue(YmvidParser.isLoggedInCheckResponse("""{"msg":"success","code":0,"data":"true"}"""))
        assertFalse(YmvidParser.isLoggedInCheckResponse("""{"msg":"success","code":0,"data":0}"""))
        assertFalse(YmvidParser.isLoggedInCheckResponse("""{"msg":"success","code":0,"data":"0"}"""))
        assertFalse(YmvidParser.isLoggedInCheckResponse("""{"msg":"success","code":0,"data":false}"""))
        assertFalse(YmvidParser.isLoggedInCheckResponse("""{"msg":"error","code":500,"data":1}"""))

        // Authenticated listing page verification (page 5+)
        val listingHtml = """
            <div class="list-content"><div class="grid-content">
              <div class="title"><a href="https://www.ymvid.com/play/7066" title="蓝色管弦乐">蓝色管弦乐</a></div>
            </div></div>
        """.trimIndent()
        assertTrue(
            YmvidParser.isAuthenticatedListingResponse(
                "https://www.ymvid.com/list/5/c1-s0-v0-l0-t0-y0/time_desc",
                listingHtml,
            )
        )
        assertFalse(
            YmvidParser.isAuthenticatedListingResponse(
                "https://www.ymvid.com/login",
                listingHtml,
            )
        )
        assertFalse(
            YmvidParser.isAuthenticatedListingResponse(
                "https://www.ymvid.com/list/5/c1-s0-v0-l0-t0-y0/time_desc",
                "<html><body>empty</body></html>",
            )
        )

        // Pasted cookie header sanitization (Cookie: prefix, -b flag, quotes, newlines)
        val pasted = "Cookie: 'lang=zh-CN; JSESSIONID=OLD;\n X-AUTH-TOKEN=tok-1'"
        val parsedPasted = YmvidParser.parseCookieHeader(pasted)
        assertEquals("zh-CN", parsedPasted["lang"])
        assertEquals("OLD", parsedPasted["JSESSIONID"])
        assertEquals("tok-1", parsedPasted["X-AUTH-TOKEN"])

        // Merging refreshed server session cookies
        val merged = YmvidParser.mergeUpdatedSessionCookies(
            rawSavedCookie = "lang=zh-CN; JSESSIONID=OLD; X-AUTH-TOKEN=tok-1",
            responseCookies = mapOf("JSESSIONID" to "NEW123", "ignored" to "val"),
        )
        assertEquals("lang=zh-CN; JSESSIONID=NEW123; X-AUTH-TOKEN=tok-1", merged)
        assertNull(
            YmvidParser.mergeUpdatedSessionCookies(
                rawSavedCookie = "lang=zh-CN; JSESSIONID=NEW123; X-AUTH-TOKEN=tok-1",
                responseCookies = mapOf("JSESSIONID" to "NEW123"),
            )
        )
    }

    @Test
    fun parseCheckPlayStatus_browserCodeHelpers_andMaintenanceDetection() {
        // Heartbeat interval matches official web client (detail-play.js: 5 * 1000ms)
        assertEquals(5_000L, YmvidProvider.HEARTBEAT_INTERVAL_MS)

        // parseCheckPlayStatus distinguishes logged-in, guest, and error
        assertEquals(
            YmvidParser.PlayStatusResult.LOGGED_IN,
            YmvidParser.parseCheckPlayStatus("""{"msg":"success","code":0,"data":1}"""),
        )
        assertEquals(
            YmvidParser.PlayStatusResult.LOGGED_IN,
            YmvidParser.parseCheckPlayStatus("""{"msg":"success","code":0,"data":"1"}"""),
        )
        assertEquals(
            YmvidParser.PlayStatusResult.LOGGED_IN,
            YmvidParser.parseCheckPlayStatus("""{"msg":"success","code":0,"data":true}"""),
        )
        assertEquals(
            YmvidParser.PlayStatusResult.GUEST,
            YmvidParser.parseCheckPlayStatus("""{"msg":"success","code":0,"data":0}"""),
        )
        assertEquals(
            YmvidParser.PlayStatusResult.GUEST,
            YmvidParser.parseCheckPlayStatus("""{"msg":"success","code":0,"data":"0"}"""),
        )
        assertEquals(
            YmvidParser.PlayStatusResult.ERROR,
            YmvidParser.parseCheckPlayStatus("""{"msg":"error","code":500,"data":1}"""),
        )
        assertEquals(YmvidParser.PlayStatusResult.ERROR, YmvidParser.parseCheckPlayStatus(""))

        // extractBrowserCode and ensureBrowserCodeCookie
        assertEquals(
            "codeABC",
            YmvidParser.extractBrowserCode("JSESSIONID=1; browser-code-v1=codeABC; X-AUTH-TOKEN=t"),
        )
        assertNull(YmvidParser.extractBrowserCode("JSESSIONID=1; X-AUTH-TOKEN=t"))
        assertEquals(
            "JSESSIONID=1; X-AUTH-TOKEN=t; browser-code-v1=stable123",
            YmvidParser.ensureBrowserCodeCookie("JSESSIONID=1; X-AUTH-TOKEN=t", "stable123"),
        )
        assertEquals(
            "browser-code-v1=existing; X-AUTH-TOKEN=t",
            YmvidParser.ensureBrowserCodeCookie("browser-code-v1=existing; X-AUTH-TOKEN=t", "stable123"),
        )

        // Maintenance / rate-limit detection
        assertTrue(YmvidParser.isMaintenanceOrRateLimited(429, "<html>Too Many Requests</html>"))
        assertTrue(YmvidParser.isMaintenanceOrRateLimited(503, "<html>Service Unavailable</html>"))
        assertTrue(YmvidParser.isMaintenanceOrRateLimited(200, "<html><body>系统维护中，请稍后再试</body></html>"))
        assertTrue(YmvidParser.isMaintenanceOrRateLimited(200, "<html><body>Site is under maintenance</body></html>"))
        assertTrue(YmvidParser.isMaintenanceOrRateLimited(200, "<html><body>您的访问过于频繁</body></html>"))
        assertFalse(YmvidParser.isMaintenanceOrRateLimited(200, """{"msg":"success","code":0,"data":1}"""))
        assertFalse(
            YmvidParser.isMaintenanceOrRateLimited(
                200,
                """<div class="list-content"><div class="grid-content">维护者动画</div></div>""",
            )
        )
        assertFalse(
            YmvidParser.isMaintenanceOrRateLimited(
                200,
                """<ul class="play-list"><li class="item">01</li></ul>""",
            )
        )
    }

    @Test
    fun rewriteM3u8ForProxy_rewritesSegmentsAndAuxiliaryUrisAndParsesDurations() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-TARGETDURATION:12
            #EXT-X-KEY:METHOD=AES-128,URI="/keys/k1.key"
            #EXTINF:10.010000,
            https://v.acvid.top/video/a/001.ts?e=1&t=abc
            #EXTINF:5.25,
            https://v.acvid.top/video/a/002.ts?e=1&t=abc
            #EXT-X-ENDLIST
        """.trimIndent()

        val rewritten = YmvidParser.rewriteM3u8ForProxy(
            m3u8Text = m3u8,
            baseUrl = "https://www.ymvid.com/allocate/playlist/xyz?t=123&vId=7066",
            segmentProxyUrl = { idx -> "http://127.0.0.1:9999/seg/tok/$idx.ts" },
            auxiliaryProxyUrl = { idx -> "http://127.0.0.1:9999/aux/tok/$idx" },
        )

        assertEquals(2, rewritten.segmentUrls.size)
        assertEquals("https://v.acvid.top/video/a/001.ts?e=1&t=abc", rewritten.segmentUrls[0])
        assertEquals("https://v.acvid.top/video/a/002.ts?e=1&t=abc", rewritten.segmentUrls[1])
        assertEquals(listOf(10010L, 5250L), rewritten.segmentDurationsMs)
        assertEquals(listOf("https://www.ymvid.com/keys/k1.key"), rewritten.auxiliaryUrls)
        assertTrue(rewritten.playlistText.contains("http://127.0.0.1:9999/seg/tok/0.ts"))
        assertTrue(rewritten.playlistText.contains("http://127.0.0.1:9999/seg/tok/1.ts"))
        assertTrue(rewritten.playlistText.contains("""URI="http://127.0.0.1:9999/aux/tok/0""""))
        assertFalse(rewritten.playlistText.contains("v.acvid.top"))

        // Set-Cookie header parsing
        val parsedCookies = YmvidParser.parseSetCookieHeaders(
            listOf(
                "JSESSIONID=NEW999; Path=/; HttpOnly",
                "X-AUTH-TOKEN=tok-2; Path=/; Secure",
            )
        )
        assertEquals(mapOf("JSESSIONID" to "NEW999", "X-AUTH-TOKEN" to "tok-2"), parsedCookies)

        // WebView bootstrap HTML seeds localStorage + cookie before redirecting
        val freshCode = YmvidParser.generateBrowserCode(
            visitorId = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4",
            utcDate = "2026-12-10",
        )
        assertEquals(64, freshCode.length)
        val bootstrap = YmvidParser.buildWebViewBootstrapHtml(freshCode, "https://www.ymvid.com/login")
        assertTrue(bootstrap.contains("localStorage.setItem('browser-code-v1', '$freshCode')"))
        assertTrue(bootstrap.contains("document.cookie = 'browser-code-v1=$freshCode; max-age=2592000; Path=/'"))
        assertTrue(bootstrap.contains("window.location.replace('https://www.ymvid.com/login')"))

        // Escapes quotes/angle brackets safely
        val escaped = YmvidParser.buildWebViewBootstrapHtml("a'b</script>", "https://www.ymvid.com/login")
        assertFalse(escaped.contains("a'b</script>"))
        assertTrue(escaped.contains("a\\'b\\u003C/script\\u003E"))
    }
}
