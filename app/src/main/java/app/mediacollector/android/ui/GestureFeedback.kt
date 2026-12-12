package app.mediacollector.android.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.FrameRateCategory
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

@Composable
internal fun MediaPager(state: PagerState, modifier: Modifier, userScrollEnabled: Boolean,
                        dragMotion: HorizontalDragMotion, key: (Int) -> Any, content: @Composable (Int) -> Unit) {
    val system = LocalViewConfiguration.current
    val dragSlop = with(LocalDensity.current) { 4.dp.toPx() }
    val pagerConfiguration = remember(system, dragSlop) {
        object : ViewConfiguration by system {
            override val touchSlop = minOf(dragSlop, system.touchSlop)
        }
    }
    val settleThreshold = with(LocalDensity.current) { .75.dp.toPx() }
    val fling = PagerDefaults.flingBehavior(state = state, snapAnimationSpec = spring(
        dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 320f, visibilityThreshold = settleThreshold))
    CompositionLocalProvider(LocalViewConfiguration provides pagerConfiguration) {
        HorizontalPager(state = state, modifier = modifier.nestedScroll(dragMotion).preferredFrameRate(FrameRateCategory.High),
            userScrollEnabled = userScrollEnabled,
            key = key, beyondViewportPageCount = 1, flingBehavior = fling, overscrollEffect = null) { page ->
            // Grids and text fields retain the system's own gesture thresholds.
            CompositionLocalProvider(LocalViewConfiguration provides system) {
                Box(Modifier.fillMaxSize().graphicsLayer { translationX = dragMotion.offset }) { content(page) }
            }
        }
    }
}

@Composable
internal fun rememberHorizontalDragMotion(): HorizontalDragMotion {
    val scope = rememberCoroutineScope()
    val immediateDistance = with(LocalDensity.current) { 20.dp.toPx() }
    return remember(scope, immediateDistance) { HorizontalDragMotion(scope, immediateDistance) }
}

internal class HorizontalDragMotion(private val scope: CoroutineScope, private val immediateDistance: Float) : NestedScrollConnection {
    private val translation = mutableFloatStateOf(0f)
    private var settling: Job? = null
    val offset: Float get() = translation.floatValue

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val movement = consumed.x
        if (source != NestedScrollSource.UserInput || movement == 0f) return Offset.Zero
        val durationScale = scope.coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (durationScale == 0f) return Offset.Zero

        // Spread only large input batches over several display frames. Keep the pager's drag and snap state native.
        val excess = movement - movement.coerceIn(-immediateDistance, immediateDistance)
        val start = if (movement * offset > 0f) offset - sign(offset) * minOf(abs(offset), abs(movement)) else offset
        val correction = start - excess
        if (correction != offset) {
            settling?.cancel()
            translation.floatValue = correction
            if (correction != 0f) settling = scope.launch { decayCorrection(correction, durationScale) }
        }
        return Offset.Zero
    }

    private suspend fun decayCorrection(initial: Float, durationScale: Float) {
        val durationNanos = 72_000_000f * durationScale
        var elapsedNanos = 0f
        var previousFrame = withFrameNanos { it }
        while (elapsedNanos < durationNanos) {
            withFrameNanos { frame ->
                // A late frame should not consume the rest of the correction in one jump.
                elapsedNanos += (frame - previousFrame).coerceIn(0L, 20_000_000L)
                previousFrame = frame
                val progress = (elapsedNanos / durationNanos).coerceAtMost(1f)
                translation.floatValue = initial * (1f - FastOutSlowInEasing.transform(progress))
            }
        }
    }

    fun clear() {
        settling?.cancel()
        translation.floatValue = 0f
    }
}

@Composable
internal fun rememberPageEdgeStretch(grid: LazyGridState): PageEdgeStretch {
    val limit = with(LocalDensity.current) { 26.dp.toPx() }
    val scope = rememberCoroutineScope()
    return remember(scope, grid, limit) { PageEdgeStretch(scope, grid, limit) }
}

internal fun Modifier.trackEdgeContact(stretch: PageEdgeStretch): Modifier = pointerInput(stretch) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.type != PointerType.Touch && down.type != PointerType.Stylus) return@awaitEachGesture
        stretch.touchStarted()
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
        } finally {
            stretch.touchEnded()
        }
    }
}

internal class PageEdgeStretch(private val scope: CoroutineScope, private val grid: LazyGridState,
                               private val limit: Float) : OverscrollEffect {
    private class Fling(val speed: Float) {
        var hitEdge = false
        var lastFrame = 0L
    }

    private val stretch = mutableFloatStateOf(0f)
    private var pullDistance = 0f
    private var touching = false
    private var rebound: Job? = null
    private var fling: Fling? = null

    override val isInProgress: Boolean get() = stretch.floatValue != 0f

    override val node: DelegatableNode = object : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            val offset = stretch.floatValue
            if (offset == 0f || size.height == 0f) {
                drawContent()
                return
            }
            val pivot = Offset(size.width / 2f, if (offset > 0f) 0f else size.height)
            clipRect {
                translate(top = offset * .45f) {
                    scale(1f, 1f + abs(offset) * .55f / size.height, pivot) { this@draw.drawContent() }
                }
            }
        }
    }

    override fun applyToScroll(delta: Offset, source: NestedScrollSource,
                               performScroll: (Offset) -> Offset): Offset {
        if (!motionEnabled() || delta.y == 0f) return performScroll(delta)
        if (source == NestedScrollSource.UserInput && touching) {
            catchRebound()
            // Give movement back to the stretch before letting the list scroll in reverse.
            val unwind = if (delta.y * pullDistance < 0f) sign(delta.y) * minOf(abs(delta.y), abs(pullDistance)) else 0f
            pullDistance += unwind
            val available = Offset(delta.x, delta.y - unwind)
            val consumed = performScroll(available)
            val remaining = available.y - consumed.y
            val edgePull = if (abs(remaining) >= .5f && atEdge(remaining)) remaining else 0f
            pullDistance += edgePull
            stretch.floatValue = limit * pullDistance / (limit + abs(pullDistance))
            return consumed + Offset(0f, unwind + edgePull)
        }

        val consumed = performScroll(delta)
        val remaining = delta.y - consumed.y
        val currentFling = fling
        if (source == NestedScrollSource.SideEffect && currentFling != null && !currentFling.hitEdge) {
            val now = System.nanoTime()
            val elapsed = if (currentFling.lastFrame == 0L) .016f
                          else ((now - currentFling.lastFrame) / 1_000_000_000f).coerceIn(.008f, .035f)
            currentFling.lastFrame = now
            // Draw from the first clipped fling frame, before the fling coroutine unwinds.
            if (abs(remaining) >= .5f && atEdge(remaining)) {
                currentFling.hitEdge = true
                val impactSpeed = sign(remaining) * minOf(abs(currentFling.speed), abs(delta.y) / elapsed)
                impact(remaining, impactSpeed)
            }
        }
        return consumed
    }

    fun touchStarted() {
        touching = true
        if (motionEnabled()) catchRebound()
    }

    fun touchEnded() {
        touching = false
        if (pullDistance != 0f) scope.launch {
            // The drag-end callback normally supplies velocity. Also recover from cancelled gestures.
            withFrameNanos { }
            if (!touching && pullDistance != 0f) release(0f)
        }
    }

    override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
        if (!motionEnabled()) {
            pullDistance = 0f
            stretch.floatValue = 0f
            performFling(velocity)
            return
        }
        if (pullDistance != 0f) {
            release(velocity.y)
            performFling(Velocity(velocity.x, 0f))
            return
        }
        val session = Fling(velocity.y)
        fling = session
        try {
            val remaining = velocity.y - performFling(velocity).y
            if (fling === session && !session.hitEdge && !isInProgress && abs(remaining) > limit * 3f && atEdge(remaining)) {
                impact(0f, remaining)
            }
        } finally {
            if (fling === session) fling = null
        }
    }

    private fun atEdge(movement: Float) = if (movement > 0f) !grid.canScrollBackward else !grid.canScrollForward

    private fun motionEnabled() = scope.coroutineContext[MotionDurationScale]?.scaleFactor != 0f

    private fun catchRebound() {
        fling = null
        if (rebound?.isActive != true) return
        rebound?.cancel()
        val offset = stretch.floatValue.coerceIn(-limit * .95f, limit * .95f)
        pullDistance = offset * limit / (limit - abs(offset))
    }

    private fun impact(remainder: Float, speed: Float) {
        val start = (remainder * .24f).coerceIn(-limit * .24f, limit * .24f)
        springBack(start, speed * .78f, stiffness = 245f)
    }

    private fun release(speed: Float) {
        val held = stretch.floatValue
        pullDistance = 0f
        val outwardSpeed = if (held * speed > 0f) speed * .55f else 0f
        springBack(held, outwardSpeed, stiffness = 350f)
    }

    private fun springBack(start: Float, speed: Float, stiffness: Float) {
        rebound?.cancel()
        stretch.floatValue = start
        val velocity = speed.coerceIn(-limit * 31f, limit * 31f)
        rebound = scope.launch {
            animate(start, 0f, initialVelocity = velocity, animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness, visibilityThreshold = .35f)) { value, _ ->
                stretch.floatValue = value.coerceIn(-limit, limit)
            }
            stretch.floatValue = 0f
        }
    }
}
