package com.yuno

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Seconds the person must wait on the limit screen before Continue shows. */
const val LimitWaitSeconds = 10

/**
 * The daily limit screen (Settings › Wellbeing). It covers the page with black, over the video
 * cards, and leaves the top bar and the tab bar out: Settings stays open to change the limit.
 *
 * [secondsLeft] counts down on a ring; at zero a white Continue button grows in. Close the app
 * sits under it the whole time and ends the app.
 */
@Composable
fun WatchLimitOverlay(
    secondsLeft: Int,
    visible: Boolean,
    onContinue: () -> Unit,
    onCloseApp: () -> Unit,
) {
    val reduced = rememberReducedMotion()
    val show by animateFloatAsState(
        if (visible) 1f else 0f,
        if (reduced) snap() else tween(220),
        label = "limitScreen",
    )
    if (show == 0f) return
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = show }
            // Black over the page, so the cards behind stay but nothing there can be tapped.
            .background(Color.Black.copy(alpha = 0.94f))
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 32.dp),
        ) {
            Text(
                "Watch limit reached",
                color = Color.White,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 26.sp,
                lineHeight = 31.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "You have watched ${Wellbeing.label(Wellbeing.today)} today.",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            if (secondsLeft > 0) {
                CountdownRing(secondsLeft)
            } else {
                ContinueButton(onContinue)
            }
            Spacer(Modifier.height(28.dp))
            Text(
                "Close the app",
                color = Color.White.copy(alpha = 0.75f),
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier
                    .pressable(pressedScale = 0.94f, onClick = onCloseApp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

/** A thin ring that empties as the seconds run out, with the count in the middle. */
@Composable
private fun CountdownRing(secondsLeft: Int) {
    // A step a second: the ring slides to each new value instead of jumping.
    val sweep by animateFloatAsState(
        secondsLeft / LimitWaitSeconds.toFloat(),
        tween(900, easing = LinearEasing),
        label = "limitRing",
    )
    Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 5.dp.toPx()
            val inset = stroke / 2f
            val arcSize = size.copy(width = size.width - stroke, height = size.height - stroke)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = Color.White.copy(alpha = 0.16f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            drawArc(
                color = Color.White,
                startAngle = -90f,
                sweepAngle = 360f * sweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Text(
            "$secondsLeft",
            color = Color.White,
            fontFamily = RoundedHeavy,
            fontWeight = FontWeight.ExtraBold,
            fontSize = 34.sp,
        )
    }
}

/** The way out once the countdown ends: white on black, growing in with a small pop. */
@Composable
private fun ContinueButton(onContinue: () -> Unit) {
    val reduced = rememberReducedMotion()
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        grow.animateTo(
            1f,
            if (reduced) snap() else spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium),
        )
    }
    Box(
        Modifier
            .graphicsLayer {
                val s = 0.82f + 0.18f * grow.value
                scaleX = s
                scaleY = s
                alpha = grow.value
            }
            .pressable(pressedScale = 0.95f, onClick = onContinue)
            .height(48.dp)
            .background(Color.White, CircleShape)
            .padding(horizontal = 34.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("Continue", color = Color.Black, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
    }
}
