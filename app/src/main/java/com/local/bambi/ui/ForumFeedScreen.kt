package com.local.bambi.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.local.bambi.data.ForumPost
import com.local.bambi.data.ForumStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 排序方式 */
private enum class SortBy(val label: String) {
    NEW("最新"),
    HOT("热门"),
}

/**
 * 交流。
 *
 * 帖子是**真随机生成 + 本地持久化**的：
 *   * 每次生成随机挑片段组合，不是查表，所以不会看到重复内容
 *   * 存在本地，重启之后还在，点赞和评论也一起存
 *   * 关闭期间的时间会补上，回来能看到这几天论坛一直在活动
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ForumFeedScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var version by remember { mutableIntStateOf(0) }
    var sort by remember { mutableStateOf(SortBy.NEW) }
    var refreshing by remember { mutableStateOf(false) }
    var noNew by remember { mutableStateOf(false) }
    var replyTo by remember { mutableStateOf<ForumPost?>(null) }

    // 首次进来先把论坛推进到当前时刻（补上关掉 App 期间的内容）
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ForumStore.sync(ctx, System.currentTimeMillis()) }
        version++
    }

    LaunchedEffect(noNew) {
        if (noNew) {
            delay(1600)
            noNew = false
        }
    }

    val posts = remember(version, sort) {
        val all = ForumStore.posts(ctx)
        when (sort) {
            SortBy.NEW -> all
            SortBy.HOT -> all.sortedByDescending { it.heat }
        }
    }

    replyTo?.let { p ->
        CommentDialog(
            onDismiss = { replyTo = null },
            onSend = { text ->
                ForumStore.addComment(ctx, p.id, text)
                replyTo = null
                version++
            },
        )
    }

    Column(Modifier.fillMaxSize()) {
        // 排序切换
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SortBy.entries.forEach { s ->
                val sel = s == sort
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { sort = s },
                    shape = RoundedCornerShape(999.dp),
                    color = if (sel) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        s.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (sel) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 7.dp),
                    )
                }
            }
        }

        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    val before = ForumStore.posts(ctx).maxOfOrNull { it.atMs } ?: 0L
                    delay(350)
                    // 真正决定"有没有新内容"的是随机间隔到没到，不是拉不拉
                    val made = withContext(Dispatchers.IO) {
                        ForumStore.sync(ctx, System.currentTimeMillis())
                    }
                    refreshing = false
                    version++
                    if (made <= 0 && before > 0L) noNew = true
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp, top = 8.dp,
                    bottom = 20.dp + LocalNavInset.current,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (noNew) {
                    item {
                        Text(
                            "还没有新帖",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                items(posts, key = { it.id }) { p ->
                    Box(Modifier.animateItem()) {
                        PostCard(
                            post = p,
                            liked = ForumStore.liked(ctx, p.id),
                            onLike = {
                                ForumStore.toggleLike(ctx, p.id)
                                version++
                            },
                            onReply = { replyTo = p },
                        )
                    }
                }
            }
        }
    }
}

/** 时间戳：今天只显示时分，昨天加前缀，更早的带日期 */
private fun fmtTime(ms: Long): String {
    val now = System.currentTimeMillis()
    val hm = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
    val today = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return when {
        ms >= today -> "今天 $hm"
        ms >= today - 86_400_000L -> "昨天 $hm"
        else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
    }
}

@Composable
private fun PostCard(
    post: ForumPost,
    liked: Boolean,
    onLike: () -> Unit,
    onReply: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    AppCard(highlighted = liked) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                post.poster,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.width(8.dp))
            Text("#${post.tag}", style = MaterialTheme.typography.labelSmall, color = c.primary)
            Spacer(Modifier.weight(1f))
            Text(
                fmtTime(post.atMs),
                style = MaterialTheme.typography.labelSmall,
                color = c.outline,
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(post.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(post.body, style = MaterialTheme.typography.bodySmall)

        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (liked) "♥ " else "♡ ") + post.likes,
                style = MaterialTheme.typography.labelMedium,
                color = if (liked) c.primary else c.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onLike() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                "💬 " + post.replies.size,
                style = MaterialTheme.typography.labelMedium,
                color = c.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .clickable { onReply() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }

        // 自己的评论和程序生成的评论**按时间合并**，不分成两段。
        // 分开显示会让人一眼看出"这几条是我发的"，不像真论坛。
        if (post.replies.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            post.replies.sortedBy { it.atMs }.forEach { r ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Text(
                        r.who,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (r.mine) c.primary else c.onSurfaceVariant,
                        modifier = Modifier.width(64.dp),
                    )
                    Column(Modifier.weight(1f)) {
                        Text(r.text, style = MaterialTheme.typography.bodySmall, color = c.onSurface)
                        Text(
                            fmtTime(r.atMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.outline,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CommentDialog(onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("写一条") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (text.isNotBlank()) onSend(text.trim()) },
                enabled = text.isNotBlank(),
            ) { Text("发送") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
