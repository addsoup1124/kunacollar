package com.local.bambi.ui

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.notify.ReminderNotifier
import com.local.bambi.player.PlayerEngine
import com.local.bambi.ui.theme.BambiTheme

/**
 * 锁屏全屏提醒落地页。目标只有一个：让用户少点两下就开始听。
 */
class ReminderActivity : ComponentActivity() {

    // 沉浸模式要判断 App 在不在前台。这个落地页也是 App 的一部分，
    // 不放这里的话，从这里进播放会被判成"人离开了"。

    /** 拦截页/提醒页也要跟随**包语言**：它们的资源由系统按设备语言解析，
     *  不包一层的话，英文包在中文系统上整页中文。 */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(com.local.bambi.i18n.LocalePrefs.wrap(newBase))
    }
    override fun onStart() {
        super.onStart()
        // 提醒页算"还在 bambi 里"：玩家是在响应我们的提醒，不是离开
        com.local.bambi.immersive.ForegroundTracker.onReminderStarted()
    }

    override fun onStop() {
        com.local.bambi.immersive.ForegroundTracker.onReminderStopped()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentViewPlaceholder()

        val app = application as BambiApp
        // 通知里带了 planId 就用它；没有（旧通知、或者从别处进来）就退回"上次听的那套"
        val planId = intent.getStringExtra(EXTRA_PLAN).orEmpty().ifBlank { app.lastPlayedPlanId }
        val plan = app.planById(planId)
        val dayIndex = intent.getIntExtra(EXTRA_DAY, app.dueDay())
        val day = plan.days.firstOrNull { it.dayIndex == dayIndex && it.available }
            ?: plan.availableDays.lastOrNull()

        setContent {
            BambiTheme {
                ReminderScreen(
                    dayIndex = day?.dayIndex ?: dayIndex,
                    dayTitle = day?.title ?: "",
                    planName = plan.name,
                    trackCount = day?.trackCount ?: 0,
                    onStart = {
                        day?.let { d ->
                            ReminderNotifier.cancel(this)
                            // 从提醒进来开始听，也把"上次听的课程"更新掉
                            app.lastPlayedPlanId = plan.id
                            app.activePlanId = plan.id
                            PlayerEngine.playQueue(d.dayIndex, d.tracks, 0, plan.id, resumeFromUnfinished = true)
                        }
                        startActivity(
                            android.content.Intent(this, MainActivity::class.java)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        )
                        finish()
                    },
                    onLater = {
                        ReminderNotifier.cancel(this)
                        finish()
                    },
                )
            }
        }
    }

    private fun setContentViewPlaceholder() {
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
        )
    }

    companion object {
        const val EXTRA_DAY = "day"
        const val EXTRA_PLAN = "plan"
    }
}

@Composable
private fun ReminderScreen(
    dayIndex: Int,
    dayTitle: String,
    planName: String,
    trackCount: Int,
    onStart: () -> Unit,
    onLater: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(R.string.t_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        if (planName.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            // 两套课程并存，这里要说清楚是哪一套
            Text(
                planName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            "DAY $dayIndex",
            fontSize = 64.sp,
            fontWeight = FontWeight.Black,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            dayTitle,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.outline,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.t_tracks, trackCount),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.outline,
        )

        Spacer(Modifier.height(48.dp))

        Button(
            onClick = onStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            Text(stringResource(R.string.t_start), style = MaterialTheme.typography.titleMedium)
        }

        Spacer(Modifier.height(14.dp))

        Text(
            stringResource(R.string.t_later),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.outline,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onLater() }
                .padding(12.dp),
        )
    }
}
