package com.mvffm

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf

class MvffmMoviesProvider : MvffmBaseProvider() {
    override var name = "Mvffm Movies"
    override val defaultTvType = TvType.Movie
    override val defaultItemKind = MvffmParser.ItemKind.MOVIE
    override val supportedTypes = setOf(
        TvType.Movie,
    )

    companion object {
        const val OTHER_REGIONS_SPEC = "movies-other-regions"

        // All regions on https://www.mvffm.net/movies/ other than 歐美, 香港, 日本
        val OTHER_REGION_SPECS = listOf(
            "movies:region=台灣",
            "movies:region=大陸",
            "movies:region=韓國",
            "movies:region=泰國",
            "movies:region=印度",
            "movies:region=海外",
        )
    }

    // Regions (Euro/US, HK, Japan, Others) + all movie types (類型) from https://www.mvffm.net/movies/
    override val mainPage = mainPageOf(
        "movies:region=歐美" to "歐美電影",
        "movies:region=香港" to "香港電影",
        "movies:region=日本" to "日本電影",
        OTHER_REGIONS_SPEC to "其他地區電影",
        "movies:genres=action" to "動作片",
        "movies:genres=science-fiction" to "科幻片",
        "movies:genres=fantasy" to "奇幻片",
        "movies:genres=adventure" to "冒險片",
        "movies:genres=thriller" to "驚悚片",
        "movies:genres=mystery" to "懸疑片",
        "movies:genres=crime" to "犯罪片",
        "movies:genres=horror" to "恐怖片",
        "movies:genres=war" to "戰爭片",
        "movies:genres=comedy" to "喜劇片",
        "movies:genres=romance" to "愛情片",
        "movies:genres=disaster" to "災難片",
        "movies:genres=history" to "歷史片",
        "movies:genres=biography" to "傳記片",
        "movies:genres=drama" to "劇情片",
        "movies:genres=animation" to "動畫片",
        "movies:genres=family" to "家庭片",
        "movies:genres=music" to "音樂片",
        "movies:genres=western" to "西部片",
        "movies:genres=sports" to "運動片",
        "movies:genres=documentary" to "紀錄片",
    )

    override suspend fun fetchListingForSpec(
        spec: String,
        page: Int,
    ): MvffmParser.ListingPage {
        if (spec == OTHER_REGIONS_SPEC) {
            return fetchMergedListings(OTHER_REGION_SPECS, page)
        }
        return super.fetchListingForSpec(spec, page)
    }

    override fun filterSearchItems(items: List<MvffmParser.ListingItem>): List<MvffmParser.ListingItem> {
        return items.filter { it.kind == MvffmParser.ItemKind.MOVIE || it.url.contains("/movies/") }
    }
}
