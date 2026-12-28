<div align="center">

<img src="docs/logo-dark.png#gh-dark-mode-only" width="112" alt="Ark Search icon (dark)" /><img src="docs/logo-light.png#gh-light-mode-only" width="112" alt="Ark Search icon (light)" />

# Ark Search

**A fast, private, Arc Search–style Android browser built on Firefox's GeckoView engine in Material 3 Expressive.**  
Built-in uBlock Origin, Firefox add-ons, encrypted Local Sync, smart downloads, AI summaries, Browser agent, spaces, profiles, and installable web apps. No ads, no tracking, no account.

<sub>Based on <a href="https://github.com/visiuun/ark-browser">Ark</a> by visiuun · Customized fork with orange default theme, new woven emblem, Local Sync, smart downloads, pin reordering, and smooth logo physics.</sub>

<br><br>

<a href="https://github.com/jmm1112/Ark-Search/releases/latest">
  <img src="https://img.shields.io/badge/Download-APK-EF6C00?style=for-the-badge&logo=android&logoColor=white&labelColor=1A1412" alt="Download Ark Search APK for Android">
</a>

<br><br>

<img src="https://img.shields.io/github/v/release/jmm1112/Ark-Search?style=flat-square&color=EF6C00&label=release" alt="Latest release">
<img src="https://img.shields.io/badge/Android-8.0%2B-3ddc84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+">
<img src="https://img.shields.io/badge/engine-GeckoView%20(Firefox)-ff7139?style=flat-square&logo=firefox&logoColor=white" alt="GeckoView (Firefox engine)">
<img src="https://img.shields.io/badge/languages-18-E26A10?style=flat-square" alt="18 languages supported">
<img src="https://img.shields.io/badge/license-PolyForm%20Noncommercial%20%2B%20credit-black?style=flat-square" alt="PolyForm Noncommercial 1.0.0 + Ark terms">
<img src="https://img.shields.io/badge/written%20in-Kotlin%20%2B%20Compose-black?style=flat-square" alt="Kotlin + Jetpack Compose">

</div>

<br>

<img src="docs/screenshots/hero-dark.jpg" alt="Ark Search for Android in OLED black with the default orange theme: Blank Home with the woven orange-and-peach Ark Search emblem, webpage view, Arc-style bottom menu sheet, Settings, and the card tab switcher" width="100%" />

**Contents:** [At a glance](#at-a-glance) · [Screenshots](#screenshots) · [What's new in this fork](#whats-new-in-this-fork) · [Features](#features) · [The layout](#the-layout) · [Local Sync](#local-sync) · [Smart downloads](#smart-downloads) · [AI & Browser agent](#ai-summaries-and-browse-for-me) · [Spaces and profiles](#spaces-and-profiles) · [Web apps](#installable-web-apps) · [Privacy](#privacy) · [FAQ](#faq) · [Build](#build) · [License](#license)

## At a glance

```text
Problem     Arc Search on Android has a great layout, but misses core browser capabilities:
            no extensions, limited downloads, no file uploads, no location, no local sync.

Ark Search  Rebuilt on Mozilla's GeckoView (the real Firefox engine) with Material 3 Expressive,
            a warm orange default identity, OLED true-black mode, encrypted peer-to-peer Local
            Sync, smart downloads, pinned-site reordering, smooth interactive logo toys, and
            full support for extensions, web apps, camera, mic, location, and passkeys.

Setup       Install the APK and start browsing. Optionally set Ark Search as your default
            browser in Settings. No account, no cloud, no Google Play Services required.
```

## Screenshots

### OLED Dark theme
<img src="docs/screenshots/hero-dark.jpg" alt="Ark Search OLED dark screenshots: Blank Home, webpage, bottom menu sheet, Settings, and tab switcher" width="100%" />

### Light theme
<img src="docs/screenshots/hero-light.jpg" alt="Ark Search light theme screenshots: Blank Home, webpage, bottom menu sheet, Settings, and tab switcher" width="100%" />

## What's new in this fork

- **New woven emblem & orange default theme**: Unified single-color orange **A** woven with a sweeping light peach **U**-curve, crisp pure-white sticker border, subtle uniform overhead shadow, and smooth top-to-bottom splash animation. **Ark orange** is the default accent across light, dark, and OLED modes, with matching adaptive icons, splash screens, widgets, and orange-by-default new spaces.
- **Built-in video, audio & image suite**: Full offline and local media hub right inside Ark Search — **Video player** with gesture controls (brightness, volume, seek, pinch-to-zoom, hold for 2× speed), Picture-in-Picture (PiP), audio track selection, external/embedded subtitles, and background audio; **Audio player** with background service, queue management, equalizer, sleep timer, and speed control; **Image viewer** with zoom, pan, rotate, swipe gallery, and EXIF metadata inspector.
- **Inbuilt background playback & media notification controls**: Keep web video and audio playing when switching tabs, locking the screen, or leaving Ark — no third-party extension needed (enabled by default in Settings and synced via Local Sync). Displays rich playback details in Android's notification panel along with **Previous**, **Next**, and **Like / Unlike** actions for supported web players (YouTube, YouTube Music, Spotify, SoundCloud, Apple Music, Deezer, and more).
- **Multi-engine web media downloader**: Grab video, audio, and playlists directly from supported pages with format/quality selection, live extractor updates, and output validation.
- **No default pins & custom pin order**: Fresh installs start clean with zero pre-pinned websites — pin only the sites you use, drag to reorder after a long press (smooth GPU slot animation) or move with left/right arrows and TalkBack actions, and sync pin order across devices via **Local Sync**.
- **Local Sync (no cloud)**: End-to-end encrypted peer-to-peer sync over your local network for open tabs, history, bookmarks, reading list, pinned sites (including order), spaces, profiles, passwords/cards/addresses, settings, add-ons, per-site looks, zoom, and web apps.
- **Smart downloads + external handoff**: Pre-download confirmation sheet with filename editing, duplicate warnings, risky-file alerts, *Wait for Wi‑Fi*, multi-connection boost, SHA-256 verification, AI document summaries, **Download with…**, **Open with…** chooser, smart MIME resolution, `FileProvider` URI permission grants, and APK unknown-sources prompting.
- **Expressive Settings hub, search & high-contrast badges**: Category-grouped Settings with live fuzzy search, inline toggles, jump-to-highlight, adaptive single-line choice pills, primary-container icon badges and status pills tuned for clarity in both light and dark mode across every theme, optional frosted glass, and private-tab AI agent controls.
- **Interactive logo toys**: Blank Home supports **Ark Fling**, **Ark Spin**, and **Ark Drift** with haptics, zero-pause velocity-matched upright gliding after slow spins, and immediate parallel alignment when double-tapping blank space to pin the logo back home.
- **18 languages**: Full translations across Czech, German, Greek, Spanish, French, Hindi, Italian, Japanese, Korean, Dutch, Odia, Polish, Portuguese, Russian, Swedish, Turkish, Ukrainian, and Chinese.
- **Built-in QR scanner**: Fast on-device QR scanning powered by CameraX and ML Kit Barcode Scanning.

## Features

| | |
|---|---|
| **Arc-style layout** | Three-button bottom bar, swipe between tabs, card/grid tab switcher, full-screen search |
| **Firefox engine** | Mozilla GeckoView kept up to date |
| **Ad blocker** | uBlock Origin built in and enabled from first launch |
| **Firefox add-ons** | Search addons.mozilla.org inside Ark Search and review permissions before installing |
| **Local Sync** | Encrypted device-to-device sync over Wi‑Fi/LAN with no cloud account |
| **Smart downloads** | Pre-download sheet, Wi‑Fi queueing, multi-connection boost, media grabber, Download with…, Open with…, SHA-256 check |
| **Built-in media & background play** | Video player (gestures, PiP, subtitles), Audio player (EQ, queue, sleep timer), Image viewer (zoom, EXIF), inbuilt web background playback + Previous/Next/Like notification controls |
| **Pinned site ordering** | Clean empty default, smooth drag-to-reorder + arrow controls, synced via Local Sync |
| **AI, your choice** | Conversational summaries with follow-ups & pinch-in gesture, *Browse for me*, and *Browser agent*; free default or your own API key |
| **Spaces & profiles** | Up to 5 named colored spaces with scoped pins, plus up to 5 isolated profiles |
| **Web apps** | Install sites with a manifest as standalone apps with their own icon and window |
| **Reader tools** | Reading mode, Listen (read aloud), permanent element hiding, on-device translation |
| **Themes** | **Ark orange** default, Material You, 8 presets or any custom hue, OLED true black, interface scaling, adjustable corners, Dark Reader |
| **Privacy** | Tracking protection, HTTPS-only, Global Privacy Control, DNS over HTTPS, screenshot restriction, forget-on-close, configurable app lock |
| **Encrypted backup** | One AES-256-GCM password-protected backup file for everything important |
| **Widgets & QR** | Search bar, pinned sites, and flexible Ark Logo home-screen widgets, plus built-in QR scanner |

## The layout

- **Bottom bar**: Tap for tabs, new tab, and menu. Swipe up for the menu, swipe left/right to switch tabs, long-press for a private tab. Optionally auto-hides while scrolling (Settings › Appearance).
- **Menu sheet**: Summarize · Pin · Find · Share across the top, then Translate, Zoom, Desktop Site, and Site Settings. Expand **More** for History, Downloads, Add-ons, Settings, Private, Install / Home screen, PDF, Print, Reader, Hide, Duplicate, and Reopen.
- **Tab switcher**: Swipeable card deck with previews, grid view, tab search, space tabs along the top, reopen-closed-tab button, and a dedicated private space.
- **One search field**: Type a URL or query with history autofill, open-tab matches, suggestions, *Browse for me*, and reorderable pinned sites right below.

## Local Sync

Pair two or more devices running **Ark Search** over your local network — no servers, accounts, or cloud storage involved:

- Encrypted peer-to-peer transfers over LAN with per-device pairing.
- Merges changes with tombstone tracking so deletions stay deleted.
- Syncs pinned sites **and** their custom order using last-updated order timestamps, while preserving pins unique to either device.
- Choose which sync engines are enabled under **Settings › Sync** (bookmarks & pins, history, open tabs, passwords/cards/addresses, settings, spaces, profiles, add-ons, site looks, zoom, and web apps).

## Smart downloads

- **Confirmation sheet**: Review filename, file category, size, host, duplicate warnings, and risky/installer alerts before downloading.
- **Wait for Wi‑Fi**: Hold downloads on metered connections and automatically resume once Wi‑Fi connects.
- **Multi-connection boost**: Split large supported downloads across up to 4 streams.
- **Download with…**: Hand off HTTP(S) download links directly to another app or download manager (excluding Ark Search itself).
- **Reliable file opening**: Fixes generic `application/octet-stream` and charset-suffixed MIME types, enforces `application/vnd.android.package-archive` for APKs with an unknown-sources permission prompt, converts `file://` URIs via `FileProvider`, attaches `ClipData` read-permission grants, provides an **Open with…** system chooser, and falls back to `*/*` when needed.
- **File details**: Verify SHA-256 checksums, rename files, locate moved files, share, or summarize supported documents with AI.

## Everything works

Because Ark Search runs on GeckoView:

- **Location**, **camera & microphone** (`getUserMedia`), **file uploads** & camera capture, **Firefox add-ons**, **installable web apps**, **web notifications**, **WebAuthn/passkeys**, **password manager & autofill**, **fullscreen video**, **picture-in-picture**, **print**, and **share** all work out of the box.

## Built-in ad blocker

[uBlock Origin](https://github.com/gorhill/uBlock) ships inside the app and activates on first launch. It blocks ads, trackers, malware domains, and annoyances — including in private tabs — and lets you manage filters and allowed sites directly under **Settings › Ad blocker**.

## AI summaries and Browse for me

- **Master AI control**: **Settings › AI › AI answers & summaries** turns all AI features on or off cleanly while preserving your saved provider, model, and encrypted API key.
- **Summarize**: Streaming Markdown summaries of webpages and supported downloaded documents, follow-up questions, inline message editing, regeneration, and two-finger pinch-in summarization. Turn AI off for on-device extractive summaries.
- **Browse for me**: Searches the web, reads top pages, and produces a concise answer with numbered, tappable sources.
- **Providers**: Free default via Kilo, or choose NVIDIA, OpenAI, Google Gemini, Claude (Anthropic), OpenRouter, or any OpenAI-compatible server. Keys are encrypted on-device.

AI only runs when enabled and triggered by you, and never in private tabs.

## Browser agent

Choose **Guided** for frequent approvals or **Autopilot** for routine navigation in foreground non-private tabs.

- **Ask tabs**: Select up to five loaded non-private tabs to compare or summarize with numbered source links.
- **Direct browser shortcuts**: Switch tabs, reopen closed tabs, open downloads, search, bookmark, add to reading list, find in page, and customize sites without unnecessary model calls.
- **Long tasks & safeguards**: Tracks step counts and checklists past 30 steps, detects stalled loops, lets you **Pause**, **Resume**, **Take over**, or swipe down to stop, and lets you validate NVIDIA models via **Check** in **Settings › AI**.
- **Battery care**: Includes silent background video pausing and reduced style-check overhead.

Your selected provider may receive your goal, visible page text, form context, non-private tab excerpts, and tool results (and a viewport image on supported vision providers during recovery). Never put passwords or secrets inside agent instructions.

## Spaces and profiles

- **Spaces**: Up to five named, colored tab groups with optional emoji; new tabs and pins scope cleanly to the active space, and **All** shows everything.
- **Profiles**: Up to five separate browser identities with independent tabs, history, cookies, site storage, and permissions.

## Installable web apps

Install sites with a web app manifest as standalone apps with their own icon, window, splash screen, Recents entry, and share-sheet support. Manage them under **Settings › Installed web apps**.

## Reader tools

- **Reading mode & Listen**: Clean article view with customizable text size and device TTS playback with lock-screen and headset controls.
- **Hide elements permanently**: Visually pick banners or sidebars to hide on every future visit before the page draws.
- **On-device Translate**: Firefox's offline page translation engine.
- **Reopen, Duplicate, Find in page, per-site Zoom**, and reader-style error pages.

## A home worth opening

Choose between:
- **Dashboard**: Greeting, clock, search bar, your pinned sites (empty until you pin what you want), Weather ([Open-Meteo](https://open-meteo.com)), Wikipedia featured content, Hacker News top stories, and recent history.
- **Blank**: Pure **Ark Search** woven logo with interactive **Ark Fling**, **Ark Spin**, and **Ark Drift** modes, haptics, shake-when-loose physics, smooth velocity-matched upright return, and instant parallel alignment on double-tap pin.
- **Custom URL**: Any homepage you prefer.

Includes three home-screen widgets: **Easy Search**, **Ark pinned sites**, and **Ark Logo**.

## Privacy

- No analytics, no telemetry, no accounts, no Google Play Services required for browsing.
- Daily GitHub release check (sends only app version, can be disabled in **Settings › Updates**).
- Enhanced Tracking Protection, HTTPS-only mode, Global Privacy Control, optional DNS over HTTPS (Cloudflare, Quad9, Mullvad, AdGuard, NextDNS, or custom URL), screenshot restriction (`FLAG_SECURE` + Android 15 sensitivity APIs), time-range Clear Browsing Data, Forget-on-close with Fireproofing, and biometric App Lock with configurable auto-lock timeout and Recents preview hiding.
- Private tabs store no history, cookies, or cache and never invoke AI or search suggestions.

## FAQ

**Is Ark Search made by The Browser Company?**  
No. Ark Search is an independent fork based on [Ark by visiuun](https://github.com/visiuun/ark-browser), reproducing the Arc Search layout on Mozilla's GeckoView engine.

**Does it use Firefox or Chromium?**  
Firefox's GeckoView engine — so Firefox add-ons like uBlock Origin, Dark Reader, and Bitwarden work.

**Why is the home screen empty of pinned sites at first?**  
By design, nothing is pinned by default. Pin sites from the menu whenever you want, drag to reorder them (or use the arrow buttons), and sync their order with Local Sync.

**How do updates work?**  
Ark Search checks `jmm1112/Ark-Search` releases once a day and verifies that each downloaded APK matches the installed app's signing certificate before handing it to Android's installer.

## Compatibility

Android 8.0 (API 26) and up. `applicationId`: `jm.ark.search`.

## Build

```bash
git clone https://github.com/jmm1112/Ark-Search.git
cd Ark-Search
./gradlew assembleRelease
# APK in app/build/outputs/apk/release/
```

Requires JDK 17 and the Android SDK (`compileSdk 37`). Release signing is read from `~/.ark-signing/signing.properties` (or `ARK_SIGNING`); debug builds use the Android debug keystore.

## Credits

- **Based on [Ark](https://github.com/visiuun/ark-browser) by visiuun**
- [Mozilla GeckoView](https://mozilla.github.io/geckoview/): Firefox web engine (MPL 2.0)
- [uBlock Origin](https://github.com/gorhill/uBlock) by Raymond Hill: bundled ad blocker (GPL 3.0)
- [Dark Reader](https://github.com/darkreader/darkreader): bundled website darkening (MIT)
- [Material Symbols](https://fonts.google.com/icons): icons (Apache 2.0)
- Data: Open-Meteo, OpenStreetMap, Wikipedia, Hacker News, DuckDuckGo, addons.mozilla.org; free AI by Kilo

## License

Ark Search follows [PolyForm Noncommercial 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0) plus the Ark Additional Terms in [LICENSE](LICENSE).

- **You can** use Ark Search for noncommercial purposes, read and modify the code, share it for free, and fork it under your own name.
- **You must** keep the credit **"Based on Ark by visiuun"** with a link to `https://github.com/visiuun/ark-browser` inside the app and wherever you distribute it, and include [LICENSE](LICENSE).
- **You can't**, without written permission: sell it, add ads or paid placements, monetize user data, ship it in a for-profit product, or pass a fork off as the original Ark.

Bundled components (GeckoView, uBlock Origin, Dark Reader, Material Symbols) retain their own licenses, listed in [LICENSE](LICENSE). Not affiliated with The Browser Company or Arc.
