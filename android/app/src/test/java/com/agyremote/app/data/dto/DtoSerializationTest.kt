package com.agyremote.app.data.dto

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DtoSerializationTest {

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        classDiscriminator = "type"
    }

    @Test
    fun `QrPairingPayload parses v1_1 JSON format`() {
        val raw = """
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
        """.trimIndent()

        val parsed = json.decodeFromString(QrPairingPayload.serializer(), raw)
        assertEquals(1, parsed.v)
        assertEquals("My-Windows-PC", parsed.hostName)
        assertEquals(2, parsed.endpoints.size)
        assertEquals("https://100.88.12.34:8765", parsed.endpoints[0])
        assertEquals(
            "sha256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
            parsed.certSha256
        )
        assertEquals("A7K9-M2P4-X8Q1", parsed.pairCode)
    }

    @Test
    fun `REST DTOs round-trip cleanly with snake_case field names`() {
        val pairReq = PairRequest(pairCode = "A7K9-M2P4-X8Q1", deviceName = "Pixel 9 Pro")
        val pairReqJson = json.encodeToString(PairRequest.serializer(), pairReq)
        assertTrue(pairReqJson.contains("\"pair_code\":\"A7K9-M2P4-X8Q1\""))
        assertTrue(pairReqJson.contains("\"platform\":\"android\""))

        val errorJson = """
            {
              "error": {
                "code": "APPROVAL_ALREADY_RESOLVED",
                "message": "Approval request has already been resolved or expired",
                "details": {
                  "approval_id": "apr_01J9Z",
                  "current_status": "expired"
                }
              }
            }
        """.trimIndent()
        val errorResp = json.decodeFromString(ErrorResponse.serializer(), errorJson)
        assertEquals(ApiErrorCode.APPROVAL_ALREADY_RESOLVED, errorResp.error.code)
        assertEquals("expired", errorResp.error.details?.get("current_status")?.jsonPrimitive?.content)

        val gitStatusJson = """
            {
              "workspace_id": "ws_chat_app",
              "branch": "main",
              "ahead": 1,
              "behind": 0,
              "files": [
                {"path": "src/auth/login.py", "status": "modified", "additions": 18, "deletions": 4, "is_binary": false},
                {"path": "assets/logo.png", "status": "modified", "additions": 0, "deletions": 0, "is_binary": true}
              ]
            }
        """.trimIndent()
        val gitStatus = json.decodeFromString(GitStatusResponse.serializer(), gitStatusJson)
        assertEquals("ws_chat_app", gitStatus.workspaceId)
        assertEquals(2, gitStatus.files.size)
        assertFalse(gitStatus.files[0].isBinary)
        assertTrue(gitStatus.files[1].isBinary)

        val diffJson = """
            {
              "workspace_id": "ws_chat_app",
              "path": "src/auth/login.py",
              "is_binary": false,
              "truncated": true,
              "max_bytes": 131072,
              "total_bytes": 262144,
              "diff": "@@ -1,2 +1,3 @@\n+hello"
            }
        """.trimIndent()
        val diff = json.decodeFromString(GitDiffResponse.serializer(), diffJson)
        assertTrue(diff.truncated)
        assertEquals(131072, diff.maxBytes)
        assertEquals(262144, diff.totalBytes)

        val workspacesJson = """
            {
              "workspaces": [
                {
                  "id": "ws_chat_app",
                  "name": "chat",
                  "root_path": "C:/repo/chat",
                  "is_git_repo": true,
                  "git_branch": "main",
                  "changed_files_count": 2
                }
              ]
            }
        """.trimIndent()
        val workspacesResp = json.decodeFromString(WorkspacesResponse.serializer(), workspacesJson)
        assertEquals(1, workspacesResp.workspaces.size)
        assertEquals("ws_chat_app", workspacesResp.workspaces[0].id)
        assertEquals("main", workspacesResp.workspaces[0].gitBranch)
        assertTrue(workspacesResp.workspaces[0].isGitRepo)
    }

    @Test
    fun `ClientWsMessage serializes exact type discriminator and once-only approval scope`() {
        val sub = json.encodeToString(
            ClientWsMessage.serializer(),
            SubscribeSessionMessage(sessionId = "ses_1", lastSeq = 42)
        )
        val subObj = json.parseToJsonElement(sub).jsonObject
        assertEquals("subscribe_session", subObj["type"]?.jsonPrimitive?.content)
        assertEquals("ses_1", subObj["session_id"]?.jsonPrimitive?.content)
        assertEquals("42", subObj["last_seq"]?.jsonPrimitive?.content)

        val prompt = json.encodeToString(
            ClientWsMessage.serializer(),
            SendPromptMessage(sessionId = "ses_1", clientMsgId = "uuid-1", text = "run tests")
        )
        val promptObj = json.parseToJsonElement(prompt).jsonObject
        assertEquals("send_prompt", promptObj["type"]?.jsonPrimitive?.content)
        assertEquals("uuid-1", promptObj["client_msg_id"]?.jsonPrimitive?.content)

        val approve = json.encodeToString(
            ClientWsMessage.serializer(),
            ApproveToolMessage(approvalId = "apr_1", decision = ApprovalDecision.ALLOW)
        )
        val approveObj = json.parseToJsonElement(approve).jsonObject
        assertEquals("approve_tool", approveObj["type"]?.jsonPrimitive?.content)
        assertEquals("allow", approveObj["decision"]?.jsonPrimitive?.content)
        assertEquals("once", approveObj["scope"]?.jsonPrimitive?.content)
    }

    @Test
    fun `WsEnvelope decodes sync_complete with active_streams and null seq`() {
        val raw = """
            {
              "seq": null,
              "session_id": "ses_01",
              "run_id": "run_01",
              "timestamp": "2026-12-07T15:36:12.345Z",
              "type": "sync_complete",
              "payload": {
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
            }
        """.trimIndent()

        val env = json.decodeFromString(WsEnvelope.serializer(), raw)
        assertNull(env.seq)
        assertEquals("ses_01", env.sessionId)
        val payload = env.decodePayload(json) as SyncCompletePayload
        assertEquals(42L, payload.latestSeq)
        assertFalse(payload.truncated)
        assertEquals("running", payload.runState)
        assertEquals(1, payload.activeStreams.size)
        assertEquals("blk_01J9Z2", payload.activeStreams[0].blockId)
        assertEquals(17, payload.activeStreams[0].offset)
    }

    @Test
    fun `WsEnvelope decodes unknown event gracefully`() {
        val raw = """{"seq":null,"type":"future_event","payload":{"x":1}}"""
        val env = json.decodeFromString(WsEnvelope.serializer(), raw)
        val payload = env.decodePayload(json)
        assertTrue(payload is UnknownWsPayload)
        assertEquals("future_event", (payload as UnknownWsPayload).rawType)
    }

    @Test
    fun `DashboardResponse deserializes full bridge v2 contract`() {
        val raw = """
            {
              "host_name": "My-Windows-PC",
              "adapter": "agy_acp",
              "online": true,
              "network_mode": "局域网直连 · TLS 加密",
              "active_runs": 1,
              "pending_approvals": 0,
              "default_model": "gemini-4-neon-high",
              "quota_pools": [
                {
                  "id": "gemini",
                  "name": "Gemini",
                  "status_label": "充裕",
                  "five_hour_pct": 85,
                  "weekly_pct": 79,
                  "reset_hint": "约 4 小时后重置"
                },
                {
                  "id": "claude_gpt",
                  "name": "Claude / GPT",
                  "status_label": "充裕",
                  "five_hour_pct": 100,
                  "weekly_pct": 72,
                  "reset_hint": "约 5 小时后重置"
                }
              ],
              "quota_details": [
                {
                  "model_id": "gemini-4-neon-high",
                  "display_name": "Gemini 4 Neon",
                  "pool": "gemini",
                  "remaining_pct": 85,
                  "reset_at": "2026-12-07T17:00:00Z"
                }
              ],
              "models": [
                {
                  "id": "gemini-4-neon-high",
                  "display_name": "Gemini 4 Neon",
                  "tier": "高",
                  "pool": "gemini",
                  "available": true
                }
              ],
              "heatmap_26w": [
                [0, 1, 0, 2, 0, 0, 3]
              ],
              "stats": {
                "session_count": 29,
                "model_calls": 1172,
                "total_tokens": 218000000,
                "active_days": 3,
                "cache_hit_pct": 93,
                "hp_books": 2177
              }
            }
        """.trimIndent()

        val dash = json.decodeFromString(DashboardResponse.serializer(), raw)
        assertEquals("My-Windows-PC", dash.hostName)
        assertEquals("agy_acp", dash.adapter)
        assertTrue(dash.online)
        assertEquals("局域网直连 · TLS 加密", dash.networkMode)
        assertEquals(1, dash.activeRuns)
        assertEquals(0, dash.pendingApprovals)
        assertEquals("gemini-4-neon-high", dash.defaultModel)
        assertEquals(2, dash.quotaPools.size)
        assertEquals(85, dash.quotaPools[0].fiveHourPct)
        assertEquals(72, dash.quotaPools[1].weeklyPct)
        assertEquals(1, dash.quotaDetails.size)
        assertEquals("Gemini 4 Neon", dash.quotaDetails[0].displayName)
        assertEquals(1, dash.models.size)
        assertEquals("高", dash.models[0].tier)
        assertEquals(listOf(0, 1, 0, 2, 0, 0, 3), dash.heatmap26w[0])
        assertEquals(29, dash.stats.sessionCount)
        assertEquals(1172, dash.stats.modelCalls)
        assertEquals(218_000_000L, dash.stats.totalTokens)
        assertEquals(3, dash.stats.activeDays)
        assertEquals(93, dash.stats.cacheHitPct)
        assertEquals(2177, dash.stats.hpBooks)
    }

    @Test
    fun `SessionDto handles v1 backward compatibility and v2 desktop read_only fields`() {
        val v1Raw = """
            {
              "session_id": "ses_legacy",
              "workspace_id": "ws_1",
              "title": "Legacy Chat",
              "model": "pro",
              "run_state": "idle",
              "last_seq": 5,
              "pending_approvals": 0
            }
        """.trimIndent()
        val legacy = json.decodeFromString(SessionDto.serializer(), v1Raw)
        assertEquals(SessionSource.AGY, legacy.source)
        assertFalse(legacy.readOnly)

        val desktopRaw = """
            {
              "session_id": "ses_desk",
              "workspace_id": "ws_1",
              "title": "Desktop Mirror",
              "model": "gemini-4-neon-high",
              "run_state": "idle",
              "last_seq": 12,
              "pending_approvals": 0,
              "source": "desktop",
              "read_only": true
            }
        """.trimIndent()
        val desktop = json.decodeFromString(SessionDto.serializer(), desktopRaw)
        assertEquals(SessionSource.DESKTOP, desktop.source)
        assertTrue(desktop.readOnly)
    }

    @Test
    fun `Dashboard token formatter formats Chinese units accurately`() {
        assertEquals("2.18 亿", com.agyremote.app.ui.components.formatTokensZh(218_000_000L))
        assertEquals("12.5 万", com.agyremote.app.ui.components.formatTokensZh(125_000L))
        assertEquals("9,500", com.agyremote.app.ui.components.formatTokensZh(9_500L))
    }
}
