package com.example.voicebrainlive.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp

@Composable
fun AnimatedRobotAvatar(status: VoiceStatus, modifier: Modifier = Modifier) {
    // Animations for eyes and aura
    val infiniteTransition = rememberInfiniteTransition(label = "robot_animation")

    val breathePulse by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = LinearOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "breathe"
    )

    val speakPulse by infiniteTransition.animateFloat(
        initialValue = 0.7f,
        targetValue = 1.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(250, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "speak"
    )
    
    val processingRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "processing"
    )

    val techRingRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(10000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "tech_ring"
    )

    // Smooth state transitions
    val targetEyeHeight = when (status) {
        VoiceStatus.LISTENING -> 24f
        VoiceStatus.SPEAKING -> 18f
        VoiceStatus.PROCESSING -> 14f
        VoiceStatus.IDLE -> 15f
    }
    
    val targetEyeWidth = when (status) {
        VoiceStatus.LISTENING -> 19f
        VoiceStatus.SPEAKING -> 20f
        VoiceStatus.PROCESSING -> 16f
        VoiceStatus.IDLE -> 15f
    }

    val eyeHeight by animateFloatAsState(targetValue = targetEyeHeight, animationSpec = tween(260), label = "eyeH")
    val eyeWidth by animateFloatAsState(targetValue = targetEyeWidth, animationSpec = tween(260), label = "eyeW")

    val eyeColor = when (status) {
        VoiceStatus.LISTENING -> Color(0xFF38BDF8) // Crisp Sky Cyan
        VoiceStatus.SPEAKING -> Color(0xFFF43F5E) // Modern Rose
        VoiceStatus.PROCESSING -> Color(0xFFFBBF24) // Warm Amber
        VoiceStatus.IDLE -> Color(0xFF94A3B8) // Cool Titanium
    }

    Canvas(modifier = modifier.size(64.dp)) {
        val center = Offset(size.width / 2, size.height / 2 + size.height * 0.03f)
        val radius = size.width / 2.35f * if (status == VoiceStatus.IDLE || status == VoiceStatus.LISTENING) breathePulse else 1f

        // Subtle antenna / sensor crown for recognizable robot silhouette
        val antennaBaseY = center.y - radius
        val antennaTopY = antennaBaseY - radius * 0.22f
        drawLine(
            color = Color(0xFF64748B),
            start = Offset(center.x, antennaBaseY + 2f),
            end = Offset(center.x, antennaTopY),
            strokeWidth = (radius * 0.08f).coerceAtLeast(2f)
        )
        drawCircle(
            color = eyeColor,
            radius = (radius * 0.10f).coerceAtLeast(2.5f),
            center = Offset(center.x, antennaTopY)
        )

        // Draw 3D Sphere Body (Modern Titanium/Obsidian Metallic Look)
        val bodyGradient = Brush.radialGradient(
            colors = listOf(
                Color(0xFF475569), // Highlight
                Color(0xFF1E293B), // Mid tone
                Color(0xFF0F172A), // Shadow
                Color(0xFF020617)  // Deep shadow edge
            ),
            center = Offset(center.x * 0.65f, center.y * 0.55f),
            radius = radius * 1.35f
        )
        
        // Aura / Glow
        if (status != VoiceStatus.IDLE) {
            val auraRadius = radius * (if (status == VoiceStatus.SPEAKING) speakPulse else breathePulse) * 1.38f
            val auraBrush = Brush.radialGradient(
                colors = listOf(eyeColor.copy(alpha = 0.42f), Color.Transparent),
                center = center,
                radius = auraRadius
            )
            drawCircle(brush = auraBrush, radius = auraRadius, center = center)
        }

        // Tech Ring (Subtle futuristic detail)
        rotate(degrees = techRingRotation, pivot = center) {
            drawCircle(
                color = eyeColor.copy(alpha = if (status == VoiceStatus.IDLE) 0.20f else 0.45f),
                radius = radius * 1.14f,
                center = center,
                style = Stroke(
                    width = 3f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 10f, 4f, 10f))
                )
            )
        }

        // Draw the robot head sphere
        drawCircle(brush = bodyGradient, radius = radius, center = center)

        // Sleek dark glass visor plate
        val visorWidth = radius * 1.48f
        val visorHeight = radius * 1.06f
        val visorTopLeft = Offset(center.x - visorWidth / 2, center.y - visorHeight / 2.2f)
        drawRoundRect(
            color = Color(0xFF060B19).copy(alpha = 0.92f),
            topLeft = visorTopLeft,
            size = Size(visorWidth, visorHeight),
            cornerRadius = CornerRadius(visorHeight * 0.42f, visorHeight * 0.42f)
        )
        drawRoundRect(
            color = eyeColor.copy(alpha = if (status == VoiceStatus.IDLE) 0.28f else 0.55f),
            topLeft = visorTopLeft,
            size = Size(visorWidth, visorHeight),
            cornerRadius = CornerRadius(visorHeight * 0.42f, visorHeight * 0.42f),
            style = Stroke(width = 1.8f)
        )

        // Draw Eyes (inside visor)
        val eyeSpacing = radius * 0.34f
        val eyeYOffset = if (status == VoiceStatus.SPEAKING) (speakPulse - 1f) * 4f else 0f
        val eyeY = center.y - (radius * 0.10f) + eyeYOffset
        
        var leftEyeX = center.x - eyeSpacing
        var rightEyeX = center.x + eyeSpacing
        
        if (status == VoiceStatus.PROCESSING) {
            val offset = kotlin.math.sin(processingRotation * Math.PI / 180).toFloat() * (radius * 0.16f)
            leftEyeX += offset
            rightEyeX += offset
        }
        
        val leftEyeCenter = Offset(leftEyeX, eyeY)
        val rightEyeCenter = Offset(rightEyeX, eyeY)
        val scaleFactor = (radius / 29f).coerceIn(0.6f, 1.8f)
        val scaledEyeW = eyeWidth * scaleFactor * 0.55f
        val scaledEyeH = eyeHeight * scaleFactor * 0.55f
        
        if (status != VoiceStatus.IDLE) {
            val glowR = scaledEyeW * 2.2f
            drawCircle(
                brush = Brush.radialGradient(listOf(eyeColor.copy(alpha = 0.65f), Color.Transparent), leftEyeCenter, glowR),
                radius = glowR,
                center = leftEyeCenter
            )
            drawCircle(
                brush = Brush.radialGradient(listOf(eyeColor.copy(alpha = 0.65f), Color.Transparent), rightEyeCenter, glowR),
                radius = glowR,
                center = rightEyeCenter
            )
        }

        val eyeSize = Size(scaledEyeW, scaledEyeH)
        val cornerRadius = CornerRadius(scaledEyeW / 2, scaledEyeW / 2)
        drawRoundRect(
            color = if (status == VoiceStatus.IDLE) Color(0xFFE2E8F0) else Color.White,
            topLeft = Offset(leftEyeCenter.x - scaledEyeW / 2, leftEyeCenter.y - scaledEyeH / 2),
            size = eyeSize,
            cornerRadius = cornerRadius
        )
        drawRoundRect(
            color = if (status == VoiceStatus.IDLE) Color(0xFFE2E8F0) else Color.White,
            topLeft = Offset(rightEyeCenter.x - scaledEyeW / 2, rightEyeCenter.y - scaledEyeH / 2),
            size = eyeSize,
            cornerRadius = cornerRadius
        )

        // Expressive speaking equalizer mouth (3-bar waveform when speaking, sleek pill otherwise)
        val mouthY = center.y + (radius * 0.28f)
        if (status == VoiceStatus.SPEAKING) {
            val barW = (radius * 0.11f).coerceAtLeast(3f)
            val barGap = barW * 1.45f
            val heights = listOf(
                radius * 0.14f * speakPulse,
                radius * 0.26f * (2f - speakPulse).coerceIn(0.6f, 1.4f),
                radius * 0.14f * speakPulse
            )
            heights.forEachIndexed { idx, h ->
                val x = center.x + (idx - 1) * barGap - barW / 2
                drawRoundRect(
                    color = eyeColor,
                    topLeft = Offset(x, mouthY - h / 2),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(barW / 2, barW / 2)
                )
            }
        } else {
            val mouthWidth = radius * 0.44f
            val mouthHeight = if (status == VoiceStatus.IDLE) 2.5f * scaleFactor else 4f * scaleFactor
            drawRoundRect(
                color = eyeColor.copy(alpha = if (status == VoiceStatus.IDLE) 0.7f else 1f),
                topLeft = Offset(center.x - mouthWidth / 2, mouthY - mouthHeight / 2),
                size = Size(mouthWidth, mouthHeight),
                cornerRadius = CornerRadius(mouthHeight / 2, mouthHeight / 2)
            )
        }
        
        // Subtle glass rim reflection
        val reflectionGradient = Brush.linearGradient(
            colors = listOf(Color.White.copy(alpha = 0.45f), Color.Transparent),
            start = Offset(center.x - radius, center.y - radius),
            end = Offset(center.x + radius * 0.5f, center.y + radius * 0.5f)
        )
        drawCircle(brush = reflectionGradient, radius = radius * 0.96f, center = center, style = Stroke(width = 1.6f))
    }
}
