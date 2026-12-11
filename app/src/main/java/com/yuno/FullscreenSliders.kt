package com.yuno

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.yuno.icons.SfIcons

/**
 * Fullscreen brightness and volume (GitHub issues #3 and #6): a vertical drag that starts on the
 * left [SideShare] of the video sets the screen's brightness, on the right the media volume; up
 * is more, [SwipeRangeShare] of the screen's height is the whole range. A level pill on that side shows where it
 * is. The middle keeps swipe down to leave fullscreen ([onSwipeDown]). Nothing is taken before
 * touch slop, so taps and double-tap seek are untouched. The brightness is the window's own
 * (the system setting is never changed) and goes back to the system's when fullscreen closes,
 * or once a drag passes a little below the bottom: then adaptive brightness runs the screen again.
 * A drag keeps a level a little under zero so the auto band is easy to reach, and an upward drag
 * out of auto starts just under the threshold instead of jumping to the system's own level.
 * Brightness levels are on Android's own slider curve ([toSlider] / [fromSlider]), not the raw
 * linear value: on that, the top half of a drag barely changed anything, everything happened
 * in the bottom third, and the pill disagreed with the system slider (40% vs its 82%).
 */
@Stable
class FullscreenSliders(context: Context, playerWindow: android.view.Window? = null) {
    enum class Kind { Brightness, Volume }

    private val activity = context.findActivity()
    private val window = playerWindow ?: activity?.window
    private val audio = context.getSystemService(AudioManager::class.java)
    private val maxVolume = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1
    /**
     * The level this player session set, kept so a new drag carries on from it. Reading the
     * window back instead let Android's adaptive brightness move the level between drags, and
     * an upward swipe then started from whatever it had picked (the reported "starts from the
     * minimum" jump).
     */
    private var sessionSlider: Float? = null
    /**
     * The drag's own level, which may sit a little below zero: the band where the phone's auto
     * brightness has the screen. It stops at [AutoFloor], so a long drag down is easy to undo.
     */
    private var rawLevel = 0f

    /** What's being dragged right now (null: nothing), and its level, 0..1. */
    var active by mutableStateOf<Kind?>(null)
        private set
    var level by mutableFloatStateOf(0f)
        private set
    /** Last time a drag moved, so the pill fades out a moment after it stops. */
    var touchedAt by mutableStateOf(0L)
        private set
    var shown by mutableStateOf<Kind?>(null)
        private set

    fun begin(kind: Kind): Boolean {
        if (kind == Kind.Volume && (audio == null || audio.isVolumeFixed)) return false
        level = when (kind) {
            Kind.Brightness -> currentBrightness()
            Kind.Volume -> audio!!.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
        }
        rawLevel = level
        active = kind
        shown = kind
        touchedAt = System.nanoTime()
        return true
    }

    /** [fraction] of the full range; positive = more. */
    fun move(fraction: Float) {
        val kind = active ?: return
        touchedAt = System.nanoTime()
        when (kind) {
            // Past a little below the bottom = "let the phone decide": the window stops keeping
            // a level, so adaptive brightness takes the screen back (it keeps using the
            // system's setting). The drag keeps its own level so it can come back up.
            Kind.Brightness -> {
                rawLevel = (rawLevel + fraction).coerceIn(AutoFloor, 1f)
                level = rawLevel.coerceIn(0f, 1f)
                if (rawLevel < AutoBelow) releaseBrightness() else setBrightness(rawLevel)
            }
            // Whole steps only; the level itself stays fractional so slow drags still get there.
            Kind.Volume -> {
                level = (level + fraction).coerceIn(0f, 1f)
                val step = (level * maxVolume).roundToInt()
                if (step != audio?.getStreamVolume(AudioManager.STREAM_MUSIC)) audio?.setStreamVolume(AudioManager.STREAM_MUSIC, step, 0)
            }
        }
    }

    fun end() {
        if (active == Kind.Volume) level = (audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0).toFloat() / maxVolume
        // Brightness stays the session's own until fullscreen closes: the window keeps the
        // value the person chose instead of going back to the system's while they watch.
        if (active == Kind.Brightness) sessionSlider?.let { applyBrightness(it) }
        active = null
        touchedAt = System.nanoTime()
    }

    fun hide() { if (active == null) shown = null }

    /**
     * Where the brightness is now, as a slider position: the window's own if one is set, else the
     * system's (which follows adaptive brightness too: Android writes what it picked into it).
     */
    private fun currentBrightness(): Float {
        sessionSlider?.let { return it }
        val own = window?.attributes?.screenBrightness ?: -1f
        // No level of our own means the phone's auto brightness is in charge: start just under
        // the threshold, so the first nudge up leaves auto instead of jumping to the old level.
        if (own < 0f) return AutoSeed
        if (own >= 0f) return toSlider(own)
        val system = runCatching { Settings.System.getInt(activity?.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128)
        // The setting's 1..255 is the 0..1 brightness, linearly (BrightnessSynchronizer).
        return toSlider(((system - 1) / 254f).coerceIn(0f, 1f))
    }

    private fun setBrightness(slider: Float) {
        sessionSlider = slider.coerceIn(0f, 1f)
        applyBrightness(slider)
    }

    private fun applyBrightness(slider: Float) {
        val host = window ?: return
        val linear = fromSlider(slider.coerceIn(0f, 1f)).coerceAtLeast(MinLinearBrightness)
        if (host.attributes.screenBrightness == linear) return
        host.attributes = host.attributes.apply { screenBrightness = linear }
    }

    /** Back to following the system's brightness (the bottom of a drag, or leaving fullscreen). */
    fun releaseBrightness() {
        sessionSlider = null
        val host = window ?: return
        host.attributes = host.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (true) {
        when (current) {
            is Activity -> return current
            is android.content.ContextWrapper -> current = current.baseContext
            else -> return null
        }
    }
}

// Android's brightness slider curve (SettingsLib BrightnessUtils, HLG-based): a slider position
// 0..1 ↔ the linear 0..1 brightness a window sets. Equal drags then look like equal changes.
private const val CurveR = 0.5f
private const val CurveA = 0.17883277f
private const val CurveB = 0.28466892f
private const val CurveC = 0.55991073f

internal fun toSlider(linear: Float): Float {
    val n = linear.coerceIn(0f, 1f) * 12f
    val g = if (n <= 1f) sqrt(n) * CurveR else CurveA * ln(n - CurveB) + CurveC
    return g.coerceIn(0f, 1f)
}

internal fun fromSlider(slider: Float): Float {
    val g = slider.coerceIn(0f, 1f)
    val n = if (g <= CurveR) (g / CurveR) * (g / CurveR) else exp((g - CurveC) / CurveA) + CurveB
    return (n / 12f).coerceIn(0f, 1f)
}

/**
 * One swipe over this share of the screen's height runs the whole range. 0.5.58 used the full
 * height: top to bottom took two full swipes (Derek, 2026-10-29).
 */
private const val SwipeRangeShare = 0.4f
/**
 * The level a drag out of auto brightness starts from: just under [AutoBelow], so the first small
 * nudge up takes the screen over from the phone's own choice without a jump.
 */
private const val AutoSeed = -0.06f
/** Below this, a brightness drag means auto: the phone's adaptive brightness runs the screen. */
private const val AutoBelow = -0.05f
/** The lowest a drag banks; below this a long pull down would be hard to undo. */
private const val AutoFloor = -0.12f
/**
 * The dimmest the window is set to. Exactly 0 is "brightness off" to the window manager, and
 * some phones (ColorOS) hand the screen back to adaptive brightness at the very bottom of the
 * drag; a little above it keeps the person's choice in charge.
 */
private const val MinLinearBrightness = 0.01f
/** Share of the video's width, from each side, whose vertical drags set brightness / volume. */
private const val SideShare = 0.35f
/** Starts this close to the top or bottom edge are left to the system's own swipes. */
private val EdgeGuard = 28.dp
/** The middle's swipe down leaves fullscreen past this far, or on a flick ([ExitFlick] px/s). */
private const val ExitDistancePx = 120f
private const val ExitFlick = 1400f

@Composable
fun rememberFullscreenSliders(): FullscreenSliders {
    val context = LocalContext.current
    val playerWindow = LocalPlayerWindow.current
    val sliders = remember(context, playerWindow) { FullscreenSliders(context, playerWindow) }
    DisposableEffect(sliders) { onDispose { sliders.releaseBrightness() } }
    // The pill fades a moment after the finger stops.
    LaunchedEffect(sliders.touchedAt, sliders.active) {
        if (sliders.active == null && sliders.shown != null) { delay(700); sliders.hide() }
    }
    return sliders
}

/**
 * The gestures: side drags go to [sliders]; middle drags follow [onPull] (how far down, for a
 * little give) and leave fullscreen on release past [ExitDistancePx] or a flick down.
 */
fun Modifier.fullscreenGestures(sliders: FullscreenSliders, onPull: (Float) -> Unit, onSwipeDown: () -> Unit) = pointerInput(sliders) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val guard = EdgeGuard.toPx()
        if (down.position.y < guard || down.position.y > size.height - guard) return@awaitEachGesture
        val x = down.position.x / size.width
        val kind = when {
            x < SideShare -> FullscreenSliders.Kind.Brightness
            x > 1f - SideShare -> FullscreenSliders.Kind.Volume
            else -> null
        }
        var over = 0f
        val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop -> change.consume(); over = overSlop } ?: return@awaitEachGesture
        val range = (size.height * SwipeRangeShare).coerceAtLeast(1f)
        if (kind != null && sliders.begin(kind)) {
            sliders.move(-over / range)
            try {
                verticalDrag(start.id) { change -> sliders.move(-change.positionChange().y / range); change.consume() }
            } finally {
                sliders.end()
            }
        } else {
            val tracker = VelocityTracker()
            tracker.addPosition(start.uptimeMillis, start.position)
            var pulled = over.coerceAtLeast(0f)
            onPull(pulled)
            val finished = verticalDrag(start.id) { change ->
                tracker.addPosition(change.uptimeMillis, change.position)
                pulled = (pulled + change.positionChange().y).coerceAtLeast(0f)
                onPull(pulled)
                change.consume()
            }
            onPull(0f)
            if (finished && (pulled > ExitDistancePx || tracker.calculateVelocity().y > ExitFlick)) onSwipeDown()
        }
    }
}

/** The level pill on the gesture's side: a tall glass capsule filling from the bottom, its icon underneath. */
@Composable
fun BoxScope.SliderLevel(sliders: FullscreenSliders) {
    val reduced = rememberReducedMotion()
    val kind = sliders.shown
    val alpha by animateFloatAsState(
        if (kind != null) 1f else 0f,
        if (reduced) tween(0) else tween(if (kind != null) 120 else 260, easing = Motion.Emphasized),
        label = "sliderLevel",
    )
    // Keeps the last side while it fades out.
    var side by remember { mutableStateOf(FullscreenSliders.Kind.Brightness) }
    if (kind != null) side = kind
    if (alpha <= 0f) return
    val level = sliders.level
    val icon = when (side) {
        FullscreenSliders.Kind.Brightness -> when {
            level < 0.34f -> SfIcons.BrightnessLow
            level < 0.67f -> SfIcons.BrightnessMedium
            else -> SfIcons.BrightnessHigh
        }
        FullscreenSliders.Kind.Volume -> when {
            level <= 0f -> SfIcons.VolumeOff
            level < 0.5f -> SfIcons.VolumeDown
            else -> SfIcons.VolumeUp
        }
    }
    Column(
        Modifier
            .align(if (side == FullscreenSliders.Kind.Brightness) Alignment.CenterStart else Alignment.CenterEnd)
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(horizontal = 40.dp)
            .graphicsLayer { this.alpha = alpha }
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.width(6.dp).height(132.dp).drawBehind {
                val r = androidx.compose.ui.geometry.CornerRadius(size.width / 2f)
                drawRoundRect(Color.White.copy(alpha = 0.28f), cornerRadius = r)
                val h = size.height * level
                drawRoundRect(Color.White, topLeft = Offset(0f, size.height - h), size = Size(size.width, h), cornerRadius = r)
            },
        )
        Spacer(Modifier.height(10.dp))
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}
