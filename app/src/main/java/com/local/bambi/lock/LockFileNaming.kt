package com.local.bambi.lock

import com.local.bambi.net.SecurityGuards

/** 锁照片落档文件名的纯逻辑（供 JVM 测试；planId 来自导入课程/外部数据，不能直接拼路径）。 */
internal object LockFileNaming {
    fun shotFileName(
        planId: String,
        round: Int,
        day: Int,
        at: Long,
        fallback: String = "item",
        extension: String = "jpg",
    ): String {
        val ext = extension.lowercase().takeIf { it.matches(Regex("[a-z0-9]{2,5}")) } ?: "jpg"
        return "${SecurityGuards.sanitizeFileNameSegment(planId, fallback)}_${round}_${day}_$at.$ext"
    }
}
