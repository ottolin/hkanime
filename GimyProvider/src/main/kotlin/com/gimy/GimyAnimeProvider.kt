package com.gimy

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf

class GimyAnimeProvider : GimyBaseProvider() {
    override var name = "Gimy Anime"
    override val defaultTvType = TvType.Anime
    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
    )

    // Japanese anime categories from https://gimyai.tw/explore/4-%E6%97%A5%E6%9C%AC----------.html
    override val mainPage = mainPageOf(
        "explore:4:日本" to "最近更新",
        "explore:4:日本:hits_week" to "本週人氣",
        "explore:4:日本:hits" to "總人氣",
        "explore:4:日本:time_add" to "最新上架",
        "explore:4:日本::2026" to "2026 日本動漫",
        "explore:4:日本::2025" to "2025 日本動漫",
    )
}
