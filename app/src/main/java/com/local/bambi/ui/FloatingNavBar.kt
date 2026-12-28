package com.local.bambi.ui

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.local.bambi.BambiApp
import com.local.bambi.R
import com.local.bambi.data.CourseMode
import com.local.bambi.data.Day
import com.local.bambi.player.PlayerEngine
import com.local.bambi.data.TaskStore
import com.local.bambi.data.UiPrefs
import com.local.bambi.map.LocationSource
import com.local.bambi.perm.PermNeed
import com.local.bambi.perm.Permissions
import com.local.bambi.ui.theme.BambiTheme
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.derivedStateOf

internal val NAV_SPACE = 104.dp

/** 收起时导航栏往屏幕外移多少 */
internal val NAV_OFFSCREEN = 118.dp

/**
 * 悬浮导航栏。
 *
 * 从 Scaffold.bottomBar 挪出来做成覆盖层，两个原因：
 *   1. 要圆角 + 留边 + 悬浮观感，bottomBar 那个槽位只能贴边画一整条
 *   2. 要能在任何页面收起
 *
 * ⚠️ 这里只发一个 Surface，外面不套任何 Box。
 *    之前套了一层容器，那层容器本身占满整条底边，看起来就是"导航栏外面有个大方框"，
 *    而且会把下面界面的点击吃掉。
 */
/** 底栏上的一个页签。labelRes 是字符串资源 id —— 界面语言要在运行时能切。 */
internal data class NavTab(val index: Int, val icon: Int, val labelRes: Int)

/**
 * 当前该显示哪些页签。
 *
 * 「论坛」「地图」「锁」默认关闭 —— 一装上就摆五个页签太满，
 * 而且这三个都是可选玩法。用户想要就去设置里打开。
 */
/**
 * 论坛 / 地图这两个模块有大量原创中文语料，英文版还没做，先不给入口。
 * 用构建期常量判，不做成运行期开关 —— 英文包里这两页就是不存在。
 */
internal val forumMapAvailable: Boolean
    get() = com.local.bambi.i18n.LocalePrefs.isChinese(com.local.bambi.BambiApp.instance)

internal fun visibleTabs(): List<NavTab> = buildList {
    add(NavTab(0, R.drawable.ic_tab_plan, R.string.nav_plan))
    if (forumMapAvailable && UiPrefs.showForum) {
        add(NavTab(1, R.drawable.ic_tab_board, R.string.nav_forum))
    }
    if (forumMapAvailable && UiPrefs.showMap) {
        add(NavTab(2, R.drawable.ic_tab_map, R.string.nav_map))
    }
    if (UiPrefs.showLock) add(NavTab(3, R.drawable.ic_tab_lock, R.string.nav_lock))
    add(NavTab(4, R.drawable.ic_tab_settings, R.string.nav_settings))

}
@Composable
internal fun FloatingNavBar(
    modifier: Modifier = Modifier,
    tab: Int,
    tabs: List<NavTab>,
    slide: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    onSelect: (Int) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    // 收起的位移量：NAV_OFFSCREEN 是导航栏高度 + 边距，够把它整个推出屏幕
    val hidePx = with(LocalDensity.current) { NAV_OFFSCREEN.toPx() }

    Surface(
        modifier = modifier
            .navigationBarsPadding()
            // 抬高一点，之前贴着系统手势条太近
            .padding(start = 20.dp, end = 20.dp, bottom = 22.dp)
            .fillMaxWidth()
            // 用 graphicsLayer 的 translationY 做收放：
            // 只在绘制阶段平移，不触发重排，也不会让下面的内容跟着动。
            // （以前用 layout 的 offset，动画时整块重新布局，容易把点击吃掉。）
            .graphicsLayer { translationY = (1f - slide.value) * hidePx },
        shape = RoundedCornerShape(30.dp),
        color = c.surface,
        // 用一道很淡的描边代替重阴影，避免看着像一块白板
        border = BorderStroke(1.dp, c.outlineVariant.copy(alpha = 0.7f)),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { t ->
                BarItem(tab == t.index, t.icon, stringResource(t.labelRes)) { onSelect(t.index) }

        }
    }
}
}
@Composable
internal fun RowScope.BarItem(
    selected: Boolean,
    iconRes: Int,
    label: String,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    // 选中态平滑过渡：底色胶囊淡入淡出，图标/文字颜色渐变，图标轻微放大。
    val indicator by animateColorAsState(
        targetValue = if (selected) c.primary else Color.Transparent,
        animationSpec = tween(220),
        label = "navIndicator",
    )
    val content by animateColorAsState(
        targetValue = if (selected) c.onPrimary else c.outline,
        animationSpec = tween(200),
        label = "navContent",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.94f,
        animationSpec = tween(220),
        label = "navIconScale",
    )
    Box(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .padding(vertical = 6.dp, horizontal = 2.dp)
            .clip(RoundedCornerShape(20.dp))
            // 选中项做成实心胶囊。之前只是换个文字颜色，五个页签挤在一起分不清哪个是当前页。
            .background(indicator)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = label,
                tint = content,
                modifier = Modifier.size(21.dp).graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
            )
            Spacer(Modifier.height(3.dp))
            Text(
                label,
                fontSize = 10.sp,
                lineHeight = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = content,
            )
        }
    }
}
