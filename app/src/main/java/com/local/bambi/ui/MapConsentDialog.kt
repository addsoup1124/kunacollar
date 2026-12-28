package com.local.bambi.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.local.bambi.R
import com.local.bambi.map.MapFetcher
import com.local.bambi.map.MapStore
import java.util.Locale

/**
 * 首次联网抓地图前的发送前确认（统一 BambiDialog 视觉）。
 * 取消/点外面 = 不向任何镜像发送坐标；已缓存的离线地图不经过此弹窗仍可使用。
 */
@Composable
internal fun MapConsentDialog(request: MapStore.NetworkConsentRequest) {
    val ctx = LocalContext.current
    val lat = String.format(Locale.US, "%.5f", request.lat)
    val lon = String.format(Locale.US, "%.5f", request.lon)
    val radiusKm = (request.radiusM / 1000.0).let {
        if (it == it.toInt().toDouble()) it.toInt().toString() else String.format(Locale.US, "%.1f", it)
    }
    val mirrors = MapFetcher.endpoints.joinToString("\n")
    val deny = { MapStore.denyNetworkConsent(ctx) }
    BambiDialog(
        title = stringResource(R.string.map_privacy_title),
        onDismissRequest = deny,
        acknowledgeContent = true,
        maxContentHeight = 330.dp,
        content = {
            Text(
                stringResource(R.string.map_privacy_body, lat, lon, radiusKm, mirrors),
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.map_privacy_persistent_note),
                fontSize = 13.sp,
                lineHeight = 21.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        actions = { canProceed ->
            BambiDialogPrimaryButton(
                text = stringResource(R.string.map_privacy_allow),
                onClick = { MapStore.grantNetworkConsent(ctx) },
                enabled = canProceed,
            )
            Spacer(Modifier.height(4.dp))
            BambiDialogSecondaryButton(
                text = stringResource(R.string.map_privacy_deny),
                onClick = deny,
            )
        },
    )
}
