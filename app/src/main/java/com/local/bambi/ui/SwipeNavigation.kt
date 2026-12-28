package com.local.bambi.ui

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/**
 * 横向滑动翻页。
 *
 * [onSwipe] 的方向按手指移动方向给：
 *   - `+1`：手指向左划（下一页 / 下一个 Tab）
 *   - `-1`：手指向右划（上一页 / 返回）
 *
 * 只有水平方向的滑动才会被消费；竖向列表、横向滚动的子组件先吃掉手势时不会触发，
 * 所以不会抢 LazyColumn 的上下滚动和横向滚动条的拖动。
 */
@Composable
internal fun Modifier.horizontalPageSwipe(
    enabled: Boolean,
    thresholdDp: Float = 56f,
    onSwipe: (Int) -> Unit,
): Modifier {
    val thresholdPx = with(LocalDensity.current) { thresholdDp.dp.toPx() }
    val currentOnSwipe by rememberUpdatedState(onSwipe)
    return pointerInput(enabled, thresholdPx) {
        if (!enabled) return@pointerInput
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragCancel = { total = 0f },
            onDragEnd = {
                val direction = when {
                    total <= -thresholdPx -> 1
                    total >= thresholdPx -> -1
                    else -> 0
                }
                total = 0f
                if (direction != 0) currentOnSwipe(direction)
            },
            onHorizontalDrag = { change, dragAmount ->
                change.consume()
                total += dragAmount
            },
        )
    }
}

/**
 * 地图页左右边界的手势区（只有一个检测器，自己判定轴向，避免横/竖两个检测器互相抢占）：
 *   - 手指水平滑动超过阈值：左滑 → 下一屏，右滑 → 上一屏；
 *   - 手指上滑超过阈值：呼出底部导航栏；
 *   - 其它情况不消费事件，不干扰地图本身的拖拽与缩放。
 */
@Composable
internal fun Modifier.edgePageSwipe(
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSwipeUp: () -> Unit,
    thresholdDp: Float = 48f,
): Modifier {
    val thresholdPx = with(LocalDensity.current) { thresholdDp.dp.toPx() }
    val currentPrev by rememberUpdatedState(onPrev)
    val currentNext by rememberUpdatedState(onNext)
    val currentUp by rememberUpdatedState(onSwipeUp)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val slop = viewConfiguration.touchSlop
            var totalX = 0f
            var totalY = 0f
            var axis = 0 // 0 未定，1 水平，2 垂直
            var pressed = true
            while (pressed) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null) {
                    axis = 0
                    pressed = false
                    break
                }
                if (!change.pressed) {
                    pressed = false
                    break
                }
                val dx = change.positionChange().x
                val dy = change.positionChange().y
                if (axis == 0) {
                    totalX += dx
                    totalY += dy
                    if (kotlin.math.abs(totalX) > slop || kotlin.math.abs(totalY) > slop) {
                        axis = if (kotlin.math.abs(totalX) >= kotlin.math.abs(totalY)) 1 else 2
                        change.consume()
                    }
                } else {
                    if (axis == 1) totalX += dx else totalY += dy
                    change.consume()
                }
            }
            when (axis) {
                1 -> when {
                    totalX <= -thresholdPx -> currentNext()
                    totalX >= thresholdPx -> currentPrev()
                }
                2 -> if (totalY <= -thresholdPx) currentUp()
            }
        }
    }
}
