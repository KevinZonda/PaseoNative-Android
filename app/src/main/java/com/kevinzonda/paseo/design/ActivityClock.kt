package com.kevinzonda.paseo.design

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kevinzonda.paseo.core.preference.ActivityFrameRate
import com.kevinzonda.paseo.ui.MotionFrameRate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class ActivityCycle(durationMs: Long) {
    Running(1600), Loading(950), Connection(2100), Reflection(4000);

    private val period = durationMs * 1_000_000L
    fun phase(nanos: Long) = (nanos % period).toFloat() / period
}

// Keep a deadline across vsyncs so 60 FPS also works on a 90 Hz display.
internal class ActivityFramePacer {
    private var rate: ActivityFrameRate? = null
    private var next = 0L

    fun due(now: Long, requested: ActivityFrameRate): Boolean {
        if (rate != requested) {
            rate = requested
            next = now
        }
        if (requested == ActivityFrameRate.Highest) return true
        // Tolerate sub-millisecond timestamp jitter at exact multiples of the target.
        if (now + 1_000_000L < next) return false
        val period = 1_000_000_000L / requested.fps
        next = if (now >= next + period) now + period else next + period
        return true
    }

    // Sleep through most of a low-rate interval, then align to the display clock.
    fun sleepMs(now: Long): Long = when (rate) {
        ActivityFrameRate.Fps15, ActivityFrameRate.Fps30 -> ((next - now) / 1_000_000L - 16).coerceAtLeast(0)
        else -> 0L
    }
}

// One time base for the activity, inherited by drawers, dialogs and lazy items.
// Consumers read the phase while drawing, never invalidating the screen on every frame.
internal class ActivityClock(
    private val scope: CoroutineScope,
    private val lifecycle: Lifecycle,
    private val frameRate: State<ActivityFrameRate>,
) {
    private var elapsed by mutableLongStateOf(0L)
    private val phases = ActivityCycle.entries.associateWith { cycle ->
        derivedStateOf { cycle.phase(elapsed) }
    }
    private var observers = 0
    private var ticker: Job? = null

    @Composable
    fun observe(cycle: ActivityCycle): State<Float> {
        if (frameRate.value == ActivityFrameRate.Highest) MotionFrameRate { true }
        DisposableEffect(this) {
            if (++observers == 1) ticker = scope.launch {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val scale = coroutineContext[MotionDurationScale]
                    val pacer = ActivityFramePacer()
                    var previous = withInfiniteAnimationFrameNanos { it }
                    while (isActive) {
                        val sleep = withInfiniteAnimationFrameNanos { now ->
                            if (pacer.due(now, frameRate.value)) {
                                val durationScale = scale?.scaleFactor ?: 1f
                                if (durationScale > 0f) elapsed += ((now - previous) / durationScale).toLong()
                                previous = now
                            }
                            pacer.sleepMs(now)
                        }
                        if (sleep > 0) delay(sleep)
                    }
                }
            }
            onDispose {
                if (--observers == 0) {
                    ticker?.cancel()
                    ticker = null
                }
            }
        }
        return phases.getValue(cycle)
    }
}

// Parking a recently closed drawer should unsubscribe its infinite animations
// without rebuilding every motion-aware button and row on the next gesture.
internal val LocalActivityPaused = compositionLocalOf { false }

internal val LocalActivityClock = staticCompositionLocalOf<ActivityClock?> { null }

@Composable
internal fun rememberActivityClock(frameRate: ActivityFrameRate = ActivityFrameRate.Fps60): ActivityClock {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val rate = rememberUpdatedState(frameRate)
    return remember(scope, lifecycle) { ActivityClock(scope, lifecycle, rate) }
}

@Composable
internal fun activityPhase(cycle: ActivityCycle, enabled: Boolean = true, still: Float = 0f): State<Float> {
    if (!enabled || !LocalMotion.current || LocalActivityPaused.current)
        return remember(still) { mutableFloatStateOf(still) }
    // Standalone previews and component tests can also render outside the activity.
    val clock = LocalActivityClock.current ?: rememberActivityClock()
    return clock.observe(cycle)
}
