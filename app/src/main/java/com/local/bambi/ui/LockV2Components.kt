package com.local.bambi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.local.bambi.R

/** 锁页 v2 的扁平线性徽记：只用新的单色线性图标，不使用写实渲染图。 */
@Composable
internal fun LockEmblemBadge(size: Dp, iconSize: Dp) {
    val cs = MaterialTheme.colorScheme
    Box(
        Modifier.size(size).clip(CircleShape).background(cs.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_lock_v2_emblem),
            contentDescription = null,
            tint = cs.primary,
            modifier = Modifier.size(iconSize),
        )
    }
}
