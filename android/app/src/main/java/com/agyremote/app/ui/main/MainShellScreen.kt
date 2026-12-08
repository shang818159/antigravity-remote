package com.agyremote.app.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agyremote.app.core.update.OtaPhase
import com.agyremote.app.core.update.OtaState
import com.agyremote.app.core.update.ReleaseInfo
import com.agyremote.app.core.update.UpdateManager
import com.agyremote.app.ui.components.AgyCanvasBackground
import com.agyremote.app.ui.components.AgyStatusPill
import com.agyremote.app.ui.components.BottomCanvasFadeScrim
import com.agyremote.app.ui.dashboard.DashboardScreen
import com.agyremote.app.ui.settings.SettingsScreen
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyBorderStrong
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyEmerald
import com.agyremote.app.ui.theme.AgyInnerCardBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyProgressTrack
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyShadowTint
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.workspaces.WorkspacesScreen
import java.io.File
import kotlin.math.roundToInt

enum class MainTab(val label: String, val icon: ImageVector) {
    DASHBOARD("工作台", Icons.Rounded.GridView),
    SESSIONS("会话", Icons.Rounded.ChatBubble),
    SETTINGS("设置", Icons.Rounded.Settings)
}

@Composable
fun MainShellScreen(
    onOpenSession: (sessionId: String, workspaceId: String) -> Unit,
    onOpenDiff: (workspaceId: String) -> Unit,
    onUnpaired: () -> Unit,
    updateViewModel: MainUpdateViewModel = hiltViewModel()
) {
    var selectedTab by rememberSaveable { mutableStateOf(MainTab.DASHBOARD) }
    val density = LocalDensity.current
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0
    val context = LocalContext.current
    val otaState by updateViewModel.otaState.collectAsStateWithLifecycle()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        updateViewModel.refreshInstallPermission()
    }

    val hasUpdateBadge = otaState.phase is OtaPhase.Available ||
        otaState.phase is OtaPhase.Downloading ||
        otaState.phase is OtaPhase.Verifying ||
        otaState.phase is OtaPhase.ReadyToInstall

    AgyCanvasBackground {
        Box(modifier = Modifier.fillMaxSize()) {
            when (selectedTab) {
                MainTab.DASHBOARD -> DashboardScreen(
                    onOpenChat = onOpenSession,
                    onSwitchToSessions = { selectedTab = MainTab.SESSIONS }
                )

                MainTab.SESSIONS -> WorkspacesScreen(
                    onOpenSession = onOpenSession,
                    onOpenDiff = onOpenDiff
                )

                MainTab.SETTINGS -> SettingsScreen(
                    onUnpaired = onUnpaired
                )
            }

            if (!isImeVisible) {
                BottomCanvasFadeScrim(
                    height = 112.dp,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
                FloatingBottomPillNav(
                    selectedTab = selectedTab,
                    hasSettingsBadge = hasUpdateBadge,
                    onSelectTab = { selectedTab = it },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 10.dp)
                )
            }
        }
    }

    val dialogRelease: ReleaseInfo? = when (val phase = otaState.phase) {
        is OtaPhase.Available -> phase.release
        is OtaPhase.Downloading -> phase.release
        is OtaPhase.Verifying -> phase.release
        is OtaPhase.ReadyToInstall -> phase.release
        is OtaPhase.Error -> phase.release
        else -> null
    }

    if (selectedTab != MainTab.SETTINGS && !otaState.bannerDismissed && dialogRelease != null) {
        UpdateAvailableDialog(
            otaState = otaState,
            release = dialogRelease,
            onDismiss = { updateViewModel.dismissBanner() },
            onStartDownload = { updateViewModel.startDownload(dialogRelease) },
            onOpenInstallPermission = {
                context.startActivity(updateViewModel.buildUnknownSourcesSettingsIntent())
            },
            onInstallApk = { apkFile ->
                context.startActivity(updateViewModel.buildInstallIntent(apkFile))
            }
        )
    }
}

@Composable
private fun UpdateAvailableDialog(
    otaState: OtaState,
    release: ReleaseInfo,
    onDismiss: () -> Unit,
    onStartDownload: () -> Unit,
    onOpenInstallPermission: () -> Unit,
    onInstallApk: (File) -> Unit
) {
    val phase = otaState.phase
    AlertDialog(
        onDismissRequest = {
            if (phase !is OtaPhase.Downloading && phase !is OtaPhase.Verifying) {
                onDismiss()
            }
        },
        containerColor = AgyCardBg,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "发现新版本 v${release.version}",
                    fontWeight = FontWeight.Bold,
                    color = AgyTextPrimary
                )
                AgyStatusPill(
                    text = "v${otaState.currentVersion} → v${release.version}",
                    containerColor = AgyPrimarySoft,
                    contentColor = AgyPrimary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AgyInnerCardBg,
                    border = BorderStroke(1.dp, AgyBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                ) {
                    Text(
                        text = release.releaseNotes.ifBlank { "包含性能优化、体验改进与稳定性修复。" },
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AgyTextPrimary,
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }

                when (phase) {
                    is OtaPhase.Downloading -> {
                        val progress = phase.progress
                        val pct = (progress.fraction * 100f).roundToInt().coerceIn(0, 100)
                        LinearProgressIndicator(
                            progress = { progress.fraction.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(CircleShape),
                            color = AgyPrimary,
                            trackColor = AgyProgressTrack,
                            strokeCap = StrokeCap.Round
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val sizeLabel = if (progress.totalBytes > 0L) {
                                "${UpdateManager.formatBytesMb(progress.bytesRead)} / ${UpdateManager.formatBytesMb(progress.totalBytes)}"
                            } else {
                                UpdateManager.formatBytesMb(progress.bytesRead)
                            }
                            Text(text = sizeLabel, fontSize = 12.sp, color = AgyTextSecondary)
                            Text(
                                text = "$pct%",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyPrimary
                            )
                        }
                    }

                    is OtaPhase.Verifying -> {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(CircleShape),
                            color = AgyAmber,
                            trackColor = AgyProgressTrack,
                            strokeCap = StrokeCap.Round
                        )
                        Text(
                            text = "正在校验安装包 SHA-256 签名摘要...",
                            fontSize = 12.sp,
                            color = AgyAmber
                        )
                    }

                    is OtaPhase.ReadyToInstall -> {
                        Text(
                            text = if (otaState.canInstallPackages) {
                                "安装包下载并校验完成，点击下方按钮立即安装。"
                            } else {
                                "安装包已就绪，请先开启「允许安装未知来源应用」权限。"
                            },
                            fontSize = 12.sp,
                            color = if (otaState.canInstallPackages) AgyEmerald else AgyAmber
                        )
                    }

                    is OtaPhase.Error -> {
                        Text(
                            text = phase.message,
                            fontSize = 12.sp,
                            color = AgyRose
                        )
                    }

                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (phase) {
                is OtaPhase.Available -> {
                    Button(
                        onClick = onStartDownload,
                        colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                        shape = CircleShape
                    ) {
                        Text("立即更新")
                    }
                }

                is OtaPhase.Downloading -> {
                    Button(
                        onClick = {},
                        enabled = false,
                        shape = CircleShape
                    ) {
                        Text("下载中...")
                    }
                }

                is OtaPhase.Verifying -> {
                    Button(
                        onClick = {},
                        enabled = false,
                        shape = CircleShape
                    ) {
                        Text("校验中...")
                    }
                }

                is OtaPhase.ReadyToInstall -> {
                    if (!otaState.canInstallPackages) {
                        Button(
                            onClick = onOpenInstallPermission,
                            colors = ButtonDefaults.buttonColors(containerColor = AgyAmber),
                            shape = CircleShape
                        ) {
                            Text("去开启安装权限")
                        }
                    } else {
                        Button(
                            onClick = { onInstallApk(phase.apkFile) },
                            colors = ButtonDefaults.buttonColors(containerColor = AgyEmerald),
                            shape = CircleShape
                        ) {
                            Text("安装更新")
                        }
                    }
                }

                is OtaPhase.Error -> {
                    Button(
                        onClick = onStartDownload,
                        colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                        shape = CircleShape
                    ) {
                        Text("重试")
                    }
                }

                else -> Unit
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = if (phase is OtaPhase.Downloading) "后台下载" else "稍后",
                    color = AgyTextSecondary
                )
            }
        }
    )
}

@Composable
private fun FloatingBottomPillNav(
    selectedTab: MainTab,
    hasSettingsBadge: Boolean,
    onSelectTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .shadow(
                elevation = 10.dp,
                shape = CircleShape,
                ambientColor = AgyShadowTint,
                spotColor = AgyShadowTint
            ),
        shape = CircleShape,
        color = AgyCardBg,
        border = BorderStroke(1.dp, AgyBorderStrong)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MainTab.entries.forEach { tab ->
                val isSelected = tab == selectedTab
                Column(
                    modifier = Modifier
                        .widthIn(min = 84.dp)
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) AgyPrimarySoft else Color.Transparent)
                        .clickable { onSelectTab(tab) }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = if (isSelected) AgyPrimary else AgyTextPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                        if (tab == MainTab.SETTINGS && hasSettingsBadge) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 3.dp, y = (-2).dp)
                                    .size(7.dp)
                                    .background(AgyRose, CircleShape)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = tab.label,
                        fontSize = 12.sp,
                        lineHeight = 14.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) AgyPrimary else AgyTextPrimary
                    )
                }
            }
        }
    }
}
