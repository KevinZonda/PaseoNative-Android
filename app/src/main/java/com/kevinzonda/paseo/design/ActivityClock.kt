package com.kevinzonda.paseo.design

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.runtime.*
import androidx.compose.ui.MotionDurationScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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

// One time base for the activity, inherited by drawers, dialogs and lazy items.
// Consumers read the phase while drawing, never invalidating the screen on every frame.
internal class ActivityClock(private val scope: CoroutineScope, private val lifecycle: Lifecycle) {
    private var elapsed by mutableLongStateOf(0L)
    private val phases = ActivityCycle.entries.associateWith { cycle ->
        derivedStateOf { cycle.phase(elapsed) }
    }
    private var observers = 0
    private var ticker: Job? = null

    @Composable
    fun observe(cycle: ActivityCycle): State<Float> {
        DisposableEffect(this) {
            if (++observers == 1) ticker = scope.launch {
                lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val scale = coroutineContext[MotionDurationScale]
                    var previous = withInfiniteAnimationFrameNanos { it }
                    while (isActive) {
                        withInfiniteAnimationFrameNanos { now ->
                            val durationScale = scale?.scaleFactor ?: 1f
                            if (durationScale > 0f) elapsed += ((now - previous) / durationScale).toLong()
                            previous = now
                        }
                        // Start moving on the first frame after a reveal, then sleep
                        // before requesting another vsync. Skipping only the phase
                        // write would still wake Compose at the display refresh rate.
                        delay(50)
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
internal fun rememberActivityClock(): ActivityClock {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return remember(scope, lifecycle) { ActivityClock(scope, lifecycle) }
}

@Composable
internal fun activityPhase(cycle: ActivityCycle, enabled: Boolean = true, still: Float = 0f): State<Float> {
    if (!enabled || !LocalMotion.current || LocalActivityPaused.current)
        return remember(still) { mutableFloatStateOf(still) }
    // Standalone previews and component tests can also render outside the activity.
    val clock = LocalActivityClock.current ?: rememberActivityClock()
    return clock.observe(cycle)
}
