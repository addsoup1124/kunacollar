package com.local.bambi.map

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.Log
import java.io.File
import kotlin.math.cos
import kotlin.math.min

/**
 * SQLite + RTree index for downloaded JSON province packs. The JSON is converted
 * once by streaming JsonReader (no giant JSONObject tree); map/task only query
 * a nearby bbox, so a 100MB province pack does not become a 100MB in-memory list.
 */
object OfflinePackDb {
    private const val DB_SUFFIX = ".sqlite"
    /** 索引结构版本；升结构时旧库会被重建（包本体不动）。 */
    private const val SCHEMA = "2"

    private fun dbFile(ctx: Context, pack: File): File =
        File(File(ctx.applicationContext.filesDir, "map/offline_packs"), pack.name + DB_SUFFIX)

    private fun stamp(file: File): String = "${file.length()}:${file.lastModified()}"

    fun ensureBuilt(ctx: Context, pack: File): SQLiteDatabase? {
        if (!pack.isFile) return null
        val out = dbFile(ctx, pack)
        return runCatching {
            if (out.isFile) {
                val db = SQLiteDatabase.openDatabase(out.path, null, SQLiteDatabase.OPEN_READWRITE)
                var stampOk = false
                var schemaOk = false
                db.rawQuery("SELECT key,value FROM meta WHERE key IN ('stamp','schema')", null).use { c ->
                    while (c.moveToNext()) when (c.getString(0)) {
                        "stamp" -> stampOk = c.getString(1) == stamp(pack)
                        "schema" -> schemaOk = c.getString(1) == SCHEMA
                    }
                }
                if (stampOk && schemaOk) return db
                db.close()
            }
            build(ctx, pack, out)
        }.onFailure { Log.e("OfflinePackDb", "ensureBuilt failed for ${pack.name}: ${it.message}", it) }.getOrNull()
    }

    private fun build(ctx: Context, pack: File, out: File): SQLiteDatabase? {
        val tmp = File(out.path + ".tmp")
        if (tmp.exists()) tmp.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(tmp, null)
        var readCount = 0
        try {
            db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT)")
            db.execSQL("CREATE TABLE places (id INTEGER PRIMARY KEY, name TEXT, brand TEXT, lat REAL, lon REAL, categories TEXT, rawKind TEXT, address TEXT, source TEXT, sourceId TEXT, snapshot TEXT, license TEXT, tel TEXT, website TEXT, rawCategories TEXT)")
            // Many Android SQLite builds omit the optional rtree module. Use a normal
            // indexed bbox table as a portable spatial index instead.
            db.execSQL("CREATE TABLE places_rtree (id INTEGER PRIMARY KEY, minLat REAL, maxLat REAL, minLon REAL, maxLon REAL)")
            db.execSQL("CREATE INDEX idx_places_bbox ON places_rtree(minLat, maxLat, minLon, maxLon)")
            db.beginTransaction()
            // Insert in batches so the first screen can be used without waiting for whole JSON conversion.
            val reader = JsonReader(pack.reader(Charsets.UTF_8))
            try {
                reader.beginObject()
                var packId = ""
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "packId" -> packId = reader.nextString()
                        "places" -> {
                            reader.beginArray()
                            var idSeq = 0L
                            while (reader.hasNext()) {
                                val p = readPlace(reader) ?: continue
                                idSeq++
                                // 用自增序号做主键：不再用 32 位 hashCode（可能碰撞后被 REPLACE 静默覆盖）。
                                // 真实来源保存在 source/sourceId 列，不用主键表达来源。
                                val id = idSeq
                                val cv = ContentValues().apply {
                                    put("id", id); put("name", p.name); put("brand", p.brand)
                                    put("lat", p.lat); put("lon", p.lon)
                                    put("categories", p.categories.joinToString("|")); put("rawKind", p.rawKind)
                                    put("address", p.address); put("source", p.source); put("sourceId", p.sourceId)
                                    put("snapshot", p.snapshot); put("license", p.license)
                                    put("tel", p.tel); put("website", p.website); put("rawCategories", p.rawCategories)
                                }
                                db.insertWithOnConflict("places", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                                val rv = ContentValues().apply {
                                    put("id", id); put("minLat", p.lat); put("maxLat", p.lat); put("minLon", p.lon); put("maxLon", p.lon)
                                }
                                db.insertWithOnConflict("places_rtree", null, rv, SQLiteDatabase.CONFLICT_REPLACE)
                                readCount++
                            }
                            reader.endArray()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
            } finally { reader.close() }
            db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('stamp',?)", arrayOf(stamp(pack)))
            db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('packId',?)", arrayOf(pack.name))
            db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('schema',?)", arrayOf(SCHEMA))
            db.setTransactionSuccessful()
            db.endTransaction()
            db.close()
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) { tmp.delete(); return null }
            return SQLiteDatabase.openDatabase(out.path, null, SQLiteDatabase.OPEN_READWRITE)
        } catch (t: Throwable) {
            Log.e("OfflinePackDb", "build failed after $readCount rows: ${t.message}", t)
            runCatching { db.endTransaction() }
            runCatching { db.close() }
            tmp.delete()
            return null
        }
    }

    private data class RawPlace(
        val id: String, val source: String, val sourceId: String, val name: String,
        val brand: String?, val lat: Double, val lon: Double, val categories: List<PoiCategory>,
        val rawKind: String, val address: String?, val snapshot: String?, val license: String?,
        val tel: String?, val website: String?, val rawCategories: String,
    )

    private fun readNullableString(r: JsonReader): String? =
        if (r.peek() == android.util.JsonToken.NULL) { r.nextNull(); null } else r.nextString().takeIf { it.isNotBlank() && it != "null" }

    private fun readPlace(r: JsonReader): RawPlace? {
        r.beginObject()
        var id = ""; var source = ""; var sourceId = ""; var name: String? = null; var brand: String? = null
        var lat = Double.NaN; var lon = Double.NaN; val cats = ArrayList<PoiCategory>(); var rawCats = ArrayList<String>()
        var rawKind = ""; var address: String? = null; var snapshot: String? = null; var license: String? = null
        var tel: String? = null; var website: String? = null
        while (r.hasNext()) {
            when (r.nextName()) {
                "id" -> id = readNullableString(r) ?: ""
                "source" -> source = readNullableString(r) ?: ""
                "sourceId" -> sourceId = readNullableString(r) ?: ""
                "name" -> name = readNullableString(r)
                "brand" -> brand = readNullableString(r)
                "lat" -> lat = if (r.peek() == android.util.JsonToken.NULL) { r.nextNull(); Double.NaN } else r.nextDouble()
                "lon" -> lon = if (r.peek() == android.util.JsonToken.NULL) { r.nextNull(); Double.NaN } else r.nextDouble()
                "categories" -> { r.beginArray(); while (r.hasNext()) PoiCategory.fromId(r.nextString())?.let { cats.add(it) }; r.endArray() }
                "rawCategories" -> { r.beginArray(); while (r.hasNext()) rawCats.add(r.nextString()); r.endArray() }
                "rawKind" -> rawKind = readNullableString(r) ?: ""
                "address" -> address = readNullableString(r)
                "snapshot" -> snapshot = readNullableString(r)
                "license" -> license = readNullableString(r)
                "tel" -> tel = readNullableString(r)
                "website" -> website = readNullableString(r)
                else -> r.skipValue()
            }
        }
        r.endObject()
        if (name.isNullOrBlank() || lat.isNaN() || lon.isNaN() || !GeoPoint(lat, lon).isValid()) return null
        if (cats.isEmpty()) cats.add(PoiCategory.OTHER)
        return RawPlace(id, source, sourceId, name, brand, lat, lon, cats, rawKind, address, snapshot, license, tel, website, rawCats.joinToString(" > "))
    }

    fun queryNearby(ctx: Context, pack: File, lat: Double, lon: Double, radiusM: Double, limit: Int = 1500): List<PoiPlace> {
        val db = ensureBuilt(ctx, pack) ?: return emptyList()
        val rKm = radiusM / 1000.0
        val dLat = rKm / 111.0
        val dLon = rKm / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
        val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        val out = ArrayList<PoiPlace>(min(limit, 1500))
        // 先按近似距离排序再 LIMIT：矩形 bbox 内取前 N 条会把更近的点漏掉。
        // 近似距离用 (Δlat)² + (Δlon·cos lat)²（同一局部区域内与真实距离单调一致）。
        db.rawQuery(
            """SELECT p.id,p.name,p.brand,p.lat,p.lon,p.categories,p.rawKind,p.address,p.source,p.sourceId,p.snapshot,p.license,p.tel,p.website,p.rawCategories
               FROM places p JOIN places_rtree r ON p.id=r.id
               WHERE r.minLat>=? AND r.maxLat<=? AND r.minLon>=? AND r.maxLon<=?
               ORDER BY ((p.lat - ?) * (p.lat - ?)) + ((p.lon - ?) * (p.lon - ?) * ?) LIMIT ?""",
            arrayOf(
                (lat - dLat).toString(), (lat + dLat).toString(), (lon - dLon).toString(), (lon + dLon).toString(),
                lat.toString(), lat.toString(), lon.toString(), lon.toString(), (cosLat * cosLat).toString(),
                limit.toString(),
            )
        ).use { c ->
            while (c.moveToNext() && out.size < limit) {
                val id = c.getLong(0); val name = c.getString(1) ?: continue
                val point = GeoPoint(c.getDouble(3), c.getDouble(4)); if (!point.isValid()) continue
                if (SpatialMath.distanceM(GeoPoint(lat, lon), point) > radiusM) continue
                val cats = (c.getString(5) ?: "").split('|').mapNotNull { PoiCategory.fromId(it) }.ifEmpty { listOf(PoiCategory.OTHER) }.toSet()
                val source = c.getString(8) ?: "public-snapshot"
                val sourceId = c.getString(9)
                val tags = HashMap<String, String>()
                tags["source"] = source
                c.getString(9)?.takeIf { it.isNotBlank() }?.let { tags["sourceId"] = it }
                c.getString(10)?.takeIf { it.isNotBlank() }?.let { tags["snapshot"] = it }
                c.getString(11)?.takeIf { it.isNotBlank() }?.let { tags["license"] = it }
                c.getString(12)?.takeIf { it.isNotBlank() }?.let { tags["tel"] = it }
                c.getString(13)?.takeIf { it.isNotBlank() }?.let { tags["website"] = it }
                c.getString(14)?.takeIf { it.isNotBlank() }?.let { tags["rawCategories"] = it }
                out += PoiPlace(
                    // 不把离线快照（FSQ / Overture / 公共快照）伪装成 OSM node：保留来源与原标识。
                    ref = OsmObjectRef(OsmType.NODE, id, 0, c.getString(10), source = source, sourceId = sourceId),
                    categories = cats, name = name, brand = c.getString(2)?.takeIf { it.isNotBlank() && it != "null" },
                    geometry = PlaceGeometry(GeometryKind.POINT, GeometryStatus.COMPLETE, point = point, displayAnchor = point),
                    address = c.getString(7)?.takeIf { it.isNotBlank() && it != "null" },
                    completeness = if (c.getString(7).isNullOrBlank()) DataCompleteness.PARTIAL else DataCompleteness.COMPLETE,
                    rawKind = c.getString(6) ?: "public-snapshot/$source", rawTags = tags,
                )
            }
        }
        db.close()
        return out
    }

    fun totalCount(ctx: Context, pack: File): Int {
        val db = ensureBuilt(ctx, pack) ?: return 0
        val n = db.rawQuery("SELECT count(*) FROM places", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        db.close()
        return n
    }

    /** Parse the optional offline base map bundled in a pack (roads/water/green) into RealMap. */
    fun readBaseMap(pack: File): RealMap? = runCatching {
        val root = org.json.JSONObject(pack.readText())
        val base = root.optJSONObject("base") ?: return null
        val bb = root.optJSONArray("bbox") ?: return null
        if (bb.length() < 4) return null
        val minLon = bb.getDouble(0); val minLat = bb.getDouble(1); val maxLon = bb.getDouble(2); val maxLat = bb.getDouble(3)
        val cLat = (minLat + maxLat) / 2.0; val cLon = (minLon + maxLon) / 2.0
        val mLon = RealMap.M_PER_DEG_LAT * cos(Math.toRadians(cLat))
        fun pt(a: org.json.JSONArray) = Pt(((a.getDouble(1) - cLon) * mLon).toFloat(), ((a.getDouble(0) - cLat) * RealMap.M_PER_DEG_LAT).toFloat())
        fun line(a: org.json.JSONArray): List<Pt> = (0 until a.length()).map { pt(a.getJSONArray(it)) }
        val roads = ArrayList<MapRoad>()
        base.optJSONArray("roads")?.let { arr -> for (i in 0 until arr.length()) { val o = arr.optJSONObject(i) ?: continue; val p = o.optJSONArray("p") ?: continue; if (p.length() < 2) continue; roads.add(MapRoad(o.optDouble("w", 6.0).toFloat(), o.optInt("l", 4), line(p), o.optString("n").takeIf { it.isNotBlank() }, o.optString("r").takeIf { it.isNotBlank() }, o.optBoolean("b", false), o.optBoolean("t", false), o.optString("s").takeIf { it.isNotBlank() })) } }
        fun polys(key: String): List<List<Pt>> { val out = ArrayList<List<Pt>>(); base.optJSONArray(key)?.let { arr -> for (i in 0 until arr.length()) { val p = arr.optJSONArray(i) ?: continue; if (p.length() >= 3) out.add(line(p)) } }; return out }
        val radius = maxOf((maxLat - minLat) * RealMap.M_PER_DEG_LAT, (maxLon - minLon) * mLon).toFloat() / 2f + 1000f
        RealMap(cLat, cLon, radius, "© OpenStreetMap contributors (ODbL)", roads, polys("water"), polys("green"))
    }.getOrNull()

    /** Stream only placeLabels from the optional base section; no full JSONObject tree. */
    fun readPlaceLabels(pack: File): List<PlaceLabel> = runCatching {
        val out = ArrayList<PlaceLabel>()
        JsonReader(pack.reader(Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == "base") {
                    r.beginObject()
                    while (r.hasNext()) {
                        if (r.nextName() == "placeLabels") {
                            r.beginArray()
                            while (r.hasNext()) {
                                r.beginObject()
                                var id = ""; var name = ""; var kind = ""; var lat = Double.NaN; var lon = Double.NaN
                                while (r.hasNext()) when (r.nextName()) {
                                    "id" -> id = r.nextString(); "name" -> name = r.nextString(); "kind" -> kind = r.nextString()
                                    "lat" -> lat = r.nextDouble(); "lon" -> lon = r.nextDouble(); else -> r.skipValue()
                                }
                                r.endObject()
                                if (name.isNotBlank() && !lat.isNaN() && !lon.isNaN()) out += PlaceLabel(OsmObjectRef(OsmType.NODE, id.hashCode().toLong(), 0, id), kind.ifBlank { "place" }, name, GeoPoint(lat, lon))
                            }
                            r.endArray()
                        } else r.skipValue()
                    }
                    r.endObject()
                } else r.skipValue()
            }
            r.endObject()
        }
        out
    }.getOrDefault(emptyList())

    /** Stream the huge offline base JSON and keep only geometry near the requested viewport. */
    fun readBaseSlice(pack: File, lat: Double, lon: Double, radiusM: Int): RealMap? = runCatching {
        val cull = (radiusM + 2500).toDouble()
        val dLat = cull / RealMap.M_PER_DEG_LAT
        val dLon = cull / (RealMap.M_PER_DEG_LAT * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
        val latMin = lat - dLat; val latMax = lat + dLat; val lonMin = lon - dLon; val lonMax = lon + dLon
        val mLon = RealMap.M_PER_DEG_LAT * cos(Math.toRadians(lat))
        fun proj(la: Double, lo: Double) = Pt(((lo - lon) * mLon).toFloat(), ((la - lat) * RealMap.M_PER_DEG_LAT).toFloat())
        val roads = ArrayList<MapRoad>(); val water = ArrayList<List<Pt>>(); val green = ArrayList<List<Pt>>()
        val r = JsonReader(pack.reader(Charsets.UTF_8))
        try {
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() != "base") { r.skipValue(); continue }
                r.beginObject()
                while (r.hasNext()) {
                    val baseKey = r.nextName()
                    when (baseKey) {
                        "roads" -> {
                            r.beginArray()
                            while (r.hasNext()) {
                                r.beginObject()
                                var w = 6.0; var layer = 4; var name: String? = null; var ref: String? = null
                                var bridge = false; var tunnel = false; var surface: String? = null
                                val pts = ArrayList<Pt>()
                                while (r.hasNext()) when (r.nextName()) {
                                    "w" -> w = r.nextDouble(); "l" -> layer = r.nextInt()
                                    "n" -> name = r.nextString(); "r" -> ref = r.nextString()
                                    "b" -> bridge = r.nextBoolean(); "t" -> tunnel = r.nextBoolean(); "s" -> surface = r.nextString()
                                    "p" -> {
                                        r.beginArray()
                                        while (r.hasNext()) {
                                            r.beginArray(); val la = r.nextDouble(); val lo = r.nextDouble(); r.endArray()
                                            if (la in latMin..latMax && lo in lonMin..lonMax) pts += proj(la, lo)
                                        }
                                        r.endArray()
                                    }
                                    else -> r.skipValue()
                                }
                                r.endObject()
                                if (pts.size >= 2) roads += MapRoad(w.toFloat(), layer, pts, name, ref, bridge, tunnel, surface)
                            }
                            r.endArray()
                        }
                        "water", "green" -> {
                            val dst = if (baseKey == "water") water else green
                            r.beginArray()
                            while (r.hasNext()) {
                                r.beginArray()
                                val poly = ArrayList<Pt>()
                                while (r.hasNext()) {
                                    r.beginArray(); val la = r.nextDouble(); val lo = r.nextDouble(); r.endArray()
                                    poly += proj(la, lo)
                                }
                                r.endArray()
                                if (poly.size >= 3 && polyNear(poly, cull)) dst += poly
                            }
                            r.endArray()
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
            }
            r.endObject()
        } finally { r.close() }
        fun distKey(r: MapRoad): Float = r.pts.firstOrNull()?.let { it.x * it.x + it.y * it.y } ?: Float.MAX_VALUE
        val limitedRoads = if (roads.size > 2500) roads.sortedBy(::distKey).take(2500) else roads
        // 水绿面同样先按视口 bbox 裁剪、再按离视口中心的距离保留最近的，不能按文件顺序硬截 800。
        val waterKept = if (water.size > 800) water.sortedBy(::polyDist).take(800) else water
        val greenKept = if (green.size > 800) green.sortedBy(::polyDist).take(800) else green
        RealMap(lat, lon, radiusM.coerceAtLeast(4000).toFloat(), "© OpenStreetMap contributors (ODbL)", limitedRoads, waterKept, greenKept)
    }.getOrNull()

    private fun polyNear(poly: List<Pt>, cull: Double): Boolean {
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in poly) {
            if (p.x < minX) minX = p.x
            if (p.x > maxX) maxX = p.x
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        val c = cull.toFloat()
        return maxX >= -c && minX <= c && maxY >= -c && minY <= c
    }

    private fun polyDist(poly: List<Pt>): Float {
        var min = Float.MAX_VALUE
        for (p in poly) {
            val d = p.x * p.x + p.y * p.y
            if (d < min) min = d
        }
        return min
    }

}
