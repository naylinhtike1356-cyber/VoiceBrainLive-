package com.example.voicebrainlive.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** Cache the paths and brushes. The audio envelope changes only the drawing pass. */
@Composable
internal fun VoiceRibbon(status: VoiceStatus, modifier: Modifier, audioAmplitude: Float = 0f) {
    val phase by rememberInfiniteTransition(label = "voice").animateFloat(
        0f, (2 * PI).toFloat(), infiniteRepeatable(tween(
            if (status == VoiceStatus.IDLE) 4600 else 1650, easing = LinearEasing
        )), label = "phase"
    )
    val level by animateFloatAsState(audioAmplitude.coerceIn(0f, 1f), tween(105), label = "voiceLevel")
    Spacer(modifier.drawWithCache {
        val color = status.robotAccent
        val light = Brush.horizontalGradient(listOf(color.copy(.05f), Color(0xFF56E5DE),
            color, Color(0xFFAAA1FF), color.copy(.05f)))
        val wave = Path()
        val core = Stroke(1.65.dp.toPx(), cap = StrokeCap.Round)
        val echo = Stroke(.95.dp.toPx(), cap = StrokeCap.Round)
        val halo = Stroke(5.dp.toPx(), cap = StrokeCap.Round)
        val pi = PI.toFloat()
        onDrawBehind {
            val t = phase
            val energy = when (status) {
                VoiceStatus.IDLE -> .18f
                VoiceStatus.PROCESSING -> .46f
                VoiceStatus.LISTENING -> .26f + .7f * level
                VoiceStatus.SPEAKING -> .62f + .34f * level
            }
            for (layer in 2 downTo 0) {
                wave.reset()
                wave.moveTo(0f, center.y)
                for (i in 1..120) {
                    val x = i / 120f
                    val envelope = sin(pi*x)
                    val carrier = sin((6f + layer)*pi*x - t + layer*1.4f)
                    val overtone = sin(12f*pi*x + 2f*t - layer)
                    val y = envelope * envelope * (.7f * carrier + .3f * overtone)
                    wave.lineTo(x * size.width, center.y + y * center.y * energy)
                }
                if (layer == 0) drawPath(wave,light,.13f,style=halo)
                drawPath(wave,light,if (layer == 0) 1f else .47f,style=if (layer==0) core else echo)
            }
        }
    })
}
