import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

android {
    namespace = "com.ymvid"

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
version = 10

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

    isCrossPlatform = false
}

dependencies {
    val cloudstream by configurations
    // Required for Android-only CloudStream APIs (e.g. CloudStreamApp.getKey/setKey for settings UI)
    cloudstream("com.lagradost:cloudstream3:pre-release")
}
