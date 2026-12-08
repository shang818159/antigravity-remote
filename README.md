# Antigravity Remote

> **Android 远程控制端（Jetpack Compose） + PC Bridge 服务（Python FastAPI）**，让你在手机上通过局域网或 Tailscale 安全掌控本机 Google Antigravity（CLI ACP + 桌面端 Antigravity 2.0）。
>
> *Android remote controller & workstation dashboard for Google Antigravity (CLI `agy acp` + Desktop 2.0 two-way control) over LAN or Tailscale with mandatory HTTPS/WSS ECDSA TLS certificate pinning.*

---

## 核心功能 / Highlights

- **工作台仪表盘（Workstation Dashboard）**：实时查看本机 Antigravity 额度/模型可用性、近 26 周会话活跃热力图、工作区列表与会话统计。
- **双引擎远程控制（`agy acp` + Desktop Antigravity 2.0 双向控制）**：
  - 支持直接接入本地已登录的 `agy acp`（无需额外 `GEMINI_API_KEY`），流式同步思考过程、正文回复、工具调用与一次性审批（`scope: "once"`）。
  - 支持实时监听与双向操控桌面端 Antigravity 2.0 会话（发送消息、中断生成、实时流式增量回传，带草稿保护与锁屏检测）。
- **Markdown 阅读器与代码/Diff 浏览**：原生渲染 Markdown 对话内容、思考折叠块、工作区文件浏览与 Git Diff 查看。
- **安全通信（Tailscale / LAN + TLS 证书钉扎）**：
  - 首次启动自动生成 ECDSA P-256 自签名证书，并将 `cert_sha256` 嵌入配对二维码，两端禁止明文 HTTP。
  - 一次性 5 分钟配对码（5 次失败自动作废 + IP 限流），访问令牌仅在 SQLite 中保存 SHA-256 哈希。
  - 严格工作区白名单沙箱与敏感文件拦截，Git 命令禁止 `shell=True`。
- **云端 OTA 自动更新**：支持通过 GitHub Releases（[`shang818159/antigravity-remote`](https://github.com/shang818159/antigravity-remote/releases)）进行 Android 应用内检查更新、SHA-256 校验与一键安装，以及 PC Bridge 一键 `agy-bridge update`。

---

## 仓库结构 / Repository Layout

```text
antigravity-remote/
├── bridge/                  # PC Bridge (Python 3.11+, FastAPI, HTTPS/WSS, SQLite, agy acp & Desktop 2.0)
├── android/                 # Android 客户端 (Kotlin, Jetpack Compose, Material 3, minSdk 26 / targetSdk 35)
├── .github/workflows/       # GitHub Actions CI & 自动签名 Release 工作流
└── docs/
    └── protocol.md          # v1.1 架构与通信协议规范
```

---

## 快速开始 — PC Bridge

### 1. 安装与配置（Windows PowerShell）

```powershell
git clone https://github.com/shang818159/antigravity-remote.git
cd antigravity-remote\bridge

python -m venv .venv
.\.venv\Scripts\Activate.ps1
pip install -e ".[dev]"

Copy-Item config.example.yaml config.yaml
Copy-Item .env.example .env
# 编辑 config.yaml：添加允许远程访问的 workspaces 白名单
# （默认使用本地 agy acp 无需 GEMINI_API_KEY；若切换 sdk 模式可在 .env 中填入 GEMINI_API_KEY）
```

### 2. 启动与常用命令

```powershell
agy-bridge serve --config config.yaml               # 启动 HTTPS/WSS Bridge 并打印配对二维码
agy-bridge pair-code --config config.yaml           # 单独生成新的配对二维码
agy-bridge devices --config config.yaml             # 查看已配对设备列表
agy-bridge revoke <device_id> --config config.yaml  # 吊销指定设备令牌
```

运行单元测试（无需 `GEMINI_API_KEY`）：

```powershell
.\.venv\Scripts\pytest -v tests
```

---

## 快速开始 — Android 客户端

### 方式一：直接安装 GitHub Release 签名 APK（推荐）

1. 前往 [GitHub Releases](https://github.com/shang818159/antigravity-remote/releases/latest) 下载最新的 `antigravity-remote-v*-release.apk`（可对照 `sha256sums.txt` 校验完整性）。
2. 在手机上安装并打开 **Antigravity Remote**。
3. 扫描 PC Bridge 终端显示的配对二维码（支持 Tailscale / 局域网多端点自动回退与 TLS 指纹钉扎）即可开始使用。

### 方式二：本地从源码构建

需要 JDK 17 与 Android SDK（compileSdk 35）：

```powershell
cd antigravity-remote\android
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```

如需构建签名 Release APK，可配置环境变量 `AGY_KEYSTORE_PATH`、`AGY_KEYSTORE_PASSWORD`、`AGY_KEY_ALIAS`、`AGY_KEY_PASSWORD`（或在本地未提交的 `android/keystore.properties` 中配置），然后运行：

```powershell
.\gradlew.bat :app:assembleRelease -PversionName=0.1.0 -PversionCode=100
```

---

## 云端 OTA 更新 / Cloud OTA Update

### Android 应用内更新

- 在 Android 客户端 **设置 -> 检查更新** 中，App 会自动查询 `https://api.github.com/repos/shang818159/antigravity-remote/releases/latest`。
- 发现新版本后自动下载 Release APK，对照同版本发布的 `sha256sums.txt` 进行 **SHA-256 完整性校验**，校验通过后通过系统 `FileProvider` 拉起安装界面。
- 由 GitHub Actions 使用固定正式签名密钥构建，支持直接覆盖升级保留本地配置与已配对主机。

### PC Bridge 一键更新

使用内置 `agy-bridge update` 子命令（或在 `bridge/` 下运行 `.\update-bridge.ps1`）：

```powershell
agy-bridge update --check          # 仅检查远端更新与最新 v* 标签，不修改本地文件
agy-bridge update                  # 自动检查工作区干净 -> git pull --ff-only -> 同步 pip 依赖
agy-bridge update --skip-install   # 仅拉取最新代码，跳过 pip 依赖同步
```

或使用快捷脚本：

```powershell
.\bridge\update-bridge.ps1
.\bridge\update-bridge.ps1 -Check
```

更新完成后，请重启正在运行的 `agy-bridge serve` 进程以加载新版本。

---

## 协议文档 / Protocol Specification

完整的 REST API、WebSocket 事件流、TLS 证书钉扎与安全模型详见 [docs/protocol.md](docs/protocol.md)。
