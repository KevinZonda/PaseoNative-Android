package com.kevinzonda.paseo.ui

import android.os.Build
import android.view.View
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kevinzonda.paseo.navigation.LocalPageActive
import java.util.WeakHashMap

// A fling can overlap a drawer gesture on the same Compose host. Only the last
// effect to leave should clear the vote. Access is confined to the UI thread.
private class MotionVote(val previous: Float, var users: Int = 0)
private val motionVotes = WeakHashMap<View, MotionVote>()

@Composable
internal fun MotionFrameRate(moving: () -> Boolean) {
    if (Build.VERSION.SDK_INT < 35 || !LocalPageActive.current) return
    val active by remember(moving) { derivedStateOf(structuralEqualityPolicy(), moving) }
    if (!active) return
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return

    // Vote on the existing host, avoiding an additional graphics layer around
    // the transcript. Android chooses a rate and only counts invalidated views.
    val view = LocalView.current
    DisposableEffect(view) {
        val high = View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        val vote = motionVotes.getOrPut(view) { MotionVote(view.requestedFrameRate) }
        if (++vote.users == 1) view.requestedFrameRate = high
        onDispose {
            if (--vote.users == 0) {
                motionVotes.remove(view)
                if (view.requestedFrameRate == high) view.requestedFrameRate = vote.previous
            }
        }
    }
}
