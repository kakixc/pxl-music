package com.lostf1sh.pixelplayeross.presentation.components

import android.animation.ValueAnimator
import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.lostf1sh.pixelplayeross.ui.theme.LocalPlayerMotionBlur
import com.lostf1sh.pixelplayeross.ui.theme.LocalPlayerMotionBlurIntensity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun isMotionBlurSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocalView.current.isHardwareAccelerated

private fun blurStep(speedDpPerSecond: Float): Int =
    ((speedDpPerSecond - 300f) / 375f).roundToInt().coerceIn(0, 4)

@Composable
internal fun Modifier.pagerMotionBlur(state: PagerState): Modifier {
    if (!LocalPlayerMotionBlur.current || !isMotionBlurSupported()) return this
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val effects = rememberScrollBlurEffects(Orientation.Horizontal)
    val radiusStep = remember(state) { mutableIntStateOf(0) }
    LaunchedEffect(state, density) {
        snapshotFlow { state.isScrollInProgress }.collectLatest { moving ->
            if (!moving) {
                radiusStep.intValue = 0
                return@collectLatest
            }
            var lastFrame = 0L
            var lastPosition = state.currentPage.toDouble() + state.currentPageOffsetFraction
            try {
                while (state.isScrollInProgress) {
                    withFrameNanos { frame ->
                        val position = state.currentPage.toDouble() + state.currentPageOffsetFraction
                        if (lastFrame != 0L && frame > lastFrame && ValueAnimator.areAnimatorsEnabled()) {
                            val distanceInPages = abs(position - lastPosition)
                            // A far-away programmatic jump is not a displayed sweep.
                            val pageInterval = state.layoutInfo.pageSize + state.layoutInfo.pageSpacing
                            val speed = distanceInPages * pageInterval * 1_000_000_000.0 /
                                ((frame - lastFrame) * density)
                            radiusStep.intValue = if (distanceInPages <= 1.0) blurStep(speed.toFloat()) else 0
                        } else {
                            radiusStep.intValue = 0
                        }
                        lastFrame = frame
                        lastPosition = position
                    }
                }
            } finally {
                radiusStep.intValue = 0
            }
        }
    }
    return graphicsLayer {
        val step = if (state.isScrollInProgress) radiusStep.intValue else 0
        renderEffect = if (step > 0 &&
            (scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f &&
            ValueAnimator.areAnimatorsEnabled()
        ) effects[step] else null
    }
}

@Composable
private fun rememberScrollBlurEffects(orientation: Orientation): List<BlurEffect?> {
    val density = LocalDensity.current
    val intensity = LocalPlayerMotionBlurIntensity.current / 100f
    return remember(density, intensity, orientation) {
        with(density) {
            listOf(null) + (1..4).map { step ->
                val along = step.dp.toPx() * intensity
                val across = 0.25.dp.toPx()
                when (orientation) {
                    Orientation.Horizontal -> BlurEffect(along, across, TileMode.Clamp)
                    Orientation.Vertical -> BlurEffect(across, along, TileMode.Clamp)
                }
            }
        }
    }
}

/** Install on the moving viewport itself, below any fixed screen chrome. */
@Composable
internal fun Modifier.scrollMotionBlur(orientation: Orientation = Orientation.Vertical): Modifier {
    if (!LocalPlayerMotionBlur.current || !isMotionBlurSupported()) return this

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val effects = rememberScrollBlurEffects(orientation)
    val radiusStep = remember(orientation) { mutableIntStateOf(0) }
    val connection = remember(orientation, density, scope) {
        object : NestedScrollConnection {
            private var lastMotionMs = 0L
            private var lastSampleMs = 0L
            private var resetJob: Job? = null

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val delta = when (orientation) {
                    Orientation.Horizontal -> consumed.x
                    Orientation.Vertical -> consumed.y
                }
                val crossDelta = when (orientation) {
                    Orientation.Horizontal -> consumed.y
                    Orientation.Vertical -> consumed.x
                }
                if (delta == 0f || abs(delta) < abs(crossDelta)) return Offset.Zero
                if (!ValueAnimator.areAnimatorsEnabled()) {
                    radiusStep.intValue = 0
                    return Offset.Zero
                }

                val now = SystemClock.uptimeMillis()
                val elapsedMs = (now - lastSampleMs).coerceIn(8L, 24L)
                lastSampleMs = now
                lastMotionMs = now
                val speedDpPerSecond = abs(delta) * 1000f / (elapsedMs * density.density)
                radiusStep.intValue = blurStep(speedDpPerSecond)
                if (radiusStep.intValue != 0 && resetJob?.isActive != true) {
                    resetJob = scope.launch {
                        var remaining = 45L - (SystemClock.uptimeMillis() - lastMotionMs)
                        while (remaining > 0L) {
                            delay(remaining)
                            remaining = 45L - (SystemClock.uptimeMillis() - lastMotionMs)
                        }
                        radiusStep.intValue = 0
                    }
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                radiusStep.intValue = 0
                lastSampleMs = 0L
                return Velocity.Zero
            }
        }
    }
    return nestedScroll(connection).graphicsLayer {
        val step = radiusStep.intValue
        renderEffect = if (step > 0 &&
            (scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f &&
            ValueAnimator.areAnimatorsEnabled()
        ) effects[step] else null
    }
}
