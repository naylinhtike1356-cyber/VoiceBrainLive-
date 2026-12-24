package com.example.voicebrainlive.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

internal val VoiceStatus.robotAccent: Color
    get() = when (this) {
        VoiceStatus.LISTENING -> Color(0xFF56E5FF) // Crisp Sky Cyan
        VoiceStatus.SPEAKING -> Color(0xFFFF91BA) // Modern Rose
        VoiceStatus.PROCESSING -> Color(0xFFFFCB69) // Warm Amber
        VoiceStatus.IDLE -> Color(0xFFA7CBFF) // Cool Titanium
    }

/** One coordinate system for the small floating control and the large home companion. */
@Composable
fun AnimatedRobotAvatar(status: VoiceStatus, modifier: Modifier = Modifier, audioAmplitude: Float = 0f) {
    // Animations for eyes and aura
    val cycle by rememberInfiniteTransition(label = "robot").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(4800, easing = LinearEasing)),
        label = "breathing"
    )
    // Smooth state transitions
    val tilt by animateFloatAsState(
        when (status) {
            VoiceStatus.LISTENING -> -7f
            VoiceStatus.PROCESSING -> 5f
            else -> 0f
        },
        tween(260), label = "headTilt"
    )
    val amplitude by rememberUpdatedState(audioAmplitude.coerceIn(0f, 1f))
    val accent = status.robotAccent

    // Cache shaders and read the clock only at draw time. Animation never recomposes Home.
    Spacer(modifier.size(64.dp).drawWithCache {
        val unit = size.minDimension / 100f
        val enamel = Brush.linearGradient(
            0f to Color.White, 0.40f to Color(0xFFDFEDFF), 0.78f to Color(0xFFA5BCE5),
            1f to Color(0xFF718BE6), start = Offset(30f, 21f), end = Offset(64f, 72f)
        )
        val glass = Brush.radialGradient(
            colors = listOf(
                Color(0xFF344663), // Highlight
                Color(0xFF182542), // Mid tone
                Color(0xFF0E152F), // Shadow
                Color(0xFF080F24)  // Deep shadow edge
            ),
            center = Offset(37f, 22f), radius = 40f
        )
        val aura = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.4f), Color.Transparent), Offset(50f, 50f), 50f
        )
        val glow = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.6f), Color.Transparent), Offset.Zero, 11f
        )
        val rim = Stroke(1.1f)
        val smile = Stroke(2.3f, cap = StrokeCap.Round)
        onDrawBehind {
            if (unit <= 0f) return@onDrawBehind
            val t = cycle
            val angle = t * 2f * PI.toFloat()
            val bob = sin(angle)
            val signal = if (status == VoiceStatus.LISTENING || status == VoiceStatus.SPEAKING) amplitude else 0f
            withTransform({
                translate(center.x - unit * 50f, center.y - unit * 50f)
                scale(unit, unit, Offset.Zero)
            }) {
                // Aura / Glow
                drawCircle(aura, 50f, Offset(50f, 50f), alpha = 0.7f + bob * 0.08f + signal * 0.2f)
                drawOval(accent.copy(alpha = 0.14f + bob * 0.06f), Offset(33f, 96f), Size(34f, 2.5f))
                translate(top = bob * 2f) {
                    // Draw 3D Sphere Body (Modern Titanium/Obsidian Metallic Look)
                    drawRoundRect(enamel, Offset(34f, 63f), Size(32f, 29f), CornerRadius(14f))
                    drawCircle(Color(0xFF1E294B), 5f, Offset(50f, 80f))
                    // Tech Ring (Subtle futuristic detail)
                    drawCircle(accent, 3f + signal, Offset(50f, 80f), style = rim)
                    for (side in -1..1 step 2) {
                        val joint = Offset(50f + 21f * side, 74f)
                        rotate(-side * (23f + bob * 6f), joint) {
                            drawOval(enamel, joint - Offset(4.5f, 5f), Size(9f, 17f))
                        }
                    }
                    rotate(tilt, Offset(50f, 45f)) {
                        // Subtle antenna / sensor crown for recognizable robot silhouette
                        drawLine(Color(0xFFACBEE5), Offset(50f, 10f), Offset(50f, 23f), 2.8f)
                        drawCircle(accent, 4f + signal * 1.5f, Offset(50f, 10f))
                        drawCircle(Color.White, 1.6f, Offset(49f, 9f))
                        for (side in -1..1 step 2) {
                            val pad = Offset(50f + side * 35f, 44f)
                            drawRoundRect(Color(0xFF5676B8), pad - Offset(8f, 11f), Size(16f, 22f), CornerRadius(7f))
                            drawRoundRect(accent, pad - Offset(6f, 8f), Size(12f, 16f), CornerRadius(5f))
                        }
                        // Draw the robot head sphere
                        drawRoundRect(enamel, Offset(14f, 18f), Size(72f, 52f), CornerRadius(23f))
                        // Subtle glass rim reflection
                        drawRoundRect(Color.White.copy(alpha = 0.65f), Offset(15f, 19f), Size(70f, 50f), CornerRadius(22f), style = rim)
                        // Sleek dark glass visor plate
                        drawRoundRect(glass, Offset(20f, 25f), Size(60f, 38f), CornerRadius(17f))
                        drawArc(Color.White.copy(alpha = 0.38f), 196f, 60f, false, Offset(23f, 28f), Size(26f, 26f), style = rim)

                        // Draw Eyes (inside visor)
                        val blink = (abs(t - 0.77f) * 55f).coerceIn(0.13f, 1f)
                        val height = if (status == VoiceStatus.LISTENING) 7f else 5.7f
                        val gaze = if (status == VoiceStatus.PROCESSING) sin(angle * 3f) * 3f else 0f
                        for (side in -1..1 step 2) {
                            translate(left = 50f + side * 12f + gaze, top = 42f) {
                                drawCircle(glow, 11f, Offset.Zero, alpha = blink)
                                drawLine(accent, Offset(0f, -height * blink), Offset(0f, height * blink),
                                    strokeWidth = 6.5f * blink.coerceAtLeast(0.38f), cap = StrokeCap.Round)
                                if (blink > 0.8f) drawCircle(Color.White, 1.4f, Offset(-0.7f, -3f))
                            }
                        }
                        // Expressive speaking equalizer mouth (3-bar waveform when speaking, sleek pill otherwise)
                        when (status) {
                            VoiceStatus.SPEAKING -> for (i in -1..1) {
                                val h = 1.3f + abs(sin(angle * 8f + i * 1.5f)) * 2f + signal * 1.5f
                                drawLine(accent, Offset(50f + i * 4f, 54f - h), Offset(50f + i * 4f, 54f + h),
                                    strokeWidth = 2.5f, cap = StrokeCap.Round)
                            }
                            VoiceStatus.PROCESSING -> for (i in -1..1) {
                                drawCircle(accent, 1.7f, Offset(50f + i * 5f, 54f + sin(angle * 4f - i) * 1.5f))
                            }
                            VoiceStatus.LISTENING -> drawLine(accent, Offset(47f, 54f), Offset(53f, 54f), 2.5f, StrokeCap.Round)
                            VoiceStatus.IDLE -> drawArc(accent, 24f, 132f, false, Offset(44f, 47f), Size(12f, 9f), style = smile)
                        }
                    }
                }
            }
        }
    })
}
