package com.local.bambi.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.local.bambi.data.TaskStore

/**
 * 论坛。两级：
 *   任务 —— 今天要做什么（按玩法模式生成）
 *   交流 —— 别人的帖子，能点赞和评论
 */
@Composable
fun ForumTabScreen(store: TaskStore) {
    // 默认进交流，所以交流必须排在第一个 —— 默认项和第一项不在同一处很别扭。
    var sub by remember { mutableIntStateOf(0) }

    // 返回键：停在「任务」子页时先退回「交流」，不要一下跳出论坛。
    // 这是论坛内部的第三级，MainActivity 那层的返回处理管不到这儿。
    // enabled = false 时这个处理器不注册，返回键就交给上一层。
    BackHandler(enabled = sub != 0) { sub = 0 }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SubTab("交流", sub == 0) { sub = 0 }
            SubTab("任务", sub == 1) { sub = 1 }
        }

        when (sub) {
            0 -> ForumFeedScreen()
            else -> TaskScreen(store)
        }
    }
}

@Composable
private fun SubTab(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 9.dp),
        )
    }
}
