<div align="center">
  <img src="assets/logo.png" width="110" alt="LiteDrop Logo" />
  <h1><b>轻传 (LiteDrop)</b></h1>
  <p><b>极简轻量、零云端、无损直传的 Windows ⇄ 安卓全能互传中心、双向全盘文件管理与局域网远控工具</b></p>
  <p>零依赖 Node.js 本地服务 · Windows 桌面悬浮拖放小胶囊 · 不足 500 KB 原生安卓 App · 双向全盘浏览 · 实时远控与 UDP 触控板</p>

  <p>
    <a href="./README.md">English</a> | <b>简体中文</b>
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

## v2.2.0 更新亮点

- **MacBook 风格大触控板与极速无线键盘（手机端遥控页）**：顶部新增正统 Apple 分段切换（**实时画面 | 大触控板**）。切至大触控板自动停流省电零延迟，支持 `慢 / 标准 / 快` 三档灵敏度、单指移动与轻点左键、双指轻点右键与惯性滚轮，以及底部极速中文/语音直达输入框与常用快捷键（`退格` / `回车` / `Win+D` / `播放/暂停` / `音量-` / `音量+`）。
- **影院级 HTTP Range 视频直看播放器（手机端电脑文件页）**：目录工具栏新增「**仅看视频**」筛选胶囊并统计数量，内置 Apple 影院级流媒体播放器，局域网 0 占用手机存储直看电脑 `.mp4/.mkv/.webm/.mov`，支持 `0.75x~2.0x` 倍速、左右双击快退/快进 `10` 秒、一键横屏全屏与自动记忆续播进度。
- **电脑网页端第 4 栏「应用管理」**：基于无线 ADB 提供完整的手机第三方软件管理——支持拖拽 `.apk` 安装包直接安装到手机、查看与搜索已装第三方应用、一键提取备份 `.apk` 到电脑，以及二次确认安全卸载（自动保护系统应用）。
- **自绘 Apple iOS 浅色悬浮通知横幅（`PhoneStatusTray.exe`）**：彻底替代 Win11 易被勿扰模式吞掉的系统气泡，自绘不抢焦点的浅色圆角悬浮横幅，支持丝滑淡入淡出、悬停暂停消失、5 秒自动收起，并自带一键复制验证码蓝色胶囊按钮。

### 历史亮点（v2.1.0）

- **手机通知实时镜像与验证码一键复制**：通过安卓原生 `NotificationListenerService` 实时将微信、QQ、短信、办公等重要通知镜像到 Windows 桌面气泡，智能过滤常驻播放栏、下载进度条与广告推送；自动提取 4~8 位短信验证码，点击电脑弹窗即一键复制到剪贴板；支持托盘右键一键静音与分应用通知黑名单管理。
- **远程全屏快捷触控条与电脑媒体/电源遥控**：横屏全屏远控界面新增顶部居中毛玻璃快捷条（`复制` / `粘贴` / `桌面` / `切窗` / 触控模式与三档画质切换：`高清` / `流畅` / `省流量`），内置展开式遥控面板（电脑音量加减/静音、上一曲/播放暂停/下一曲、一键锁屏/一键休眠），并支持 `open_remote` 直达 Intent 外部一键拉起远控画面。
- **手机相册按月流式打包 ZIP**：电脑端手机相册按月份自动分组，每个月份旁新增「打包本月 ZIP」按钮，直接从手机流式无损打包整月照片视频下载，不占用手机额外存储空间。
- **无线 ADB 隔空唤醒与横屏全屏（v2.0.1+）**：手机后台被划掉时电脑发文件/逛相册前自动通过无线 ADB 无感唤醒轻传服务。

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

| 维度 | 轻传 (LiteDrop) v2.2 | 微信 / QQ 文件助手 | LocalSend | AirDrop (隔空投送) |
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

1. **安卓手机**：安装 `LiteDrop-Android-v2.2.0.apk`，打开后按提示授予通知、通知使用权（可选，用于电脑端通知镜像）与「所有文件访问权限」（`MANAGE_EXTERNAL_STORAGE`），确保后台传输、相册直览与双向全盘管理顺畅运行。
2. **Windows 电脑**（需先安装 [Node.js 18+](https://nodejs.org/)）：
   - 解压 `LiteDrop-Windows-v2.2.0.zip` 到任意目录。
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

### 编译 Windows 桌面小胶囊（`PhoneStatusTray.exe`）

无需安装 Visual Studio，直接使用 Windows 系统自带 .NET Framework 4.x 编译器即可：

```powershell
C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe `
  /nologo /warn:4 /warnaserror+ /target:winexe /optimize+ `
  /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll `
  /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs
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
