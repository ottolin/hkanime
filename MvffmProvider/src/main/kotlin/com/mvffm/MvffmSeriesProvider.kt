package com.mvffm

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf

/**
 * Unified Drama (/drama/) + multi-season TVShows (/tvshows/) provider for mvffm.net,
 * categorized by region/location.
 */
class MvffmSeriesProvider : MvffmBaseProvider() {
    override var name = "Mvffm Series"
    override val defaultTvType = TvType.TvSeries
    override val defaultItemKind = MvffmParser.ItemKind.DRAMA
    override val supportedTypes = setOf(
        TvType.TvSeries,
    )

    // Each row pairs /drama/ with matching /tvshows/ (separated by '|') for the same location
    override val mainPage = mainPageOf(
        "drama:tvtype=hkdrama|tvshows:region=香港" to "港劇",
        "drama:tvtype=twdrama|tvshows:region=台灣" to "台劇",
        "drama:tvtype=cndrama|tvshows:region=大陸" to "陸劇",
        "drama:tvtype=krdrama|tvshows:region=韓國" to "韓劇",
        "drama:tvtype=jpdrama|tvshows:region=日本" to "日劇",
        "drama:tvtype=usdrama|tvshows:region=歐美" to "歐美劇",
        "drama:region=英國" to "英劇",
        "drama:tvtype=thdrama" to "泰劇",
        "drama:tvtype=11" to "海外劇",
    )

    override suspend fun fetchListingForSpec(
        spec: String,
        page: Int,
    ): MvffmParser.ListingPage {
        if (!spec.contains('|')) {
            return super.fetchListingForSpec(spec, page)
        }
        val subSpecs = spec.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        return fetchMergedListings(subSpecs, page)
    }

    override fun filterSearchItems(items: List<MvffmParser.ListingItem>): List<MvffmParser.ListingItem> {
        return items.filter { item ->
            (item.url.contains("/drama/") || item.url.contains("/tvshows/")) &&
                item.kind != MvffmParser.ItemKind.ANIME
        }
    }
}
