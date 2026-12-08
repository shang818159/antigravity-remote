package com.agyremote.app.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.core.storage.ReaderFontScale
import com.agyremote.app.data.dto.BlockType
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionSource
import com.agyremote.app.data.repository.ErrorBannerItem
import com.agyremote.app.data.repository.PendingApprovalItem
import com.agyremote.app.data.repository.StreamBlockItem
import com.agyremote.app.data.repository.ToolCallItem
import com.agyremote.app.data.repository.UserMessageItem
import com.agyremote.app.ui.components.AgyCard
import com.agyremote.app.ui.components.AgyStatusPill
import com.agyremote.app.ui.components.MarkdownParser
import com.agyremote.app.ui.components.MarkdownText
import com.agyremote.app.ui.components.formatRunStateZh
import com.agyremote.app.ui.components.formatSourceZh
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyAmberBg
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyCanvas
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyEmerald
import com.agyremote.app.ui.theme.AgyEmeraldBg
import com.agyremote.app.ui.theme.AgyInnerCardBg
import com.agyremote.app.ui.theme.AgyPillBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimaryDisabled
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyShadowTint
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.AgyTextTertiary
import com.agyremote.app.ui.theme.CodeTextStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    sessionId: String,
    workspaceId: String,
    onBack: () -> Unit,
    onOpenDiff: (workspaceId: String) -> Unit,
    onSwitchToSession: (sessionId: String, workspaceId: String) -> Unit = { _, _ -> },
    viewModel: ChatViewModel = hiltViewModel()
) {
    LaunchedEffect(sessionId, workspaceId) {
        viewModel.bindSession(sessionId, workspaceId)
    }

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val density = LocalDensity.current
    val uriHandler = LocalUriHandler.current

    var showFontMenu by remember { mutableStateOf(false) }
    var hasInitialScrolled by rememberSaveable(sessionId) { mutableStateOf(false) }
    var initialSyncSettled by rememberSaveable(sessionId) { mutableStateOf(false) }
    var stickToBottom by remember(sessionId) { mutableStateOf(true) }
    var isProgrammaticScroll by remember(sessionId) { mutableStateOf(false) }

    val showToast: (String) -> Unit = remember(coroutineScope, snackbarHostState) {
        { message ->
            coroutineScope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = message,
                    duration = SnackbarDuration.Short
                )
            }
        }
    }

    val handleLinkClick: (String, String) -> Unit = remember(uriHandler, clipboard, showToast) {
        { _, url ->
            if (url.startsWith("https://", ignoreCase = true) ||
                url.startsWith("http://", ignoreCase = true)
            ) {
                val opened = runCatching { uriHandler.openUri(url) }.isSuccess
                if (!opened) {
                    clipboard.setText(AnnotatedString(url))
                    showToast("已复制链接")
                }
            } else {
                clipboard.setText(AnnotatedString(MarkdownParser.cleanUrlForCopy(url)))
                showToast("已复制路径")
            }
        }
    }

    val nearBottomThresholdPx = remember(density) { with(density) { 48.dp.roundToPx() } }

    // Bottom anchor sits at index == state.items.size (totalItemsCount - 1).
    // User is considered "near bottom" when the bottom anchor is visible OR the last real
    // message's bottom edge is within a small threshold of the viewport bottom.
    val isNearBottom by remember(listState, nearBottomThresholdPx) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val total = layoutInfo.totalItemsCount
            if (total <= 1) {
                true
            } else {
                val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
                if (lastVisible.index >= total - 1) {
                    true
                } else if (lastVisible.index == total - 2) {
                    val itemBottom = lastVisible.offset + lastVisible.size
                    val viewportBottom = layoutInfo.viewportEndOffset
                    (itemBottom - viewportBottom) <= nearBottomThresholdPx
                } else {
                    false
                }
            }
        }
    }

    val lastItemSignature = state.items.lastOrNull()?.let { item ->
        when (item) {
            is StreamBlockItem -> "${item.stableId}:${item.content.length}:${item.isStreaming}"
            is ToolCallItem -> "${item.stableId}:${item.status}:${item.outputPreview.length}"
            else -> item.stableId
        }
    }

    val isBoundToSession = state.sessionId == sessionId
    val itemCount = state.items.size
    val bottomAnchorIndex = itemCount // index of "__bottom_anchor__" item (totalItemsCount - 1)

    suspend fun snapToBottom(anchorIndex: Int) {
        if (anchorIndex <= 0) return
        isProgrammaticScroll = true
        try {
            listState.scrollToItem(anchorIndex)
            // After layout settles (e.g., first composition of tall Markdown items),
            // verify the bottom anchor is actually in view and re-snap once if needed.
            withFrameNanos { }
            val currentTotal = listState.layoutInfo.totalItemsCount
            val lastVisibleIdx = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            if (currentTotal > 1 && lastVisibleIdx < currentTotal - 1) {
                listState.scrollToItem(currentTotal - 1)
            }
        } finally {
            isProgrammaticScroll = false
        }
    }

    // Track manual user scroll so reading earlier history is never yanked, while preserving
    // stickToBottom=true across layout shifts (new tall replies or IME keyboard opening).
    LaunchedEffect(listState, sessionId) {
        snapshotFlow {
            Triple(
                listState.isScrollInProgress,
                isNearBottom,
                listState.layoutInfo.totalItemsCount
            )
        }.collect { (scrolling, nearBottom, total) ->
            if (total > 1) {
                if (scrolling && !isProgrammaticScroll) {
                    stickToBottom = nearBottom
                } else if (!scrolling && nearBottom) {
                    stickToBottom = true
                }
            }
        }
    }

    // 1. Initial open & initial WS/REST replay: jump immediately (non-animated) to the bottom
    // anchor so any conversation (including long histories or tall final Markdown replies,
    // cold open or warm re-open) lands at the very bottom immediately.
    LaunchedEffect(sessionId, isBoundToSession, itemCount, state.isSyncing, state.syncVersion) {
        if (!isBoundToSession || itemCount == 0) return@LaunchedEffect

        val shouldSnapInitial = !hasInitialScrolled || (!initialSyncSettled && stickToBottom)
        if (shouldSnapInitial) {
            snapToBottom(bottomAnchorIndex)
            hasInitialScrolled = true
            if (!state.isSyncing && state.syncVersion > 0) {
                initialSyncSettled = true
            }
        } else if (!initialSyncSettled && !state.isSyncing && state.syncVersion > 0) {
            initialSyncSettled = true
        }
    }

    // 2. Auto-scroll when the user just sent a prompt.
    LaunchedEffect(state.userSentTrigger) {
        if (state.userSentTrigger > 0 && itemCount > 0) {
            stickToBottom = true
            isProgrammaticScroll = true
            try {
                listState.animateScrollToItem(bottomAnchorIndex)
            } finally {
                isProgrammaticScroll = false
            }
        }
    }

    // 3. Smart auto-scroll for incoming messages / live streaming tokens while reading:
    // ONLY follow when the user is already near the bottom and not manually scrolling.
    LaunchedEffect(itemCount, lastItemSignature) {
        if (initialSyncSettled &&
            hasInitialScrolled &&
            stickToBottom &&
            !listState.isScrollInProgress &&
            itemCount > 0
        ) {
            isProgrammaticScroll = true
            try {
                listState.animateScrollToItem(bottomAnchorIndex)
            } finally {
                isProgrammaticScroll = false
            }
        }
    }

    // 4. Keep the latest message visible above the IME keyboard when it opens while near bottom.
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    var previousImeBottomPx by remember(sessionId) { mutableIntStateOf(0) }
    LaunchedEffect(imeBottomPx) {
        val imeGrowing = imeBottomPx > previousImeBottomPx
        previousImeBottomPx = imeBottomPx
        if (imeGrowing && hasInitialScrolled && stickToBottom && itemCount > 0) {
            snapToBottom(bottomAnchorIndex)
        }
    }

    val isDesktopTwoWay = state.source.equals(SessionSource.DESKTOP, ignoreCase = true) && !state.isReadOnly
    val fontScale = state.readerFontScale.scale

    Scaffold(
        containerColor = AgyCanvas,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = Color(0xFF1E293B),
                    contentColor = Color.White,
                    shape = CircleShape,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
                )
            }
        },
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = AgyCardBg,
                        titleContentColor = AgyTextPrimary
                    ),
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = AgyTextPrimary
                            )
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = state.title,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val connText = when (state.connectionState) {
                                WsConnectionState.Connected -> {
                                    when {
                                        isDesktopTwoWay && state.runState == RunState.IDLE ->
                                            "桌面端 · 双向同步"
                                        isDesktopTwoWay ->
                                            "桌面端 · 双向同步 · ${formatRunStateZh(state.runState)}"
                                        else -> {
                                            val roSuffix = if (state.isReadOnly) " · 只读" else ""
                                            "${formatSourceZh(state.source)} · ${formatRunStateZh(state.runState)}$roSuffix"
                                        }
                                    }
                                }
                                WsConnectionState.Connecting -> "正在连接..."
                                is WsConnectionState.Reconnecting -> "正在重连..."
                                WsConnectionState.Disconnected -> "离线"
                            }
                            Text(
                                text = connText,
                                fontSize = 12.sp,
                                color = if (isDesktopTwoWay && state.connectionState == WsConnectionState.Connected) {
                                    AgyPrimary
                                } else {
                                    AgyTextSecondary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        // Quick "Aa" reading font size switcher
                        Box {
                            val isCustomScale = state.readerFontScale != ReaderFontScale.STANDARD
                            Surface(
                                shape = CircleShape,
                                color = if (isCustomScale) AgyPrimarySoft else AgyPillBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (isCustomScale) AgyPrimary.copy(alpha = 0.35f) else AgyBorder
                                ),
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .clip(CircleShape)
                                    .semantics { contentDescription = "调整阅读字号" }
                                    .clickable { showFontMenu = true }
                            ) {
                                Text(
                                    text = "Aa",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isCustomScale) AgyPrimary else AgyTextPrimary,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }

                            DropdownMenu(
                                expanded = showFontMenu,
                                onDismissRequest = { showFontMenu = false },
                                containerColor = AgyCardBg
                            ) {
                                ReaderFontScale.entries.forEach { option ->
                                    val selected = option == state.readerFontScale
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = "${option.labelZh}（${option.percentLabel}）",
                                                    fontSize = 14.sp,
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                    color = if (selected) AgyPrimary else AgyTextPrimary
                                                )
                                            }
                                        },
                                        trailingIcon = if (selected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = AgyPrimary,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            viewModel.setReaderFontScale(option)
                                            showFontMenu = false
                                        }
                                    )
                                }
                            }
                        }

                        if (state.isBusy && !state.isReadOnly) {
                            IconButton(onClick = viewModel::cancelRun) {
                                Icon(
                                    imageVector = Icons.Rounded.Cancel,
                                    contentDescription = "停止运行",
                                    tint = AgyRose
                                )
                            }
                        }
                        if (state.workspaceId.isNotBlank()) {
                            IconButton(onClick = { onOpenDiff(state.workspaceId) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Difference,
                                    contentDescription = "查看 Git Diff",
                                    tint = AgyTextPrimary
                                )
                            }
                        }
                    }
                )
                HorizontalDivider(color = AgyBorder)
            }
        },
        bottomBar = {
            // Preserves V1 navigationBars.union(ime) inset fix so gesture bar & keyboard never overlap.
            Surface(
                color = AgyCardBg,
                shadowElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                ) {
                    state.pendingApprovals.firstOrNull()?.let { approval ->
                        ApprovalActionBar(
                            approval = approval,
                            pendingCount = state.pendingApprovals.size,
                            onAllowOnce = { viewModel.allowApprovalOnce(approval.approvalId) },
                            onDeny = { viewModel.denyApproval(approval.approvalId) }
                        )
                    }

                    HorizontalDivider(color = AgyBorder)

                    if (state.isReadOnly) {
                        ReadOnlyDesktopBanner(
                            hasWorkspace = state.workspaceId.isNotBlank(),
                            isCreating = state.isCreatingWritable,
                            onStartNewChat = {
                                viewModel.startNewSessionInWorkspace(onSwitchToSession)
                            }
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = state.promptInput,
                                onValueChange = viewModel::onPromptChange,
                                placeholder = {
                                    Text(
                                        text = when {
                                            state.isBusy -> "智能体运行中…可点击右侧停止"
                                            isDesktopTwoWay -> "发送到桌面端 Antigravity..."
                                            else -> "输入指令发送给 Antigravity..."
                                        },
                                        color = AgyTextTertiary,
                                        fontSize = 14.sp
                                    )
                                },
                                enabled = !state.isBusy,
                                maxLines = 4,
                                shape = RoundedCornerShape(18.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = AgyInnerCardBg,
                                    unfocusedContainerColor = AgyInnerCardBg,
                                    focusedBorderColor = AgyPrimary,
                                    unfocusedBorderColor = AgyBorder
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            if (state.isBusy) {
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(AgyRose)
                                        .clickable(onClick = viewModel::cancelRun),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Stop,
                                        contentDescription = "停止运行",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            } else {
                                val canSend = state.promptInput.isNotBlank()
                                Box(
                                    modifier = Modifier
                                        .size(42.dp)
                                        .clip(CircleShape)
                                        .background(if (canSend) AgyPrimary else AgyPrimaryDisabled)
                                        .clickable(enabled = canSend, onClick = viewModel::sendPrompt),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowUpward,
                                        contentDescription = "发送指令",
                                        tint = Color.White,
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            state.errorMessage?.let { err ->
                Surface(
                    color = AgyRoseBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.dismissError() }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = err,
                            color = AgyRose,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭错误提示",
                            tint = AgyRose,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (state.items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when {
                            state.isReadOnly -> "该桌面端会话暂无可展示的历史记录。"
                            isDesktopTwoWay -> "已与桌面端 Antigravity 双向同步，发送指令即可直接续聊。"
                            else -> "输入编程任务指令，立即开始 Antigravity 远程协作。"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = AgyTextSecondary
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(state.items, key = { it.stableId }) { item ->
                            when (item) {
                                is UserMessageItem -> UserMessageBubble(
                                    item = item,
                                    fontScale = fontScale
                                )

                                is StreamBlockItem -> {
                                    if (item.type == BlockType.THOUGHT) {
                                        CollapsibleThoughtCard(
                                            item = item,
                                            fontScale = fontScale,
                                            onCopy = { text ->
                                                clipboard.setText(AnnotatedString(text))
                                                showToast("已复制")
                                            },
                                            onLinkClick = handleLinkClick
                                        )
                                    } else {
                                        AssistantTextBlock(
                                            item = item,
                                            fontScale = fontScale,
                                            onCopy = { text ->
                                                clipboard.setText(AnnotatedString(text))
                                                showToast("已复制")
                                            },
                                            onLinkClick = handleLinkClick
                                        )
                                    }
                                }

                                is ToolCallItem -> CollapsibleToolCallCard(
                                    item = item,
                                    fontScale = fontScale,
                                    onCopy = { text ->
                                        clipboard.setText(AnnotatedString(text))
                                        showToast("已复制")
                                    }
                                )

                                is ErrorBannerItem -> ErrorTimelineCard(item)
                            }
                        }

                        // Tiny bottom anchor at index == state.items.size (totalItemsCount - 1)
                        // Guarantees landing at the very bottom even for tall final Markdown replies.
                        item(key = "__bottom_anchor__") {
                            Spacer(modifier = Modifier.height(1.dp))
                        }
                    }

                    // Floating "↓ 回到底部" pill shown whenever scrolled up away from bottom
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !isNearBottom && state.items.isNotEmpty(),
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = AgyCardBg,
                            border = BorderStroke(1.dp, AgyBorder),
                            modifier = Modifier
                                .shadow(
                                    elevation = 8.dp,
                                    shape = CircleShape,
                                    ambientColor = AgyShadowTint,
                                    spotColor = AgyShadowTint
                                )
                                .clip(CircleShape)
                                .clickable {
                                    stickToBottom = true
                                    coroutineScope.launch {
                                        isProgrammaticScroll = true
                                        try {
                                            listState.animateScrollToItem(bottomAnchorIndex)
                                        } finally {
                                            isProgrammaticScroll = false
                                        }
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDownward,
                                    contentDescription = null,
                                    tint = AgyPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "回到底部",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AgyPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadOnlyDesktopBanner(
    hasWorkspace: Boolean,
    isCreating: Boolean,
    onStartNewChat: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(AgyInnerCardBg)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Lock,
            contentDescription = null,
            tint = AgyTextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "桌面端同步记录（只读查看）",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = AgyTextSecondary,
            modifier = Modifier.weight(1f)
        )
        if (hasWorkspace) {
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onStartNewChat,
                enabled = !isCreating,
                colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                if (isCreating) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.AddComment,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("新建对话", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun UserMessageBubble(
    item: UserMessageItem,
    fontScale: Float
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            color = AgyPrimary,
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 20.dp,
                bottomStart = 20.dp,
                bottomEnd = 6.dp
            ),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            SelectionContainer {
                Text(
                    text = item.text,
                    color = Color.White,
                    style = TextStyle(
                        fontSize = (15f * fontScale).sp,
                        lineHeight = (15f * 1.48f * fontScale).sp,
                        fontWeight = FontWeight.Normal
                    ),
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    }
}

@Composable
private fun AssistantTextBlock(
    item: StreamBlockItem,
    fontScale: Float,
    onCopy: (String) -> Unit,
    onLinkClick: (label: String, url: String) -> Unit
) {
    var copied by remember(item.blockId) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    AgyCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp,
        elevation = 1.dp,
        containerColor = AgyCardBg,
        borderColor = AgyBorder
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            DisableSelection {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(AgyPrimary, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (item.isStreaming) "Antigravity · 生成中" else "Antigravity",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AgyTextSecondary
                        )
                    }

                    if (item.content.isNotBlank()) {
                        Surface(
                            shape = CircleShape,
                            color = if (copied) AgyEmeraldBg else AgyPillBg,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable {
                                    onCopy(item.content)
                                    copied = true
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                                    contentDescription = "复制回复",
                                    tint = if (copied) AgyEmerald else AgyTextSecondary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (copied) "已复制" else "复制",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (copied) AgyEmerald else AgyTextSecondary
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            SelectionContainer {
                MarkdownText(
                    markdown = item.content,
                    fontScale = fontScale,
                    isStreaming = item.isStreaming,
                    onCopyCode = onCopy,
                    onLinkClick = onLinkClick
                )
            }
        }
    }
}

@Composable
private fun CollapsibleThoughtCard(
    item: StreamBlockItem,
    fontScale: Float,
    onCopy: (String) -> Unit,
    onLinkClick: (label: String, url: String) -> Unit
) {
    var expanded by rememberSaveable(item.blockId) { mutableStateOf(false) }

    AgyCard(
        containerColor = AgyInnerCardBg,
        cornerRadius = 14.dp,
        elevation = 0.dp,
        borderColor = AgyBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 40.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.Psychology,
                    contentDescription = null,
                    tint = AgyPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = if (item.isStreaming) "正在思考..." else "思考过程 · ${item.offset} 字",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (item.isStreaming) {
                    AgyStatusPill(
                        text = "运行中",
                        containerColor = AgyPrimarySoft,
                        contentColor = AgyPrimary
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                } else {
                    AgyStatusPill(
                        text = "完成",
                        containerColor = AgyPillBg,
                        contentColor = AgyTextSecondary
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = "展开或收起思考过程",
                    tint = AgyTextTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(top = 8.dp)) {
                    HorizontalDivider(color = AgyBorder)
                    Spacer(modifier = Modifier.height(8.dp))
                    SelectionContainer {
                        MarkdownText(
                            markdown = item.content.ifBlank { "..." },
                            fontScale = fontScale * 0.92f,
                            isStreaming = item.isStreaming,
                            baseTextColor = AgyTextSecondary,
                            onCopyCode = onCopy,
                            onLinkClick = onLinkClick
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CollapsibleToolCallCard(
    item: ToolCallItem,
    fontScale: Float,
    onCopy: (String) -> Unit
) {
    var expanded by rememberSaveable(item.callId) { mutableStateOf(false) }
    val (badgeBg, badgeFg, statusLabel) = when (item.status) {
        "ok" -> Triple(AgyEmeraldBg, AgyEmerald, "完成")
        "running" -> Triple(AgyPrimarySoft, AgyPrimary, "运行中")
        "denied" -> Triple(AgyAmberBg, AgyAmber, "已拒绝")
        else -> Triple(AgyRoseBg, AgyRose, "异常")
    }

    AgyCard(
        containerColor = AgyCardBg,
        cornerRadius = 14.dp,
        elevation = 0.dp,
        borderColor = AgyBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 40.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.Build,
                    contentDescription = null,
                    tint = badgeFg,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = item.tool,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(6.dp))
                AgyStatusPill(
                    text = statusLabel,
                    containerColor = badgeBg,
                    contentColor = badgeFg
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = "展开工具详情",
                    tint = AgyTextTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 10.dp)
                ) {
                    HorizontalDivider(color = AgyBorder)

                    if (item.argsPreview.isNotBlank()) {
                        ToolPayloadBox(
                            label = if (item.argsTruncated) {
                                "参数（已截断，共 ${item.argsTotalBytes} 字节）"
                            } else {
                                "参数"
                            },
                            payload = item.argsPreview,
                            fontScale = fontScale,
                            onCopy = { onCopy(item.argsPreview) }
                        )
                    }

                    if (item.outputPreview.isNotBlank()) {
                        ToolPayloadBox(
                            label = if (item.outputTruncated) {
                                "输出（已截断，共 ${item.outputTotalBytes} 字节）"
                            } else {
                                "输出"
                            },
                            payload = item.outputPreview,
                            fontScale = fontScale,
                            onCopy = { onCopy(item.outputPreview) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolPayloadBox(
    label: String,
    payload: String,
    fontScale: Float,
    onCopy: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = AgyTextSecondary
            )
            Surface(
                shape = CircleShape,
                color = AgyPillBg,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onCopy)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制",
                        tint = AgyTextSecondary,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = "复制",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = AgyTextSecondary
                    )
                }
            }
        }
        Surface(
            color = AgyInnerCardBg,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, AgyBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp)
            ) {
                SelectionContainer {
                    Text(
                        text = payload,
                        style = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = (12f * fontScale).sp,
                            lineHeight = (18f * fontScale).sp,
                            color = AgyTextPrimary
                        ),
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorTimelineCard(item: ErrorBannerItem) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AgyRoseBg,
        border = BorderStroke(1.dp, AgyRose.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = AgyRose
            )
            Spacer(modifier = Modifier.width(8.dp))
            SelectionContainer {
                Text(
                    text = "[${item.code}] ${item.message}",
                    color = AgyRose,
                    fontSize = 13.sp
                )
            }
        }
    }
}

/**
 * Sticky V1 tool approval bar: strictly supports single-use `仅本次允许` or `拒绝`
 * (no `scope: "session"` option).
 */
@Composable
private fun ApprovalActionBar(
    approval: PendingApprovalItem,
    pendingCount: Int,
    onAllowOnce: () -> Unit,
    onDeny: () -> Unit
) {
    Surface(
        color = AgyAmberBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = AgyAmber,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "审批工具：${approval.tool}（${riskLabelZh(approval.risk)}）" +
                        if (pendingCount > 1) " · 第 1 / $pendingCount 项" else "",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF92400E)
                )
            }

            if (approval.summary.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = approval.summary,
                    fontSize = 13.sp,
                    color = Color(0xFF92400E)
                )
            }

            if (approval.argsPreview.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    color = AgyCardBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AgyAmber.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = approval.argsPreview.take(400),
                        style = CodeTextStyle,
                        color = AgyTextPrimary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onDeny,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, AgyAmber.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF92400E)
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("拒绝", fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = onAllowOnce,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("仅本次允许", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private fun riskLabelZh(risk: String): String = when (risk.lowercase()) {
    "high" -> "高风险"
    "medium" -> "中风险"
    "low" -> "低风险"
    else -> risk.uppercase()
}
