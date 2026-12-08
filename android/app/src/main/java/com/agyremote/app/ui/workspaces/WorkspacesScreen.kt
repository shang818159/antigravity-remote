package com.agyremote.app.ui.workspaces

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionDto
import com.agyremote.app.data.dto.SessionSource
import com.agyremote.app.data.dto.WorkspaceDto
import com.agyremote.app.ui.components.AgyCard
import com.agyremote.app.ui.components.AgyStatusPill
import com.agyremote.app.ui.components.connectionStateZh
import com.agyremote.app.ui.components.formatRunStateZh
import com.agyremote.app.ui.components.formatSourceZh
import com.agyremote.app.ui.components.runStateColors
import com.agyremote.app.ui.components.sourceBadgeColors
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyAmberBg
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyInnerCardBg
import com.agyremote.app.ui.theme.AgyPillBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyShadowTint
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.AgyTextTertiary

@Composable
fun WorkspacesScreen(
    onOpenSession: (sessionId: String, workspaceId: String) -> Unit,
    onOpenDiff: (workspaceId: String) -> Unit,
    viewModel: WorkspacesViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val workspaceNameById = remember(state.workspaces) {
        state.workspaces.associate { it.id to it.name }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "会话",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = AgyTextPrimary
                    )
                    Text(
                        text = connectionStateZh(state.connectionState),
                        fontSize = 12.sp,
                        color = AgyTextSecondary
                    )
                }

                val diffTargetWs = state.defaultWorkspaceId
                if (diffTargetWs != null) {
                    CircularIconAction(
                        icon = Icons.Rounded.Difference,
                        contentDescription = "查看 Git 变更",
                        onClick = { onOpenDiff(diffTargetWs) }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }

                CircularIconAction(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "刷新会话",
                    isLoading = state.isLoading,
                    onClick = viewModel::refresh
                )
            }

            state.errorMessage?.let { error ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AgyRoseBg,
                    border = BorderStroke(1.dp, AgyRose.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clickable { viewModel.dismissError() }
                ) {
                    Text(
                        text = error,
                        color = AgyRose,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }

            if (state.pendingApprovalCount > 0) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AgyAmberBg,
                    border = BorderStroke(1.dp, AgyAmber.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = AgyAmber,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "当前有 ${state.pendingApprovalCount} 项工具调用待审批，已置顶显示",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF92400E)
                        )
                    }
                }
            }

            if (state.workspaces.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "ws_all") {
                        WorkspaceFilterPill(
                            label = "全部项目",
                            selected = state.filterWorkspaceId == null,
                            onClick = { viewModel.selectWorkspaceFilter(null) }
                        )
                    }
                    items(state.workspaces, key = { it.id }) { ws ->
                        val branchPart = ws.gitBranch?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                        WorkspaceFilterPill(
                            label = "${ws.name}$branchPart",
                            selected = ws.id == state.filterWorkspaceId,
                            onClick = { viewModel.selectWorkspaceFilter(ws.id) }
                        )
                    }
                }
            }

            if (state.sessions.isEmpty() && !state.isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 32.dp)
                        .padding(bottom = 120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AgyCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = if (state.workspaces.isEmpty()) {
                                    "桌面端尚未配置工作区"
                                } else {
                                    "暂无会话记录"
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyTextPrimary
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (state.workspaces.isEmpty()) {
                                    "请在 PC 端 Bridge 配置文件中添加至少一个允许访问的项目目录。"
                                } else {
                                    "点击右下角“新建会话”或在工作台直接输入任务即可开始。"
                                },
                                fontSize = 13.sp,
                                color = AgyTextSecondary
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 6.dp,
                        bottom = 156.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(state.sessions, key = { it.sessionId }) { session ->
                        SessionListCard(
                            session = session,
                            workspaceName = workspaceNameById[session.workspaceId],
                            onClick = { onOpenSession(session.sessionId, session.workspaceId) },
                            onOpenDiff = { onOpenDiff(session.workspaceId) },
                            onDelete = { viewModel.deleteSession(session.sessionId) }
                        )
                    }
                }
            }
        }

        if (state.defaultWorkspaceId != null) {
            ExtendedFloatingActionButton(
                onClick = viewModel::openCreateDialog,
                containerColor = AgyPrimary,
                contentColor = Color.White,
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 18.dp, bottom = 86.dp),
                icon = {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                },
                text = {
                    Text("新建会话", fontWeight = FontWeight.SemiBold)
                }
            )
        }
    }

    if (state.showCreateDialog) {
        CreateSessionDialog(
            workspaces = state.workspaces,
            initialWorkspaceId = state.defaultWorkspaceId,
            initialModel = state.defaultModelId,
            onDismiss = viewModel::dismissCreateDialog,
            onCreate = { title, model, wsId ->
                viewModel.createSession(title, model, wsId) { created ->
                    onOpenSession(created.sessionId, created.workspaceId)
                }
            }
        )
    }
}

@Composable
private fun CircularIconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    isLoading: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .size(38.dp)
            .shadow(
                elevation = 3.dp,
                shape = CircleShape,
                ambientColor = AgyShadowTint,
                spotColor = AgyShadowTint
            )
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = AgyCardBg,
        border = BorderStroke(1.dp, AgyBorder)
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = AgyPrimary
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = AgyTextPrimary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
private fun WorkspaceFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = if (selected) AgyPrimary else AgyCardBg,
        border = BorderStroke(1.dp, if (selected) AgyPrimary else AgyBorder)
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) Color.White else AgyTextPrimary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun SessionListCard(
    session: SessionDto,
    workspaceName: String?,
    onClick: () -> Unit,
    onOpenDiff: () -> Unit,
    onDelete: () -> Unit
) {
    val needsApproval = session.pendingApprovals > 0 || session.runState == RunState.WAITING_APPROVAL
    val borderColor = if (needsApproval) AgyAmber.copy(alpha = 0.55f) else AgyBorder
    val (runBg, runFg) = runStateColors(session.runState)
    val (srcBg, srcFg) = sourceBadgeColors(session.source)
    val isDesktop = session.source.equals(SessionSource.DESKTOP, ignoreCase = true)

    AgyCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        cornerRadius = 20.dp,
        borderColor = borderColor
    ) {
        Column(modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = session.title.ifBlank { "未命名会话" },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (session.workspaceId.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onOpenDiff),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Difference,
                            contentDescription = "查看 Git Diff",
                            tint = AgyTextSecondary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }

                if (session.readOnly) {
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = "只读记录",
                        tint = AgyTextTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                } else if (!isDesktop) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDelete),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "删除会话",
                            tint = AgyTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(9.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isDesktop) {
                    if (session.readOnly) {
                        AgyStatusPill(
                            text = "桌面端 · 只读",
                            containerColor = AgyPillBg,
                            contentColor = AgyTextSecondary
                        )
                    } else {
                        AgyStatusPill(
                            text = "桌面端 · 双向",
                            containerColor = AgyPrimarySoft,
                            contentColor = AgyPrimary
                        )
                    }
                } else {
                    AgyStatusPill(
                        text = formatSourceZh(session.source),
                        containerColor = srcBg,
                        contentColor = srcFg
                    )
                }

                AgyStatusPill(
                    text = formatRunStateZh(session.runState),
                    containerColor = runBg,
                    contentColor = runFg,
                    dotColor = runFg
                )

                if (!isDesktop && session.readOnly) {
                    AgyStatusPill(
                        text = "只读",
                        containerColor = AgyPillBg,
                        contentColor = AgyTextSecondary
                    )
                }

                if (session.pendingApprovals > 0) {
                    AgyStatusPill(
                        text = "${session.pendingApprovals} 待审批",
                        containerColor = AgyAmberBg,
                        contentColor = AgyAmber
                    )
                }
            }

            val metaParts = buildList {
                workspaceName?.takeIf { it.isNotBlank() }?.let { add(it) }
                session.model.takeIf { it.isNotBlank() }?.let { add(it) }
                session.updatedAt.takeIf { it.length >= 16 }?.let {
                    add(it.substring(5, 16).replace('T', ' '))
                }
            }
            if (metaParts.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = metaParts.joinToString(" · "),
                    fontSize = 11.sp,
                    color = AgyTextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CreateSessionDialog(
    workspaces: List<WorkspaceDto>,
    initialWorkspaceId: String?,
    initialModel: String,
    onDismiss: () -> Unit,
    onCreate: (title: String, model: String, workspaceId: String?) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(initialModel.ifBlank { "pro" }) }
    var selectedWsId by remember { mutableStateOf(initialWorkspaceId ?: workspaces.firstOrNull()?.id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AgyCardBg,
        title = {
            Text(
                text = "新建智能体会话",
                fontWeight = FontWeight.Bold,
                color = AgyTextPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (workspaces.size > 1) {
                    Text(
                        text = "目标项目",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = AgyTextSecondary
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(workspaces, key = { it.id }) { ws ->
                            val active = ws.id == selectedWsId
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (active) AgyPrimarySoft else AgyInnerCardBg)
                                    .border(
                                        1.dp,
                                        if (active) AgyPrimary else AgyBorder,
                                        CircleShape
                                    )
                                    .clickable { selectedWsId = ws.id }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = ws.name,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (active) AgyPrimary else AgyTextPrimary
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("会话标题（可选）") },
                    placeholder = { Text("例如：修复登录鉴权问题") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("模型") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(title, model, selectedWsId) },
                colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                shape = CircleShape
            ) {
                Text("创建")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = AgyTextSecondary)
            }
        }
    )
}
