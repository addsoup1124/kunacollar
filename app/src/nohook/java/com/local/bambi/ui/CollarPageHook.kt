package com.local.bambi.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 普通发布包的项圈页附加入口空实现（src/nohook）。
 *
 * 发布构建只会编译这个文件：没有长按手势、没有测试弹窗、没有 unlock 文件后门、
 * 没有测试文案。测试构建才会用 src/testhook 里的同名文件替换它。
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
