package com.local.bambi.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.local.bambi.R
import com.local.bambi.immersive.Coyote
import com.local.bambi.immersive.Timeline

/**
 * 郊狼（DG-LAB Coyote 3.0）设置，拆成三级：
 *  - 二级页：连接状态 + 测试按钮 + 两个入口
 *  - `CoyoteCapCard`：强度上限
 *  - `CoyoteLinkCard`：播放联动
 */

@Composable
fun CoyoteConnectCard(ctx: Context) {
    var msg by remember { mutableStateOf("") }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            msg = ""
            runCatching { Coyote.test(ctx) }
        } else {
            msg = ctx.getString(R.string.c_need_bt)
        }
    }

    Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp)) {
            Text(
                Coyote.status.ifBlank { stringResource(R.string.cy_disconnected) },
                style = MaterialTheme.typography.bodyLarge,
                color = if (Coyote.connected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(R.string.c_test_desc),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (msg.isNotEmpty()) {
                Text(
                    msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    if (Coyote.hasPermissions(ctx)) {
                        runCatching { Coyote.test(ctx) }
                    } else {
                        launcher.launch(Coyote.permissions())
                    }
                }) { Text(stringResource(R.string.c_test)) }
                TextButton(onClick = { Coyote.stop() }) { Text(stringResource(R.string.c_stop)) }
            }
        }
    }
}

@Composable
fun CoyoteCapCard(ctx: Context) {
    Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.c_cap), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { Coyote.setCap(ctx, Coyote.capLevel - 10) }) { Text("−10") }
                Text(
                    "${Coyote.capLevel}",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(onClick = { Coyote.setCap(ctx, Coyote.capLevel + 10) }) { Text("+10") }
            }
            Text(
                stringResource(R.string.c_cap_desc),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
fun CoyoteLinkCard(ctx: Context) {
    Card(
        Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 14.dp)) {
                    Text(stringResource(R.string.c_link), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (Timeline.ready) stringResource(R.string.c_link_desc)
                        else stringResource(R.string.c_no_timeline),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
                Switch(
                    checked = Coyote.autoConnect,
                    onCheckedChange = { Coyote.setAutoConnect(ctx, it) },
                )
            }
        }
    }
}
