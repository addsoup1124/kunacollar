package com.local.bambi.data

/**
 * 任务落点类型。既决定任务文本里说"在哪做"，
 * 也决定它在地图上画成什么标记。
 */
enum class PlaceKind(val label: String) {
    HOME("房间"),
    BATH("浴室"),
    BED("床上"),
    MIRROR("镜子前"),
    FLOOR("地板"),
    DESK("书桌前"),
    WINDOW("窗边"),
    CLOSET("衣帽间"),
}
