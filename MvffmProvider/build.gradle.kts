// Use an integer for version numbers
version = 1

cloudstream {
    description = "Movieffm (mvffm.net) — 電影 (地區/類型)、連續劇與電視劇 (依地區)、日本動漫"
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
    iconUrl = "https://www.mvffm.net/wp-content/uploads/2019/04/cropped-movie-alt-192x192.png"

    isCrossPlatform = true
}
