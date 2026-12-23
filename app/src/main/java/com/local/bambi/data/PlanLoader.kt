package com.local.bambi.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 读 assets/plans/。用系统自带的 org.json，不引第三方序列化库。
 * 内容由 tools/build_assets.py 生成：
 *
 *   assets/plans/index.json      列出有哪些课程
 *   assets/plans/<id>.json       每套课程
 */
object PlanLoader {

    /** 导入课程的课程表目录（与 assets 里的格式完全一样）。 */
    fun importedDir(ctx: Context): java.io.File =
        java.io.File(ctx.filesDir, "imported/plans").also { it.mkdirs() }

    fun loadAll(ctx: Context): List<Plan> = loadAll(ctx, includeImported = true)

    /**
     * 内置 + 导入，**导入的同 id 覆盖内置**。
     *
     * 为什么覆盖而不是并列：官方音频包里的 `pack.json` 用的是内置 id（`20day` / `20day-en`），
     * 它存在的意义就是"给这套课补上音频"。如果并列成两套（内置 `20day` 缺音频 +
     * 导入 `imp-20day` 有音频），切换器里会出现两套同名课，而 `activePlanId`
     * 默认落到内置那套 → 用户看到的永远是"缺音频"。
     *
     * `includeImported=false` 只用于极少数需要排除导入课的场景；正常一律 true。
     */
    fun loadAll(ctx: Context, includeImported: Boolean): List<Plan> {
        val builtin = builtin(ctx)
        if (!includeImported) return builtin
        val imported = imported(ctx)
        if (imported.isEmpty()) return builtin

        // LinkedHashMap 保持内置的先后顺序；同 id 用导入的替换
        val byId = LinkedHashMap<String, Plan>(builtin.size + imported.size)
        builtin.forEach { byId[it.id] = it }
        imported.forEach { byId[it.id] = it }
        return byId.values.toList()
    }

    /** 内置课程（assets/plans/index.json 里列的）。 */
    fun builtin(ctx: Context): List<Plan> {
        val indexText = runCatching {
            ctx.assets.open("plans/index.json")
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull() ?: return emptyList()
        val ids = runCatching { JSONObject(indexText).getJSONArray("plans") }.getOrNull()
            ?: return emptyList()

        val out = ArrayList<Plan>(ids.length())
        for (i in 0 until ids.length()) {
            val id = ids.getString(i)
            val plan = runCatching {
                val text = ctx.assets.open("plans/$id.json")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                parse(text)
            }.getOrNull()
            if (plan != null) out.add(plan)
        }
        return out
    }

    /**
     * 用户导入的课程：filesDir/imported/plans 下的 .json。
     *
     * 文件格式与 assets 里的一模一样（同一个 [parse]），所以加载、计划页、打卡、
     * 接管、锁定期这些链路一行都不用改。`imported = true` 是这里补的。
     */
    fun imported(ctx: Context): List<Plan> {
        val dir = importedDir(ctx)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.sortedBy { it.name }.mapNotNull { f ->
            val raw = try {
                f.readText(Charsets.UTF_8)
            } catch (t: Throwable) {
                DataHealth.reportReadFailed("plan", "imported/${f.name}", "${t.javaClass.simpleName}: ${t.message}")
                return@mapNotNull null
            }
            try {
                parse(raw).copy(imported = true)
            } catch (t: Throwable) {
                // 导入的课程 JSON 损坏：原文先备份，再跳过；下一次写回不会把证据覆盖掉。
                DataHealth.reportCorrupt(ctx, "plan", "imported/${f.name}", raw, t)
                null
            }
        }
    }

    fun parse(text: String): Plan {
        val root = JSONObject(text)
        val id = root.optString("id", "unknown")
        val daysArr = root.optJSONArray("days") ?: JSONArray()
        val days = ArrayList<Day>(daysArr.length())

        for (i in 0 until daysArr.length()) {
            val d = daysArr.getJSONObject(i)
            val tracksArr = d.optJSONArray("tracks")
            val tracks = ArrayList<Track>(tracksArr?.length() ?: 0)
            if (tracksArr != null) {
                for (j in 0 until tracksArr.length()) {
                    val t = tracksArr.getJSONObject(j)
                    tracks.add(
                        Track(
                            order = t.optInt("order", j + 1),
                            sessionNo = t.optInt("sessionNo", -1).takeIf { it >= 0 },
                            name = t.optString("name").takeIf { it.isNotBlank() && it != "null" },
                            display = t.optString("display").ifBlank { t.optString("file") },
                            file = t.optString("file"),
                            blob = t.optString("blob"),
                            sizeBytes = t.optLong("size", 0L),
                        durationMs = t.optLong("duration", 0L),
                        )
                    )
                }
            }
            days.add(
                Day(
                    dayIndex = d.optInt("dayIndex", i + 1),
                    folder = d.optString("folder"),
                    title = d.optString("title"),
                    durationMin = d.optInt("durationMin", 0),
                    available = d.optBoolean("available", tracks.isNotEmpty()),
                    tracks = tracks,
                )
            )
        }

        return Plan(
            id = id,
            name = root.optString("name", id),
            description = root.optString("description"),
            installed = root.optBoolean("installed", days.isNotEmpty()),
            totalFiles = root.optInt("totalFiles", 0),
            totalBytes = root.optLong("totalBytes", 0L),
            uniqueBlobs = root.optInt("uniqueBlobs", 0),
            uniqueBytes = root.optLong("uniqueBytes", 0L),
            days = days,
        )
    }
}
