package com.local.bambi.ui

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.local.bambi.R
import com.local.bambi.i18n.L

/**
 * 拦截页的**第二套画法**：系统级悬浮层。
 *
 * 为什么需要它：拦截页是一个 Activity，小米在没给「后台弹出界面」权限时会直接拒绝
 * `startActivity`，结果就是"限制应用"完全失效 —— 玩家只会收到一条通知，然后被扔回桌面。
 * 而 `TYPE_APPLICATION_OVERLAY` 走的是「显示在其他应用上层」这条独立权限，
 * 两条路互相不依赖，一条被挡还有另一条能盖住屏幕。
 *
 * 只在拦截页 **1.1～2.6 秒内没真的显示出来** 时才启用，正常路径仍然是 Activity。
 */
object BlockerOverlay {

    private var root: View? = null
    private var wm: WindowManager? = null
    private var shownFor: String? = null

    val visible: Boolean get() = root != null

    /** 这个包是不是正被悬浮层挡着。 */
    fun isShowingFor(pkg: String?): Boolean = root != null && pkg != null && shownFor == pkg

    fun canShow(ctx: Context): Boolean =
        runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)

    /**
     * 盖上悬浮层。返回是否成功（没有悬浮窗权限 / 系统拒绝时返回 false，
     * 调用方据此决定要不要退回"通知 + 回桌面"）。
     */
    fun show(ctx: Context, pkg: String?, label: String?): Boolean {
        if (!canShow(ctx)) return false
        if (root != null && shownFor == pkg) return true
        hide()
        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false

        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(32), dp(28), dp(32))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(0xFF16101E.toInt())
                setStroke(dp(1), 0xFF6B35A8.toInt())
            }
        }

        panel.addView(TextView(ctx).apply {
            text = L.s(R.string.ov_block_title)
            setTextColor(0xFFE9D8FF.toInt())
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })

        if (!label.isNullOrBlank()) {
            panel.addView(TextView(ctx).apply {
                text = label
                setTextColor(0xFFB48CE0.toInt())
                textSize = 15f
                gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, 0)
            })
        }

        panel.addView(TextView(ctx).apply {
            text = L.s(R.string.ov_block_body)
            setTextColor(0xFFCBBBDD.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(22))
        })

        val leave = Button(ctx).apply {
            text = L.s(R.string.ov_block_home)
            setOnClickListener {
                hide()
                runCatching {
                    ctx.startActivity(
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        }
        panel.addView(leave)

        val container = FrameLayout(ctx).apply {
            setBackgroundColor(0xF20B070F.toInt())
            // 吃掉触摸，避免点到下面的 App
            isClickable = true
            isFocusable = true
            addView(
                panel,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER,
                ),
            )
        }

        val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            android.graphics.PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }

        return runCatching {
            manager.addView(container, params)
            wm = manager
            root = container
            shownFor = pkg
            true
        }.getOrElse {
            com.local.bambi.immersive.Uniform.log(
                ctx,
                "悬浮层拦截页加不上（${it.javaClass.simpleName}）",
            )
            root = null
            wm = null
            shownFor = null
            false
        }
    }

    fun hide() {
        val v = root ?: return
        runCatching { wm?.removeView(v) }
        root = null
        wm = null
        shownFor = null
    }

    /** 前台已经换了别的 App：把悬浮层收掉。由无障碍服务的轮询调用。 */
    fun syncWithForeground(foreground: String?) {
        if (root == null) return
        if (foreground != shownFor) hide()
    }


    /** 服务断开 / 关闭时收掉，别留一个盖屏的残影。 */
    fun shutdown() {
        hide()
    }
}
