# HKanime, Gimy, Ymvid & Movieffm CloudStream Repository

Custom [CloudStream 3](https://github.com/recloudstream/cloudstream) extension repository optimized for **CloudStream on Android TV**, containing:

## Plugins & Providers

### 1. HKanime (`HKanimeProvider`)
- Source: **[HKanime 香港動畫網](https://www.hkanime.com/play)** (粵語配音動畫平台)
- **Android TV-first Home Screen**: 5 widescreen (`16:9`) horizontal rows (`最近更新`, `點擊熱度`, `連載中動畫`, `已完結動畫`, `劇場版`) with smooth pagination and in-memory catalog caching.
- **Fast Search & Quick Search**: Searches anime titles and tags with case-insensitive matching and Simplified↔Traditional Chinese normalization for Android TV IMEs and voice input.
- **Dual-Audio & Subtitles (HLS)**: Streams native `master.m3u8` manifests so CloudStream's ExoPlayer lets you switch between **粵語 (Cantonese)** and **日本語 (Japanese)** audio tracks and toggle embedded **粵語 subtitles**.

### 2. Gimy 劇迷 (`GimyProvider`)
Source: **[Gimy 劇迷](https://gimyai.tw)** — registers 3 separate CloudStream providers with multi-route direct HLS (`.m3u8`) playback:
- **Gimy Movies** (`https://gimyai.tw/genre/1.html`): Categorized by country/region of origin (`香港`, `台灣`, `中國大陸`, `美國`, `歐美`, `英國`, `日本`, `韓國`, `泰國`, `新加坡`, `其他`).
- **Gimy Series** (`https://gimyai.tw/genre/2.html`): Categorized by country/region of origin (`港劇`, `台劇`, `陸劇`, `韓劇`, `日劇`, `美劇`, `英劇`, `泰劇`, `海外劇`).
- **Gimy Anime** (`https://gimyai.tw/explore/4-%E6%97%A5%E6%9C%AC----------.html`): Japanese anime (`最近更新`, `本週人氣`, `總人氣`, `最新上架`, `2026 日本動漫`, `2025 日本動漫`).

### 3. Ymvid 粵漫之家 (`YmvidProvider`)
- Source: **[粵漫之家](https://www.ymvid.com/list/1/c1-s0-v0-l0-t0-y0/time_desc)** (粵語配音動畫平台)
- **Categories**: `最近更新` (`c1-s0-v0-l0-t0-y0/time_desc`), `連載中動畫` (`c1-s1-v1-l0-t0-y0/time_desc`), `已完結動畫` (`c1-s2-v1-l0-t0-y0/time_desc`), and `劇場版` (`c1-s2-v2-l0-t0-y0/time_desc`) with pagination and Cantonese catalog search.
- **Direct HLS Playback & Session Keepalive**: Decrypts episode playlist URLs and session keys via XXTEA, sends periodic `/video/check_play_status` heartbeats during playback, and includes an Android TV Settings login WebView (plus manual cookie paste) for full-length authenticated playback.

### 4. Movieffm (`MvffmProvider`)
Source: **[Movieffm 電影線上看](https://www.mvffm.net/)** — cross-platform (no login or Cloudflare bypass required), registers 3 CloudStream providers with multi-mirror direct HLS (`.m3u8`) playback:
- **Mvffm Movies** (`https://www.mvffm.net/movies/`): Region categories (`歐美電影`, `香港電影`, `日本電影`, `其他地區電影` combining 台灣/大陸/韓國/泰國/印度/海外) plus all movie genres (`動作片`, `科幻片`, `奇幻片`, `冒險片`, `驚悚片`, `懸疑片`, `犯罪片`, `恐怖片`, `戰爭片`, `喜劇片`, `愛情片`, `災難片`, `歷史片`, `傳記片`, `劇情片`, `動畫片`, `家庭片`, `音樂片`, `西部片`, `運動片`, `紀錄片`).
- **Mvffm Series** (`https://www.mvffm.net/drama/` + `/tvshows/`): Combines `/drama/` and multi-season `/tvshows/` into one provider categorized by location (`港劇`, `台劇`, `陸劇`, `韓劇`, `日劇`, `歐美劇`, `英劇`, `泰劇`, `海外劇`).
- **Mvffm Anime** (`https://www.mvffm.net/drama/?region=日本&tvtype=anime`): Japanese anime only (`最近更新`, `最新上架`, `本週人氣`, `總人氣`, `高分推薦`, `2026 日本動漫`, `2025 日本動漫`, `日本動畫電影`).

---

## Install on CloudStream (Android TV)

### Option 1: Add GitHub Repository (Recommended)

1. On Android TV, open **CloudStream**:
   - Go to **Settings → Extensions → Add repository**.
   - Enter the repository URL:
     ```text
     https://raw.githubusercontent.com/ottolin/hkanime/main/repo.json
     ```
   - Open **HKanime Repository** and install **HKanime**, **Gimy**, **Ymvid**, and/or **Mvffm**.
   - On the Home screen, select **HKanime**, **Gimy Movies**, **Gimy Series**, **Gimy Anime**, **Ymvid**, **Mvffm Movies**, **Mvffm Series**, or **Mvffm Anime** as your active source (make sure Chinese / `zh` is enabled in your preferred provider languages if filtered).

### Option 2: Direct Sideload via ADB (Android TV)

If Developer Options & Wireless Debugging / Network ADB are enabled on your Android TV:

```bash
adb connect <ANDROID_TV_IP>:5555
./gradlew :HKanimeProvider:deployWithAdb
./gradlew :GimyProvider:deployWithAdb
./gradlew :YmvidProvider:deployWithAdb
./gradlew :MvffmProvider:deployWithAdb
```

---

## Local Development & Building

Requires **JDK 17** and **Android SDK (API 35)**.

```bash
# Run unit tests for all providers
./gradlew testDebugUnitTest

# Build .cs3 plugins and plugins.json
./gradlew make makePluginsJson ensureJarCompatibility
```

Compiled outputs:
- `HKanimeProvider/build/HKanimeProvider.cs3`
- `GimyProvider/build/GimyProvider.cs3`
- `YmvidProvider/build/YmvidProvider.cs3`
- `MvffmProvider/build/MvffmProvider.cs3`
- `build/plugins.json`

### Runtime & ABI Compatibility Notes (Important!)

CloudStream `.cs3` plugins compile against `cloudstream3:pre-release` / `library:-SNAPSHOT`, which can pull newer transitive dependencies (such as `kotlinx-coroutines-core:1.11.0`) than what **stable CloudStream Android / Android TV APKs** bundle at runtime (e.g. older `kotlinx-coroutines-core` 1.8/1.9 and Jackson 2.13.1). Targeting incompatible SDK/library bytecode will compile cleanly locally but crash at runtime with `java.lang.NoSuchMethodError` (causing CloudStream to enter Safe Mode and disable plugins):

- **Avoid `kotlinx-coroutines` 1.11+ ABI traps:**
  - `job.cancel()` (no-arg default) compiles against coroutines 1.11+ as a static interface call `Job.cancel$default`, which does **not** exist in older CloudStream APKs (`NoSuchMethodError`). Always pass an explicit argument (`job.cancel(null)`) or use standard JDK concurrency (`ScheduledExecutorService`, `ScheduledFuture`, `ReentrantLock`) in non-suspending code such as OkHttp interceptors.
  - `runBlocking { ... }` compiles against coroutines 1.11+ to `BuildersKt.runBlockingK$default`, which does **not** exist in coroutines 1.8/1.9. Avoid `runBlocking` in plugin code.
- **Keep bundled dependency targets conservative:**
  - Keep `jvmTarget` at `JVM_1_8` unless a module strictly needs `JVM_11` to compile against `cloudstream3:pre-release` Android API stubs (like `YmvidProvider`), and keep `jackson-module-kotlin` pinned at `2.13.1` for Android TV compatibility.
- **Verify compiled bytecode before releasing:**
  ```bash
  # Ensure no static interface $default bridges or runBlockingK calls were emitted
  javap -c -p <Provider>/build/tmp/kotlin-classes/debug/**/*.class \
    | grep -E "invokestatic.*InterfaceMethod|runBlockingK"
  ```
  (Expected output: empty.)
