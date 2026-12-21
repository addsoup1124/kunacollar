package com.local.bambi.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.local.bambi.R
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.local.bambi.net.ApiClient
import com.local.bambi.net.ApiPrefs
import kotlinx.coroutines.launch

/**
 * API 设置页。
 *
 * 结构照手机里那个 App 来：上面是服务商胶囊（预设 + 自定义），
 * 下面是**当前服务商自己**的 Key / Base URL / 模型；切换胶囊只换显示，
 * 每家数据独立存在 prefs 里，来回切换不会互相覆盖。
 *
 * 改动即时保存（没有"保存"按钮），最下面是连通性测试。
 */
@Composable
fun ApiSettingsContent(ctx: Context) {
    val scope = rememberCoroutineScope()
    var provider by remember { mutableStateOf(ApiPrefs.active) }

    var keyText by remember(provider) { mutableStateOf(ApiPrefs.key(ctx, provider)) }
    var baseText by remember(provider) { mutableStateOf(ApiPrefs.base(ctx, provider)) }
    var modelText by remember(provider) { mutableStateOf(ApiPrefs.model(ctx, provider)) }
    var showKey by remember { mutableStateOf(false) }


    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth()) {

        // ---------------- 服务商 ----------------
        AppCard {
            Text(stringResource(R.string.k_pick_provider), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.k_provider_desc),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            val providers = ApiPrefs.Provider.entries
            providers.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { p ->
                        Pill(
                            text = p.label,
                            selected = provider == p,
                            modifier = Modifier.weight(1f),
                        ) {
                            provider = p
                            ApiPrefs.setActive(ctx, p)
                            testResult = null
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
            }
            Text(
                provider.note,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(10.dp))

        // ---------------- 当前服务商配置 ----------------
        AppCard {
            Text(stringResource(R.string.k_provider_cfg, provider.label), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = keyText,
                onValueChange = {
                    keyText = it
                    ApiPrefs.setKey(ctx, provider, it)
                },
                label = { Text("API Key") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None
                else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            painter = painterResource(
                                if (showKey) R.drawable.ic_eye_off else R.drawable.ic_eye
                            ),
                            contentDescription = if (showKey) stringResource(R.string.k_hide_key) else stringResource(R.string.k_show_key),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = baseText,
                onValueChange = {
                    baseText = it
                    ApiPrefs.setBase(ctx, provider, it)
                },
                label = { Text(stringResource(R.string.k_base_url)) },
                placeholder = { Text("https://api.example.com/v1") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            OutlinedTextField(
                value = modelText,
                onValueChange = {
                    modelText = it
                    ApiPrefs.setModel(ctx, provider, it)
                },
                label = { Text(stringResource(R.string.k_model)) },
                placeholder = { Text(stringResource(R.string.k_model_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            if (provider.models.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.k_model_quick),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                provider.models.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { m ->
                            Pill(
                                text = m,
                                selected = modelText == m,
                                modifier = Modifier.weight(1f),
                            ) {
                                modelText = m
                                ApiPrefs.setModel(ctx, provider, m)
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // ---------------- 连通性测试 ----------------
        AppCard {
            Text(stringResource(R.string.k_test_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.k_test_desc),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    testing = true
                    testResult = null
                    scope.launch {
                        val r = runCatching { ApiClient.test(ctx) }
                        testResult = r.fold(
                            onSuccess = { ctx.getString(R.string.k_ok_reply, it.take(60)) },
                            onFailure = { ctx.getString(R.string.k_fail, it.message ?: "") },
                        )
                        testing = false
                    }
                },
                enabled = !testing,
            ) {
                Text(if (testing) stringResource(R.string.k_testing) else stringResource(R.string.k_start_test))
            }
            testResult?.let {
                Spacer(Modifier.height(8.dp))
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (it.startsWith(stringResource(R.string.k_ok))) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.k_footer),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(16.dp))
    }
}
