package com.local.bambi.immersive

import android.content.Context
import android.os.Build
import com.local.bambi.data.DataHealth
import com.local.bambi.data.LocalDay
import java.io.File

/**
 * 手机制服的壁纸池挑选（从 Uniform.kt 拆出，行为不变）：
 * 分级表/横图元数据缓存、按导入优先/内置兜底建池、启用壁纸包并集、小米系跳过横图、
 * 桌面/锁屏两池的每日挑选。
 */
internal object UniformPool {

    /** 缓存：编号 -> 等级。读不到就返回空表（全部按 L2 处理，属于保守放桌面池）。 */
    private var levelCache: Map<Int, Int>? = null

    /** 缓存：编号 -> 是否横图（宽 > 高）。 */
    private var landscapeCache: Set<Int>? = null

    /** 解析一次分级表，等级和横图标记一起读。 */
    private fun loadMeta(ctx: Context) {
        if (levelCache != null && landscapeCache != null) return
        val levels = HashMap<Int, Int>()
        val wide = HashSet<Int>()
        runCatching {
            val text = ctx.assets.open(Uniform.LEVELS_ASSET).bufferedReader().use { it.readText() }
            val obj = org.json.JSONObject(text)
            val arr = obj.getJSONArray("levels")
            for (i in 0 until arr.length()) levels[i + 1] = arr.getInt(i)
            // landscape 是 v2 才有的字段；老包没有就当全竖图
            obj.optJSONArray("landscape")?.let { w ->
                for (i in 0 until w.length()) if (w.getInt(i) == 1) wide.add(i + 1)
            }
        }
        levelCache = levels
        landscapeCache = wide
    }

    private fun levelTable(ctx: Context): Map<Int, Int> {
        loadMeta(ctx)
        return levelCache ?: emptyMap()
    }

    /** 文件名（001.jpg）-> 等级。没有分级数据的当 L2。 */
    private fun levelOf(ctx: Context, src: Uniform.WallSource): Int {
        val num = src.name.substringBefore('.').toIntOrNull() ?: return 2
        return levelTable(ctx)[num] ?: 2
    }

    /** 文件名 -> 是否横图（宽 > 高）。 */
    private fun isLandscape(ctx: Context, src: Uniform.WallSource): Boolean {
        loadMeta(ctx)
        val num = src.name.substringBefore('.').toIntOrNull() ?: return false
        return landscapeCache?.contains(num) == true
    }

    /**
     * 是不是小米系（小米 / 红米 / POCO）。
     *
     * 小米 15 那代系统对横图壁纸适配有问题（铺不满或被裁得很怪），
     * 所以这类机型跳过横图。**只是跳过，不删** —— 别的机型照样用。
     */
    private fun isXiaomiLike(): Boolean {
        val man = (Build.MANUFACTURER ?: "").lowercase()
        val brand = (Build.BRAND ?: "").lowercase()
        val keys = listOf("xiaomi", "redmi", "poco")
        return keys.any { man.contains(it) || brand.contains(it) }
    }

    /**
     * 从池子里挑今天的第 [salt] 张。桌面和锁屏用不同的 salt，保证两张图不一样。
     */
    private fun pickFrom(pool: List<Uniform.WallSource>, salt: Int): Uniform.WallSource? {
        if (pool.isEmpty()) return null
        val day = LocalDay.today()
        val idx = (((day + salt * 7919L) % pool.size) + pool.size).toInt() % pool.size
        return pool[idx]
    }

    /**
     * 算今天该用哪两张。
     *   桌面池 = L0 + L1 + L2
     *   锁屏池 = L2 + L3
     * 小米系机型再把横图剔掉（只影响挑选，不删文件）。
     * 任一池为空就退到另一池；都空返回 null —— 调用方会跳过贴壁纸，
     * 保留用户当前壁纸，制服其它部分照常生效。
     */
    fun pickPools(ctx: Context): Pair<Uniform.WallSource?, Uniform.WallSource?> {
        val usable = wallPool(ctx)
        if (usable.isEmpty()) return null to null

        val deskPool = usable.filter { levelOf(ctx, it) <= Uniform.DESK_MAX_LEVEL }
        val lockPool = usable.filter { levelOf(ctx, it) >= Uniform.LOCK_MIN_LEVEL }

        val desk = pickFrom(deskPool.ifEmpty { lockPool }.ifEmpty { usable }, 0)
        val lock = pickFrom(lockPool.ifEmpty { deskPool }.ifEmpty { usable }, 1)
        return desk to lock
    }

    /**
     * 可用的壁纸池：**先看 filesDir/uniform（导入的），没有再回 assets（内置的）**。
     *
     * ⚠️ 必须排除 `preset.jpg`（用户自己选的常驻壁纸）和 `wallpaper.png`（还原快照）——
     * 这两个文件就躺在 filesDir/uniform 里，不过滤的话穿上制服会把用户自己的壁纸
     * 当成池子图抽，而且它们不是池子编号，`levelOf()` 也算不出来。
     */
    fun wallPool(ctx: Context): List<Uniform.WallSource> {
        val crops = manifestCrops(ctx)
        val fromFiles = runCatching {
            Uniform.wallpaperDir(ctx).listFiles()
                ?.filter { it.isFile && Uniform.isImageName(it.name) && !Uniform.isReservedName(it.name) }
                ?.map { Uniform.WallSource(true, it.name, crops[it.name]) }
                ?.sortedBy { it.name }
        }.getOrNull()

        if (!fromFiles.isNullOrEmpty()) {
            // 按清单的 enabled 取并集（多包可一起用，也可只启用其中几个）；旧版没有 _packs 清单则用全部文件。
            val allowed = enabledManifestHashes(ctx)
            val base = if (allowed == null) fromFiles else fromFiles.filter { it.name in allowed }
            if (allowed != null && base.isEmpty()) return emptyList()
            val noWide = if (isXiaomiLike()) base.filterNot { isLandscape(ctx, it) } else base
            return noWide.ifEmpty { base }
        }

        val fromAssets = runCatching {
            ctx.assets.list(Uniform.ASSET_DIR)
                ?.filter { Uniform.isImageName(it) && !Uniform.isReservedName(it) }
                ?.map { Uniform.WallSource(false, it) }
                ?.sortedBy { it.name }
        }.getOrNull()

        if (fromAssets.isNullOrEmpty()) return emptyList()
        val noWide = if (isXiaomiLike()) fromAssets.filterNot { isLandscape(ctx, it) } else fromAssets
        return noWide.ifEmpty { fromAssets }
    }

    /** 所有壁纸包清单的启用并集；没有任何清单时返回 null（旧版单池，全部文件可用）。 */
    private fun enabledManifestHashes(ctx: Context): Set<String>? {
        val files = runCatching {
            File(Uniform.wallpaperDir(ctx), "_packs")
                .listFiles { f -> f.isFile && f.name.endsWith(".json") }?.toList()
        }.getOrNull().orEmpty()
        if (files.isEmpty()) return null
        val out = HashSet<String>()
        for (f in files) {
            val raw = try {
                f.readText(Charsets.UTF_8)
            } catch (t: Throwable) {
                DataHealth.reportReadFailed("wallpack", f.name, "${t.javaClass.simpleName}: ${t.message}")
                continue
            }
            val o = try {
                org.json.JSONObject(raw)
            } catch (t: Throwable) {
                DataHealth.reportCorrupt(ctx, "wallpack", f.name, raw, t)
                continue
            }
            if (!o.optBoolean("enabled", true)) continue
            val a = o.optJSONArray("hashes") ?: continue
            for (i in 0 until a.length()) out.add(a.optString(i))
        }
        return out
    }

    /** 所有启用壁纸包清单里记录的裁剪元数据（hash 文件名 → WallCrop）。旧清单没有 crops 就是空。 */
    private fun manifestCrops(ctx: Context): Map<String, WallCrop> {
        val out = HashMap<String, WallCrop>()
        val files = runCatching {
            File(Uniform.wallpaperDir(ctx), "_packs")
                .listFiles { f -> f.isFile && f.name.endsWith(".json") }?.toList()
        }.getOrNull().orEmpty()
        for (f in files) {
            runCatching {
                val o = org.json.JSONObject(f.readText(Charsets.UTF_8))
                if (!o.optBoolean("enabled", true)) return@runCatching
                val crops = o.optJSONObject("crops") ?: return@runCatching
                for (k in crops.keys()) {
                    val meta = WallCrop.parse(crops.optJSONObject(k)) ?: continue
                    out[k] = meta
                }
            }
        }
        return out
    }
}
