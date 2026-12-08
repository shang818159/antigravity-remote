# Antigravity Remote — 双端目录结构与接口协议规范 (v1.1)

> **版本状态**：`v1.1 (正式版 — 已完成架构评审修订，并与 Windows 实测 sdk-spike #6 对齐)`
>
> **v1.1 核心变更摘要**：
> - **安全加固**：全面禁用局域网明文 HTTP/WS，默认采用 Bridge 自签 ECDSA TLS 证书 + QR `cert_sha256` 证书固定（另提供 Tailscale-only 替代方案）；强制 `Path.resolve(strict=True)` + `is_relative_to` 双端路径边界与敏感文件拦截（覆盖 `PreToolCallDecideHook` 全部路径参数键）；Git 命令禁用 `shell=True` 且强制 `--` 路径分隔；配对码防爆破限流、禁用通配符 CORS；V1 彻底移除 `scope: "session"`。
> - **实时通道与流完整性**：升级为单主机 WebSocket `/ws/v1/stream`（会话订阅 + 全局审批/状态广播）；为所有流式块引入 `block_id` 与单调字符 `offset`，重连时通过 `sync_complete.active_streams` 恢复在途文本，避免乱序或丢字；回放限流 200 条 + REST 分页兜底。
> - **SDK 实测对齐与大负载治理**：基于 `google-antigravity==0.1.24` Windows 实测确认 `PreToolCallDecideHook` + `policies=[policy.allow_all()]` 阻塞审批、`PostToolCallHook` 捕获工具结果（`response.chunks` 不产出 `ToolResult`）、单流 `response.chunks` 按 `step_index` 切分块、`await response.cancel()` 结合显式审批 Future 清理、`save_dir` + `conversation_id` + `CREATE_OR_RESUME` 跨重启会话恢复；澄清 `ConversationService` 仅用于元数据管理；拆分 Git `status` 与按文件懒加载 `diff`；截断 `tool_call` 大体积入参/输出预览。
> - **MVP V1 裁剪与 Android 15 适配**：Android V1 移除 Room 数据库、重型 Entity/Mapper 层及 CameraX+MLKit，改为 `EncryptedSharedPreferences` + 内存 `StateFlow` + `play-services-code-scanner`/手动粘贴；规范 Android 15 (`targetSdk=35`) 前台服务类型为 `remoteMessaging` / `connectedDevice`（严禁 `dataSync`）；裁剪项统一归档至 V2 Roadmap。

本文档定义 PC 端 Bridge（Python / FastAPI）与 Android 客户端（Kotlin / Jetpack Compose）的工程目录结构、安全模型及完整通信协议。项目采用 Monorepo 结构（`antigravity-remote/`），方便两端同步维护协议。

---

## 1. 仓库总览结构

```text
antigravity-remote/
├── bridge/                  # PC 端中继服务 (Python 3.11+ / FastAPI / google-antigravity SDK)
├── android/                 # Android 原生客户端 (Kotlin / Jetpack Compose, minSdk 26 / targetSdk 35)
└── docs/
    └── protocol.md          # 接口协议与变更记录（与本文档保持同步）
```

---

## 2. PC 端 Bridge 目录结构 (`bridge/`)

```text
bridge/
├── pyproject.toml           # 依赖与打包配置 (fastapi, uvicorn, google-antigravity, aiosqlite, cryptography, qrcode, pyyaml)
├── config.example.yaml      # 配置模板（绑定地址、TLS、允许的工作区白名单、静态只读工具白名单、审批超时）
├── .env.example             # 敏感环境变量模板
└── src/
    └── agy_bridge/
        ├── __init__.py
        ├── main.py                  # CLI 入口：初始化自签 TLS 证书、启动 HTTPS/WSS 服务、打印配对二维码、本地 Token 吊销 CLI
        ├── app.py                   # FastAPI 应用装配、禁用通配符 CORS、全局异常处理
        ├── config.py                # Pydantic Settings 配置加载与校验
        ├── auth/
        │   ├── tls.py               # 首次运行自动生成 ECDSA P-256 自签证书/私钥，计算 cert_sha256 指纹
        │   ├── pairing.py           # 一次性 pair_code 生成、5 分钟 TTL、IP 限流、5 次失败/1 次成功立即作废、二维码渲染
        │   └── token.py             # Bearer Token 签发、SHA-256 哈希存储、依赖注入鉴权
        ├── agent/
        │   ├── base.py              # 抽象 AgentAdapter 接口（方便未来扩展 CLI / LSP）
        │   ├── hooks.py             # PreToolCallDecideHook（全路径参数键校验/只读白名单/审批挂起）与 PostToolCallHook（捕获 ToolResult）
        │   ├── sdk_adapter.py       # google-antigravity SDK 封装（workspaces/save_dir/CREATE_OR_RESUME/allow_all、单流 response.chunks、cancel）
        │   ├── approval.py          # 工具审批管理器（asyncio.Lock + 原子 DB 更新 + Future 挂起/超时拒绝/取消清理）
        │   └── session_manager.py   # 会话状态机、单会话并发锁、(session_id, client_msg_id) 幂等、active_streams 快照、任务取消
        ├── workspace/
        │   ├── registry.py          # 工作区白名单管理、Path.resolve(strict=True) + is_relative_to 安全校验与敏感文件屏蔽
        │   └── git_service.py       # 只读 git status（含行统计/二进制标记）与按文件 git diff -- <rel_path>（禁用 shell=True、带字节上限）
        ├── storage/
        │   ├── db.py                # aiosqlite 连接池与建表迁移（devices, sessions[含 sdk_conversation_id], events, approvals）
        │   └── repositories.py      # Device / Session / Event / Approval 原子 CRUD（含条件更新与截断入库）
        ├── api/
        │   ├── deps.py              # FastAPI 公共依赖（鉴权、获取 Manager）
        │   ├── routes_auth.py       # /api/v1/health, /api/v1/pair
        │   ├── routes_workspace.py  # /api/v1/workspaces, /git/status, /git/diff
        │   ├── routes_sessions.py   # /api/v1/sessions CRUD、/events 分页查询、/approvals/{id}/resolve
        │   └── ws_stream.py         # /ws/v1/stream 单主机实时通道（会话订阅 + 全局事件广播 + active_streams 快照）
        └── schemas/
            ├── common.py            # 统一错误结构、错误码枚举、分页结构
            ├── rest.py              # REST 请求与响应 Pydantic 模型
            └── ws_events.py         # WebSocket 上下行事件强类型定义
```

---

## 3. Android 客户端目录结构 (`android/`)

V1 采用轻量 **MVVM + 单向数据流（UDF）**（`DTO -> Repository -> ViewModel`），基于 Kotlin、Jetpack Compose、Coroutines/Flow、OkHttp、Retrofit、Hilt、`EncryptedSharedPreferences` 与 `play-services-code-scanner`。

> [!NOTE]
> V1 刻意移除 Room 本地数据库（`AppDatabase`/DAO）、重型 Entity/Mapper 分层以及 CameraX+MLKit：单主机凭证与证书指纹保存在 `EncryptedSharedPreferences`，会话与消息状态使用内存 `StateFlow` 维护，断线或冷启动通过 REST + WS `sync_complete` 恢复。

```text
android/
├── build.gradle.kts
├── settings.gradle.kts
└── app/
    └── src/main/
        ├── AndroidManifest.xml              # 禁止 usesCleartextTraffic；声明 POST_NOTIFICATIONS 与 remoteMessaging FGS
        └── java/com/agyremote/app/
            ├── AgyRemoteApp.kt              # Application 与高优先级审批/完成通知渠道初始化
            ├── MainActivity.kt              # 单 Activity 入口、权限申请与导航宿主
            ├── di/                          # Hilt 依赖注入（Pinned OkHttp, Retrofit, WS Client, Repo）
            ├── core/
            │   ├── network/
            │   │   ├── TlsPinningConfig.kt  # 基于 cert_sha256 的自定义 X509TrustManager（仅放行已固定自签证书）
            │   │   ├── AuthInterceptor.kt   # 自动注入 Bearer Token 与动态 HTTPS BaseUrl
            │   │   ├── AgyApiService.kt     # Retrofit REST 接口定义
            │   │   └── HostStreamWsClient.kt # /ws/v1/stream 封装（OkHttp 25s Ping、指数退避重连、订阅管理、active_streams 合并）
            │   ├── storage/
            │   │   └── SecurePrefs.kt       # EncryptedSharedPreferences（单主机 endpoints、access_token、cert_sha256、host_name）
            │   └── service/
            │       └── AgentKeepAliveService.kt # Android 15 按需前台服务（remoteMessaging / connectedDevice）与快捷审批通知
            ├── data/
            │   ├── dto/                     # Kotlinx Serialization 协议模型（直接对齐 PC 端 schemas）
            │   └── repository/              # 内存 StateFlow 仓库（WorkspaceRepository, SessionRepository, StreamRepository）
            └── ui/
                ├── theme/                   # Material 3 主题与深色模式配色
                ├── navigation/              # Compose Navigation 路由定义
                ├── pairing/                 # 扫码配对（play-services-code-scanner 或手动粘贴 JSON）
                ├── workspaces/              # 工作区与会话列表页
                ├── chat/                    # 核心对话页（Markdown 渲染、思考/工具折叠卡、单次审批悬浮条）
                └── diff/                    # Git 状态清单与按文件懒加载红绿 Diff 审阅页
```

---

## 4. 传输安全、配对与鉴权协议

### 4.1 强制 HTTPS/WSS 与证书固定（禁止明文局域网 HTTP）

所有通信（REST 与 WebSocket）**必须**走加密链路（`https://` / `wss://`），Android 端 `AndroidManifest.xml` **严禁**配置 `android:usesCleartextTraffic="true"`。

- **主推方案（自签 ECDSA TLS + Certificate Pinning）**：
  1. Bridge 首次启动时在本地数据目录自动生成 **ECDSA (P-256) 自签证书**（含当前局域网 IP、Tailscale IP、主机名 SAN）与受限权限私钥，并计算叶证书 SHA-256 指纹 `cert_sha256`（格式：`sha256:<64位小写hex>`）。
  2. 配对二维码携带 `cert_sha256`。Android 端完成配对后将该指纹持久化至 `EncryptedSharedPreferences`。
  3. Android 端 OkHttp 客户端针对该自签证书配置自定义 `X509TrustManager` + 受限 `HostnameVerifier`：握手时**严格校验服务端呈现的叶证书 SHA-256 摘要与 `cert_sha256` 完全一致**，不匹配则直接拒绝连接（注：单纯使用 OkHttp `CertificatePinner` 仍会因自签证书不在系统 CA 信任链中而失败，因此必须结合自定义 `X509TrustManager` 做精确指纹固定）。
- **备选部署方案（Tailscale-only 绑定）**：
  - 用户可将 Bridge 配置为仅绑定 Tailscale 虚拟网卡 IP（如 `100.x.y.z`），禁止监听局域网网卡，并配合 `tailscale cert` 签发的受信任 HTTPS 证书（此时 `cert_sha256` 可选，直接使用系统 CA 校验 + WireGuard 加密隧道）。

### 4.2 配对二维码内容格式

PC 端启动 `agy-bridge` 时生成一个 5 分钟有效的一次性 `pair_code`，终端渲染如下 JSON 二维码（Android 端通过 `play-services-code-scanner` 扫码，或支持手动复制粘贴该 JSON 完成配对）：

```json
{
  "v": 1,
  "host_name": "My-Windows-PC",
  "endpoints": [
    "https://100.88.12.34:8765",
    "https://192.168.1.23:8765"
  ],
  "cert_sha256": "sha256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
  "pair_code": "A7K9-M2P4-X8Q1",
  "expires_at": "2026-12-07T15:40:00Z"
}
```

> [!TIP]
> `endpoints` 按优先级列出可用 HTTPS 地址（如 Tailscale 地址在前、局域网地址在后），Android 端使用二维码中的 `cert_sha256` 构造临时固定证书客户端依次探测 `/api/v1/health`，选择最快可达的地址。

### 4.3 鉴权、配对防爆破与 CORS 加固

- **Bearer Token 鉴权**：
  - 除 `/api/v1/health` 与 `/api/v1/pair` 外，所有 REST 请求必须携带 Header：`Authorization: Bearer <access_token>`。
  - WebSocket 握手同样通过 HTTP Header 携带 `Authorization: Bearer <access_token>`（禁止通过 URL Query 传递 Token，避免泄露至日志）。
  - Bridge 仅在 SQLite 中存储 `access_token` 的 SHA-256 哈希；V1 可通过 PC 端 CLI（如 `agy-bridge revoke <device_id>`）吊销设备 Token。
- **`POST /api/v1/pair` 防爆破策略**：
  - 启用按源 IP 速率限制（如每分钟最多 5 次请求，超限返回 `429 PAIR_RATE_LIMITED`）。
  - 当前 `pair_code` 满足以下任一条件立即作废：① **累计失败 5 次**；② **成功配对 1 次**；③ **超过 5 分钟 TTL**。作废后需在 PC 终端重新生成。
- **CORS 加固**：
  - 严禁配置 `allow_origins=["*"]`。默认完全禁用 CORS（Android 原生 OkHttp 客户端不依赖浏览器 CORS）；仅当开发者显式配置固定本地调试 Origin 列表时才允许放行。

---

## 5. REST API 协议 (`/api/v1`)

### 5.1 统一错误响应与错误码清单

所有非 2xx 响应统一返回如下结构：

```json
{
  "error": {
    "code": "APPROVAL_ALREADY_RESOLVED",
    "message": "Approval request has already been resolved or expired",
    "details": {
      "approval_id": "apr_01J9Z...",
      "current_status": "expired"
    }
  }
}
```

| HTTP 状态码 | `error.code` | 触发场景 |
| :---: | :--- | :--- |
| `401` | `UNAUTHORIZED` | 缺少或无效的 Bearer Token |
| `401` | `PAIR_CODE_INVALID` | 配对码错误、已使用或已因连续失败 5 次作废 |
| `403` | `PATH_FORBIDDEN` | 请求路径越界工作区或命中敏感文件黑名单（如 `.env`、`.git/config`） |
| `404` | `WORKSPACE_NOT_FOUND` / `SESSION_NOT_FOUND` / `APPROVAL_NOT_FOUND` | 资源不存在 |
| `409` | `APPROVAL_ALREADY_RESOLVED` | 审批已被其他端/通知栏处理或已超时过期 |
| `409` | `RUN_IN_PROGRESS` | 该会话已有运行中/待审批任务，拒绝并发启动新 Run |
| `410` | `PAIR_CODE_EXPIRED` | 配对码超过 5 分钟有效期 |
| `429` | `PAIR_RATE_LIMITED` | `/api/v1/pair` 触发源 IP 限流 |
| `500` | `AGENT_RUNTIME_ERROR` | SDK 运行时异常或内部错误 |

### 5.2 V1 接口清单

| 分类 | Method & Path | 说明 |
| :--- | :--- | :--- |
| **系统** | `GET /api/v1/health` | 健康检查，返回 Bridge 版本、主机名、SDK 状态（免鉴权） |
| **配对** | `POST /api/v1/pair` | 用一次性 `pair_code` + 设备信息换取永久 `access_token`（含限流与防爆破） |
| **工作区** | `GET /api/v1/workspaces` | 获取配置白名单内的项目目录列表及当前 Git 分支摘要 |
| **工作区** | `GET /api/v1/workspaces/{ws_id}/git/status` | 获取变更文件清单、增删行统计与二进制标记（不含 diff 正文，避免 OOM） |
| **工作区** | `GET /api/v1/workspaces/{ws_id}/git/diff?path=<rel_path>` | 按单文件懒加载 unified diff（带路径边界校验、二进制跳过与字节上限截断标记） |
| **会话** | `GET /api/v1/sessions?workspace_id=&limit=20` | 会话列表（含 `run_state`、`last_seq` 与 `pending_approvals` 计数） |
| **会话** | `POST /api/v1/sessions` | 在指定工作区新建会话（可选模型、标题） |
| **会话** | `GET /api/v1/sessions/{session_id}` | 获取会话详情与当前状态 |
| **会话** | `DELETE /api/v1/sessions/{session_id}` | 删除会话（若运行中则先取消任务） |
| **历史** | `GET /api/v1/sessions/{session_id}/events?after_seq=0&limit=200` | 按序号分页增量拉取历史落盘事件（用于首次加载与 WS 回放截断兜底） |
| **审批** | `POST /api/v1/approvals/{approval_id}/resolve` | REST 审批接口（用于通知栏快捷操作回调，与 WS 共享并发锁与原子状态机） |

### 5.3 关键接口示例

**1) `POST /api/v1/pair`**
```json
// Request
{
  "pair_code": "A7K9-M2P4-X8Q1",
  "device_name": "Pixel 9 Pro",
  "platform": "android"
}

// Response (200 OK)
{
  "device_id": "dev_01J9X...",
  "access_token": "agy_tok_live_...",
  "host_name": "My-Windows-PC",
  "bridge_version": "0.1.0"
}
```

**2) `GET /api/v1/workspaces/{ws_id}/git/status`**
```json
// Response (200 OK)
{
  "workspace_id": "ws_chat_app",
  "branch": "main",
  "ahead": 1,
  "behind": 0,
  "files": [
    {
      "path": "src/auth/login.py",
      "status": "modified",
      "additions": 18,
      "deletions": 4,
      "is_binary": false
    },
    {
      "path": "assets/logo.png",
      "status": "modified",
      "additions": 0,
      "deletions": 0,
      "is_binary": true
    }
  ]
}
```

**3) `GET /api/v1/workspaces/{ws_id}/git/diff?path=src/auth/login.py`**
```json
// Response (200 OK)
{
  "workspace_id": "ws_chat_app",
  "path": "src/auth/login.py",
  "is_binary": false,
  "truncated": false,
  "max_bytes": 131072,
  "total_bytes": 1420,
  "diff": "@@ -12,6 +12,10 @@\n..."
}
```
> 字节上限默认 `128 KB`（可配置上限 `256 KB`）。若超过上限，仅返回前 `max_bytes` UTF-8 安全截断文本并置 `truncated: true`；若为二进制文件则返回 `is_binary: true` 且 `diff: ""`。

**4) `POST /api/v1/sessions`**
```json
// Request
{
  "workspace_id": "ws_chat_app",
  "title": "修复登录鉴权超时",
  "model": "pro"
}

// Response (201 Created)
{
  "session_id": "ses_01J9Y...",
  "workspace_id": "ws_chat_app",
  "title": "修复登录鉴权超时",
  "model": "pro",
  "run_state": "idle",
  "last_seq": 0,
  "pending_approvals": 0,
  "created_at": "2026-12-07T15:35:00Z",
  "updated_at": "2026-12-07T15:35:00Z"
}
```
> 创建会话时，Bridge 同步在内部生成 32 位十六进制 `sdk_conversation_id`（`uuid.uuid4().hex`）持久化至 SQLite，用于跨重启按 `CREATE_OR_RESUME` 恢复 SDK 对话上下文（见第 7.3 节）。

**5) `POST /api/v1/approvals/{approval_id}/resolve`**
```json
// Request
{
  "decision": "allow",
  "scope": "once"
}

// Response (200 OK)
{
  "approval_id": "apr_01J9Z...",
  "status": "resolved",
  "decision": "allow",
  "resolved_by": "dev_01J9X...",
  "resolved_at": "2026-12-07T15:36:30Z"
}
```
> 若该审批已被其他通道处理或已超时过期，返回 `409 Conflict`（`code: "APPROVAL_ALREADY_RESOLVED"`）。

---

## 6. WebSocket 实时协议 (`/ws/v1/stream`)

### 6.1 单主机连接、订阅模型与全局推送

- **连接地址**：`wss://<host>:<port>/ws/v1/stream`（Header 携带 `Authorization: Bearer <access_token>`）。
- **单连接复用**：Android 端整个应用仅维护一条到 PC Bridge 的主机级长连接，切换对话页无需断线重连。
- **订阅机制**：
  - 进入某会话页时，客户端发送 `subscribe_session`（携带 `session_id` 与本地已知 `last_seq`）；离开时可发送 `unsubscribe_session`。
  - 会话明细事件（`user_message`、`run_started`、`block_started`、`thought_delta`、`token_delta`、`block_finished`、`tool_call_started`、`tool_call_finished`、`error`、`sync_complete`）仅推送给已订阅对应 `session_id` 的连接。
- **全局事件（跨会话必推）**：无论当前是否订阅对应会话，以下 4 类全局事件**始终**推送至该设备连接，确保后台审批与任务完成绝不遗漏：
  - `approval_required`
  - `approval_resolved`
  - `run_finished`
  - `session_updated`

### 6.2 心跳与重连策略

- **统一采用 WebSocket 传输层控制帧心跳**（避免与自定义应用层 25 秒 JSON ping 重复竞争导致时钟漂移与额外唤醒）：
  - Android OkHttp 配置 `pingInterval(25, TimeUnit.SECONDS)`；
  - PC Bridge (Uvicorn) 配置 `ws_ping_interval=25`、`ws_ping_timeout=10`；
  - 任一端在 10 秒内未收到传输层 Pong 帧即判定断线，Android 端触发指数退避重连（`1s -> 2s -> 4s -> 8s -> max 30s` + 随机抖动），并在重连成功后自动重新发送当前活跃会话的 `subscribe_session(last_seq)`。

### 6.3 流式块完整性、断线快照与防 OOM 约束

为防止多轮 `thought -> text -> tool_call -> thought -> text` 交错乱序以及断线重连丢失在途未落盘流，协议定义严格的**块生命周期 + 单调偏移量**机制：

1. **块标识与偏移量**：
   - 每个思考块或文本回复块由 Bridge 分配唯一 `block_id`（如 `blk_01J9Z...`），顺序落盘 `block_started`（占 `seq`）→ 推送若干 `thought_delta` / `token_delta`（不落盘、不占 `seq`，携带 `block_id`、`offset`、`delta`）→ 块结束时合并全文落盘 `block_finished`（占 `seq`）。
   - `offset` 为当前 `delta` 在该块内的 **0-based 起始字符索引（统一按 Unicode code point 计数，与 Python `len(str)` 一致，Android 侧按 `codePointCount` 计数）**；客户端仅当 `offset == current_len` 时追加，若 `offset < current_len` 自动幂等忽略，若 `offset > current_len` 则重新发送 `subscribe_session` 以通过 `active_streams` 快照对齐。
2. **内存 `active_streams` 快照恢复**：
   - Bridge 在内存中为每个进行中的块实时累加缓冲，形成 `active_streams` 快照。
   - 客户端发送 `subscribe_session(session_id, last_seq)` 后，Bridge 先回放 `seq > last_seq` 的已落盘事件（含未处理的 `approval_required`），紧接着发送 `sync_complete`，其中携带当前尚未 `block_finished` 的所有在途块快照：
     ```json
     {
       "latest_seq": 42,
       "truncated": false,
       "run_state": "running",
       "active_streams": [
         {
           "block_id": "blk_01J9Z2",
           "type": "text",
           "content": "我已定位到问题，正在运行测试...",
           "offset": 17
         }
       ]
     }
     ```
   - `active_streams[].offset` 表示当前 `content` 的已累积长度（即下一条 `delta` 的预期起始 `offset`）。客户端直接用快照覆盖该 `block_id` 的本地缓冲，彻底杜绝重连丢字或重复拼接。
3. **WS 回放上限与截断兜底**：
   - 单次 `subscribe_session` 最多通过 WS 回放 **`200` 条**已落盘事件。
   - 若缺失事件超过 200 条（`latest_seq - last_seq > 200`），Bridge 在 `sync_complete` 中置 `"truncated": true`（仅推送必要上下文或跳过全量灌入），客户端收到后立即调用 `GET /api/v1/sessions/{session_id}/events?after_seq=<last_seq>&limit=200` 分页补齐历史，再合并 `active_streams` 进入实时态。
4. **`tool_call` 大体积载荷截断**：
   - 在写入 SQLite 与推送 WS 前，Bridge 强制截断工具入参和输出预览：
     - `args_preview` 上限 **4 KB**；
     - `output_preview` 上限 **16 KB**；
     - 触发截断时附带 `"truncated": true` 与 `"total_bytes"`，防止单次构建日志撑爆数据库和手机内存。

### 6.4 并发控制、幂等性与超时状态

- **指令幂等与单会话互斥 (`send_prompt`)**：
  - 每条 `send_prompt` 必须携带客户端生成的唯一 `client_msg_id`（UUID）。
  - Bridge 在 SQLite 中对 `(session_id, client_msg_id)` 建立唯一索引：若网络重试收到重复 `client_msg_id`，直接幂等忽略（或返回已关联事件），绝不重复触发 Agent 运行。
  - 每个会话持有独立 `asyncio.Lock`：若会话当前处于 `running` 或 `waiting_approval`，新的 `send_prompt` 直接返回错误事件 `code: "RUN_IN_PROGRESS"`（对应 HTTP 语义 `409`）。
- **审批并发锁与原子状态机**：
  - WS `approve_tool` 与 REST `POST /api/v1/approvals/{approval_id}/resolve` 走同一个 `ApprovalManager.resolve()` 服务入口。
  - 内部通过 `asyncio.Lock` + 原子 SQL 更新保证幂等与互斥：
    ```sql
    UPDATE approvals
    SET status = 'resolved', decision = ?, resolved_by = ?, resolved_at = ?
    WHERE id = ? AND status = 'pending';
    ```
  - 仅当受影响行数 `rowcount == 1` 时唤醒挂起的审批 Future 并全局广播 `approval_resolved`；若 `rowcount == 0`，REST 返回 `409 APPROVAL_ALREADY_RESOLVED`，WS 下发 `error`（`code: "APPROVAL_ALREADY_RESOLVED"`）。
  - 审批超时未响应时，Bridge 自动将状态置为过期、唤醒 Future 返回 `HookResult(allow=False, message="Approval expired")`，并全局广播 `approval_resolved`（`decision: "expired"`, `resolved_by: "system"`）。
  - 当会话处于 `waiting_approval` 且客户端发送 `cancel_run` 时，Bridge **必须先显式决议挂起的审批 Future**（返回 `HookResult(allow=False, message="Run cancelled")`，全局广播 `approval_resolved` 携带 `decision: "cancelled"`, `resolved_by: "system"`），再执行 `await response.cancel()`，防止挂起的 Python Hook 协程泄漏。

### 6.5 上行事件（Android → PC）

| `type` | 说明 | Payload 示例 |
| :--- | :--- | :--- |
| `subscribe_session` | 订阅指定会话实时流与增量回放 | `{"type": "subscribe_session", "session_id": "ses_01...", "last_seq": 42}` |
| `unsubscribe_session` | 取消订阅指定会话明细流（全局事件仍推送） | `{"type": "unsubscribe_session", "session_id": "ses_01..."}` |
| `send_prompt` | 发送用户指令（带幂等 ID） | `{"type": "send_prompt", "session_id": "ses_01...", "client_msg_id": "uuid-v4", "text": "帮我跑一下单测并修掉报错"}` |
| `cancel_run` | 中止会话当前运行 | `{"type": "cancel_run", "session_id": "ses_01...", "run_id": "run_01..."}` |
| `approve_tool` | 响应工具审批（V1 仅支持 `once`） | `{"type": "approve_tool", "approval_id": "apr_01...", "decision": "allow", "scope": "once"}` |

> `decision` 仅允许 `"allow"` / `"deny"`；`scope` 在 V1 中固定为 `"once"`（**彻底移除 `"session"`**，防止同一会话内静默提权；安全只读工具改由 PC 端静态配置文件白名单放行）。

### 6.6 下行事件（PC → Android）

所有下行事件统一包裹在信封结构中（非落盘控制/流增量事件 `seq` 为 `null`）：

```json
{
  "seq": 42,
  "session_id": "ses_01J9Y...",
  "run_id": "run_01...",
  "timestamp": "2026-12-07T15:36:12.345Z",
  "type": "<event_type>",
  "payload": {}
}
```

| `type` | 推送范围 | 是否落盘递增 `seq` | `payload` 核心字段 |
| :--- | :---: | :---: | :--- |
| `sync_complete` | 已订阅会话 | 否 | `{"latest_seq": 42, "truncated": false, "run_state": "running", "active_streams": [{"block_id": "blk_2", "type": "text", "content": "...", "offset": 17}]}` |
| `session_updated` | **全局必推** | 否 | `{"run_state": "waiting_approval", "last_seq": 43, "pending_approvals": 1, "updated_at": "..."}` |
| `user_message` | 已订阅会话 | 是 | `{"client_msg_id": "uuid-v4", "text": "..."}` |
| `run_started` | 已订阅会话 | 是 | `{"model": "pro"}` |
| `block_started` | 已订阅会话 | 是 | `{"block_id": "blk_1", "type": "thought"}`（`type`: `"thought"` \| `"text"`） |
| `thought_delta` | 已订阅会话 | 否（内存缓冲） | `{"block_id": "blk_1", "offset": 0, "delta": "先检查测试配置..."}` |
| `token_delta` | 已订阅会话 | 否（内存缓冲） | `{"block_id": "blk_2", "offset": 0, "delta": "我已定位到问题..."}` |
| `block_finished` | 已订阅会话 | 是（全文落盘） | `{"block_id": "blk_1", "type": "thought", "content": "先检查测试配置...", "offset": 10}` |
| `tool_call_started` | 已订阅会话 | 是 | `{"call_id": "<step_id>", "tool": "run_command", "args_preview": "{\"command\":\"pytest\"}", "truncated": false, "total_bytes": 20}` |
| `approval_required` | **全局必推** | 是 | `{"approval_id": "apr_1", "call_id": "<step_id>", "tool": "run_command", "summary": "执行 pytest tests/", "args_preview": "...", "risk": "high", "expires_at": "..."}` |
| `approval_resolved` | **全局必推** | 是 | `{"approval_id": "apr_1", "decision": "allow", "resolved_by": "dev_01..."}`（`decision`: `"allow"` \| `"deny"` \| `"expired"` \| `"cancelled"`；超时或取消运行由 `resolved_by: "system"` 广播） |
| `tool_call_finished` | 已订阅会话 | 是 | `{"call_id": "<step_id>", "status": "ok", "output_preview": "12 passed in 1.4s", "truncated": false, "total_bytes": 17}`（由 `PostToolCallHook` 驱动产出） |
| `run_finished` | **全局必推** | 是 | `{"status": "completed", "changed_files_count": 3}`（`status`: `"completed"` \| `"cancelled"` \| `"failed"`） |
| `error` | 已订阅会话 | 视错误类型 | `{"code": "RUN_IN_PROGRESS", "message": "...", "details": {}}` |

---

## 7. SDK 集成架构、安全边界与 Android 后台保活

### 7.1 `google-antigravity` SDK 审批 Hook、`PostToolCallHook` 与 `ConversationService` 边界

- **工具审批必须走 `PreToolCallDecideHook`（严禁依赖 `response.tool_calls`）**：
  - `response.tool_calls` 仅为工具执行的**旁路观测流**，无法阻断高危操作。
  - Bridge 在初始化 `Agent` 时继承 `google.antigravity.hooks.PreToolCallDecideHook`（或使用 `@pre_tool_call_decide` 装饰器），实现 `async def run(self, context: HookContext, data: types.ToolCall) -> types.HookResult`（返回 `HookResult(allow: bool, message: str, modified_args: dict | None)`；声明式替代方案为 `google.antigravity.hooks.policy.ask_user(tool, handler=async_fn)`）：
    1. 遍历全部路径参数键执行工作区路径边界与敏感文件校验（越界直接返回 `HookResult(allow=False, message=...)`）；
    2. 命中 PC 端 `config.yaml` 静态只读工具白名单则直接返回 `HookResult(allow=True)`；
    3. 其余写入/命令执行工具在 `ApprovalManager` 创建待审记录并全局推送 `approval_required`，通过 `await asyncio.wait_for(future, timeout=...)`（应用层超时如 5 分钟）挂起等待手机单次确认（`once`），超时返回 `HookResult(allow=False, message="Approval expired")`。
  - **关键策略配置约束（实测）**：`LocalAgentConfig` 默认携带 `policies=policy.confirm_run_command()`，会在 `localharness.exe` 层直接拒绝 `run_command`，即使 `PreToolCallDecideHook` 返回 `allow=True` 仍会被拦截。因此采用 `PreToolCallDecideHook` 统一审批时，**必须显式配置 `policies=[policy.allow_all()]`**（或改用 `policy.ask_user` + `policy.allow(...)` 组合）。
- **工具结果捕获与 `step_id` 关联规范（实测）**：
  - `response.chunks`（`Conversation.receive_chunks()`）**从不产出 `ToolResult`**，仅有序产出 `types.Thought`、`types.Text`、`types.ToolCall`。Bridge **必须**额外注册 **`PostToolCallHook`**（入参 `data: types.ToolResult`，含 `id`、`step_id`、`name`、`result`、`error`，内置工具输出已解析为 `RunCommandResult` / `EditFileResult` 等结构）以截断 `output_preview`（≤ 16 KB）并推送 `tool_call_finished`（被 `PreToolCallDecideHook` 拒绝的调用不会触发 `PostToolCallHook`）。
  - `PreToolCallDecideHook` 收到模型原始参数键（如 `CommandLine`、`Cwd`）与 UUID `id`，而 `response.chunks` / `response.tool_calls` 收到 Proto 归一化参数键（如 `command_line`、`working_dir`）且 `id == step_id == "<trajectory_id>:<step_index>"`。Bridge 统一以 **`step_id`** 作为三者关联键并映射为协议字段 `call_id`。
- **明确 `ConversationService` 的能力边界**：
  - Antigravity 本地的 `ConversationService` 仅用于桌面端会话的**元数据管理**（列表、重命名、置顶、归档、分组、删除），**不是**实时 Token 流式输出通道，也**不提供**远程工具调用审批挂起能力。
  - 因此 V1 远程编程控制统一基于 `google-antigravity` Python SDK 独立驱动 Agent 实例；未来仅可在 V2 作为可选的“桌面会话列表只读同步”辅助能力集成。

### 7.2 沙箱路径边界与防提权规则

1. **双重工作区路径边界校验**（REST 接口与 SDK 配置/Hook 均强制执行）：
   - 对所有用户或工具传入的路径，先拼接至工作区根目录，再强制执行：
     ```python
     root = Path(workspace.root_path).resolve(strict=True)
     target = (root / rel_path).resolve(strict=True)
     if not target.is_relative_to(root):
         raise PathForbiddenError("Path escapes workspace root")
     ```
   - 同时覆盖符号链接逃逸（`resolve(strict=True)` 解析真实路径后再做 `is_relative_to` 判断）；对于新建文件场景，对父目录执行 `resolve(strict=True)` + `is_relative_to(root)` 校验。
   - **敏感文件黑名单**：无论是否在工作区内，REST 接口与 `PreToolCallDecideHook` 均拦截对 `.env`、`.env.*`、`.git/config`、`*.pem`、`*.key`、`id_rsa` 等敏感凭据文件的读取与 Diff 暴露，返回 `403 PATH_FORBIDDEN` 或直接 Hook 拒绝。
   - **SDK 工作区配置与 Hook 强制兜底（实测约束）**：
     - `LocalAgentConfig` 使用 **`workspaces=[str(root)]`**（**不是 `cwd` 参数**）限定工作区，并可通过 `CapabilitiesConfig(run_command_config=types.RunCommandConfig(enable_sandbox=True))`（`RunCommandConfig` 位于 `google.antigravity.types`；Windows 实测 `agent.sandbox_status.available == True`）开启沙箱作为纵深防御。
     - 实测发现 `policy.workspace_only([ws])` 与 `policy.allow_all()` 组合在 Windows 下**未能阻断** `view_file(AbsolutePath=<工作区外路径>)`，且 `AbsolutePath` 未纳入 SDK `WIRE_PATH_ARGUMENT_KEYS`（导致 `ToolCall.canonical_path` 为 `None`）。因此 Bridge **必须**在 `PreToolCallDecideHook` 中直接扫描以下全部路径参数键并执行上述 `Path.resolve()` + `is_relative_to(root)` 与敏感文件检查：
       `AbsolutePath`、`TargetFile`、`DirectoryPath`、`SearchPath`、`Cwd`、`path`、`file_path`、`directory_path`、`output_path`、`script_path`、`ScriptPath`。
2. **Git 子进程安全**：
   - 严禁使用 `shell=True` 或字符串拼接命令；统一使用 `asyncio.create_subprocess_exec` 传参列表。
   - 任何带路径参数的 Git 命令必须显式传入 `--` 分隔符，阻断参数注入攻击（如 `--output=...`）：
     ```python
     ["git", "-C", str(root), "diff", "--", rel_path]
     ```
3. **最小权限审批模型（V1）**：
   - V1 仅提供两种放行来源：① PC 端 `config.yaml` 静态配置的**只读安全工具白名单**；② 手机端逐次点击的 **`scope: "once"`** 人工确认。
   - V1 彻底移除 `scope: "session"`，杜绝因一次放行导致同会话后续恶意命令被自动放行的提权风险。

### 7.3 SDK 运行时实测约束（`sdk-spike` #6 已验证）

> [!IMPORTANT]
> 以下结论已在当前 Windows 环境通过 `google-antigravity==0.1.24`、Python `3.13.9` 及真实 `localharness.exe` 实测验证（详见 `sdk-spike` #6），作为 Bridge 开发的强制实现约束：

| 验证维度 | 实测验证结论与 Bridge 强制约束 | 状态 |
| :--- | :--- | :---: |
| **1. 阻塞审批 Hook 与超时** | `PreToolCallDecideHook.run(context, data: types.ToolCall) -> types.HookResult`（及 `policy.ask_user`）**无 30s/60s 底层硬超时**，实测挂起 15s 与 65s（实际 66.4s/66.2s）后放行均可干净执行 `run_command`。`HookResult(allow=False, message=...)` 干净阻断工具、跳过 `PostToolCallHook` 并将错误返回模型 `functionResponse`，不崩溃 `Agent`。Bridge 自行施加应用层超时（如 5 分钟），并**必须传 `policies=[policy.allow_all()]`** 以防默认 `confirm_run_command()` 二次拒绝。 | **已实测** |
| **2. 并发流消费与事件结构** | `types.ChatResponse` 通过 `_pull_lock: asyncio.Lock` 保护共享 `_buffered_chunks` 多游标，并发 `asyncio.gather` 消费 `response` / `response.thoughts` / `response.tool_calls` / `response.chunks` 零死锁零丢包。Bridge 推荐**单流消费 `response.chunks`**（有序产出 `types.Thought(step_index, text, signature)`、`types.Text(step_index, text)`、`types.ToolCall(id, step_id, name, args, canonical_path, server_name)`），按 `step_index` 切分多轮 `block_id`；另注册 **`PostToolCallHook`** 获取 `types.ToolResult` 推送 `tool_call_finished`；三方以 **`step_id`** 关联。 | **已实测** |
| **3. Windows 任务取消与进程清理** | 调用 `await response.cancel()`（内部发送 `InputEvent(halt_request=True)`），实测取消延迟 **0.02s**，流消费侧抛出 `types.AntigravityCancelledError`（`asyncio.CancelledError` 子类）。`localharness.exe` 使用 Windows Job Objects（`CreateJobObjectW`/`AssignProcessToJobObject`/`TerminateJobObject`）完整回收子进程树（`powershell.exe` + 嵌套 `python.exe` 孙进程 0 残留），且同一 `Agent` 可复用继续后续对话。**强制注意**：`response.cancel()` 不会取消挂起中的 `PreToolCallDecideHook` 协程（直至 `Agent.__aexit__()`），取消任务时 Bridge 必须先显式拒绝/释放挂起的审批 Future。 | **已实测** |
| **4. 会话持久化与跨重启恢复** | **原生支持跨 Bridge 重启恢复**（非纯内存）：通过 `LocalAgentConfig(save_dir=..., conversation_id=..., session_continuation_mode=types.SessionContinuationMode.CREATE_OR_RESUME)`，由 `localharness.exe` 持久化轨迹至 `<save_dir>/<conversation_id>.db`。**3 项强制约束**：① 必须指定持久化 `save_dir`（否则用临时目录）；② 创建会话时 Bridge 预生成满足 `>=32` 字符且匹配 `^[a-zA-Z0-9-]+$` 的 `conversation_id`（如 `uuid.uuid4().hex`）存入 SQLite（握手后首步到达前 `agent.conversation_id` 为 `None`）；③ 统一使用 `CREATE_OR_RESUME`（对尚无 DB 文件的新会话调用 `RESUME` 会在 `Agent.__aenter__()` 抛出 `RuntimeError`）。 | **已实测** |

### 7.4 Android 15 (`targetSdk = 35`) 前台保活服务规范

- **Foreground Service 类型**：`AgentKeepAliveService` 声明为 `android:foregroundServiceType="remoteMessaging"`（推荐）或 `"connectedDevice"`；**严禁使用 `dataSync`**（Android 15 对 `dataSync` 施加严格 6 小时/24 小时配额限制且易触发系统强杀）。
- **按需启停策略**：仅当任意会话存在 `run_state == "running"` 或 `pending_approvals > 0` 时启动前台服务；当所有会话回到 `idle` 且待审批归零后自动 `stopSelf()`，降低耗电与系统限制风险。
- **权限声明**：清单与运行时明确申请 `POST_NOTIFICATIONS`（Android 13+）、`FOREGROUND_SERVICE` 及对应 `FOREGROUND_SERVICE_REMOTE_MESSAGING`（或 `FOREGROUND_SERVICE_CONNECTED_DEVICE`）。

---

## 8. 带审批与流式块的完整交互时序

```mermaid
sequenceDiagram
    participant App as Android App (HTTPS/WSS + Cert Pin)
    participant Bridge as PC Bridge (FastAPI)
    participant PreHook as PreToolCallDecideHook
    participant PostHook as PostToolCallHook
    participant Agent as Antigravity SDK

    App->>Bridge: WSS /ws/v1/stream (Bearer Token)
    App->>Bridge: subscribe_session(ses_1, last_seq=9)
    Bridge-->>App: sync_complete(latest_seq=9, active_streams=[])

    App->>Bridge: send_prompt(ses_1, client_msg_id, "修复测试并清理缓存")
    Bridge->>Agent: agent.chat(prompt) -> 消费 response.chunks
    Bridge-->>App: user_message(seq=10), run_started(seq=11)

    Agent-->>Bridge: chunks: Thought(step_index=1, text)
    Bridge-->>App: block_started(blk_1, thought, seq=12)
    Bridge-->>App: thought_delta(blk_1, offset=0, delta)
    Bridge-->>App: block_finished(blk_1, seq=13)

    Agent->>PreHook: run(context, ToolCall[step_id, raw args])
    Note over PreHook,Bridge: 全路径参数键边界校验 + 创建 Future 挂起等待
    Agent-->>Bridge: chunks: ToolCall(step_id)
    Bridge-->>App: tool_call_started(call_id=step_id, seq=14)
    Bridge-->>App: [全局] approval_required(apr_1, call_id=step_id, seq=15) + FGS 通知

    App->>Bridge: approve_tool(apr_1, decision="allow", scope="once")
    Note over Bridge: asyncio.Lock + 原子 SQL UPDATE WHERE status=pending
    Bridge-->>App: [全局] approval_resolved(apr_1, allow, seq=16)
    Bridge->>PreHook: 唤醒 Future 返回 HookResult(allow=True)
    PreHook-->>Agent: Allow (once)

    Agent->>PostHook: run(context, ToolResult[step_id, result])
    PostHook-->>Bridge: 截断 output_preview(<=16KB)
    Bridge-->>App: tool_call_finished(call_id=step_id, seq=17)

    Agent-->>Bridge: chunks: Text(step_index=3, text)
    Bridge-->>App: block_started(blk_2, text, seq=18) + token_delta + block_finished(seq=19)
    Bridge-->>App: [全局] run_finished(completed, seq=20)
```

---

## 9. V2 Roadmap（MVP V1 裁剪项归档）

以下能力已从 V1 刻意裁剪以聚焦核心“远程发指令 + 实时流 + 工具单次审批 + 只读 Diff 审阅”闭环，计划在 V2 按需迭代：

1. **Android 本地持久化缓存**：引入 Room DB（`AppDatabase`、DAO）与离线消息浏览能力。
2. **自研扫码体验**：按需评估 CameraX + MLKit 自定义扫码 UI（V1 使用 `play-services-code-scanner` 或手动粘贴）。
3. **语音输入**：对话页集成语音转文字输入。
4. **多主机切换**：支持绑定并管理多台 PC Bridge 主机（V1 为单主机）。
5. **工作区文件浏览器**：`GET /api/v1/workspaces/{ws_id}/tree` 与 `GET /api/v1/workspaces/{ws_id}/file` 目录树与文件源码只读浏览。
6. **会话管理增强**：`PATCH /api/v1/sessions/{session_id}`（重命名、置顶、归档）。
7. **Git 写操作**：远程 `git commit` 与 `git discard`（需配套高危二次确认机制）。
8. **外部通知兜底**：PC 端 Webhook 推送（飞书 / 钉钉 / ntfy）。
9. **设备管理 UI 与接口**：Android 端已授权设备列表与远程吊销界面（`GET /api/v1/devices`、`DELETE /api/v1/devices/{device_id}`；V1 仅提供 PC 端本地 CLI 吊销）。
10. **桌面会话元数据联动**：对接本地 `ConversationService` 实现桌面会话列表只读查看。

---

## 10. 待确认事项（开工前确认）

1. **项目存放位置**：是否直接在 `c:\Users\LENOVO\Desktop\GOOGLE\chat\antigravity-remote` 下创建这个 Monorepo？
2. **TLS 默认部署偏好**：是否默认采用“自签 ECDSA 证书 + QR `cert_sha256` 固定”（开箱即用支持局域网与 Tailscale），还是你只需要 Tailscale-only 模式？
3. **Android 端包名与系统版本**：默认 `com.agyremote.app`、`minSdk = 26`（Android 8.0+）、`targetSdk = 35`（Android 15），以及前台服务类型默认 `remoteMessaging`，是否需要调整？
