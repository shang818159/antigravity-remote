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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Terminal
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
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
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
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionSource
import com.agyremote.app.data.repository.ErrorBannerItem
import com.agyremote.app.data.repository.PendingApprovalItem
import com.agyremote.app.data.repository.StreamBlockItem
import com.agyremote.app.data.repository.ToolCallItem
import com.agyremote.app.data.repository.UserMessageItem
import com.agyremote.app.ui.components.AgyStatusPill
import com.agyremote.app.ui.components.AntigravityLogoBadge
import com.agyremote.app.ui.components.MarkdownParser
import com.agyremote.app.ui.components.MarkdownText
import com.agyremote.app.ui.components.formatRunStateZh
import com.agyremote.app.ui.components.formatSourceZh
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyAmberBg
import com.agyremote.app.ui.theme.AgyAmberText
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyBorderStrong
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyEmerald
import com.agyremote.app.ui.theme.AgyEmeraldText
import com.agyremote.app.ui.theme.AgyInnerCardBg
import com.agyremote.app.ui.theme.AgyPillBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimaryDark
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyRoseText
import com.agyremote.app.ui.theme.AgyShadowTint
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.AgyTextTertiary
import com.agyremote.app.ui.theme.CodeTextStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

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
    val displayEntries = remember(state.items) { ChatTimelineGrouper.group(state.items) }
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

    // Bottom anchor sits at index == displayEntries.size (totalItemsCount - 1).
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

    // Track underlying state.items updates (not only displayEntries size) so streaming steps
    // appended inside an existing ExecutionGroup also keep auto-scroll engaged.
    val lastItemSignature = "${state.items.size}:" + (state.items.lastOrNull()?.let { item ->
        when (item) {
            is StreamBlockItem -> "${item.stableId}:${item.content.length}:${item.isStreaming}"
            is ToolCallItem -> "${item.stableId}:${item.status}:${item.outputPreview.length}"
            else -> item.stableId
        }
    } ?: "empty")

    val isBoundToSession = state.sessionId == sessionId
    val displayCount = displayEntries.size
    val bottomAnchorIndex = displayCount

    suspend fun snapToBottom(anchorIndex: Int) {
        if (anchorIndex <= 0) return
        isProgrammaticScroll = true
        try {
            listState.scrollToItem(anchorIndex)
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

    // 1. Initial open & initial WS/REST replay: jump immediately to the bottom anchor.
    LaunchedEffect(sessionId, isBoundToSession, displayCount, state.isSyncing, state.syncVersion) {
        if (!isBoundToSession || displayCount == 0) return@LaunchedEffect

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
        if (state.userSentTrigger > 0 && displayCount > 0) {
            stickToBottom = true
            isProgrammaticScroll = true
            try {
                listState.animateScrollToItem(bottomAnchorIndex)
            } finally {
                isProgrammaticScroll = false
            }
        }
    }

    // 3. Smart auto-scroll for incoming messages / live streaming tokens & tool steps.
    LaunchedEffect(displayCount, lastItemSignature) {
        if (initialSyncSettled &&
            hasInitialScrolled &&
            stickToBottom &&
            !listState.isScrollInProgress &&
            displayCount > 0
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
        if (imeGrowing && hasInitialScrolled && stickToBottom && displayCount > 0) {
            snapToBottom(bottomAnchorIndex)
        }
    }

    val isDesktopTwoWay = state.source.equals(SessionSource.DESKTOP, ignoreCase = true) && !state.isReadOnly
    val fontScale = state.readerFontScale.scale

    Scaffold(
        containerColor = AgyCardBg,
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
                                lineHeight = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val (statusDotColor, connText) = resolveHeaderStatus(
                                connectionState = state.connectionState,
                                runState = state.runState,
                                source = state.source,
                                isDesktopTwoWay = isDesktopTwoWay,
                                isReadOnly = state.isReadOnly
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .background(statusDotColor, CircleShape)
                                )
                                Text(
                                    text = connText,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = AgyTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        Box(
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val isCustomScale = state.readerFontScale != ReaderFontScale.STANDARD
                            Surface(
                                onClick = { showFontMenu = true },
                                shape = CircleShape,
                                color = if (isCustomScale) AgyPrimarySoft else AgyPillBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (isCustomScale) AgyPrimary.copy(alpha = 0.35f) else AgyBorder
                                ),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 32.dp)
                                    .semantics { contentDescription = "调整阅读字号" }
                            ) {
                                Text(
                                    text = "Aa",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isCustomScale) AgyPrimaryDark else AgyTextPrimary,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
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
                                            Text(
                                                text = "${option.labelZh}（${option.percentLabel}）",
                                                fontSize = 14.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) AgyPrimaryDark else AgyTextPrimary
                                            )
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
            // Preserves navigationBars.union(ime) inset fix so gesture bar & keyboard never overlap.
            Surface(color = AgyCardBg) {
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

                    if (state.isReadOnly) {
                        HorizontalDivider(color = AgyBorder)
                        ReadOnlyDesktopBanner(
                            hasWorkspace = state.workspaceId.isNotBlank(),
                            isCreating = state.isCreatingWritable,
                            onStartNewChat = {
                                viewModel.startNewSessionInWorkspace(onSwitchToSession)
                            }
                        )
                    } else {
                        ChatComposerBar(
                            promptInput = state.promptInput,
                            isBusy = state.isBusy,
                            isDesktopTwoWay = isDesktopTwoWay,
                            source = state.source,
                            model = state.model,
                            onPromptChange = viewModel::onPromptChange,
                            onSend = viewModel::sendPrompt,
                            onCancel = viewModel::cancelRun
                        )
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
                            .defaultMinSize(minHeight = 44.dp)
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = err,
                            color = AgyRoseText,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭错误提示",
                            tint = AgyRoseText,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (displayEntries.isEmpty()) {
                ChatEmptyState(
                    isReadOnly = state.isReadOnly,
                    isDesktopTwoWay = isDesktopTwoWay
                )
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(
                            items = displayEntries,
                            key = { _, entry -> entry.stableKey }
                        ) { index, entry ->
                            when (entry) {
                                is ChatDisplayEntry.UserMessage -> UserMessageBubble(
                                    item = entry.item,
                                    fontScale = fontScale,
                                    modifier = if (index > 0) Modifier.padding(top = 6.dp) else Modifier
                                )

                                is ChatDisplayEntry.AssistantText -> AssistantTextBlock(
                                    item = entry.item,
                                    fontScale = fontScale,
                                    onCopy = { text ->
                                        clipboard.setText(AnnotatedString(text))
                                        showToast("已复制")
                                    },
                                    onLinkClick = handleLinkClick
                                )

                                is ChatDisplayEntry.ExecutionGroup -> ExecutionGroupBlock(
                                    group = entry,
                                    fontScale = fontScale,
                                    onCopy = { text ->
                                        clipboard.setText(AnnotatedString(text))
                                        showToast("已复制")
                                    },
                                    onLinkClick = handleLinkClick
                                )

                                is ChatDisplayEntry.ErrorBanner -> ErrorTimelineCard(entry.item)
                            }
                        }

                        // Tiny bottom anchor at index == displayEntries.size (totalItemsCount - 1)
                        // Guarantees landing at the very bottom even for tall final Markdown replies.
                        item(key = "__bottom_anchor__") {
                            Spacer(modifier = Modifier.height(1.dp))
                        }
                    }

                    // Floating "↓ 回到底部" pill anchored cleanly to BottomEnd so it never occludes center prose/code
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !isNearBottom && displayEntries.isNotEmpty(),
                        enter = fadeIn() + slideInVertically { it / 2 },
                        exit = fadeOut() + slideOutVertically { it / 2 },
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 14.dp)
                    ) {
                        Surface(
                            onClick = {
                                stickToBottom = true
                                coroutineScope.launch {
                                    isProgrammaticScroll = true
                                    try {
                                        listState.animateScrollToItem(bottomAnchorIndex)
                                    } finally {
                                        isProgrammaticScroll = false
                                    }
                                }
                            },
                            shape = CircleShape,
                            color = AgyCardBg,
                            border = BorderStroke(1.dp, AgyBorderStrong),
                            modifier = Modifier.shadow(
                                elevation = 6.dp,
                                shape = CircleShape,
                                ambientColor = AgyShadowTint,
                                spotColor = AgyShadowTint
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 40.dp)
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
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
                                    color = AgyPrimaryDark
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun resolveHeaderStatus(
    connectionState: WsConnectionState,
    runState: String,
    source: String,
    isDesktopTwoWay: Boolean,
    isReadOnly: Boolean
): Pair<Color, String> = when (connectionState) {
    WsConnectionState.Connected -> {
        val dotColor = when (runState) {
            RunState.RUNNING -> AgyPrimary
            RunState.WAITING_APPROVAL -> AgyAmber
            RunState.FAILED -> AgyRose
            else -> AgyEmerald
        }
        val label = when {
            isDesktopTwoWay && runState == RunState.IDLE -> "桌面端 · 双向同步"
            isDesktopTwoWay -> "桌面端 · 双向同步 · ${formatRunStateZh(runState)}"
            else -> {
                val roSuffix = if (isReadOnly) " · 只读" else ""
                "${formatSourceZh(source)} · ${formatRunStateZh(runState)}$roSuffix"
            }
        }
        dotColor to label
    }

    WsConnectionState.Connecting -> AgyAmber to "正在连接..."
    is WsConnectionState.Reconnecting -> AgyAmber to "正在重连..."
    WsConnectionState.Disconnected -> AgyTextTertiary to "离线"
}

@Composable
private fun ChatEmptyState(
    isReadOnly: Boolean,
    isDesktopTwoWay: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        AntigravityLogoBadge(size = 44.dp)
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = when {
                isReadOnly -> "暂无历史记录"
                isDesktopTwoWay -> "桌面端已同步"
                else -> "开始协作"
            },
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = AgyTextPrimary
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = when {
                isReadOnly -> "该桌面端会话暂无可展示的对话内容。"
                isDesktopTwoWay -> "发送指令即可在电脑与手机端双向续聊。"
                else -> "输入编程任务或代码问题，随时远程推进。"
            },
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = AgyTextSecondary
        )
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
            .padding(horizontal = 16.dp, vertical = 12.dp),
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
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.defaultMinSize(minHeight = 40.dp)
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
private fun ChatComposerBar(
    promptInput: String,
    isBusy: Boolean,
    isDesktopTwoWay: Boolean,
    source: String,
    model: String,
    onPromptChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(color = AgyBorder)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = AgyInnerCardBg,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isFocused) AgyPrimary.copy(alpha = 0.55f) else AgyBorderStrong
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp)
                    ) {
                        if (promptInput.isEmpty()) {
                            Text(
                                text = when {
                                    isBusy -> "智能体运行中…可点击右下角停止"
                                    isDesktopTwoWay -> "发送到桌面端 Antigravity..."
                                    else -> "向 Antigravity 发送指令..."
                                },
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                color = AgyTextTertiary
                            )
                        }
                        BasicTextField(
                            value = promptInput,
                            onValueChange = onPromptChange,
                            enabled = !isBusy,
                            maxLines = 5,
                            textStyle = TextStyle(
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                color = AgyTextPrimary
                            ),
                            cursorBrush = SolidColor(AgyPrimary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { isFocused = it.isFocused }
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val modeLabel = remember(isDesktopTwoWay, source, model) {
                            buildComposerMetaLabel(
                                isDesktopTwoWay = isDesktopTwoWay,
                                source = source,
                                model = model
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(
                                        color = if (isBusy) AgyPrimary else AgyEmerald,
                                        shape = CircleShape
                                    )
                            )
                            Text(
                                text = modeLabel,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = AgyTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (isBusy) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button, onClick = onCancel),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(AgyRose, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Stop,
                                        contentDescription = "停止运行",
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else {
                            val canSend = promptInput.isNotBlank()
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = canSend, role = Role.Button, onClick = onSend),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(
                                            color = if (canSend) AgyPrimary else AgyBorderStrong,
                                            shape = CircleShape
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowUpward,
                                        contentDescription = "发送指令",
                                        tint = Color.White,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildComposerMetaLabel(
    isDesktopTwoWay: Boolean,
    source: String,
    model: String
): String {
    if (isDesktopTwoWay) return "桌面端 · 双向"
    val srcLabel = formatSourceZh(source)
    val shortModel = formatModelShort(model)
    return if (shortModel.isNotEmpty()) "$srcLabel · $shortModel" else srcLabel
}

private fun formatModelShort(model: String): String {
    val trimmed = model.trim()
    if (trimmed.isEmpty()) return ""
    val lower = trimmed.lowercase(Locale.ROOT)
    return when {
        lower == "pro" -> "Pro"
        lower == "flash" -> "Flash"
        else -> trimmed.substringAfterLast('/').take(24)
    }
}

@Composable
private fun UserMessageBubble(
    item: UserMessageItem,
    fontScale: Float,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            color = AgyPillBg,
            border = BorderStroke(1.dp, AgyBorder),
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
                    color = AgyTextPrimary,
                    style = TextStyle(
                        fontSize = (15f * fontScale).sp,
                        lineHeight = (15f * 1.50f * fontScale).sp,
                        fontWeight = FontWeight.Normal
                    ),
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 10.dp)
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

    Column(modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            MarkdownText(
                markdown = item.content,
                fontScale = fontScale,
                isStreaming = item.isStreaming,
                onCopyCode = onCopy,
                onLinkClick = onLinkClick
            )
        }

        if (item.isStreaming || item.content.isNotBlank()) {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (item.isStreaming) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(vertical = 8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(AgyPrimary, CircleShape)
                            )
                            Text(
                                text = "正在生成...",
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = AgyPrimaryDark
                            )
                        }
                    } else {
                        Surface(
                            onClick = {
                                onCopy(item.content)
                                copied = true
                            },
                            shape = CircleShape,
                            color = Color.Transparent,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Rounded.Check else Icons.Outlined.ContentCopy,
                                    contentDescription = "复制回复",
                                    tint = if (copied) AgyEmeraldText else AgyTextTertiary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = if (copied) "已复制" else "复制",
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (copied) AgyEmeraldText else AgyTextTertiary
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
private fun ExecutionGroupBlock(
    group: ChatDisplayEntry.ExecutionGroup,
    fontScale: Float,
    onCopy: (String) -> Unit,
    onLinkClick: (label: String, url: String) -> Unit
) {
    var expanded by rememberSaveable(group.groupKey) { mutableStateOf(false) }
    val summary = remember(group.steps) { ChatTimelineGrouper.summarizeGroup(group.steps) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            onClick = { expanded = !expanded },
            shape = RoundedCornerShape(12.dp),
            color = AgyInnerCardBg,
            border = BorderStroke(1.dp, AgyBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when {
                    summary.isRunning -> CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.8.dp,
                        color = AgyPrimary
                    )

                    summary.hasError -> Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = AgyRose,
                        modifier = Modifier.size(16.dp)
                    )

                    group.steps.all { it is StreamBlockItem } -> Icon(
                        imageVector = Icons.Rounded.Psychology,
                        contentDescription = null,
                        tint = AgyTextSecondary,
                        modifier = Modifier.size(16.dp)
                    )

                    else -> Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = AgyEmerald,
                        modifier = Modifier.size(16.dp)
                    )
                }

                Spacer(modifier = Modifier.width(9.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = summary.headline,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                        color = AgyTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    summary.detail?.let { detailText ->
                        val isMonospaceHint = group.steps.size == 1 && group.steps[0] is ToolCallItem
                        Text(
                            text = detailText,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontFamily = if (isMonospaceHint) FontFamily.Monospace else FontFamily.Default,
                            color = AgyTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowDown
                    } else {
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight
                    },
                    contentDescription = "展开或收起执行步骤",
                    tint = AgyTextTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(start = 10.dp, top = 8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .padding(vertical = 4.dp)
                        .width(1.5.dp)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(AgyBorderStrong)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    group.steps.forEach { step ->
                        when (step) {
                            is StreamBlockItem -> ThoughtStepRow(
                                item = step,
                                fontScale = fontScale,
                                onCopy = onCopy,
                                onLinkClick = onLinkClick
                            )

                            is ToolCallItem -> ToolStepRow(
                                item = step,
                                fontScale = fontScale,
                                onCopy = onCopy
                            )

                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThoughtStepRow(
    item: StreamBlockItem,
    fontScale: Float,
    onCopy: (String) -> Unit,
    onLinkClick: (label: String, url: String) -> Unit
) {
    var expanded by rememberSaveable(item.blockId) { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            onClick = { expanded = !expanded },
            shape = RoundedCornerShape(10.dp),
            color = if (expanded) AgyInnerCardBg else Color.Transparent,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 40.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (item.isStreaming) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.6.dp,
                        color = AgyPrimary
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Psychology,
                        contentDescription = null,
                        tint = AgyTextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = if (item.isStreaming) "正在思考..." else "思考过程 · ${item.offset} 字",
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = AgyTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowDown
                    } else {
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight
                    },
                    contentDescription = "展开或收起思考内容",
                    tint = AgyTextTertiary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 6.dp)
            ) {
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

@Composable
private fun ToolStepRow(
    item: ToolCallItem,
    fontScale: Float,
    onCopy: (String) -> Unit
) {
    var expanded by rememberSaveable(item.callId) { mutableStateOf(false) }
    val hint = remember(item.tool, item.argsPreview) {
        ChatTimelineGrouper.extractToolHint(item.tool, item.argsPreview)
    }
    val hasPayload = item.argsPreview.isNotBlank() || item.outputPreview.isNotBlank()

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            onClick = { if (hasPayload) expanded = !expanded },
            enabled = hasPayload,
            shape = RoundedCornerShape(10.dp),
            color = if (expanded) AgyInnerCardBg else Color.Transparent,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 42.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = toolIconFor(ChatTimelineGrouper.classifyTool(item.tool)),
                    contentDescription = null,
                    tint = AgyTextSecondary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.tool,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AgyTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (hint != null) {
                        Text(
                            text = hint,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            color = AgyTextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                when (item.status) {
                    "ok" -> Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "完成",
                        tint = AgyEmerald,
                        modifier = Modifier.size(15.dp)
                    )

                    "running" -> CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.6.dp,
                        color = AgyPrimary
                    )

                    "denied" -> Icon(
                        imageVector = Icons.Rounded.Block,
                        contentDescription = "已拒绝",
                        tint = AgyAmber,
                        modifier = Modifier.size(15.dp)
                    )

                    else -> Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "异常",
                        tint = AgyRose,
                        modifier = Modifier.size(15.dp)
                    )
                }
                if (hasPayload) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = if (expanded) {
                            Icons.Rounded.KeyboardArrowDown
                        } else {
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight
                        },
                        contentDescription = "展开工具详情",
                        tint = AgyTextTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }

        AnimatedVisibility(visible = expanded && hasPayload) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
            ) {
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

private fun toolIconFor(kind: ExecutionStepKind): ImageVector = when (kind) {
    ExecutionStepKind.COMMAND -> Icons.Rounded.Terminal
    ExecutionStepKind.FILE_READ -> Icons.Rounded.Description
    ExecutionStepKind.FILE_EDIT -> Icons.Rounded.Edit
    ExecutionStepKind.SEARCH -> Icons.Rounded.Search
    ExecutionStepKind.THOUGHT -> Icons.Rounded.Psychology
    ExecutionStepKind.TOOL -> Icons.Rounded.Build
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
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = AgyTextSecondary
            )
            Surface(
                onClick = onCopy,
                shape = CircleShape,
                color = AgyPillBg
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制",
                        tint = AgyTextSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "复制",
                        fontSize = 12.sp,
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
        shape = RoundedCornerShape(12.dp),
        color = AgyRoseBg,
        border = BorderStroke(1.dp, AgyRose.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = AgyRoseText,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            SelectionContainer {
                Text(
                    text = "[${item.code}] ${item.message}",
                    color = AgyRoseText,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

/**
 * Sticky Cursor-style V1 tool approval card docked cleanly above the composer.
 * Strictly supports single-use `仅本次允许` or `拒绝` (no `scope: "session"` option).
 */
@Composable
private fun ApprovalActionBar(
    approval: PendingApprovalItem,
    pendingCount: Int,
    onAllowOnce: () -> Unit,
    onDeny: () -> Unit
) {
    val isHighRisk = approval.risk.equals("high", ignoreCase = true)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = AgyCardBg,
        border = BorderStroke(1.dp, AgyAmber.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .shadow(
                elevation = 4.dp,
                shape = RoundedCornerShape(16.dp),
                ambientColor = AgyShadowTint,
                spotColor = AgyShadowTint
            )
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
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = approval.tool,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(6.dp))
                AgyStatusPill(
                    text = riskLabelZh(approval.risk),
                    containerColor = if (isHighRisk) AgyRoseBg else AgyAmberBg,
                    contentColor = if (isHighRisk) AgyRoseText else AgyAmberText
                )
                if (pendingCount > 1) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "1 / $pendingCount",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = AgyTextSecondary
                    )
                }
            }

            if (approval.summary.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = approval.summary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = AgyTextSecondary
                )
            }

            if (approval.argsPreview.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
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
                            .padding(9.dp)
                    ) {
                        Text(
                            text = approval.argsPreview.take(400),
                            style = CodeTextStyle,
                            color = AgyTextPrimary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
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
                    border = BorderStroke(1.dp, AgyBorderStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = AgyCardBg,
                        contentColor = AgyTextPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("拒绝", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }

                Button(
                    onClick = onAllowOnce,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 44.dp)
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("仅本次允许", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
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
