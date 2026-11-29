import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

android {
    namespace = "com.gimy"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

tasks.withType<KotlinJvmCompile> {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

// Use an integer for version numbers
version = 4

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

    isCrossPlatform = false
}

dependencies {
    val cloudstream by configurations
    // Required for Android-only CloudStream APIs (e.g. CloudStreamApp.getKey/setKey for settings UI)
    cloudstream("com.lagradost:cloudstream3:pre-release")
}
