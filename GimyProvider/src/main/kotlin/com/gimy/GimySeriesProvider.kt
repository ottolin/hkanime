package com.gimy

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf

class GimySeriesProvider : GimyBaseProvider() {
    override var name = "Gimy Series"
    override val defaultTvType = TvType.TvSeries
    override val supportedTypes = setOf(
        TvType.TvSeries,
    )

    // Categories divided by country/region of origin from https://gimyai.tw/genre/2.html
    override val mainPage = mainPageOf(
        "explore:21::time_add" to "港劇",
        "explore:14::time_add" to "台劇",
        "genre:13" to "陸劇",
        "genre:20" to "韓劇",
        "genre:15" to "日劇",
        "genre:16" to "美劇",
        "explore:2:英國" to "英劇",
        "explore:2:泰國" to "泰劇",
        "genre:31" to "海外劇",
    )
}
