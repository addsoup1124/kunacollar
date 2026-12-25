package com.local.bambi.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R
import com.local.bambi.admin.SetupRecoveryPolicy
import com.local.bambi.admin.SetupRecoveryStore

/**
 * 激活中断后的启动提示（统一 BambiDialog 视觉）：只给普通用户看得懂的处理步骤，不展示内部设置名/ADB 命令。
 */
@Composable
internal fun SetupRecoveryDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    BambiDialog(
        title = stringResource(R.string.sr_title),
        onDismissRequest = onDismiss,
        acknowledgeContent = true,
        maxContentHeight = 340.dp,
        content = {
            Text(
                stringResource(R.string.sr_body),
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        actions = { canProceed ->
            BambiDialogPrimaryButton(
                text = stringResource(R.string.sr_ok),
                onClick = onDismiss,
                enabled = canProceed,
            )
        },
    )
}
