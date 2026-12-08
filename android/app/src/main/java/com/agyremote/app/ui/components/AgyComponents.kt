package com.agyremote.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agyremote.app.core.network.WsConnectionState
import com.agyremote.app.data.dto.RunState
import com.agyremote.app.data.dto.SessionSource
import com.agyremote.app.ui.theme.AgyAmber
import com.agyremote.app.ui.theme.AgyAmberBg
import com.agyremote.app.ui.theme.AgyAmberText
import com.agyremote.app.ui.theme.AgyBorder
import com.agyremote.app.ui.theme.AgyCanvas
import com.agyremote.app.ui.theme.AgyCardBg
import com.agyremote.app.ui.theme.AgyEmerald
import com.agyremote.app.ui.theme.AgyEmeraldBg
import com.agyremote.app.ui.theme.AgyEmeraldText
import com.agyremote.app.ui.theme.AgyIndigo
import com.agyremote.app.ui.theme.AgyIndigoBg
import com.agyremote.app.ui.theme.AgyPillBg
import com.agyremote.app.ui.theme.AgyPrimary
import com.agyremote.app.ui.theme.AgyPrimaryDark
import com.agyremote.app.ui.theme.AgyPrimarySoft
import com.agyremote.app.ui.theme.AgyRose
import com.agyremote.app.ui.theme.AgyRoseBg
import com.agyremote.app.ui.theme.AgyRoseText
import com.agyremote.app.ui.theme.AgyShadowTint
import com.agyremote.app.ui.theme.AgyTextSecondary
import com.agyremote.app.ui.theme.AgyTopWash
import java.text.NumberFormat
import java.util.Locale

/**
 * Airy canvas background with a subtle cool-blue wash at the top matching the Antigravity mobile UI.
 */
@Composable
fun AgyCanvasBackground(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to AgyTopWash,
                        0.28f to AgyCanvas,
                        1.0f to AgyCanvas
                    )
                )
            )
    ) {
        content()
    }
}

/**
 * Stylized Antigravity "A" ribbon vector logo in a crisp rounded white icon tile.
 */
@Composable
fun AntigravityLogoBadge(
    size: Dp = 32.dp,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .size(size)
            .shadow(
                elevation = 4.dp,
                shape = RoundedCornerShape(9.dp),
                ambientColor = AgyShadowTint,
                spotColor = AgyShadowTint
            ),
        shape = RoundedCornerShape(9.dp),
        color = Color.White,
        border = BorderStroke(1.dp, AgyBorder)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .padding(size * 0.19f)
        ) {
            val w = this.size.width
            val h = this.size.height
            val strokeWidth = w * 0.20f

            val archPath = Path().apply {
                moveTo(w * 0.12f, h * 0.88f)
                cubicTo(
                    w * 0.30f, h * 0.56f,
                    w * 0.36f, h * 0.10f,
                    w * 0.50f, h * 0.10f
                )
                cubicTo(
                    w * 0.64f, h * 0.10f,
                    w * 0.70f, h * 0.56f,
                    w * 0.88f, h * 0.88f
                )
            }

            drawPath(
                path = archPath,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF4285F4),
                        Color(0xFF34A853),
                        Color(0xFFFBBC05),
                        Color(0xFFEA4335)
                    ),
                    start = Offset(0f, h),
                    end = Offset(w, h * 0.25f)
                ),
                style = Stroke(
                    width = strokeWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )

            // Subtle inner blue highlight on left sweep
            val accentPath = Path().apply {
                moveTo(w * 0.14f, h * 0.86f)
                cubicTo(
                    w * 0.32f, h * 0.54f,
                    w * 0.40f, h * 0.14f,
                    w * 0.50f, h * 0.12f
                )
            }
            drawPath(
                path = accentPath,
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF4C7BF4), Color(0xFF38BDF8))
                ),
                style = Stroke(
                    width = strokeWidth * 0.88f,
                    cap = StrokeCap.Round
                )
            )
        }
    }
}

/**
 * Smooth bottom canvas fade scrim placed behind floating chrome (nav capsule / quick composer)
 * so scrolled cards fade cleanly into `#F3F6FB` instead of bleeding behind controls.
 */
@Composable
fun BottomCanvasFadeScrim(
    height: Dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Transparent,
                        0.28f to AgyCanvas.copy(alpha = 0.86f),
                        0.55f to AgyCanvas,
                        1.0f to AgyCanvas
                    )
                )
            )
    )
}

/**
 * Pure white flat rounded card with `#E6ECF5` 1dp hairline border.
 * Elevation defaults to 0dp (declare elevation once — hairline border on `#F3F6FB` canvas).
 */
@Composable
fun AgyCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    elevation: Dp = 0.dp,
    containerColor: Color = AgyCardBg,
    borderColor: Color = AgyBorder,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val surfaceModifier = if (elevation > 0.dp) {
        modifier.shadow(
            elevation = elevation,
            shape = shape,
            ambientColor = AgyShadowTint,
            spotColor = AgyShadowTint
        )
    } else {
        modifier
    }
    Surface(
        modifier = surfaceModifier,
        shape = shape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(content = content)
    }
}

/**
 * Compact status pill with optional leading indicator dot (`>= 12sp` readable label).
 */
@Composable
fun AgyStatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    dotColor: Color? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(dotColor, CircleShape)
                )
                Spacer(modifier = Modifier.width(5.dp))
            }
            Text(
                text = text,
                color = contentColor,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

fun formatTokensZh(tokens: Long): String {
    if (tokens < 0L) return "0"
    return when {
        tokens >= 100_000_000L -> String.format(Locale.US, "%.2f 亿", tokens / 100_000_000.0)
        tokens >= 10_000L -> String.format(Locale.US, "%.1f 万", tokens / 10_000.0)
        else -> NumberFormat.getIntegerInstance(Locale.US).format(tokens)
    }
}

fun formatCount(value: Int): String = NumberFormat.getIntegerInstance(Locale.US).format(value)

fun formatRunStateZh(runState: String): String = when (runState) {
    RunState.RUNNING -> "运行中"
    RunState.WAITING_APPROVAL -> "待审批"
    RunState.FAILED -> "失败"
    RunState.CANCELLED -> "已取消"
    else -> "空闲"
}

fun runStateColors(runState: String): Pair<Color, Color> = when (runState) {
    RunState.RUNNING -> AgyPrimarySoft to AgyPrimaryDark
    RunState.WAITING_APPROVAL -> AgyAmberBg to AgyAmberText
    RunState.FAILED -> AgyRoseBg to AgyRoseText
    RunState.CANCELLED -> AgyPillBg to AgyTextSecondary
    else -> AgyEmeraldBg to AgyEmeraldText
}

fun formatSourceZh(source: String): String = when (source.lowercase(Locale.ROOT)) {
    SessionSource.DESKTOP -> "桌面端"
    SessionSource.BRIDGE -> "移动端"
    else -> "CLI"
}

fun sourceBadgeColors(source: String): Pair<Color, Color> = when (source.lowercase(Locale.ROOT)) {
    SessionSource.DESKTOP -> AgyIndigoBg to AgyIndigo
    SessionSource.BRIDGE -> AgyPrimarySoft to AgyPrimaryDark
    else -> AgyPillBg to AgyTextSecondary
}

fun connectionStateZh(state: WsConnectionState): String = when (state) {
    WsConnectionState.Connected -> "已连接 · WSS 加密"
    WsConnectionState.Connecting -> "正在连接..."
    is WsConnectionState.Reconnecting -> "重连中（第 ${state.attempt} 次）..."
    WsConnectionState.Disconnected -> "未连接"
}

fun quotaStatusColors(statusLabel: String, pct: Int): Pair<Color, Color> = when {
    statusLabel.contains("充裕") || pct >= 50 -> AgyEmeraldBg to AgyEmeraldText
    statusLabel.contains("偏低") || statusLabel.contains("紧张") || statusLabel.contains("偏紧") || pct >= 20 ->
        AgyAmberBg to AgyAmberText
    else -> AgyRoseBg to AgyRoseText
}
