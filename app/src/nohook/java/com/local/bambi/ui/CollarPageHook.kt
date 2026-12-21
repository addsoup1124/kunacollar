package com.local.bambi.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 项圈页附加入口的空实现（src/nohook）。
 *
 * 这里没有长按手势、没有调试面板、没有隐藏解锁入口。
 */
internal fun collarStartupHook(ctx: Context) = Unit

@Composable
internal fun rememberCollarTitleModifier(
    ctx: Context,
    onChanged: () -> Unit,
    onStatus: (String?, Boolean) -> Unit,
): Modifier = Modifier

@Composable
internal fun CollarPageOverlayHost(
    ctx: Context,
    onChanged: () -> Unit,
    onStatus: (String?, Boolean) -> Unit,
) = Unit
