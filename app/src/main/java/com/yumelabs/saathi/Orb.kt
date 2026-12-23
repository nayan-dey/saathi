package com.yumelabs.saathi

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp

/**
 * The circle in the middle of the home screen. It is the start and stop button, and its
 * movement says what Plato is doing: rings spreading outward while it listens or speaks,
 * an arc going round while it connects or works on the phone.
 */
@Composable
fun Orb(
    phase: Phase,
    enabled: Boolean,
    diameter: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = phase != Phase.IDLE
    val resting = MaterialTheme.colorScheme.surfaceContainerHighest
    val color by animateColorAsState(
        targetValue = if (active || enabled) phaseColor(phase) else resting,
        label = "orb colour",
    )
    val motion = rememberInfiniteTransition(label = "orb")
    val ringTime = if (phase == Phase.SPEAKING) 1100 else 2400
    val ring by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(ringTime, easing = LinearEasing), RepeatMode.Restart),
        label = "ring",
    )
    val turn by motion.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart),
        label = "turn",
    )

    Box(contentAlignment = Alignment.Center, modifier = modifier.size(diameter)) {
        Canvas(Modifier.fillMaxSize()) {
            val core = this.size.minDimension * 0.29f
            val edge = this.size.minDimension * 0.5f
            when (phase) {
                Phase.IDLE -> drawCircle(color.copy(alpha = 0.13f), radius = core * 1.32f)

                Phase.CONNECTING, Phase.ACTING -> {
                    val track = core * 1.32f
                    drawCircle(color.copy(alpha = 0.13f), radius = track)
                    drawArc(
                        color = color,
                        startAngle = turn,
                        sweepAngle = 80f,
                        useCenter = false,
                        topLeft = Offset(center.x - track, center.y - track),
                        size = Size(track * 2, track * 2),
                        style = Stroke(width = core * 0.09f, cap = StrokeCap.Round),
                    )
                }

                Phase.LISTENING, Phase.SPEAKING -> {
                    // Two rings half a cycle apart, each fading as it spreads.
                    for (index in 0..1) {
                        val progress = (ring + index * 0.5f) % 1f
                        drawCircle(
                            color = color.copy(alpha = 0.30f * (1f - progress)),
                            radius = core + (edge - core) * progress,
                        )
                    }
                }
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(lerp(color, Color.White, 0.30f), color),
                    center = Offset(center.x - core * 0.35f, center.y - core * 0.4f),
                    radius = core * 1.7f,
                ),
                radius = core,
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(diameter * 0.58f)
                .clip(CircleShape)
                .clickable(enabled = active || enabled, role = Role.Button, onClick = onClick),
        ) {
            Icon(
                painter = painterResource(if (active) R.drawable.ic_stop else R.drawable.ic_mic),
                contentDescription = if (active) "Stop" else "Start",
                tint = if (active || enabled) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(diameter * 0.2f),
            )
        }
    }
}
