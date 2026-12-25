package com.local.bambi.map

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Fix(
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val bearing: Float?,
    val speedMps: Float?,
    val timeMs: Long,
)

/**
 * 定位。
 *
 * 地图是程序生成的，跟真实地理无关，但**定位是真实的**。
 * 所以需要一个"锚点"把两者对上：第一次定位到的位置就成为地图原点，
 * 之后每次定位都换算成"相对锚点向东/向北多少米"。
 * 这样地图上的距离是真实米数，任务落点也就有了真实意义。
 *
 * 锚点存盘，重启后地图不会跳。
 */
object LocationSource {

    private const val M_PER_DEG_LAT = 111_320.0
    /** 上一次缓存定位超过 15 分钟视为陈旧，不直接拿来初始化永久锚点。 */
    private const val MAX_LAST_KNOWN_AGE_MS = 15L * 60L * 1000L

    private var app: Context? = null
    private var listener: LocationListener? = null
    private var lm: LocationManager? = null

    private val _fix = MutableStateFlow<Fix?>(null)
    val fix: StateFlow<Fix?> = _fix.asStateFlow()

    private val _anchor = MutableStateFlow<Fix?>(null)
    val anchor: StateFlow<Fix?> = _anchor.asStateFlow()

    private val prefs get() = app?.getSharedPreferences("map", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        app = ctx.applicationContext
        // 必须用类型化的 getSystemService(Class)，getSystemService(String) 返回的是 Any!
        lm = app!!.getSystemService(LocationManager::class.java)
        _anchor.value = storedAnchor()
    }

    // ---------------- 权限 ----------------

    fun hasFine(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasCoarse(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun anyPermission(ctx: Context) = hasFine(ctx) || hasCoarse(ctx)

    fun gpsEnabled(): Boolean =
        lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) ?: false

    // ---------------- 开停 ----------------

    @Suppress("MissingPermission")
    fun start() {
        val ctx = app ?: return
        if (!anyPermission(ctx)) return
        if (listener != null) return

        val l = object : LocationListener {
            override fun onLocationChanged(loc: Location) = accept(loc)
            override fun onProviderEnabled(p: String) {}
            override fun onProviderDisabled(p: String) {}
            @Deprecated("老接口，但 API 26 上还得实现")
            override fun onStatusChanged(p: String?, status: Int, extras: Bundle?) {}
        }
        listener = l

        val mgr = lm ?: return
        runCatching {
            // 先拿一次较新的有效缓存，界面不用干等；忽略陈旧缓存，避免把旧城市位置锁死为锚点。
            val now = System.currentTimeMillis()
            val last = listOf(
                LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER
            ).mapNotNull { runCatching { mgr.getLastKnownLocation(it) }.getOrNull() }
                .filter { loc ->
                    isUsableLocation(loc) && (loc.time <= 0L || now - loc.time <= MAX_LAST_KNOWN_AGE_MS)
                }
                .maxByOrNull { it.time }
            last?.let { accept(it) }
        }
        runCatching {
            if (mgr.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                mgr.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1000L, 1f, l, Looper.getMainLooper()
                )
            }
            if (mgr.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                mgr.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 2000L, 3f, l, Looper.getMainLooper()
                )
            }
        }
        // 锚点还不知道就先不设，等第一个点来
        if (_anchor.value == null) {
            _fix.value?.let { setAnchor(it) }
        }
    }

    fun stop() {
        val l = listener ?: return
        runCatching { lm?.removeUpdates(l) }
        listener = null
    }

    private fun isUsableLocation(loc: Location): Boolean {
        if (!MapFetcher.isValidCoord(loc.latitude, loc.longitude)) return false
        if (loc.latitude == 0.0 && loc.longitude == 0.0 && (!loc.hasAccuracy() || loc.accuracy <= 0f)) {
            return false
        }
        return true
    }

    private fun accept(loc: Location) {
        if (!isUsableLocation(loc)) return
        val f = Fix(
            lat = loc.latitude,
            lon = loc.longitude,
            accuracyM = if (loc.hasAccuracy()) loc.accuracy else 0f,
            bearing = if (loc.hasBearing()) loc.bearing else null,
            speedMps = if (loc.hasSpeed()) loc.speed else null,
            timeMs = loc.time,
        )
        // 第一次拿到有效定位就当锚点，地图从此以它为原点
        if (_anchor.value == null) setAnchor(f)
        _fix.value = f
    }

    // ---------------- 锚点 ----------------

    private fun storedAnchor(): Fix? {
        val p = prefs ?: return null
        if (!p.contains("anchorLat")) return null
        val lat = Double.fromBits(p.getLong("anchorLat", 0L))
        val lon = Double.fromBits(p.getLong("anchorLon", 0L))
        if (!MapFetcher.isValidCoord(lat, lon)) return null
        return Fix(
            lat = lat,
            lon = lon,
            accuracyM = 0f, bearing = null, speedMps = null, timeMs = 0L,
        )
    }

    private fun setAnchor(f: Fix) {
        _anchor.value = f
        prefs?.edit()
            ?.putLong("anchorLat", f.lat.toBits())
            ?.putLong("anchorLon", f.lon.toBits())
            ?.apply()
    }

    /** 重新把当前位置设为地图原点 */
    fun resetAnchor() {
        _fix.value?.let { setAnchor(it) }
    }

    // ---------------- 换算 ----------------

    /** 当前定位相对锚点的（向东米, 向北米）。没有定位就返回 null。 */
    fun eastNorth(): Pt? {
        val a = _anchor.value ?: return null
        val f = _fix.value ?: return null
        val mLon = M_PER_DEG_LAT * kotlin.math.cos(Math.toRadians(a.lat))
        return Pt(
            ((f.lon - a.lon) * mLon).toFloat(),
            ((f.lat - a.lat) * M_PER_DEG_LAT).toFloat(),
        )
    }
}
