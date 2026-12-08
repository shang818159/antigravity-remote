package com.agyremote.app.ui.pairing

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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.agyremote.app.ui.components.AgyCanvasBackground
import com.agyremote.app.ui.components.AgyCard
import com.agyremote.app.ui.components.AntigravityLogoBadge
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyTextPrimary
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.CodeTextStyle
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

@Composable
fun PairingScreen(
    onPaired: () -> Unit,
    viewModel: PairingViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state.isPairedSuccess) {
        if (state.isPairedSuccess) {
            onPaired()
        }
    }

    AgyCanvasBackground {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(modifier = Modifier.height(6.dp))

            // Brand header
            Row(verticalAlignment = Alignment.CenterVertically) {
                AntigravityLogoBadge(size = 38.dp)
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "配对 Antigravity Bridge",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = AgyTextPrimary
                    )
                    Text(
                        text = "安全连接您的 PC 桌面端编程工作台",
                        fontSize = 13.sp,
                        color = AgyTextSecondary
                    )
                }
            }

            // TLS Security notice card
            AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 20.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(AgyPrimarySoft, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = AgyPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "强制使用 HTTPS/WSS 与 TLS 证书指纹固定。请扫描 PC 端 agy-bridge 输出的二维码，或在下方粘贴配对 JSON。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = AgyTextSecondary
                    )
                }
            }

            // Mode segmented pill toggle
            Surface(
                shape = CircleShape,
                color = AgyCardBg,
                border = BorderStroke(1.dp, AgyBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(4.dp)) {
                    val modes = listOf(
                        PairingMode.QR_AND_JSON to "扫码 / JSON 粘贴",
                        PairingMode.MANUAL_FIELDS to "手动输入地址"
                    )
                    modes.forEach { (mode, label) ->
                        val active = state.mode == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (active) AgyPrimary else Color.Transparent)
                                .clickable { viewModel.setMode(mode) }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) Color.White else AgyTextPrimary
                            )
                        }
                    }
                }
            }

            // Form card
            AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 22.dp) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (state.mode == PairingMode.QR_AND_JSON) {
                        Button(
                            onClick = {
                                val options = GmsBarcodeScannerOptions.Builder()
                                    .enableAutoZoom()
                                    .build()
                                val scanner = GmsBarcodeScanning.getClient(context, options)
                                scanner.startScan()
                                    .addOnSuccessListener { barcode ->
                                        val raw = barcode.rawValue
                                        if (!raw.isNullOrBlank()) {
                                            viewModel.pairFromQrJson(raw)
                                        } else {
                                            viewModel.onScanError("扫描到的二维码内容为空")
                                        }
                                    }
                                    .addOnFailureListener { err ->
                                        viewModel.onScanError(
                                            err.message ?: "系统扫码组件暂不可用，请直接粘贴下方配对 JSON"
                                        )
                                    }
                            },
                            enabled = !state.isLoading,
                            colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("扫描 Bridge 二维码", fontWeight = FontWeight.SemiBold)
                        }

                        OutlinedTextField(
                            value = state.pastedJson,
                            onValueChange = viewModel::onPastedJsonChange,
                            label = { Text("或粘贴配对 JSON 内容") },
                            placeholder = {
                                Text("""{"v":1,"host_name":"PC","endpoints":["https://..."],"cert_sha256":"sha256:...","pair_code":"..."}""")
                            },
                            textStyle = CodeTextStyle,
                            minLines = 5,
                            maxLines = 9,
                            enabled = !state.isLoading,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedButton(
                            onClick = { viewModel.pairFromQrJson(state.pastedJson) },
                            enabled = !state.isLoading && state.pastedJson.isNotBlank(),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, AgyPrimary.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                        ) {
                            Text("使用粘贴的 JSON 连接", fontWeight = FontWeight.SemiBold, color = AgyPrimary)
                        }
                    } else {
                        OutlinedTextField(
                            value = state.manualEndpoint,
                            onValueChange = viewModel::onManualEndpointChange,
                            label = { Text("HTTPS 服务地址") },
                            placeholder = { Text("https://192.168.1.23:8765") },
                            singleLine = true,
                            enabled = !state.isLoading,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = state.manualPairCode,
                            onValueChange = viewModel::onManualPairCodeChange,
                            label = { Text("一次性配对码") },
                            placeholder = { Text("A7K9-M2P4-X8Q1") },
                            singleLine = true,
                            enabled = !state.isLoading,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = state.manualCertSha256,
                            onValueChange = viewModel::onManualCertSha256Change,
                            label = { Text("TLS 证书 SHA-256 指纹（可选）") },
                            placeholder = { Text("sha256:9f86d081...") },
                            textStyle = CodeTextStyle,
                            singleLine = true,
                            enabled = !state.isLoading,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Button(
                            onClick = viewModel::pairManually,
                            enabled = !state.isLoading &&
                                state.manualEndpoint.isNotBlank() &&
                                state.manualPairCode.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = AgyPrimary),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Text("立即配对", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            if (state.isLoading) {
                AgyCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 16.dp) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = AgyPrimary
                        )
                        Text(
                            text = state.statusMessage ?: "正在连接桌面端...",
                            fontSize = 14.sp,
                            color = AgyTextPrimary
                        )
                    }
                }
            }

            state.errorMessage?.let { error ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AgyRoseBg,
                    border = BorderStroke(1.dp, AgyRose.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = error,
                        color = AgyRose,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
