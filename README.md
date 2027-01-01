<div align="center">
  <img src="assets/logo.png" width="110" alt="LiteDrop Logo" />
  <h1><b>LiteDrop</b></h1>
  <p><b>Ultra-lightweight, zero-cloud, lossless PC ↔ Android file hub, bidirectional full-disk manager &amp; LAN remote</b></p>
  <p>Zero-dependency Node.js server · Windows floating drag-and-drop pill · Sub-500 KB native Android app · Full-disk browsing · Live remote &amp; UDP trackpad</p>

  <p>
    <b>English</b> | <a href="./README.zh-CN.md">简体中文</a> | <a href="./AGENT_SETUP.md">AI Agent Setup Guide</a>
  </p>

  <p>
    <a href="https://github.com/bendanxiaogou520/lite-drop/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/bendanxiaogou520/lite-drop/ci.yml?branch=main&style=flat-square&logo=githubactions&logoColor=white&label=CI" alt="CI Status" /></a>
    <a href="https://github.com/bendanxiaogou520/lite-drop/releases/latest"><img src="https://img.shields.io/github/v/release/bendanxiaogou520/lite-drop?style=flat-square&logo=github&color=007AFF&label=Release" alt="Latest Release" /></a>
    <a href="https://github.com/bendanxiaogou520/lite-drop/stargazers"><img src="https://img.shields.io/github/stars/bendanxiaogou520/lite-drop?style=flat-square&logo=github&color=F5A623" alt="GitHub Stars" /></a>
    <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-34C759?style=flat-square" alt="MIT License" /></a>
    <img src="https://img.shields.io/badge/Platform-Windows%2010%2F11%20%26%20Android%208%2B-0A84FF?style=flat-square" alt="Platform" />
    <img src="https://img.shields.io/badge/Privacy-Zero%20Cloud-1C1C1E?style=flat-square" alt="Zero Cloud" />
  </p>
</div>

---

## What's New in v2.5.0

- **Zero-Card Seamless Background Direct Link (Android)**: Decoupled `LiteDropEngine` from the foreground service and hosted it directly inside the system-managed `NotificationListenerService` channel—your phone now stays connected to your PC for battery telemetry, instant file receiving, gallery/file browsing, and notification mirroring **even after swiping LiteDrop away from Recent Apps or right after reboot**, with **zero persistent notification bar clutter** (temporary progress notifications appear only during active transfers and dismiss automatically when done).
- **Boot Auto-Start & Cellular Auto-Sleep**: Added `LiteDropBootReceiver` (`BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` / silent wake) and `ConnectivityManager.NetworkCallback` awareness—when leaving Wi-Fi/VPN onto pure cellular data, the LAN discovery loops release the multicast lock and enter low-power sleep automatically, waking instantly once back on Wi-Fi or Tailscale.
- **Seamless Background Toggle & 2-Point Health Check UI**: Added a dedicated Apple iOS HIG **Seamless Background** switch with live green-dot indicators for **System Stealth Channel** and **Battery Whitelist** (one tap to open the exact Android setting).
- **Pure Silent ADB Fallback Wake (PC)**: Upgraded `pc/server.mjs` to wake deeply frozen phones via explicit background broadcast (`ACTION_WAKE_SILENT`) without ever popping open `MainActivity` on your phone screen.

## What's New in v2.4.0

- **Instant Remote Shutdown (5-Second Countdown) with Confirmation**: Added an **Instant Shutdown** action to the Android Remote power sheet with an iOS confirmation prompt and live second-by-second countdown pill (cancellable anytime during the 5-second window). Automatically clears any prior scheduled shutdown on Windows before applying a new one.
- **One-Click Auto-Update for Both PC & Android**: Both PC and Android now check GitHub Releases automatically (with multi-mirror fallback for fast access without a VPN). PC updates download, preserve local settings / pairing data / `ffmpeg.exe`, and restart silently with zero console windows; Android downloads the latest APK in-app with a live progress bar and launches the system installer directly.
- **AI Agent Zero-Fluff Setup Guide (`AGENT_SETUP.md`)**: Added a structured deployment and API verification checklist tailored for AI coding agents so anyone can hand this repo to their AI assistant to set up the complete H.264 live screen + WASAPI audio + floating tray stack in one pass.

## What's New in v2.3.0

- **Hardware-Accelerated H.264 + Optional WASAPI Loopback AAC fMP4 Live Remote**: Replaced legacy JPEG polling with a native `<video>` + MSE fragmented MP4 streaming pipeline over the existing `:53318` port (`ddagrab` + `h264_nvenc` ultra-low-latency GPU encoding with automatic `gdigrab` + `libx264` fallback, plus zero-driver Windows WASAPI Loopback audio via `AudioLoopbackHelper.exe`). Features 250ms auto-catchup, 4s stall watchdog, background auto-pause/resume, and instant fallback to high-DPI real-cursor screen capture when `ffmpeg.exe` is not installed.
- **Dual Pro Gesture Engine & Collapsible Fullscreen Apple Glass Capsule (Android)**: Choose between **Virtual Trackpad** (default: dynamic acceleration curve, single/double tap, **double-tap-and-hold drag**, two-finger tap right-click, two-finger inertial scroll & pinch-to-zoom) and **Direct Touch** (exact `object-fit: contain` coordinate mapping at any zoom/orientation, 380ms haptic long-press right-click, and drag). Landscape fullscreen features a draggable, collapsible translucent capsule with mute/unmute (muted by default), 3-tier quality (`HD 60fps` / `Smooth 30fps` / `Eco 20fps`), multi-display switcher, non-exiting quick IME keyboard, and instant hotkeys (`Esc`, `Enter`, `Backspace`, `Ctrl+Z/C/V`, `Alt+Tab`, `Win+D`).
- **Full-Featured `scrcpy` Wireless Screen-Mirroring Console (PC Web UI)**: Upgraded the PC header **Mirror** button into an Apple glass control modal with persistent preferences (`scrcpy-config.json`): 3 quality presets (`Smooth` / `1080p HD` / `Ultra High-FPS`), toggles for **Phone Audio Sync**, **Turn Screen Off**, **Always on Top**, and **Synchronized MP4 Recording** (with graceful stop to finalize MP4 files cleanly and 1-click folder reveal).
- **PerMonitorV2 True Physical DPI & Multi-Display Engine (`PhoneStatusTray.exe`)**: Eliminated Windows 150%/200% DPI scaling blur and click offset, added `GET /displays` physical monitor enumeration, real Windows cursor compositing onto fallback captures, and Win32 `mouseDown`/`mouseUp`/`hotkey` support.

### Previous Highlights (v2.2.0 & v2.1.0)

- **MacBook-Style Big Trackpad & Cinema HTTP Range Video Player (v2.2.0)**: Segmented **Live Screen | Big Trackpad** switcher, **Videos Only** filter pill with built-in HTTP `Range` cinema player (`0.75x–2.0x`, double-tap `±10s`, resume memory), PC Web Console **Apps** tab (wireless ADB `.apk` install/extract/uninstall), and custom Apple iOS light floating notification banner.
- **Real-Time Phone Notification Mirror & Monthly Gallery ZIP (v2.1.0)**: Native `NotificationListenerService` notification mirroring with 1-click SMS OTP copy, tray mute & per-app blacklist, monthly streaming ZIP downloads, and wireless ADB auto-wake.

## Core Capabilities (v2.0+)

- **Redesigned 3-Tab PC & Android UI**: Clean Apple iOS HIG interface split into **Transfer**, **Files / Gallery**, and **Remote**, with manual light/dark theme switching and live SSE device telemetry (battery, charging state, Wi-Fi/ADB status).
- **Resumable Chunked Uploads & Folder ZIP**: Large files stream in resumable chunks with real-time throughput (MB/s), per-task progress, and mid-flight cancel. Drop entire nested folders to upload recursively or download any folder on demand as a streaming ZIP archive.
- **Phone Gallery, Range Video Streaming, Offline OCR & Storage Audit**: Browse your phone's photo & video albums directly from Windows with smooth HTTP `Range` video seeking, run **100% offline Windows WinRT OCR** on any image to copy text in one click, and audit phone storage usage by category and largest files.
- **Full-Disk Bidirectional File Manager**: Browse, search, preview, upload, download, and manage files across **all Windows drives** from your phone—and across **Android shared storage** from your PC—out of the box with no restrictive default whitelist.
- **Guest QR Quick Share**: Generate a one-time LAN QR code so any friend's phone or laptop on the same Wi-Fi can upload files to your PC or download selected files directly in a mobile browser—no app installation required.
- **Pair QR (`litedrop://pair`) & LAN Speedtest**: Scan a pairing QR code to sync IP, port, and token in one tap, and run a built-in bidirectional LAN bandwidth benchmark to verify your Wi-Fi throughput.
- **Live Screen Remote, UDP Trackpad & Media/Power Controls**: View your PC screen live from Android, control cursor and gestures over ultra-low-latency **UDP (`:53319`) trackpad**, send keyboard shortcuts, adjust system volume/media playback, and lock/sleep/shutdown your PC remotely.
- **Artemis / Apollo & Tailscale Remote Guide**: Built-in launcher hooks and configuration guide for pairing LiteDrop with **Apollo + Artemis** (Moonlight fork) and **Tailscale** for 120 FPS low-latency remote desktop and cross-network access.
- **Floating Drag-and-Drop Pill (`PhoneStatusTray.exe`)**: Always-on-top translucent Windows desktop pill with live dual-status sync, instant file drop-to-phone, ring-my-phone, and `Ctrl+V` screenshot push.

---

## Architecture & Discovery Flow

```mermaid
flowchart LR
  PH["Android App (HTTP/UDP :53318)"] <-->|"LAN UDP Broadcast + Direct HTTP + Pair QR"| PC["Windows PC Server (UI :19876 / Drop :53318 / UDP Input :53319)"]
  PILL["Desktop Floating Pill (PhoneStatusTray.exe)"] -->|"Drag-and-Drop / Win32 Engine / Dual Status"| PC
  GUEST["Guest Browser (QR Code)"] <-->|"Temporary Token HTTP"| PC
  PC -->|"Photos & Videos"| PIC["Pictures/phone/"]
  PC -->|"Other Files / Backups / Guest"| DL["Downloads/"]
  PC -->|"Plain Text / Offline OCR"| CLIP["Windows Clipboard"]
  PH -->|"MediaStore & Full Storage"| MEDIA["Gallery / Movies / Downloads / Storage"]
  PC -.->|"Optional: Publish LAN / Tailscale IPs"| BEACON["Optional Private GitHub Gist Beacon"]
  BEACON -.->|"Optional: Cross-Subnet Lookup"| PH
```

1. **Out-of-the-box LAN Discovery**: UDP broadcast on port `53318` + remembered recent IP probing + `litedrop://pair` QR scan + one-tap manual IP entry—works completely offline with zero external dependencies.
2. **Optional Cross-Subnet Cloud Beacon**: On restricted campus or corporate Wi-Fi where UDP broadcast is blocked, you can optionally connect a private GitHub Gist so both devices find each other automatically across subnets or Tailscale.

---

## Comparison

| Feature | LiteDrop v2.3 | Chat Apps (WeChat / Telegram) | LocalSend | AirDrop |
| :--- | :---: | :---: | :---: | :---: |
| **Windows ↔ Android native workflow** | Yes | Yes | Yes | No (Apple only) |
| **Zero cloud / 100% local LAN** | Yes | No | Yes | Yes |
| **Lossless original photos & videos** | Yes | Compressed by default | Yes | Yes |
| **Resumable chunked transfer & Folder ZIP** | Yes | No | Partial | No |
| **Full-disk bidirectional file browser** | Yes | No | No | No |
| **Phone gallery + Range video + Offline OCR** | Yes | No | No | No |
| **Guest QR browser share (no app needed)** | Yes | No | Partial | No |
| **Live screen remote & UDP trackpad** | Yes | No | No | No |
| **Desktop floating drag-and-drop pill** | Yes | No | No | No |
| **`Ctrl+V` clipboard image push** | Yes | Yes | Limited | No |
| **Android APK footprint** | **< 500 KB** | 200+ MB | ~25 MB | Built-in |

---

## Quick Start

### Option A: Prebuilt Release Packages (Recommended)

Download the latest release assets from [GitHub Releases](https://github.com/bendanxiaogou520/lite-drop/releases/latest):

1. **Android**: Install `LiteDrop-Android-v2.3.0.apk`, launch the app, and grant notification, notification listener (optional, for desktop notification mirror), and all-files storage permissions (`MANAGE_EXTERNAL_STORAGE`) so background transfers, gallery browsing, and full-storage access work seamlessly.
2. **Windows** (requires [Node.js 18+](https://nodejs.org/)):
   - Extract `LiteDrop-Windows-v2.3.0.zip` to any folder.
   - *(Optional)* To unlock 60fps hardware-accelerated H.264 + AAC fMP4 live remote video streaming, place a Windows `ffmpeg.exe` binary (e.g. from [BtbN FFmpeg-Builds](https://github.com/BtbN/FFmpeg-Builds/releases) or [gyan.dev](https://www.gyan.dev/ffmpeg/builds/)) in `bin\ffmpeg.exe` next to `server.mjs`, or install `ffmpeg` into your system `PATH`. Without `ffmpeg.exe`, LiteDrop works out of the box and automatically falls back to high-DPI real-cursor screen capture.
   - Double-click `PhoneStatusTray.exe` to start the floating pill and background server silently, **or** run `launch.vbs` / `launch.ps1` to open the web console at `http://127.0.0.1:19876`.
3. Connect both devices to the same Wi-Fi, mobile hotspot, or Tailscale tailnet. Within seconds the pill turns green—or scan the **Pair QR** code from the PC console to connect instantly.

### Option B: Run PC Server Directly from Source

```powershell
git clone https://github.com/bendanxiaogou520/lite-drop.git
cd lite-drop/pc
node server.mjs
```

Then open `http://127.0.0.1:19876` in your browser (or launch silently via `powershell -ExecutionPolicy Bypass -File .\launch.ps1`).

---

## Configuration

### 1. Custom Shared Token (`LITEDROP_TOKEN`)

By default, LiteDrop uses the LAN token `litedrop-lan-v1` so both apps pair out of the box on private networks. On shared or public Wi-Fi, set your own token:

- **PC (Windows PowerShell)**:
  ```powershell
  $env:LITEDROP_TOKEN = "your-secret-token"
  node pc/server.mjs
  ```
- **Android**: Update `TOKEN` in [`android/app/src/main/java/com/litedrop/app/LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) (and `DEFAULT_TOKEN` in `android/web/index.html`) or scan the updated **Pair QR** from the PC console.

### 2. Optional Cross-Subnet Cloud Beacon

Out of the box, the cloud beacon is **disabled** (`BEACON_RAW_URL = ""` and no Gist configured) so LiteDrop makes zero outbound internet requests.

If your campus or office Wi-Fi blocks UDP broadcasts across access points:
1. Create a secret GitHub Gist containing a file named `litedrop-pc-beacon.json` (initial content `{}`).
2. Sign in with [GitHub CLI (`gh`)](https://cli.github.com/) on Windows, and enable beacon publishing via either:
   - Environment variable:
     ```powershell
     $env:LITEDROP_BEACON_GIST_ID = "<your-gist-id>"
     node pc/server.mjs
     ```
   - Or create `pc/beacon-config.json` (git-ignored):
     ```json
     { "gistId": "<your-gist-id>" }
     ```
3. Set `BEACON_RAW_URL` in [`LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) to your Gist's raw URL (`https://gist.githubusercontent.com/<user>/<gist-id>/raw/litedrop-pc-beacon.json`) and rebuild the APK.

### 3. Remote Desktop Over Internet (Artemis / Apollo + Tailscale)

For high-framerate remote gaming or desktop control outside your home Wi-Fi:
1. Install [Tailscale](https://tailscale.com/) on both Windows and Android and sign in to the same tailnet. LiteDrop automatically detects your Tailscale `100.x.y.z` IP for direct transfers and remote control.
2. Install [Apollo](https://github.com/ClassicOldSong/Apollo) on Windows and [Artemis](https://github.com/ClassicOldSong/artemis) on Android, pair them over LAN or Tailscale, and launch directly from the **Remote** tab inside LiteDrop.

---

## Build from Source

### Windows Floating Pill (`PhoneStatusTray.exe`) & WASAPI Audio Helper (`AudioLoopbackHelper.exe`)

No Visual Studio required—compile both with the built-in Windows .NET Framework 4.x compiler:

```powershell
C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe `
  /nologo /warn:4 /warnaserror+ /target:winexe /optimize+ `
  /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll `
  /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs

C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe `
  /nologo /warn:4 /warnaserror+ /target:exe /optimize+ `
  /out:pc\AudioLoopbackHelper.exe pc\AudioLoopbackHelper.cs
```

### Android APK

Requires JDK 17, Android SDK (API 34), and Gradle 8.7+ (or open `android/` directly in Android Studio):

```powershell
cd android
gradle assembleRelease
```

> **Keystore-free builds**: If `android/keystore.properties` is not present, `android/app/build.gradle` automatically falls back to debug signing so anyone can build and install locally without private signing keys.

---

## Contributing & License

Contributions, bug reports, and feature ideas are welcome! Please read [CONTRIBUTING.md](./CONTRIBUTING.md) before opening a Pull Request.

Released under the [MIT License](./LICENSE).
