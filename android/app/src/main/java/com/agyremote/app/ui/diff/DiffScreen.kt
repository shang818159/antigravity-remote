package com.agyremote.app.ui.diff

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agyremote.app.data.dto.GitDiffResponse
import com.agyremote.app.data.dto.GitFileStatusDto
import com.agyremote.app.ui.components.AgyCard
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyAmberBg
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyCanvas
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.CodeTextStyle
import com.agyremote.app.ui.theme.DiffAddBgLight
import com.agyremote.app.ui.theme.DiffAddTextLight
import com.agyremote.app.ui.theme.DiffDelBgLight
import com.agyremote.app.ui.theme.DiffDelTextLight
import com.agyremote.app.ui.theme.DiffHunkTextLight

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiffScreen(
    workspaceId: String,
    onBack: () -> Unit,
    viewModel: DiffViewModel = hiltViewModel()
) {
    LaunchedEffect(workspaceId) {
        viewModel.loadStatus(workspaceId)
    }

    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = AgyCanvas,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = AgyCardBg,
                        titleContentColor = AgyTextPrimary
                    ),
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (state.selectedPath != null) {
                                    viewModel.clearSelectedFile()
                                } else {
                                    onBack()
                                }
                            }
                        ) {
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
                                text = state.selectedPath ?: "Git 变更（只读）",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            state.status?.let { st ->
                                val branchInfo = buildString {
                                    append(st.branch.ifBlank { "游离分支" })
                                    if (st.ahead > 0) append(" ↑${st.ahead}")
                                    if (st.behind > 0) append(" ↓${st.behind}")
                                    append(" · ${st.files.size} 个文件")
                                }
                                Text(
                                    text = branchInfo,
                                    fontSize = 12.sp,
                                    color = AgyTextSecondary
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = { viewModel.loadStatus(workspaceId) }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新 Git 状态",
                                tint = AgyTextPrimary
                            )
                        }
                    }
                )
                HorizontalDivider(color = AgyBorder)
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
        ) {
            if (state.isLoadingStatus || state.isLoadingDiff) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = AgyPrimary
                )
            }

            state.errorMessage?.let { err ->
                Surface(
                    color = AgyRoseBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        color = AgyRose,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            val selectedDiff = state.currentDiff
            if (state.selectedPath != null && selectedDiff != null) {
                UnifiedDiffViewer(diff = selectedDiff)
            } else if (state.selectedPath == null) {
                val files = state.status?.files.orEmpty()
                if (files.isEmpty() && !state.isLoadingStatus) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "工作区干净，暂无未提交变更。",
                            style = MaterialTheme.typography.bodyLarge,
                            color = AgyTextSecondary
                        )
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(14.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(files, key = { it.path }) { file ->
                            GitFileStatusRow(
                                file = file,
                                onClick = { viewModel.selectFile(file.path) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GitFileStatusRow(
    file: GitFileStatusDto,
    onClick: () -> Unit
) {
    AgyCard(
        cornerRadius = 16.dp,
        elevation = 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = AgyPrimarySoft,
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = file.status.take(1).uppercase(),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = AgyPrimary,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = file.path,
                style = CodeTextStyle,
                color = AgyTextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            if (file.isBinary) {
                Text(
                    text = "二进制",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = AgyTextSecondary
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (file.additions > 0) {
                        Text("+${file.additions}", style = CodeTextStyle, color = DiffAddTextLight)
                    }
                    if (file.deletions > 0) {
                        Text("-${file.deletions}", style = CodeTextStyle, color = DiffDelTextLight)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedDiffViewer(diff: GitDiffResponse) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AgyCardBg)
    ) {
        if (diff.truncated) {
            Surface(
                color = AgyAmberBg,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = AgyAmber
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "差异内容已截断至 ${diff.maxBytes / 1024} KB（总计 ${diff.totalBytes / 1024} KB），以保护移动端内存。",
                        fontSize = 13.sp,
                        color = Color(0xFF92400E)
                    )
                }
            }
        }

        if (diff.isBinary) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "二进制文件已变更，跳过文本差异预览。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = AgyTextSecondary
                )
            }
            return
        }

        val lines = remember(diff.diff) {
            if (diff.diff.isEmpty()) emptyList() else diff.diff.split('\n')
        }

        if (lines.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "该文件暂无可显示的差异块。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = AgyTextSecondary
                )
            }
            return
        }

        // Preserves V1 BoxWithConstraints + shared horizontalScroll fix for smooth 2D scrolling.
        val horizontalScroll = rememberScrollState()
        val maxLineChars = remember(lines) { lines.maxOfOrNull { it.length } ?: 0 }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val contentWidth = maxOf(maxWidth, (maxLineChars * 8f + 32f).dp)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(horizontalScroll)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .width(contentWidth)
                        .fillMaxHeight(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(lines.size) { index ->
                        val line = lines[index]
                        val (bg, fg) = when {
                            line.startsWith("+") && !line.startsWith("+++") -> DiffAddBgLight to DiffAddTextLight
                            line.startsWith("-") && !line.startsWith("---") -> DiffDelBgLight to DiffDelTextLight
                            line.startsWith("@@") -> Color.Transparent to DiffHunkTextLight
                            else -> Color.Transparent to AgyTextPrimary
                        }

                        Text(
                            text = line.ifEmpty { " " },
                            style = CodeTextStyle,
                            color = fg,
                            softWrap = false,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(bg)
                                .padding(horizontal = 12.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}
