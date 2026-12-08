package com.agyremote.app.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.data.dto.ModelOptionDto
import com.agyremote.app.data.dto.QuotaDetailDto
import com.agyremote.app.data.dto.QuotaPoolDto
import com.agyremote.app.ui.components.AgyCard
import com.agyremote.app.ui.components.AgyStatusPill
import com.agyremote.app.ui.components.AntigravityLogoBadge
import com.agyremote.app.ui.components.BottomCanvasFadeScrim
import com.agyremote.app.ui.components.formatCount
import com.agyremote.app.ui.components.formatTokensZh
import com.agyremote.app.ui.components.quotaStatusColors
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyAmberBg
import com.agyremote.app.ui.theme.AgyAmberText
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyBorderStrong
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyEmerald
import com.agyremote.app.ui.theme.AgyEmeraldBg
import com.agyremote.app.ui.theme.AgyEmeraldText
import com.agyremote.app.ui.theme.AgyInnerCardBg
import com.agyremote.app.ui.theme.AgyPillBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimaryDark
import com.agyremote.app.ui.theme.AgyPrimaryDisabled
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyProgressTrack
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyRoseText
import com.agyremote.app.ui.theme.AgyShadowTint
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.AgyTextTertiary
import com.agyremote.app.ui.theme.HeatmapLevel0
import com.agyremote.app.ui.theme.HeatmapLevel1
import com.agyremote.app.ui.theme.HeatmapLevel2
import com.agyremote.app.ui.theme.HeatmapLevel3
import com.agyremote.app.ui.theme.HeatmapLevel4

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    onOpenChat: (sessionId: String, workspaceId: String) -> Unit,
    onSwitchToSessions: () -> Unit,
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showModelSheet by remember { mutableStateOf(false) }
    var showCommandSheet by remember { mutableStateOf(false) }
    var showWorkspaceMenu by remember { mutableStateOf(false) }

    val density = LocalDensity.current
    val imeBottomPx = WindowInsets.ime.getBottom(density)
    val isImeVisible = imeBottomPx > 0

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                // Generous bottom clearance so scrolled KPI cards clear cleanly above floating composer + nav pill
                bottom = 264.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "top_bar") {
                DashboardTopBar(
                    hostName = state.hostName,
                    isOnline = state.isOnline,
                    isLoading = state.isLoading,
                    onRefresh = viewModel::refresh
                )
            }

            item(key = "status_card") {
                DesktopStatusCard(
                    isOnline = state.isOnline,
                    connectionState = state.connectionState,
                    networkMode = state.networkMode,
                    activeRuns = state.activeRuns,
                    pendingApprovals = state.pendingApprovals,
                    onStatusPillClick = onSwitchToSessions
                )
            }

            state.errorMessage?.let { err ->
                item(key = "error_banner") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = AgyRoseBg,
                        border = BorderStroke(1.dp, AgyRose.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.dismissError() }
                    ) {
                        Text(
                            text = err,
                            color = AgyRose,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }

            item(key = "segmented_bar") {
                DashboardSegmentedBar(
                    selected = state.subTab,
                    onSelect = viewModel::selectSubTab
                )
            }

            when (state.subTab) {
                DashboardSubTab.OVERVIEW -> {
                    item(key = "filter_row") {
                        CompactFilterRow(
                            selectedRange = state.timeRange,
                            onSelectRange = viewModel::selectTimeRange,
                            workspaces = state.workspaces,
                            selectedWorkspaceId = state.selectedWorkspaceId,
                            showWorkspaceMenu = showWorkspaceMenu,
                            onToggleWorkspaceMenu = { showWorkspaceMenu = it },
                            onSelectWorkspace = {
                                showWorkspaceMenu = false
                                viewModel.selectWorkspaceFilter(it)
                            },
                            includeArchived = state.includeArchived,
                            onToggleArchived = viewModel::toggleIncludeArchived
                        )
                    }

                    item(key = "quota_pools") {
                        QuotaPoolsCard(
                            pools = state.quotaPools,
                            onViewDetails = { viewModel.selectSubTab(DashboardSubTab.QUOTA) }
                        )
                    }

                    item(key = "heatmap") {
                        ActivityHeatmapCard(heatmap = state.heatmap26w)
                    }

                    item(key = "token_fun_card") {
                        TokenFunCard(hpBooks = state.stats.hpBooks)
                    }

                    item(key = "kpi_grid") {
                        KpiStatsGrid(
                            sessionCount = state.stats.sessionCount,
                            modelCalls = state.stats.modelCalls,
                            totalTokens = state.stats.totalTokens,
                            cacheHitPct = state.stats.cacheHitPct,
                            activeDays = state.stats.activeDays
                        )
                    }
                }

                DashboardSubTab.MODELS -> {
                    item(key = "models_section") {
                        ModelsSubTabContent(
                            models = state.models,
                            selectedModelId = state.selectedModelId,
                            onSelectModel = viewModel::selectModel
                        )
                    }
                }

                DashboardSubTab.QUOTA -> {
                    item(key = "quota_section") {
                        QuotaSubTabContent(
                            pools = state.quotaPools,
                            details = state.quotaDetails
                        )
                    }
                }
            }
        }

        // Smooth bottom canvas fade scrim prevents scrolled KPI cards from bleeding behind composer or nav pill
        BottomCanvasFadeScrim(
            height = if (isImeVisible) 144.dp else 248.dp,
            modifier = Modifier.align(Alignment.BottomCenter)
        )

        // Floating Quick-Launch Composer anchored neatly above the floating bottom pill nav (or IME)
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(
                    start = 14.dp,
                    end = 14.dp,
                    bottom = if (isImeVisible) 10.dp else 88.dp
                )
        ) {
            QuickLaunchComposer(
                promptInput = state.promptInput,
                onPromptChange = viewModel::onPromptInputChange,
                selectedModelDisplay = state.selectedModelDisplay,
                selectedModelTier = state.selectedModelTier,
                cacheHitPct = state.stats.cacheHitPct,
                isOnline = state.isOnline,
                isLaunching = state.isLaunchingChat,
                onOpenCommands = { showCommandSheet = true },
                onOpenModelPicker = { showModelSheet = true },
                onSend = { viewModel.launchNewChat(onOpenChat) }
            )
        }
    }

    if (showModelSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModelSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AgyCardBg
        ) {
            ModelPickerSheetContent(
                models = state.models,
                selectedModelId = state.selectedModelId,
                onSelect = { modelId ->
                    viewModel.selectModel(modelId)
                    showModelSheet = false
                }
            )
        }
    }

    if (showCommandSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCommandSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AgyCardBg
        ) {
            QuickCommandsSheetContent(
                commands = viewModel.quickCommands,
                onPick = { template ->
                    viewModel.applyQuickCommand(template.prompt)
                    showCommandSheet = false
                }
            )
        }
    }
}

@Composable
private fun DashboardTopBar(
    hostName: String,
    isOnline: Boolean,
    isLoading: Boolean,
    onRefresh: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AntigravityLogoBadge(size = 32.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Antigravity",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = AgyTextPrimary,
                letterSpacing = (-0.3).sp
            )
        }

        Surface(
            onClick = onRefresh,
            shape = CircleShape,
            color = AgyCardBg,
            border = BorderStroke(1.dp, AgyBorder)
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(if (isOnline) AgyEmerald else AgyAmber, CircleShape)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = hostName,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = AgyTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 148.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Box(
                    modifier = Modifier.size(22.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 1.8.dp,
                            color = AgyPrimary
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新工作台",
                            tint = AgyTextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopStatusCard(
    isOnline: Boolean,
    connectionState: WsConnectionState,
    networkMode: String,
    activeRuns: Int,
    pendingApprovals: Int,
    onStatusPillClick: () -> Unit
) {
    val (statusTitle, dotColor) = when {
        isOnline -> "桌面端在线" to AgyEmerald
        connectionState is WsConnectionState.Connecting ||
            connectionState is WsConnectionState.Reconnecting -> "正在重连桌面端..." to AgyAmber
        else -> "桌面端离线" to AgyTextTertiary
    }

    val (pillText, pillBg, pillFg, pillDot) = when {
        pendingApprovals > 0 -> Quad("$pendingApprovals 待审批", AgyAmberBg, AgyAmberText, AgyAmber)
        activeRuns > 0 -> Quad("$activeRuns 进行中", AgyEmeraldBg, AgyEmeraldText, AgyEmerald)
        else -> Quad("空闲", AgyEmeraldBg, AgyEmeraldText, AgyEmerald)
    }

    AgyCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(AgyPrimarySoft, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LaptopMac,
                    contentDescription = null,
                    tint = AgyPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(dotColor, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = statusTitle,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AgyTextPrimary
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = networkMode,
                    fontSize = 12.sp,
                    color = AgyTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Surface(
                onClick = onStatusPillClick,
                shape = CircleShape,
                color = pillBg
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(pillDot, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = pillText,
                        color = pillFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardSegmentedBar(
    selected: DashboardSubTab,
    onSelect: (DashboardSubTab) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = AgyCardBg,
        border = BorderStroke(1.dp, AgyBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp)
        ) {
            val items = listOf(
                DashboardSubTab.OVERVIEW to "总览",
                DashboardSubTab.MODELS to "模型",
                DashboardSubTab.QUOTA to "配额"
            )
            items.forEach { (tab, label) ->
                val isSelected = tab == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) AgyPrimary else Color.Transparent)
                        .clickable { onSelect(tab) }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontSize = 14.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) Color.White else AgyTextPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactFilterRow(
    selectedRange: DashboardTimeRange,
    onSelectRange: (DashboardTimeRange) -> Unit,
    workspaces: List<com.agyremote.app.data.dto.WorkspaceDto>,
    selectedWorkspaceId: String?,
    showWorkspaceMenu: Boolean,
    onToggleWorkspaceMenu: (Boolean) -> Unit,
    onSelectWorkspace: (String?) -> Unit,
    includeArchived: Boolean,
    onToggleArchived: () -> Unit
) {
    val selectedWsName = workspaces.firstOrNull { it.id == selectedWorkspaceId }?.name ?: "全部项目"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Time range segmented capsule
        Surface(
            shape = CircleShape,
            color = AgyCardBg,
            border = BorderStroke(1.dp, AgyBorder)
        ) {
            Row(
                modifier = Modifier.padding(3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DashboardTimeRange.entries.forEach { range ->
                    val isSelected = range == selectedRange
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isSelected) AgyPrimarySoft else Color.Transparent)
                            .clickable { onSelectRange(range) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = range.label,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) AgyPrimary else AgyTextSecondary
                        )
                    }
                }
            }
        }

        // Workspace selector dropdown pill
        Box {
            Surface(
                onClick = { onToggleWorkspaceMenu(true) },
                shape = CircleShape,
                color = if (selectedWorkspaceId != null) AgyPrimarySoft else AgyCardBg,
                border = BorderStroke(
                    1.dp,
                    if (selectedWorkspaceId != null) AgyPrimary.copy(alpha = 0.35f) else AgyBorder
                )
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = if (selectedWorkspaceId != null) AgyPrimaryDark else AgyTextPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = selectedWsName,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (selectedWorkspaceId != null) AgyPrimaryDark else AgyTextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 110.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        tint = if (selectedWorkspaceId != null) AgyPrimaryDark else AgyTextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            DropdownMenu(
                expanded = showWorkspaceMenu,
                onDismissRequest = { onToggleWorkspaceMenu(false) },
                containerColor = AgyCardBg
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "全部项目",
                            fontWeight = if (selectedWorkspaceId == null) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selectedWorkspaceId == null) AgyPrimary else AgyTextPrimary
                        )
                    },
                    onClick = { onSelectWorkspace(null) }
                )
                workspaces.forEach { ws ->
                    val active = ws.id == selectedWorkspaceId
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = ws.name,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) AgyPrimary else AgyTextPrimary
                            )
                        },
                        onClick = { onSelectWorkspace(ws.id) }
                    )
                }
            }
        }

        // Include archived toggle pill
        Surface(
            onClick = onToggleArchived,
            shape = CircleShape,
            color = if (includeArchived) AgyPrimarySoft else AgyCardBg,
            border = BorderStroke(
                1.dp,
                if (includeArchived) AgyPrimary.copy(alpha = 0.4f) else AgyBorder
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.Archive,
                    contentDescription = null,
                    tint = if (includeArchived) AgyPrimaryDark else AgyTextSecondary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "含归档",
                    fontSize = 12.sp,
                    fontWeight = if (includeArchived) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (includeArchived) AgyPrimaryDark else AgyTextSecondary
                )
            }
        }
    }
}

@Composable
private fun QuotaPoolsCard(
    pools: List<QuotaPoolDto>,
    onViewDetails: () -> Unit
) {
    AgyCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp
    ) {
        // Outer 20dp radius with 10dp padding -> exact 10dp concentric inner card radius
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 2.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Speed,
                    contentDescription = null,
                    tint = AgyTextPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "模型配额池",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextPrimary,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    onClick = onViewDetails,
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Transparent
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "查看详情",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = AgyPrimary
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = AgyPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (pools.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AgyInnerCardBg, RoundedCornerShape(10.dp))
                        .padding(vertical = 18.dp, horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "桌面端暂未返回配额池数据",
                        fontSize = 13.sp,
                        color = AgyTextSecondary
                    )
                }
            } else {
                val displayPools = pools.take(2)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    displayPools.forEach { pool ->
                        QuotaPoolInnerCard(
                            pool = pool,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (displayPools.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun QuotaPoolInnerCard(
    pool: QuotaPoolDto,
    modifier: Modifier = Modifier,
    resetHint: String? = null
) {
    val minPct = minOf(pool.fiveHourPct, pool.weeklyPct)
    val (badgeBg, badgeFg) = quotaStatusColors(pool.statusLabel, minPct)

    Column(
        modifier = modifier
            .background(AgyInnerCardBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = pool.name.ifBlank { pool.id },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = AgyTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Surface(
                shape = CircleShape,
                color = badgeBg
            ) {
                Text(
                    text = pool.statusLabel.ifBlank { "充裕" },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = badgeFg,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MiniQuotaBar(
                label = "5h",
                pct = pool.fiveHourPct,
                modifier = Modifier.weight(1f)
            )
            MiniQuotaBar(
                label = "周",
                pct = pool.weeklyPct,
                modifier = Modifier.weight(1f)
            )
        }

        if (!resetHint.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = resetHint,
                fontSize = 12.sp,
                color = AgyTextSecondary
            )
        }
    }
}

@Composable
private fun MiniQuotaBar(
    label: String,
    pct: Int,
    modifier: Modifier = Modifier
) {
    val clamped = pct.coerceIn(0, 100)
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                color = AgyTextSecondary
            )
            Text(
                text = "$clamped%",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = AgyPrimaryDark
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(CircleShape)
                .background(AgyProgressTrack)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped / 100f)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(AgyPrimary)
            )
        }
    }
}

@Composable
private fun ActivityHeatmapCard(
    heatmap: List<List<Int>>
) {
    val legendColors = listOf(
        HeatmapLevel0,
        HeatmapLevel1,
        HeatmapLevel2,
        HeatmapLevel3,
        HeatmapLevel4
    )

    val maxVal = remember(heatmap) {
        heatmap.flatten().maxOrNull()?.coerceAtLeast(1) ?: 1
    }

    AgyCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Apps,
                    contentDescription = null,
                    tint = AgyTextPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "近 26 周活动热力图",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextPrimary,
                    modifier = Modifier.weight(1f)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(text = "少", fontSize = 12.sp, color = AgyTextSecondary)
                    legendColors.forEach { c ->
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .background(c, RoundedCornerShape(2.5.dp))
                        )
                    }
                    Text(text = "多", fontSize = 12.sp, color = AgyTextSecondary)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            val cols = 26
            val rows = 7
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
            ) {
                val gap = 2.6.dp.toPx()
                val cellW = (size.width - gap * (cols - 1)) / cols
                val cellH = (size.height - gap * (rows - 1)) / rows
                val cell = minOf(cellW, cellH).coerceAtLeast(2f)
                val totalW = cell * cols + gap * (cols - 1)
                val totalH = cell * rows + gap * (rows - 1)
                val startX = (size.width - totalW) / 2f
                val startY = (size.height - totalH) / 2f
                val radius = CornerRadius(cell * 0.24f, cell * 0.24f)

                for (col in 0 until cols) {
                    val week = heatmap.getOrNull(col)
                    for (row in 0 until rows) {
                        val count = week?.getOrNull(row) ?: 0
                        val color = heatmapColorForCount(count, maxVal)
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(
                                x = startX + col * (cell + gap),
                                y = startY + row * (cell + gap)
                            ),
                            size = Size(cell, cell),
                            cornerRadius = radius
                        )
                    }
                }
            }
        }
    }
}

private fun heatmapColorForCount(count: Int, maxVal: Int): Color {
    if (count <= 0) return HeatmapLevel0
    val ratio = count.toFloat() / maxVal.coerceAtLeast(1).toFloat()
    return when {
        ratio <= 0.25f -> HeatmapLevel1
        ratio <= 0.50f -> HeatmapLevel2
        ratio <= 0.75f -> HeatmapLevel3
        else -> HeatmapLevel4
    }
}

@Composable
private fun TokenFunCard(hpBooks: Int) {
    AgyCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 20.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoStories,
                contentDescription = null,
                tint = AgyPrimary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = "你的 Token 用量相当于 ${formatCount(hpBooks)} 本《哈利·波特与魔法石》。",
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = AgyTextPrimary,
                lineHeight = 20.sp
            )
        }
    }
}

@Composable
private fun KpiStatsGrid(
    sessionCount: Int,
    modelCalls: Int,
    totalTokens: Long,
    cacheHitPct: Int,
    activeDays: Int
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            KpiCard(
                icon = Icons.Outlined.Forum,
                label = "会话数",
                value = formatCount(sessionCount),
                subLabel = null,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            KpiCard(
                icon = Icons.Rounded.Sync,
                label = "模型调用",
                value = formatCount(modelCalls),
                subLabel = null,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            KpiCard(
                icon = Icons.Rounded.AutoAwesome,
                label = "累计 Token",
                value = formatTokensZh(totalTokens),
                subLabel = if (cacheHitPct > 0) "缓存命中 $cacheHitPct%" else null,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
            KpiCard(
                icon = Icons.Rounded.CalendarToday,
                label = "活跃天数",
                value = "$activeDays 天",
                subLabel = null,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            )
        }
    }
}

@Composable
private fun KpiCard(
    icon: ImageVector,
    label: String,
    value: String,
    subLabel: String?,
    modifier: Modifier = Modifier
) {
    AgyCard(
        modifier = modifier,
        cornerRadius = 20.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = AgyPrimary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = AgyTextSecondary
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = value,
                fontSize = 24.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Bold,
                color = AgyTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subLabel.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subLabel,
                    fontSize = 12.sp,
                    color = AgyTextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ModelsSubTabContent(
    models: List<ModelOptionDto>,
    selectedModelId: String,
    onSelectModel: (String) -> Unit
) {
    if (models.isEmpty()) {
        AgyCard(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "暂未发现可用模型，请点击右上角刷新。",
                    fontSize = 14.sp,
                    color = AgyTextSecondary
                )
            }
        }
        return
    }

    val grouped = remember(models) {
        models.groupBy { poolDisplayName(it.pool) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        grouped.forEach { (poolName, poolModels) ->
            AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = poolName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AgyTextPrimary,
                        modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 8.dp)
                    )
                    poolModels.forEachIndexed { idx, model ->
                        val isSelected = model.id == selectedModelId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSelected) AgyPrimarySoft else AgyInnerCardBg)
                                .then(
                                    if (isSelected) {
                                        Modifier.border(
                                            1.dp,
                                            AgyPrimary.copy(alpha = 0.45f),
                                            RoundedCornerShape(10.dp)
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable(enabled = model.available) { onSelectModel(model.id) }
                                .padding(horizontal = 13.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = model.displayName.ifBlank { model.id },
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (model.available) AgyTextPrimary else AgyTextTertiary
                                    )
                                    if (model.tier.isNotBlank()) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = CircleShape,
                                            color = if (isSelected) AgyPrimary.copy(alpha = 0.14f) else AgyPillBg
                                        ) {
                                            Text(
                                                text = model.tier,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isSelected) AgyPrimaryDark else AgyTextSecondary,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = model.id,
                                    fontSize = 12.sp,
                                    color = AgyTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "默认模型",
                                    tint = AgyPrimary,
                                    modifier = Modifier.size(21.dp)
                                )
                            } else if (!model.available) {
                                AgyStatusPill(
                                    text = "不可用",
                                    containerColor = AgyPillBg,
                                    contentColor = AgyTextTertiary
                                )
                            } else {
                                Text(
                                    text = "设为默认",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AgyPrimary
                                )
                            }
                        }
                        if (idx != poolModels.lastIndex) {
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuotaSubTabContent(
    pools: List<QuotaPoolDto>,
    details: List<QuotaDetailDto>
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (pools.isNotEmpty()) {
            AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "配额池概览",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AgyTextPrimary,
                        modifier = Modifier.padding(start = 6.dp, top = 4.dp, bottom = 2.dp)
                    )
                    pools.forEach { pool ->
                        QuotaPoolInnerCard(
                            pool = pool,
                            resetHint = pool.resetHint.takeIf { it.isNotBlank() },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "模型配额明细",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextPrimary
                )
                Spacer(modifier = Modifier.height(12.dp))

                if (details.isEmpty()) {
                    Text(
                        text = "暂无按模型拆分的配额明细。",
                        fontSize = 13.sp,
                        color = AgyTextSecondary
                    )
                } else {
                    details.forEachIndexed { idx, detail ->
                        val clamped = detail.remainingPct.coerceIn(0, 100)
                        val barColor = when {
                            clamped >= 50 -> AgyPrimary
                            clamped >= 20 -> AgyAmber
                            else -> AgyRose
                        }
                        val pctTextColor = when {
                            clamped >= 50 -> AgyPrimaryDark
                            clamped >= 20 -> AgyAmberText
                            else -> AgyRoseText
                        }
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = detail.displayName.ifBlank { detail.modelId },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AgyTextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "$clamped%",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = pctTextColor
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(AgyProgressTrack)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(clamped / 100f)
                                        .height(6.dp)
                                        .clip(CircleShape)
                                        .background(barColor)
                                )
                            }
                            Spacer(modifier = Modifier.height(5.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = poolDisplayName(detail.pool),
                                    fontSize = 12.sp,
                                    color = AgyTextTertiary
                                )
                                if (detail.resetAt.isNotBlank()) {
                                    Text(
                                        text = "重置：${detail.resetAt.take(19).replace('T', ' ')}",
                                        fontSize = 12.sp,
                                        color = AgyTextSecondary
                                    )
                                }
                            }
                        }
                        if (idx != details.lastIndex) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 12.dp),
                                color = AgyBorder
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickLaunchComposer(
    promptInput: String,
    onPromptChange: (String) -> Unit,
    selectedModelDisplay: String,
    selectedModelTier: String,
    cacheHitPct: Int,
    isOnline: Boolean,
    isLaunching: Boolean,
    onOpenCommands: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onSend: () -> Unit
) {
    val canSend = promptInput.isNotBlank() && !isLaunching
    val shape = RoundedCornerShape(22.dp)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 10.dp,
                shape = shape,
                ambientColor = AgyShadowTint,
                spotColor = AgyShadowTint
            ),
        shape = shape,
        color = AgyCardBg,
        border = BorderStroke(1.dp, AgyBorderStrong)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 2.dp, end = 8.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (promptInput.isEmpty()) {
                        Text(
                            text = "输入任务，直接开启新对话...",
                            color = AgyTextTertiary,
                            fontSize = 15.sp
                        )
                    }
                    BasicTextField(
                        value = promptInput,
                        onValueChange = onPromptChange,
                        textStyle = TextStyle(
                            color = AgyTextPrimary,
                            fontSize = 15.sp,
                            lineHeight = 21.sp
                        ),
                        maxLines = 3,
                        cursorBrush = SolidColor(AgyPrimary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Surface(
                    onClick = onSend,
                    enabled = canSend,
                    shape = CircleShape,
                    color = if (canSend) AgyPrimary else AgyPrimaryDisabled,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isLaunching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.ArrowUpward,
                                contentDescription = "开启新对话",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 指令 pill
                Surface(
                    onClick = onOpenCommands,
                    shape = CircleShape,
                    color = AgyPillBg
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Explore,
                            contentDescription = null,
                            tint = AgyTextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "指令",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = AgyTextSecondary
                        )
                    }
                }

                // Model selector pill
                Surface(
                    onClick = onOpenModelPicker,
                    shape = CircleShape,
                    color = AgyPillBg
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = AgyPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = selectedModelDisplay,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AgyTextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 120.dp)
                        )
                        if (selectedModelTier.isNotBlank()) {
                            Text(
                                text = " · $selectedModelTier",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyPrimaryDark
                            )
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.UnfoldMore,
                            contentDescription = null,
                            tint = AgyTextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                // Cache / online badge pill
                val (badgeText, badgeBg, badgeFg) = when {
                    cacheHitPct > 0 -> Triple("缓存 $cacheHitPct%", AgyEmeraldBg, AgyEmeraldText)
                    isOnline -> Triple("直连在线", AgyEmeraldBg, AgyEmeraldText)
                    else -> Triple("离线", AgyPillBg, AgyTextSecondary)
                }
                Surface(
                    shape = CircleShape,
                    color = badgeBg
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bolt,
                            contentDescription = null,
                            tint = badgeFg,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = badgeText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeFg
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPickerSheetContent(
    models: List<ModelOptionDto>,
    selectedModelId: String,
    onSelect: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "选择对话模型",
            style = MaterialTheme.typography.titleLarge,
            color = AgyTextPrimary
        )
        Text(
            text = "将用于工作台快速发起与新建会话",
            fontSize = 13.sp,
            color = AgyTextSecondary
        )
        Spacer(modifier = Modifier.height(4.dp))

        val effectiveModels = models.ifEmpty {
            listOf(
                ModelOptionDto(id = "pro", displayName = "Gemini Pro", tier = "高", pool = "gemini", available = true),
                ModelOptionDto(id = "flash", displayName = "Gemini Flash", tier = "快", pool = "gemini", available = true)
            )
        }

        effectiveModels.forEach { model ->
            val selected = model.id == selectedModelId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) AgyPrimarySoft else AgyInnerCardBg)
                    .border(
                        1.dp,
                        if (selected) AgyPrimary.copy(alpha = 0.45f) else AgyBorder,
                        RoundedCornerShape(14.dp)
                    )
                    .clickable(enabled = model.available) { onSelect(model.id) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = model.displayName.ifBlank { model.id },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AgyTextPrimary
                        )
                        if (model.tier.isNotBlank()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = model.tier,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyPrimaryDark
                            )
                        }
                    }
                    Text(
                        text = "${poolDisplayName(model.pool)} · ${model.id}",
                        fontSize = 12.sp,
                        color = AgyTextSecondary
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = AgyPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickCommandsSheetContent(
    commands: List<QuickCommandTemplate>,
    onPick: (QuickCommandTemplate) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "快捷指令模板",
            style = MaterialTheme.typography.titleLarge,
            color = AgyTextPrimary
        )
        Text(
            text = "点击即可填入输入框",
            fontSize = 13.sp,
            color = AgyTextSecondary
        )
        Spacer(modifier = Modifier.height(4.dp))

        commands.forEach { cmd ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AgyInnerCardBg)
                    .border(1.dp, AgyBorder, RoundedCornerShape(14.dp))
                    .clickable { onPick(cmd) }
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(
                    text = cmd.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AgyTextPrimary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = cmd.description,
                    fontSize = 12.sp,
                    color = AgyTextSecondary
                )
            }
        }
    }
}

private fun poolDisplayName(pool: String): String = when (pool.lowercase()) {
    "gemini" -> "Gemini 模型池"
    "claude_gpt", "claude", "gpt" -> "Claude / GPT 模型池"
    "" -> "其他模型"
    else -> pool
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
