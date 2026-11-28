# HKanime CloudStream Repository

Custom [CloudStream 3](https://github.com/recloudstream/cloudstream) extension repository for **[HKanime 香港動畫網](https://www.hkanime.com/play)** (粵語配音動畫平台), optimized for **CloudStream on Android TV**.

## Features

- **Android TV-first Home Screen**: 5 widescreen (`16:9`) horizontal rows (`最近更新`, `點擊熱度`, `連載中動畫`, `已完結動畫`, `劇場版`) with smooth pagination and in-memory catalog caching.
- **Fast Search & Quick Search**: Searches anime titles and tags with case-insensitive matching and Simplified↔Traditional Chinese normalization for Android TV IMEs and voice input.
- **Dual-Audio & Subtitles (HLS)**: Streams native `master.m3u8` manifests so CloudStream's ExoPlayer lets you switch between **粵語 (Cantonese)** and **日本語 (Japanese)** audio tracks and toggle embedded **粵語 subtitles**.
- **TV Series & Anime Movies**: Automatically distinguishes TV series (`TvType.Anime`) and movies (`TvType.AnimeMovie`), including related anime recommendations.

---

## Install on CloudStream (Android TV)

### Option 1: Add GitHub Repository (Recommended)

1. Push this repository to GitHub (`ottolin/hkanime`) and create an empty `builds` branch (see [First-Time GitHub Setup](#first-time-github-setup) below).
2. Wait for the **Build** GitHub Action to publish `plugins.json` and `HKanimeProvider.cs3` to the `builds` branch.
3. On Android TV, open **CloudStream**:
   - Go to **Settings → Extensions → Add repository**.
   - Enter the repository URL:
     ```text
     https://raw.githubusercontent.com/ottolin/hkanime/main/repo.json
     ```
   - Open **HKanime Repository** and install **HKanime**.
   - On the Home screen, select **HKanime** as your active source (make sure Chinese / `zh` is enabled in your preferred provider languages if filtered).

### Option 2: Direct Sideload via ADB (Android TV)

If Developer Options & Wireless Debugging / Network ADB are enabled on your Android TV:

```bash
adb connect <ANDROID_TV_IP>:5555
./gradlew :HKanimeProvider:deployWithAdb
```

---

## First-Time GitHub Setup

Before the GitHub Actions workflow can publish compiled `.cs3` plugins, create an empty `builds` branch once:

```bash
git checkout --orphan builds
git rm -rf .
git commit --allow-empty -m "Initialize builds branch"
git push -u origin builds
git checkout main
```

Also ensure **Settings → Actions → General → Workflow permissions** is set to **Read and write permissions**.

---

## Local Development & Building

Requires **JDK 17** and **Android SDK (API 35)**.

```bash
# Run unit tests
./gradlew :HKanimeProvider:testDebugUnitTest

# Build .cs3 plugin and plugins.json
./gradlew make makePluginsJson ensureJarCompatibility
```

Compiled outputs:
- `HKanimeProvider/build/HKanimeProvider.cs3`
- `build/plugins.json`
