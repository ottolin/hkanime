android {
    namespace = "com.ymvid"
}

// Use an integer for version numbers
version = 1

cloudstream {
    description = "粵漫之家 (ymvid.com) — 粵語配音動畫平台（最近更新、連載中、已完結、劇場版）"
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
    iconUrl = "https://www.ymvid.com/images/logo.png"

    isCrossPlatform = true
}
