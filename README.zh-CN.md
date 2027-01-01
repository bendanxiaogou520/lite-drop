<div align="center">
  <img src="assets/logo.png" width="110" alt="LiteDrop Logo" />
  <h1><b>轻传 (LiteDrop)</b></h1>
  <p><b>极简轻量、零云端、无损直传的 Windows ⇄ 安卓全能互传中心、双向全盘文件管理与局域网远控工具</b></p>
  <p>零依赖 Node.js 本地服务 · Windows 桌面悬浮拖放小胶囊 · 不足 500 KB 原生安卓 App · 双向全盘浏览 · 实时远控与 UDP 触控板</p>

  <p>
    <a href="./README.md">English</a> | <b>简体中文</b> | <a href="./AGENT_SETUP.md">🤖 AI Agent 一键部署指南</a>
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

## v2.5.0 更新亮点

- **无感后台直连（手机不留后台卡片、不挂常驻通知）**：将核心连接与传输引擎（`LiteDropEngine`）从普通前台服务彻底抽离，直接托管在安卓系统级「通知监听」隐形通道内——**即使一键清理划掉后台卡片、或刚开机未打开软件**，电脑端托盘电量、免确认收文件、浏览相册文件与手机通知镜像依然全部实时在线；平时下拉通知栏彻底隐身，仅在传输大文件时临时显示进度并在传完后自动收起。
- **开机自启与出门纯流量自动省电休眠**：新增开机/升级静默自启接收器（`LiteDropBootReceiver`）与网络状态感知——出门切到纯 4G/5G 流量（未连 Wi-Fi 也未开 Tailscale）时自动释放组播锁进入极低功耗休眠，回连 Wi-Fi/VPN 瞬间自动唤醒重连。
- **无感后台总开关与 2 项绿灯体检**：手机端设置区新增苹果浅色风「无感后台常驻」总开关（想临时断开随时可关）及 **系统隐形通道 / 省电白名单** 双绿灯体检卡片，缺权限点一下直达系统设置。
- **电脑端纯静默 ADB 兜底唤醒**：升级 `pc/server.mjs`，锁屏久置被系统深度冻结时自动发静默广播拉活隐形引擎，**绝不弹出手机主界面打扰日常使用**。

## v2.4.0 更新亮点

- **远程「立即关机（5 秒倒计时）」与防误触确认**：手机端「遥控 → 关机」新增红色**立即关机**选项，带苹果风二次确认弹窗与逐秒倒计时提示条，5 秒内随时可一键反悔取消；电脑端自动先撤回旧关机计划再执行新计划，彻底解决 Windows 重复设定冲突。
- **电脑端 + 手机端双端一键自动更新**：启动自动检测最新 Release（内置 `jsDelivr` / `ghfast` 国内加速镜像 + GitHub 直连三级兜底，不开梯子也能用）。电脑端点击「一键更新」自动下载升级并无黑框重启，**完整保留配对记录、本地配置与 `ffmpeg.exe`**；手机端在 App 内直接下载新版 APK 并唤起安装器，告别手动去 GitHub 找安装包。
- **AI Agent 零废话部署指南（`AGENT_SETUP.md`）**：新增专门写给 AI Coding Agent 看的部署与接口验收文档。把仓库链接发给你的 AI 助手说「照着 `AGENT_SETUP.md` 帮我配齐完整版」，即可自动完成 Node 服务、悬浮托盘、WASAPI 声音助手、`ffmpeg` 实时画面与防火墙放行。

## v2.3.0 更新亮点

- **硬件加速 H.264 + 可选 WASAPI 系统声 fMP4 超低延迟实时画面**：彻底告别传统逐帧截屏轮询，复用现有 `53318` 端口升级原生 `<video>` + MSE 硬件解码视频流（优先走 `ddagrab` + `h264_nvenc` GPU 超低延迟硬编，自动兜底 `gdigrab` + `libx264`；搭配零驱动 WASAPI Loopback 音频采集器 `AudioLoopbackHelper.exe` 可选合流电脑声音）。内置 250ms 自动追帧、4 秒防卡死看门狗与切后台自动停流省电；**未放入 `ffmpeg.exe` 时自动无感降级为高 DPI 真实光标极速抓屏**，开箱即用零报错。
- **双模式满血手势引擎与全屏可收纳毛玻璃小胶囊（安卓端）**：支持在 **虚拟触控板**（默认：动态加速曲线、单指轻点/双击、**双击不抬手左键拖拽**、双指右键、双指惯性滚轮与捏合缩放）与 **指哪点哪**（`object-fit: contain` 横竖屏与任意缩放零偏移、长按 380ms 震动右键、左键拖拽）间一键切换并记住偏好；横屏全屏提供贴边可拖动收纳的 Apple 毛玻璃小胶囊（默认静音防社死、声音开关、超清 60fps / 均衡 30fps / 省流 20fps 三档画质、多显示器切换、不退全屏极速打字与常用快捷键条）。
- **电脑网页端 `scrcpy` 满血无线投屏控制台**：顶部「投屏」按钮升级为毛玻璃控制台弹窗并持久化配置（`scrcpy-config.json`），支持 3 档画质（`流畅` / `1080p 高清` / `原画高帧`）与 4 项开关（手机声音同步、熄屏省电、窗口置顶、同步录屏 MP4 与温和停录落盘、一键定位录像文件）。
- **PerMonitorV2 真实物理 DPI 与多屏支持（`PhoneStatusTray.exe`）**：彻底根治 Windows 150%/200% DPI 缩放导致的画面模糊与点击偏移，新增 `GET /displays` 物理多屏枚举、兜底抓屏绘制真实鼠标光标，以及 Win32 `mouseDown`/`mouseUp`/`hotkey` 组合键引擎。

### 历史亮点（v2.2.0 & v2.1.0）

- **MacBook 风格大触控板与影院级 Range 视频播放器（v2.2.0）**：新增「实时画面 | 大触控板」分段切换、电脑文件页「仅看视频」与 HTTP `Range` 影院播放器（`0.75x~2.0x` 倍速、双击 `±10s`、断点续播）、电脑端第 4 栏「应用管理」（无线 ADB 装/备份/卸载 APK）以及自绘 Apple iOS 浅色悬浮通知横幅。
- **手机通知实时镜像与按月相册流式 ZIP（v2.1.0）**：安卓通知实时镜像至桌面并支持 1 键复制短信验证码、分应用黑名单、相册按月流式打包 ZIP 与无线 ADB 自动唤醒。

## 核心特性（v2.0+）

- **全新三标签电脑/手机双端界面**：遵循正统 Apple iOS HIG 极简美学，清晰划分为 **「互传」**、**「文件 / 相册」**、**「远控」** 三大标签页，支持浅色/深色手动切换与 SSE 实时设备状态（电量、充电状态、局域网与 ADB 双状态联动）。
- **大文件断点续传分片与整文件夹 ZIP 打包**：支持大文件分片上传与断点续传、实时网速（MB/s）与中途一键取消；支持拖拽多层文件夹递归发送，或将电脑/手机任意文件夹按需流式打包为 ZIP 下载。
- **手机相册直览、视频 Range 流式播放、离线 OCR 与存储体检**：电脑端直接浏览手机相册与视频，支持 HTTP `Range` 秒拖进度条播放；内置 **100% 离线 Windows WinRT OCR**，一键识别图片文字并复制；内置手机存储空间分析与大文件体检。
- **双向全盘文件管理（开箱免白名单限制）**：手机端可直接浏览、搜索、预览、下载、上传管理电脑**全盘所有盘符**；电脑端也可直接管理安卓共享存储全目录，真正做到双向无阻。
- **访客扫码快传（Guest QR）**：电脑端一键生成临时局域网二维码，同学或朋友的手机/电脑连在同一 Wi-Fi 下扫码即可通过浏览器直接上传文件到电脑或下载指定分享文件，无需安装任何 App。
- **配对二维码（`litedrop://pair`）与局域网测速**：手机扫码一键同步电脑 IP、端口与口令；内置局域网双向吞吐测速工具，直观检测当前 Wi-Fi 真实传输带宽。
- **实时屏幕远控、UDP 触控板与媒体/电源控制**：手机端实时查看电脑画面，通过超低延迟 **UDP（`53319` 端口）触控板** 控制鼠标移动、点击、滚轮与快捷键，支持媒体播放/音量调节以及一键锁屏、睡眠与关机。
- **Artemis / Apollo + Tailscale 远程串流指南**：内置远控启动入口与配置指引，搭配 **Apollo + Artemis**（高帧率串流）与 **Tailscale** 异地组网，在外也能流畅控制家中电脑并直传文件。
- **桌面悬浮拖放小胶囊（`PhoneStatusTray.exe`）**：常驻桌面的毛玻璃感悬浮胶囊，支持文件直接拖放秒传手机、一键响铃找手机、电量气泡与 `Ctrl+V` 截图原图直发。

---

## 局域网与跨网段架构流程

```mermaid
flowchart LR
  PH["安卓端 App (HTTP/UDP :53318)"] <-->|"局域网 UDP 广播 + 直连 HTTP + 配对码"| PC["Windows 电脑端 (面板 :19876 / 互传 :53318 / UDP 触控 :53319)"]
  PILL["桌面悬浮小胶囊 (PhoneStatusTray.exe)"] -->|"拖放秒传 / Win32 远控引擎 / 双状态"| PC
  GUEST["访客浏览器 (扫码快传)"] <-->|"临时口令 HTTP"| PC
  PC -->|"照片 / 视频"| PIC["Pictures/phone/"]
  PC -->|"其他文件 / 备份 / 访客"| DL["Downloads/"]
  PC -->|"纯文本 / 离线 OCR"| CLIP["系统剪贴板"]
  PH -->|"MediaStore & 全盘存储"| MEDIA["相册 / 视频 / Download / 存储目录"]
  PC -.->|"可选：同步局域网 / Tailscale IP"| BEACON["可选私有 GitHub Gist 云信标"]
  BEACON -.->|"可选：跨网段自动找回"| PH
```

1. **开箱即用纯局域网发现**：默认通过 UDP `53318` 广播 + 历史 IP 快速探测 + `litedrop://pair` 扫码配对 + 手动输入 IP 完成连接，断网纯内网环境零依赖直连。
2. **可选跨网段云信标**：若校园网或企业网禁止跨 AP 的 UDP 广播，可按需配置自己的私有 GitHub Gist 信标，实现跨网段或 Tailscale 自动找回。

---

## 横向对比

| 维度 | 轻传 (LiteDrop) v2.3 | 微信 / QQ 文件助手 | LocalSend | AirDrop (隔空投送) |
| :--- | :---: | :---: | :---: | :---: |
| **Windows ⇄ 安卓原生体验** | 支持 | 支持 | 支持 | 不支持（仅苹果生态） |
| **零云端纯局域网直传** | 是 | 否（走云端中转） | 是 | 是 |
| **原图原视频无损传输** | 是 | 默认压缩画质 | 是 | 是 |
| **大文件分片续传 & 文件夹 ZIP** | 支持 | 不支持 | 部分支持 | 不支持 |
| **双向全盘文件管理** | 支持 | 不支持 | 不支持 | 不支持 |
| **手机相册 + 视频拖动 + 离线 OCR** | 支持 | 不支持 | 不支持 | 不支持 |
| **访客浏览器扫码快传（免装 App）** | 支持 | 不支持 | 部分支持 | 不支持 |
| **实时屏幕远控 & UDP 触控板** | 支持 | 不支持 | 不支持 | 不支持 |
| **桌面悬浮胶囊拖放秒传** | 支持 | 不支持 | 不支持 | 不支持 |
| **`Ctrl+V` 贴图直发手机** | 支持 | 支持 | 有限支持 | 不支持 |
| **安卓安装包体积** | **< 500 KB** | 200+ MB | ~25 MB | 系统内置 |

---

## 快速上手

### 方式一：直接下载预编译安装包（推荐）

前往 [GitHub Releases](https://github.com/bendanxiaogou520/lite-drop/releases/latest) 下载最新版本成品：

1. **安卓手机**：安装 `LiteDrop-Android-v2.3.0.apk`，打开后按提示授予通知、通知使用权（可选，用于电脑端通知镜像）与「所有文件访问权限」（`MANAGE_EXTERNAL_STORAGE`），确保后台传输、相册直览与双向全盘管理顺畅运行。
2. **Windows 电脑**（需先安装 [Node.js 18+](https://nodejs.org/)）：
   - 解压 `LiteDrop-Windows-v2.3.0.zip` 到任意目录。
   - *（可选解锁硬件视频流）*：本仓库不含大体积 `ffmpeg.exe`。如需体验 60fps H.264 + 电脑声音实时 fMP4 视频流，可将 Windows 版 `ffmpeg.exe`（如 [BtbN FFmpeg-Builds](https://github.com/BtbN/FFmpeg-Builds/releases) 或 [gyan.dev](https://www.gyan.dev/ffmpeg/builds/)）放入同级 `bin\ffmpeg.exe` 目录或加入系统 `PATH`；未安装时会自动降级为高 DPI 真实光标极速抓屏，不影响任何其他功能。
   - 双击 `PhoneStatusTray.exe` 即可无窗口后台拉起服务并显示桌面小胶囊；或运行 `launch.vbs` / `launch.ps1` 直接打开本地控制面板 `http://127.0.0.1:19876`。
3. 手机和电脑连入同一 Wi-Fi、手机热点或 Tailscale 虚拟局域网，等待几秒胶囊变绿即可互传；也可以直接扫描电脑面板中的 **配对二维码** 秒连。

### 方式二：从源码直接启动电脑端

```powershell
git clone https://github.com/bendanxiaogou520/lite-drop.git
cd lite-drop/pc
node server.mjs
```

随后浏览器访问 `http://127.0.0.1:19876`（也可运行 `powershell -ExecutionPolicy Bypass -File .\launch.ps1` 后台静默启动）。

---

## 进阶配置

### 1. 自定义局域网口令（`LITEDROP_TOKEN`）

为保证开箱即用，默认口令为 `litedrop-lan-v1`。若在宿舍公网、图书馆或公共 Wi-Fi 下使用，强烈建议两端同步修改为自定义口令：

- **电脑端（PowerShell 环境变量）**：
  ```powershell
  $env:LITEDROP_TOKEN = "your-secret-token"
  node pc/server.mjs
  ```
- **安卓端**：修改 [`android/app/src/main/java/com/litedrop/app/LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) 中的 `TOKEN` 常量（及 `android/web/index.html` 中的 `DEFAULT_TOKEN`），或直接扫描电脑端更新后的 **配对二维码**。

### 2. 可选跨网段私有 Gist 云信标

默认情况下云信标**完全关闭**（`BEACON_RAW_URL = ""` 且未配置 Gist ID），应用不会发起任何公网请求。

如遇校园网屏蔽 UDP 广播导致跨网段搜不到电脑，可按需开启：
1. 在自己的 GitHub 账号下新建一个私密 Gist（Secret Gist），内含文件 `litedrop-pc-beacon.json`（初始内容填 `{}`）。
2. 在 Windows 安装并登录 [GitHub CLI (`gh`)](https://cli.github.com/)，然后通过以下任一方式开启电脑端上报：
   - 设置环境变量：
     ```powershell
     $env:LITEDROP_BEACON_GIST_ID = "<你的GistID>"
     node pc/server.mjs
     ```
   - 或在 `pc/` 目录新建本地配置文件 `beacon-config.json`（已被 `.gitignore` 忽略）：
     ```json
     { "gistId": "<你的GistID>" }
     ```
3. 将该 Gist 的 Raw 地址（`https://gist.githubusercontent.com/<用户名>/<GistID>/raw/litedrop-pc-beacon.json`）填入 [`LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) 的 `BEACON_RAW_URL` 并重新编译 APK。

### 3. 异地远程桌面与高帧率串流（Artemis / Apollo + Tailscale）

如需在外网高帧率控制电脑或畅玩游戏：
1. 在 Windows 和安卓端同时安装 [Tailscale](https://tailscale.com/) 并登录同一账号，轻传会自动识别 `100.x.y.z` 虚拟局域网 IP 实现异地直连互传与远控。
2. 在电脑安装 [Apollo](https://github.com/ClassicOldSong/Apollo)、手机安装 [Artemis](https://github.com/ClassicOldSong/artemis) 完成配对后，即可从轻传 App 的 **「远控」** 标签页一键拉起串流。

---

## 自编译指南

### 编译 Windows 桌面小胶囊（`PhoneStatusTray.exe`）与系统音频采集器（`AudioLoopbackHelper.exe`）

无需安装 Visual Studio，直接使用 Windows 系统自带 .NET Framework 4.x 编译器即可：

```powershell
C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe `
  /nologo /warn:4 /warnaserror+ /target:winexe /optimize+ `
  /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll `
  /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs

C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe `
  /nologo /warn:4 /warnaserror+ /target:exe /optimize+ `
  /out:pc\AudioLoopbackHelper.exe pc\AudioLoopbackHelper.cs
```

### 编译安卓 APK

环境要求：JDK 17、Android SDK (API 34)、Gradle 8.7+（或直接用 Android Studio 打开 `android/` 目录）：

```powershell
cd android
gradle assembleRelease
```

> **无私钥直接编译**：当 `android/keystore.properties` 不存在时，`android/app/build.gradle` 会自动回退为 Debug 签名，本仓库不包含任何私人签名证书，任何人克隆后均可一键编译安装。

---

## 参与贡献与开源协议

欢迎提交 Issue 或 Pull Request，详情请参阅 [CONTRIBUTING.md](./CONTRIBUTING.md)。

本项目基于 [MIT License](./LICENSE) 开源。
