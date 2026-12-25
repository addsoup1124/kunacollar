package com.local.bambi.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** LockVerify 失败/超时分支调用的 dropPending 必须能删除缓存原图副本，且对已删除/空值幂等。 */
class LockPendingCleanupTest {

    @Test
    fun dropPending_deletesCachedPhotoAndIsIdempotent() {
        val dir = kotlin.io.path.createTempDirectory("bambi-lock-pending-test").toFile()
        val cached = File(dir, "pending_test.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        assertTrue(cached.exists())
        LockGallery.dropPending(cached)
        assertFalse(cached.exists())
        // 重复清理/空值不应抛异常
        LockGallery.dropPending(cached)
        LockGallery.dropPending(null)
        dir.delete()
    }
}
