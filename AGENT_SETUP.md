# LiteDrop AI Agent 一键部署与验收指南 (`AGENT_SETUP.md`)

> 本文件专为 **AI Coding Agent**（Claude Code、Cursor、Antigravity、Windsurf、Cline 等）编写。
> 普通用户只需把下面这句话复制给你的 AI 助手，它就能自动帮你配齐 **完整版轻传（含电脑端 + 手机端 APK 下载 + H.264 实时画面与声音 + Tailscale 跨网 + Apollo/Artemis 120fps 游戏串流）**：
>
> **「请克隆 https://github.com/bendanxiaogou520/lite-drop 并严格按照仓库里的 `AGENT_SETUP.md` 帮我完成完整部署（包括电脑端实时画面与声音、自动下载手机端最新 APK 到桌面，以及配置 Tailscale 跨网和 Apollo + Artemis 串流），并验收所有接口正常。」**

---

## 0. 给 AI Agent 的执行原则

1. **全程使用当前仓库相对路径**，禁止写死特定用户名路径；优先将仓库放在用户指定目录（默认建议 `%USERPROFILE%\LiteDrop`）。
2. **严禁留下黑框窗口**：后台启动 `node server.mjs` 时必须使用 `-WindowStyle Hidden` 或 `wscript.exe pc\launch.vbs`。
3. **一次性配齐完整能力**：不要只起 `server.mjs` 就交差，必须同步编译 `PhoneStatusTray.exe`（远控输入 + 托盘胶囊 + 关机控制）与 `AudioLoopbackHelper.exe`（电脑声音采集），并安装 `ffmpeg.exe` 到 `pc\bin\ffmpeg.exe`（实时 H.264 视频流）。
4. **必须通过第 6 节的接口验收**后再向用户交付，并提示用户安装手机端最新 APK。

---

## 1. 环境前置检查（Windows 10 / 11）

在 PowerShell 中依次检查：

```powershell
# 1. 检查 Node.js（要求 >= 18，推荐 20+）
node -v

# 2. 检查 Windows 自带 .NET C# 编译器（编译托盘与音频助手必需，Windows 10/11 默认自带）
Test-Path "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
```

- 若 `node` 未安装，用 `winget install -e --id OpenJS.NodeJS.LTS` 自动安装，然后刷新 PATH。

---

## 2. 编译电脑端原生组件（远控引擎 + 音频采集）

在仓库根目录执行（零第三方依赖，约 2 秒完成）：

```powershell
$csc = "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe"

# 编译桌面悬浮托盘 & Win32 远控引擎（含立即关机/定时关机/多屏/触控板）
& $csc /nologo /target:winexe /optimize+ /utf8output `
  /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll `
  /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs

# 编译零驱动 WASAPI 系统声音采集器（实时画面带声音）
& $csc /nologo /target:exe /optimize+ /utf8output `
  /out:pc\AudioLoopbackHelper.exe pc\AudioLoopbackHelper.cs
```

确认 `pc\PhoneStatusTray.exe` 和 `pc\AudioLoopbackHelper.exe` 均已生成。

---

## 3. 安装便携 `ffmpeg.exe`（开启 60fps 实时画面必需）

`pc/server.mjs` 会自动优先查找 `pc\bin\ffmpeg.exe`，其次查找系统 `PATH` 中的 `ffmpeg.exe`。

任选以下最快的方案之一：

### 方式 A：如果系统已有 ffmpeg，直接复制到 `pc\bin\ffmpeg.exe`
```powershell
$ff = (Get-Command ffmpeg -ErrorAction SilentlyContinue).Source
if ($ff) {
  New-Item -ItemType Directory -Force -Path pc\bin | Out-Null
  Copy-Item $ff pc\bin\ffmpeg.exe -Force
}
```

### 方式 B：用 winget 安装（推荐，自动配置 PATH）
```powershell
winget install -e --id Gyan.FFmpeg --accept-package-agreements --accept-source-agreements
```
安装完成后可把 `ffmpeg.exe` 同样拷一份到 `pc\bin\ffmpeg.exe`，保证后台服务永远能找到它。

> 说明：即使暂时跳过 `ffmpeg.exe`，轻传也会自动降级为高 DPI 截屏模式，不会报错；但安装 `ffmpeg.exe` 后才拥有低延迟 H.264 硬编实时画面与电脑声音。

---

## 4. 放行 Windows 防火墙（确保手机能连上电脑）

手机与电脑在局域网互通需要放行以下端口（如果当前会话无管理员权限，可提示用户点一次 UAC 确认）：

- **TCP `53318`**：手机与电脑互传、全盘浏览、实时画面主通道
- **UDP `53318`**：局域网自动发现广播
- **UDP `53319`**：超低延迟触控板输入通道

```powershell
# 建议以管理员权限执行一次
netsh advfirewall firewall add rule name="LiteDrop TCP 53318" dir=in action=allow protocol=TCP localport=53318
netsh advfirewall firewall add rule name="LiteDrop UDP 53318" dir=in action=allow protocol=UDP localport=53318
netsh advfirewall firewall add rule name="LiteDrop UDP 53319" dir=in action=allow protocol=UDP localport=53319
```

---

## 5. 无黑框启动电脑端（服务 + 托盘胶囊）

```powershell
# 启动 Node.js 后台服务（无黑框）并打开网页控制台 http://127.0.0.1:19876
wscript.exe "$((Resolve-Path 'pc\launch.vbs').Path)"

# 启动桌面悬浮托盘 & 远控引擎（原生 WinExe，无黑框）
Start-Process -FilePath "$((Resolve-Path 'pc\PhoneStatusTray.exe').Path)" -WorkingDirectory "$((Resolve-Path 'pc').Path)"
```

### （可选）设置开机自启
将下面两个快捷方式放进 `%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup` 即可：
1. 目标 `wscript.exe`，参数 `"<仓库路径>\pc\launch.vbs"`（也可改用 `launch.ps1 -NoBrowser` 静默自启不弹浏览器）
2. 目标 `"<仓库路径>\pc\PhoneStatusTray.exe"`

---

## 6. 必做验收检查（AI Agent 执行完必须核验）

在 PowerShell 运行以下 3 条命令，全部符合预期才算部署成功：

```powershell
# 1. 验证主服务在线
Invoke-RestMethod http://127.0.0.1:53318/api/ping

# 2. 验证实时画面 + 声音 + 托盘能力全部就绪
Invoke-RestMethod http://127.0.0.1:19876/api/remote/capabilities

# 3. 验证自动更新检查接口畅通
Invoke-RestMethod http://127.0.0.1:19876/api/update/check
```

**合格标准**：
- `/api/ping` 返回 `ok: True` 且包含当前局域网 IP；
- `/api/remote/capabilities` 返回 `ffmpeg: True`、`tray: True`、`audio: True`（如果 `ffmpeg` 为 `False`，说明 `ffmpeg.exe` 还没放到 `pc\bin\ffmpeg.exe`）；
- `/api/update/check` 返回 `ok: True` 与当前版本号。

---

## 7. 手机端安装与首次配对（AI Agent 自动帮下载 APK）

AI Agent 在完成电脑端部署后，应**自动把最新版手机端 APK 下载到用户桌面**（优先走 `ghfast.top` 国内加速，失败自动回退 GitHub 直连），省去用户手动去浏览器找文件：

```powershell
$desktop = [Environment]::GetFolderPath('Desktop')
$manifest = Invoke-RestMethod 'https://cdn.jsdelivr.net/gh/bendanxiaogou520/lite-drop@main/latest.json'
$apkName = "LiteDrop-v$($manifest.version).apk"
$dest = Join-Path $desktop $apkName
try {
  Invoke-WebRequest -Uri ("https://ghfast.top/" + $manifest.apkUrl) -OutFile $dest -TimeoutSec 30
} catch {
  Invoke-WebRequest -Uri $manifest.apkUrl -OutFile $dest -TimeoutSec 30
}
Get-Item $dest | Select-Object Name, Length
```

1. **安装到安卓手机**：
   - 若用户手机已连 USB/无线 ADB，AI Agent 可直接 `adb install -r "$dest"` 静默直装；
   - 否则提示用户把桌面上的 `LiteDrop-vX.Y.Z.apk` 发到手机点击安装即可。
2. **首次配对**：
   - 确保手机与电脑连在同一个 Wi-Fi（或已按第 8 节开启 Tailscale）；
   - 打开电脑端网页 `http://127.0.0.1:19876` → 点击右上角**二维码图标** → 用手机端扫一扫或复制 `litedrop://pair?...` 配对码粘贴即可完成连接。

---

## 8. 满血增强配置（外网 5G 远程控制 + 120fps 游戏级串流）

如果用户想要完整的跨网远程体验（离开宿舍/在外面用 5G 也能互传、看屏、关机，甚至 120fps 串流玩 PC 游戏），AI Agent 应引导并协助安装以下两套黄金搭档：

### 8.1 Tailscale（5G / 外网跨网直连电脑）
- **作用**：手机和电脑装完登录同一个账号，自动分配固定 `100.x.y.z` 加密内网 IP，不管手机在不在同一个 Wi-Fi，打开轻传都能直接互传、看实时画面、遥控关机。
- **电脑端安装（AI Agent 可直接执行）**：
  ```powershell
  winget install -e --id Tailscale.Tailscale --accept-package-agreements --accept-source-agreements
  ```
- **电脑端开启无人值守（推荐，电脑锁屏/重启后依然在线）**：
  ```powershell
  tailscale up --unattended
  ```
- **手机端安装**：引导用户在手机应用商店（或 GitHub/Google Play）安装 **Tailscale** 安卓客户端，登录同一个账号并打开开关。
- **接入轻传**：在轻传手机端「手动填写 IP」处填入电脑的 Tailscale IP（`100.x.y.z`，可通过 `tailscale ip -4` 查看）即可跨网秒连。

### 8.2 Apollo（电脑端）+ Artemis（手机端）120fps 游戏级串流
- **作用**：轻传自带的 60fps H.264 实时画面适合日常看屏、办公和遥控关机；如果要拿手机玩 120fps 高帧率 PC 游戏或超低延迟虚拟屏远程桌面，搭配 Apollo + Artemis 体验最佳，且轻传 App 内已预留一键唤起 Artemis 的入口。
- **电脑端安装 Apollo（Moonlight/Sunshine 增强分支，支持自动创建匹配手机分辨率的虚拟显示器）**：
  - 项目主页：`https://github.com/ClassicOldSong/Apollo/releases/latest`
  - AI Agent 可通过 GitHub API 查询最新 Windows 安装包（`.exe`），经 `https://ghfast.top/` 加速下载到用户桌面并引导双击安装；安装后浏览器打开 `https://localhost:47990` 完成初始化。
- **手机端安装 Artemis（Moonlight 增强安卓客户端）**：
  - 项目主页：`https://github.com/ClassicOldSong/moonlight-android/releases/latest`
  - AI Agent 可同样把最新 `.apk` 下载到用户桌面，让用户与 `LiteDrop-vX.Y.Z.apk` 一起装到手机上。
- **联动方式**：在 Artemis 中添加电脑的局域网 IP（或 Tailscale `100.x.y.z` IP）完成 PIN 码配对后，以后在轻传 App 里就可以直接一键拉起 Artemis。

---

## 9. 以后如何升级？（零配置一键更新）

自 `v2.4.0` 起，**无需再手动拉仓库或去 GitHub 下载**：
- **电脑端**：网页启动时自动检测新版本，或点右上角「下载/检查更新」图标 → 点**「一键更新」**，自动通过国内加速线路下载并覆盖代码，**自动保留 `bin\ffmpeg.exe` 与全部本地配对记录**，更新完自动无黑框重启。
- **手机端**：App 启动时自动检测新版本，或在连接抽屉点**「检查更新」** → 点**「立即更新」**，App 内直接下载并唤起系统安装器完成覆盖升级。
