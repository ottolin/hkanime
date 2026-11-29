android {
    namespace = "com.gimy"
}

// Use an integer for version numbers
version = 1

cloudstream {
    description = "Gimy 劇迷 — 電影 (依國家地區)、電視劇 (依國家地區)、日本動漫 (gimyai.tw)"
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
    tvTypes = listOf("Movie", "TvSeries", "Anime", "AnimeMovie")
    iconUrl = "https://gimyai.tw/android-chrome-192x192.png"

    isCrossPlatform = true
}
