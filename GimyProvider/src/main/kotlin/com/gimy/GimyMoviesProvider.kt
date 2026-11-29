package com.gimy

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf

class GimyMoviesProvider : GimyBaseProvider() {
    override var name = "Gimy Movies"
    override val defaultTvType = TvType.Movie
    override val supportedTypes = setOf(
        TvType.Movie,
    )

    // Categories divided by country/region of origin from https://gimyai.tw/genre/1.html
    override val mainPage = mainPageOf(
        "explore:1:香港" to "香港",
        "explore:1:台灣" to "台灣",
        "explore:1:中國大陸" to "中國大陸",
        "explore:1:美國" to "美國",
        "explore:1:歐美" to "歐美",
        "explore:1:英國" to "英國",
        "explore:1:日本" to "日本",
        "explore:1:韓國" to "韓國",
        "explore:1:泰國" to "泰國",
        "explore:1:新加坡" to "新加坡",
        "explore:1:其他" to "其他",
    )
}
