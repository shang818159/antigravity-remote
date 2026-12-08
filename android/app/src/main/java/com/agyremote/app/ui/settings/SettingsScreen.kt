package com.agyremote.app.ui.settings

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.FormatSize
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.core.storage.ReaderFontScale
import com.agyremote.app.core.update.OtaPhase
import com.agyremote.app.core.update.OtaState
import com.agyremote.app.core.update.ReleaseInfo
import com.agyremote.app.core.update.UpdateManager
import com.agyremote.app.data.dto.ModelOptionDto
import com.agyremote.app.ui.components.AgyCard
import com.agyremote.app.ui.components.AgyStatusPill
import com.agyremote.app.ui.components.connectionStateZh
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyAmberBg
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyEmerald
import com.agyremote.app.ui.theme.AgyEmeraldBg
import com.agyremote.app.ui.theme.AgyInnerCardBg
import com.agyremote.app.ui.theme.AgyPillBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyProgressTrack
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.AgyTextTertiary
import com.agyremote.app.ui.theme.CodeTextStyle
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onUnpaired: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshInstallPermission()
    }

    var showModelSheet by remember { mutableStateOf(false) }
    var showUnpairDialog by remember { mutableStateOf(false) }
    var copiedNotice by remember { mutableStateOf(false) }

    LaunchedEffect(copiedNotice) {
        if (copiedNotice) {
            delay(2000)
            copiedNotice = false
        }
    }

    val (connBg, connFg) = when (state.connectionState) {
        WsConnectionState.Connected -> AgyEmeraldBg to AgyEmerald
        WsConnectionState.Connecting, is WsConnectionState.Reconnecting -> AgyAmberBg to AgyAmber
        WsConnectionState.Disconnected -> AgyPillBg to AgyTextSecondary
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = 10.dp,
            bottom = 128.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "设置",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = AgyTextPrimary
                )
                AgyStatusPill(
                    text = connectionStateZh(state.connectionState),
                    containerColor = connBg,
                    contentColor = connFg,
                    dotColor = connFg,
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { viewModel.reconnect() }
                )
            }
        }

        if (copiedNotice) {
            item(key = "copied_notice") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AgyEmeraldBg,
                    border = BorderStroke(1.dp, AgyEmerald.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "已复制 TLS 证书 SHA-256 指纹到剪贴板",
                        color = AgyEmerald,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }
        }

        // Host Connection Info Card
        item(key = "host_card") {
            AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .background(AgyPrimarySoft, RoundedCornerShape(11.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Computer,
                                contentDescription = null,
                                tint = AgyPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.hostName,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyTextPrimary
                            )
                            Text(
                                text = "已配对的桌面端 Bridge",
                                fontSize = 12.sp,
                                color = AgyTextSecondary
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp), color = AgyBorder)

                    SettingMetaRow(label = "服务地址", value = state.endpoint.ifBlank { "未配置" })
                    Spacer(modifier = Modifier.height(10.dp))
                    SettingMetaRow(label = "设备编号", value = state.deviceId.ifBlank { "未知" })
                    Spacer(modifier = Modifier.height(10.dp))

                    val cert = state.certSha256
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "TLS 证书指纹",
                                fontSize = 12.sp,
                                color = AgyTextSecondary
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = if (!cert.isNullOrBlank()) truncateCertPin(cert) else "系统 CA 校验",
                                style = CodeTextStyle,
                                color = AgyTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!cert.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        clipboard.setText(AnnotatedString(cert))
                                        copiedNotice = true
                                    },
                                shape = CircleShape,
                                color = AgyPrimarySoft
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = "复制指纹",
                                        tint = AgyPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "复制",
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

        // Default Model Preference Card
        item(key = "model_pref_card") {
            AgyCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showModelSheet = true },
                cornerRadius = 22.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(AgyPrimarySoft, RoundedCornerShape(11.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = AgyPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "默认模型偏好",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AgyTextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = state.selectedModelDisplay,
                            fontSize = 13.sp,
                            color = AgyPrimary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = AgyTextTertiary
                    )
                }
            }
        }

        // Reading Font Size Card
        item(key = "reader_font_card") {
            AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .background(AgyPrimarySoft, RoundedCornerShape(11.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.FormatSize,
                                contentDescription = null,
                                tint = AgyPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "对话阅读字号",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyTextPrimary
                            )
                            Text(
                                text = "调整长回复 Markdown 正文、代码与表格字号",
                                fontSize = 12.sp,
                                color = AgyTextSecondary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(AgyInnerCardBg)
                            .border(1.dp, AgyBorder, RoundedCornerShape(14.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ReaderFontScale.entries.forEach { option ->
                            val selected = option == state.readerFontScale
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { viewModel.selectReaderFontScale(option) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) AgyPrimary else Color.Transparent
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = option.labelZh,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (selected) Color.White else AgyTextPrimary
                                    )
                                    Text(
                                        text = option.percentLabel,
                                        fontSize = 10.sp,
                                        color = if (selected) Color.White.copy(alpha = 0.85f) else AgyTextTertiary
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AgyInnerCardBg,
                        border = BorderStroke(1.dp, AgyBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "预览：Antigravity 技术长文将以 ${state.readerFontScale.labelZh}（${state.readerFontScale.percentLabel}）字号排版。",
                            fontSize = (15f * state.readerFontScale.scale).sp,
                            lineHeight = (15f * 1.55f * state.readerFontScale.scale).sp,
                            color = AgyTextPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }

        // App Update Card (GitHub Releases Cloud OTA)
        item(key = "app_update_card") {
            AppUpdateCard(
                otaState = state.otaState,
                onCheckUpdate = { viewModel.checkForUpdate() },
                onStartDownload = { release -> viewModel.startUpdateDownload(release) },
                onOpenInstallPermission = {
                    context.startActivity(viewModel.buildUnknownSourcesSettingsIntent())
                },
                onInstallApk = { apkFile ->
                    context.startActivity(viewModel.buildInstallIntent(apkFile))
                }
            )
        }

        // Security & About Card
        item(key = "about_card") {
            AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.VerifiedUser,
                            contentDescription = null,
                            tint = AgyEmerald,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "端到端安全传输",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyTextPrimary
                            )
                            Text(
                                text = "强制 HTTPS/WSS 与叶子证书 SHA-256 固定，凭证使用硬件加密存储",
                                fontSize = 12.sp,
                                color = AgyTextSecondary
                            )
                        }
                    }

                    HorizontalDivider(color = AgyBorder)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = null,
                            tint = AgyTextSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "应用版本",
                            fontSize = 14.sp,
                            color = AgyTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "v${state.appVersion}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = AgyTextSecondary
                        )
                    }
                }
            }
        }

        // Unpair Action
        item(key = "unpair_button") {
            OutlinedButton(
                onClick = { showUnpairDialog = true },
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, AgyRose.copy(alpha = 0.4f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = AgyCardBg,
                    contentColor = AgyRose
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "断开并重新配对",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    if (showModelSheet) {
        ModalBottomSheet(
            onDismissRequest = { showModelSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = AgyCardBg
        ) {
            val effectiveModels = state.availableModels.ifEmpty {
                listOf(
                    ModelOptionDto(id = "pro", displayName = "Gemini Pro", tier = "高", pool = "gemini", available = true),
                    ModelOptionDto(id = "flash", displayName = "Gemini Flash", tier = "快", pool = "gemini", available = true)
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "选择默认模型",
                    style = MaterialTheme.typography.titleLarge,
                    color = AgyTextPrimary
                )
                effectiveModels.forEach { model ->
                    val selected = model.id == state.selectedModelId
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
                            .clickable(enabled = model.available) {
                                viewModel.selectDefaultModel(model.id)
                                showModelSheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = model.displayName.ifBlank { model.id },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AgyTextPrimary
                            )
                            Text(
                                text = model.id,
                                fontSize = 11.sp,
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
    }

    if (showUnpairDialog) {
        AlertDialog(
            onDismissRequest = { showUnpairDialog = false },
            containerColor = AgyCardBg,
            title = {
                Text(
                    text = "断开当前主机？",
                    fontWeight = FontWeight.Bold,
                    color = AgyTextPrimary
                )
            },
            text = {
                Text(
                    text = "将清除本机保存的访问令牌和证书指纹，并跳转至扫码配对页面。",
                    color = AgyTextSecondary
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUnpairDialog = false
                        viewModel.unpair(onUnpaired)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AgyRose),
                    shape = CircleShape
                ) {
                    Text("确认断开")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnpairDialog = false }) {
                    Text("取消", color = AgyTextSecondary)
                }
            }
        )
    }
}

@Composable
private fun SettingMetaRow(
    label: String,
    value: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = AgyTextSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = AgyTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun truncateCertPin(pin: String): String {
    val clean = pin.trim()
    return if (clean.length <= 28) clean else "${clean.take(18)}…${clean.takeLast(8)}"
}

@Composable
private fun AppUpdateCard(
    otaState: OtaState,
    onCheckUpdate: () -> Unit,
    onStartDownload: (ReleaseInfo) -> Unit,
    onOpenInstallPermission: () -> Unit,
    onInstallApk: (File) -> Unit
) {
    val phase = otaState.phase
    val isBusy = phase is OtaPhase.Checking || phase is OtaPhase.Downloading || phase is OtaPhase.Verifying

    val (statusText, statusBg, statusFg) = when (phase) {
        OtaPhase.Idle -> Triple("当前版本 v${otaState.currentVersion}", AgyPillBg, AgyTextSecondary)
        OtaPhase.Checking -> Triple("正在检查更新...", AgyPrimarySoft, AgyPrimary)
        is OtaPhase.UpToDate -> Triple("已是最新版本", AgyEmeraldBg, AgyEmerald)
        is OtaPhase.Available -> Triple("发现新版本 v${phase.release.version}", AgyPrimarySoft, AgyPrimary)
        is OtaPhase.Downloading -> Triple("正在下载 v${phase.release.version}", AgyPrimarySoft, AgyPrimary)
        is OtaPhase.Verifying -> Triple("正在校验安装包...", AgyAmberBg, AgyAmber)
        is OtaPhase.ReadyToInstall -> Triple("v${phase.release.version} 已就绪", AgyEmeraldBg, AgyEmerald)
        is OtaPhase.Error -> Triple("更新检查异常", AgyRoseBg, AgyRose)
    }

    val activeRelease: ReleaseInfo? = when (phase) {
        is OtaPhase.Available -> phase.release
        is OtaPhase.Downloading -> phase.release
        is OtaPhase.Verifying -> phase.release
        is OtaPhase.ReadyToInstall -> phase.release
        is OtaPhase.Error -> phase.release
        else -> null
    }

    AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(AgyPrimarySoft, RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = AgyPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "应用更新",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AgyTextPrimary
                    )
                    Text(
                        text = "当前版本 v${otaState.currentVersion}",
                        fontSize = 12.sp,
                        color = AgyTextSecondary
                    )
                }
                OutlinedButton(
                    onClick = onCheckUpdate,
                    enabled = !isBusy,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, if (isBusy) AgyBorder else AgyPrimary.copy(alpha = 0.45f)),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = AgyCardBg,
                        contentColor = AgyPrimary
                    )
                ) {
                    if (phase is OtaPhase.Checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = AgyPrimary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "检查中",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text(
                            text = "检查更新",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                AgyStatusPill(
                    text = statusText,
                    containerColor = statusBg,
                    contentColor = statusFg,
                    dotColor = statusFg
                )
                if (activeRelease != null && activeRelease.apkSizeBytes > 0L) {
                    Text(
                        text = UpdateManager.formatBytesMb(activeRelease.apkSizeBytes),
                        fontSize = 12.sp,
                        color = AgyTextTertiary
                    )
                }
            }

            if (activeRelease != null && activeRelease.releaseNotes.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AgyInnerCardBg,
                    border = BorderStroke(1.dp, AgyBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(
                            text = "更新说明",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AgyTextSecondary
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = activeRelease.releaseNotes,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            color = AgyTextPrimary,
                            maxLines = 6,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (phase is OtaPhase.Downloading) {
                val progress = phase.progress
                val pct = (progress.fraction * 100f).roundToInt().coerceIn(0, 100)
                Spacer(modifier = Modifier.height(12.dp))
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
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val sizeLabel = if (progress.totalBytes > 0L) {
                        "${UpdateManager.formatBytesMb(progress.bytesRead)} / ${UpdateManager.formatBytesMb(progress.totalBytes)}"
                    } else {
                        UpdateManager.formatBytesMb(progress.bytesRead)
                    }
                    Text(
                        text = sizeLabel,
                        fontSize = 12.sp,
                        color = AgyTextSecondary
                    )
                    Text(
                        text = "$pct%",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AgyPrimary
                    )
                }
            }

            if (phase is OtaPhase.Verifying) {
                Spacer(modifier = Modifier.height(12.dp))
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(CircleShape),
                    color = AgyAmber,
                    trackColor = AgyProgressTrack,
                    strokeCap = StrokeCap.Round
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "正在校验 SHA-256 完整性摘要...",
                    fontSize = 12.sp,
                    color = AgyAmber
                )
            }

            if (phase is OtaPhase.Error) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AgyRoseBg,
                    border = BorderStroke(1.dp, AgyRose.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = phase.message,
                        fontSize = 12.sp,
                        color = AgyRose,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            when (phase) {
                is OtaPhase.Available -> {
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { onStartDownload(phase.release) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        Text(
                            text = "立即更新",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                is OtaPhase.Error -> {
                    if (phase.release != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Button(
                            onClick = { onStartDownload(phase.release) },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                        ) {
                            Text(
                                text = "重新下载",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                is OtaPhase.ReadyToInstall -> {
                    Spacer(modifier = Modifier.height(12.dp))
                    if (!otaState.canInstallPackages) {
                        Button(
                            onClick = onOpenInstallPermission,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AgyAmber),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.InstallMobile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "去开启安装权限",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    } else {
                        Button(
                            onClick = { onInstallApk(phase.apkFile) },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AgyEmerald),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.InstallMobile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "安装更新",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                else -> Unit
            }
        }
    }
}
