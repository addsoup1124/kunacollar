package com.local.bambi.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import androidx.compose.ui.unit.sp
import com.local.bambi.immersive.LockTerm
import com.local.bambi.ui.theme.BambiTheme
import com.local.bambi.ui.theme.Figtree

/**
 * 「被限制的应用」遮罩页。
 *
 * 它只做一件事：**收解除码**。所以输入框永远在屏幕正中，不藏、不等。
 *
 *   - 码不在这里显示。码唯一的显示位置是 bambi 里的「锁定期」页
 *     （听完当天音频才会出现），这一页只负责"你把它写进来"。
 *   - 还没有码的时候输入框照样在 —— 这一页的用途就是让人输码，
 *     藏起来只会变成"一页字、没有入口"。输错了这里会说"还没有码"。
 *   - 视觉沿用「接管屏幕」：深紫近黑、同心环、大字距细体。这一页会在
 *     玩家点别的 App 时突然出现，所以不做动效、字要一眼看清。
 *
 * ## 为什么要把这一页登记成"App 在前台"
 *
 * 播放期间离开 App 是要补时长的（见 ImmersiveSession）。这一页属于 App，
 * 不登记的话，玩家点一下被限制的 App 就凭空多出一段"离开"，
 * 等于把正当的拦截记成了逃课。
 *
 * ## 「回到 bambi」为什么不是 finish()
 *
 * finish 只是关掉这一层，下面那个被限制的 App 立刻露出来 —— 等于点一下就绕过。
 * 所以这个按钮真的打开 bambi，让人去「锁定期」页看码。
 */
class BlockedAppActivity : ComponentActivity() {

    companion object {
        /** 被挡的是哪个包，只用于显示名字，不做任何操作。 */
        const val EXTRA_PKG = "pkg"

        /**
         * 拦截页现在是不是真的显示着。
         *
         * 无障碍服务用它来判断"到底有没有弹出来" —— 比读前台包名可靠：
         * 被盖在下面的那个 App 还在动，它照样会发 WINDOW_CONTENT_CHANGED，
         * 前台包名会被它一直刷成自己，看上去就像"没起来"。
         */
        @Volatile
        var visible: Boolean = false
            private set

        fun intent(ctx: Context, pkg: String): Intent =
            Intent(ctx, BlockedAppActivity::class.java)
                .putExtra(EXTRA_PKG, pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }


    /** 拦截页/提醒页也要跟随**包语言**：它们的资源由系统按设备语言解析，
     *  不包一层的话，英文包在中文系统上整页中文。 */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(com.local.bambi.i18n.LocalePrefs.wrap(newBase))
    }
    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    override fun onDestroy() {
        // 兜底：异常销毁时不一定走到 onStop，留着 true 会让拦截页以后再也不弹。
        visible = false
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 整页是近黑的，系统栏的字必须是白的
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        val pkg = intent?.getStringExtra(EXTRA_PKG) ?: ""
        val appName = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(getString(R.string.b_this_app))

        setContent {
            BambiTheme {
                BlockedScreen(appName = appName, onClose = { goToBambi() })
            }
        }
    }

    /** 「回到 bambi」：真的把 bambi 打开，而不是关掉这一层又露出被限制的 App。 */
    private fun goToBambi() {
        runCatching {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        finish()
    }

    override fun onBackPressed() {
        // 返回键等于「回 bambi」，不是「绕过」
        goToBambi()
    }
}

// ---------------- 配色（和「接管屏幕」一致的一小套） ----------------

private val Ink = Color(0xFF060209)
private val HeadlineInk = Color(0xFFFFF1F7)
private val HintInk = Color(0xCCFFB8D4)
private val TagInk = Color(0x80FF9EC9)
private val Accent = Color(0xFFFF4D94)
private val AccentSoft = Color(0xB3FF4D94)

/**
 * 这一屏要怎么说。
 *
 * @param hasCode 现在到底有没有一个能输对的码。没有的时候输入框照给，只是怎么输都不对。
 */
private class BlockState(
    val tag: String,
    val hint: String,
    val inputLabel: String,
    val action: String,
    val hasCode: Boolean,
    val verify: (String) -> Boolean,
)

@Composable
private fun BlockedScreen(appName: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    // 这些都是 Compose 状态：玩家在 bambi 里把当天听完、回来再点被限制的 App，
    // 这一页会立刻换成"有码可输"的样子，不用杀进程重来。
    val termActive = LockTerm.active
    val termReady = LockTerm.codeReady
    val dailyReady = LockTerm.dailyCodeReady
    val freeLeftMs = LockTerm.freeRemainingMs()
    var expiredCode by remember { mutableStateOf(false) }

    val state = when {
        // 期内：整期走完 → 期末码
        termActive && termReady -> BlockState(
            tag = stringResource(R.string.b_tag_term_done, appName),
            hint = stringResource(R.string.b_term_done_body),
            inputLabel = stringResource(R.string.b_enter_release),
            action = stringResource(R.string.b_end_term),
            hasCode = true,
            verify = { input -> LockTerm.tryRelease(ctx, input) },
        )
        // 期内：今天听完 → 当日码
        termActive && dailyReady -> BlockState(
            tag = stringResource(R.string.b_tag_day_done, appName),
            hint = stringResource(R.string.b_day_done_body),
            inputLabel = stringResource(R.string.b_enter_daily),
            action = stringResource(R.string.b_release_24h),
            hasCode = true,
            verify = { input ->
                when (LockTerm.tryDailyRelease(ctx, input)) {
                    LockTerm.DailyReleaseResult.OK -> { expiredCode = false; true }
                    LockTerm.DailyReleaseResult.EXPIRED -> { expiredCode = true; false }
                    else -> { expiredCode = false; false }
                }
            },
        )
        // 期内：还在放行窗口里（正常情况下拦不到这里，留着以防万一）
        termActive && freeLeftMs > 0L -> {
            val h = freeLeftMs / 3_600_000
            val m = freeLeftMs % 3_600_000 / 60_000
            BlockState(
                tag = stringResource(R.string.b_tag_released, appName),
                hint = stringResource(R.string.b_hint_released, h, m),
                inputLabel = stringResource(R.string.b_enter_release),
                action = stringResource(R.string.b_confirm),
                hasCode = false,
                verify = { _ -> false },
            )
        }
        // 期内：今天还没听完
        termActive -> BlockState(
            tag = stringResource(R.string.b_tag_held, appName),
            hint = stringResource(R.string.b_not_done),
            inputLabel = stringResource(R.string.b_enter_release),
            action = stringResource(R.string.b_confirm),
            hasCode = false,
            verify = { _ -> false },
        )
        // 期外：只是播放这段时间被扣着。没有码这回事，播完自己就还回来。
        else -> BlockState(
            tag = stringResource(R.string.b_tag_held, appName),
            hint = stringResource(R.string.b_not_done_body),
            inputLabel = stringResource(R.string.b_enter_release),
            action = stringResource(R.string.b_confirm),
            hasCode = false,
            verify = { _ -> false },
        )
    }

    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    fun submit() {
        when {
            code.isBlank() -> error = ctx.getString(R.string.b_enter_first)
            !state.hasCode -> error = ctx.getString(R.string.b_no_code)
            runCatching { state.verify(code) }.getOrDefault(false) -> onClose()
            else -> error = if (expiredCode) ctx.getString(R.string.m_daily_code_expired) else ctx.getString(R.string.b_wrong)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink),
        contentAlignment = Alignment.Center,
    ) {
        // ---- 背景：中心一点暗紫红 + 同心环，全静，不闪不动 ----
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.maxDimension * 0.85f

            drawRect(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF2A0819),
                        Color(0xFF14040E),
                        Ink,
                    ),
                    center = c,
                    radius = size.maxDimension * 0.70f,
                )
            )

            for (i in 0 until 9) {
                val t = i / 8f
                val r = maxR * (0.18f + 0.82f * t)
                drawCircle(
                    color = Accent,
                    radius = r,
                    center = c,
                    style = Stroke(width = (1.2f + 2.4f * (1f - t)).dp.toPx()),
                    alpha = 0.16f * (1f - t) + 0.03f,
                )
            }

            drawCircle(
                Brush.radialGradient(
                    colors = listOf(Color(0x33FF4D94), Color(0x00FF4D94)),
                    center = c,
                    radius = 150.dp.toPx(),
                ),
                radius = 150.dp.toPx(),
                center = c,
            )
        }

        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 30.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = state.tag,
                color = TagInk,
                fontSize = 12.sp,
                fontFamily = Figtree,
                letterSpacing = 5.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.b_now_allowed),
                color = HeadlineInk,
                fontSize = 40.sp,
                fontWeight = FontWeight.Light,
                fontFamily = Figtree,
                letterSpacing = 9.sp,
                lineHeight = 52.sp,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = state.hint,
                color = HintInk,
                fontSize = 16.sp,
                fontFamily = Figtree,
                letterSpacing = 0.6.sp,
                lineHeight = 26.sp,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(28.dp))
            OutlinedTextField(
                value = code,
                onValueChange = {
                    code = it.filter { ch -> ch.isDigit() }.take(6)
                    error = ""
                },
                singleLine = true,
                textStyle = TextStyle(
                    fontSize = 28.sp,
                    letterSpacing = 9.sp,
                    textAlign = TextAlign.Center,
                    color = HeadlineInk,
                    fontFamily = Figtree,
                    fontWeight = FontWeight.Medium,
                ),
                placeholder = {
                    Text(
                        state.inputLabel,
                        fontSize = 16.sp,
                        color = Color(0x66FF9EC9),
                        fontFamily = Figtree,
                        letterSpacing = 2.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentSoft,
                    unfocusedBorderColor = Color(0x59FF4D94),
                    cursorColor = Accent,
                    focusedContainerColor = Color(0x14FF4D94),
                    unfocusedContainerColor = Color(0x0DFF4D94),
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            if (error.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = error,
                    color = Color(0xE6FF8FB0),
                    fontSize = 14.sp,
                    fontFamily = Figtree,
                    lineHeight = 22.sp,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { submit() },
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Accent,
                    contentColor = Color.White,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
            ) {
                Text(
                    state.action,
                    fontSize = 16.sp,
                    letterSpacing = 3.sp,
                    fontFamily = Figtree,
                    fontWeight = FontWeight.Medium,
                )
            }

            Spacer(Modifier.height(22.dp))
            TextButton(onClick = onClose) {
                Text(
                    stringResource(R.string.b_back_to_bambi),
                    color = Color(0x4DFF9EC9),
                    fontSize = 13.sp,
                    fontFamily = Figtree,
                    letterSpacing = 3.sp,
                )
            }
        }
    }
}
