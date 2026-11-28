// Use an integer for version numbers
version = 1

cloudstream {
    description = "HKanime 香港動畫網 — 粵語配音動畫平台 (hkanime.com/play)"
    authors = listOf("ottolin")

    /**
     * Status int as one of the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta-only
     */
    status = 1

    language = "zh"
    tvTypes = listOf("Anime", "AnimeMovie")
    iconUrl = "https://www.hkanime.com/img/siumi.png"

    isCrossPlatform = true
}
