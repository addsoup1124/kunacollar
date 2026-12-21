package com.local.bambi.admin

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 无障碍“真实手指”手势的小驱动。
 *
 * 设计要点：
 *  - 点击尽量用 dispatchGesture 的真实 tap，不要只靠节点 ACTION_CLICK；
 *  - 滚动优先用可见的 isScrollable 容器 bounds 取起止点，坐标夹在屏幕内；
 *  - 只有 dispatchGesture 返回 false 才用节点 ACTION_CLICK / ACTION_SCROLL_* 兜底；
 *  - dispatchGesture 的返回值只代表“受理”，是否真的移动了仍由调用方的屏幕指纹比较决定。
 */
internal object GestureDriver {

    private const val TAG = "GestureDriver"
    private const val TAP_MS = 60L
    private const val SWIPE_MS = 320L

    @Volatile
    var lastCompletedAt: Long = 0L
        private set

    @Volatile
    var lastCancelledAt: Long = 0L
        private set

    fun tap(service: AccessibilityService, node: AccessibilityNodeInfo): Boolean {
        val rect = Rect()
        runCatching { node.getBoundsInScreen(rect) }
        if (rect.width() > 0 && rect.height() > 0) {
            val path = Path().apply {
                moveTo(rect.exactCenterX(), rect.exactCenterY())
            }
            if (dispatch(service, path, TAP_MS)) return true
        }
        return fallbackClick(node)
    }

    /**
     * @param forward true = 手指上滑（列表向下滚）；false = 手指下滑（列表回顶）
     */
    fun swipe(
        service: AccessibilityService,
        nodes: List<AccessibilityNodeInfo>,
        forward: Boolean,
    ): Boolean {
        val dm = service.resources.displayMetrics
        val container = nodes.firstOrNull {
            it.isScrollable && it.isVisibleToUser && onScreen(it)
        }
        val r = Rect()
        if (container != null) {
            runCatching { container.getBoundsInScreen(r) }
        }
        if (r.width() <= 0 || r.height() <= 0) {
            r.set(0, 0, dm.widthPixels, dm.heightPixels)
        }
        val left = r.left.coerceAtLeast(0)
        val right = r.right.coerceAtMost(dm.widthPixels)
        val top = r.top.coerceAtLeast(0)
        val bottom = r.bottom.coerceAtMost(dm.heightPixels)
        if (right - left < 40 || bottom - top < 80) return false

        val x = (left + right) / 2f
        val h = (bottom - top).toFloat()
        val fromY = top + h * if (forward) 0.72f else 0.28f
        val toY = top + h * if (forward) 0.28f else 0.72f
        val path = Path().apply {
            moveTo(x, fromY)
            lineTo(x, toY)
        }
        if (dispatch(service, path, SWIPE_MS)) return true

        // 只有真实手势没被受理时才用节点滚动兜底。HyperOS 有些页面会返回 true 但不移动。
        val scrollable = container ?: nodes.firstOrNull {
            it.isScrollable && it.isVisibleToUser && onScreen(it)
        }
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return scrollable != null &&
            runCatching { scrollable.performAction(action) }.getOrDefault(false)
    }

    private fun dispatch(
        service: AccessibilityService,
        path: Path,
        durationMs: Long,
    ): Boolean {
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                lastCompletedAt = SystemClock.elapsedRealtime()
            }

            override fun onCancelled(gestureDescription: GestureDescription) {
                lastCancelledAt = SystemClock.elapsedRealtime()
                Log.i(TAG, "gesture cancelled (${durationMs}ms)")
            }
        }
        return runCatching { service.dispatchGesture(gesture, callback, null) }
            .getOrDefault(false)
    }

    private fun fallbackClick(node: AccessibilityNodeInfo): Boolean =
        runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
            .getOrDefault(false)

    private fun onScreen(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        runCatching { node.getBoundsInScreen(r) }
        val dm = android.content.res.Resources.getSystem().displayMetrics
        return r.width() > 0 && r.height() > 0 &&
            r.left < dm.widthPixels && r.right > 0 &&
            r.top < dm.heightPixels && r.bottom > 0
    }
}
