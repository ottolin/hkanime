package com.mvffm

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mainPageOf

/**
 * Japanese anime provider for mvffm.net (region=日本, tvtype=anime + Japanese animation movies).
 */
class MvffmAnimeProvider : MvffmBaseProvider() {
    override var name = "Mvffm Anime"
    override val defaultTvType = TvType.Anime
    override val defaultItemKind = MvffmParser.ItemKind.ANIME
    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
    )

    override val mainPage = mainPageOf(
        "drama:region=日本&tvtype=anime&orderby=modified" to "最近更新",
        "drama:region=日本&tvtype=anime&orderby=date" to "最新上架",
        "drama:region=日本&tvtype=anime&orderby=week" to "本週人氣",
        "drama:region=日本&tvtype=anime&orderby=view" to "總人氣",
        "drama:region=日本&tvtype=anime&orderby=rating" to "高分推薦",
        "drama:region=日本&tvtype=anime&dtyear=2026" to "2026 日本動漫",
        "drama:region=日本&tvtype=anime&dtyear=2025" to "2025 日本動漫",
        "movies:genres=animation&region=日本" to "日本動畫電影",
    )

    override fun filterSearchItems(items: List<MvffmParser.ListingItem>): List<MvffmParser.ListingItem> {
        val jpAnime = items.filter { item ->
            val isAnime = item.kind == MvffmParser.ItemKind.ANIME ||
                item.genres.any { it.contains("動漫") || it.contains("動畫") }
            val isJapan = item.regions.isEmpty() || item.regions.any { it.contains("日本") }
            isAnime && isJapan
        }
        return jpAnime.ifEmpty {
            items.filter { item ->
                item.kind == MvffmParser.ItemKind.ANIME ||
                    item.genres.any { it.contains("動漫") || it.contains("動畫") }
            }
        }
    }
}
