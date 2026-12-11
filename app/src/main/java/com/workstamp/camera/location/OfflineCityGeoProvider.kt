package com.workstamp.camera.location

import android.content.Context
import com.workstamp.camera.model.AddressResult
import com.workstamp.camera.model.AddressSource
import com.workstamp.camera.model.CoordinateSystem
import com.workstamp.camera.utils.AddressFormatter
import com.workstamp.camera.utils.AppLogger
import com.workstamp.camera.utils.CoordinateConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.Reader

/**
 * 离线行政区划兜底提供者（基于内置 assets/city_geo.json）。
 * 当设备完全无网络或在线逆地理均不可用、但 GPS 已拿到真实经纬度时，
 * 按球面距离匹配最近的中国省/市/区县级行政中心（超过阈值 80km 则不强行匹配，避免误报）。
 */
class OfflineCityGeoProvider(
    private val streamProvider: () -> InputStream?,
) : OfflineGeocodingProvider {

    constructor(context: Context) : this(
        streamProvider = {
            try {
                context.applicationContext.assets.open(ASSET_NAME)
            } catch (_: Throwable) {
                null
            }
        },
    )

    private data class CityEntry(
        val province: String,
        val city: String,
        val area: String,
        val lat: Double,
        val lng: Double,
    )

    @Volatile
    private var entries: List<CityEntry>? = null

    override suspend fun reverseGeocode(
        latitude: Double,
        longitude: Double,
        coordinateSystem: CoordinateSystem,
    ): AddressResult = withContext(Dispatchers.Default) {
        val list = ensureLoaded()
        if (list.isEmpty()) {
            return@withContext AddressResult.failure("离线地理数据不可用", AddressSource.OFFLINE_CITY_GEO)
        }

        val wgs = CoordinateConverter.toWgs84(latitude, longitude, coordinateSystem)
        var best: CityEntry? = null
        var bestDist = Double.MAX_VALUE

        for (item in list) {
            // 粗筛：经纬度差大于 1.5 度（约 150km+）直接跳过，显著提速
            if (kotlin.math.abs(item.lat - wgs.latitude) > 1.5 ||
                kotlin.math.abs(item.lng - wgs.longitude) > 1.5
            ) {
                continue
            }
            val d = CoordinateConverter.distanceMeters(wgs.latitude, wgs.longitude, item.lat, item.lng)
            if (d < bestDist) {
                bestDist = d
                best = item
            }
        }

        if (best == null || bestDist > MAX_MATCH_DISTANCE_METERS) {
            return@withContext AddressResult.failure("离线数据未命中有效区划", AddressSource.OFFLINE_CITY_GEO)
        }

        val base = AddressResult(
            province = best.province,
            city = best.city,
            district = best.area,
            success = true,
            source = AddressSource.OFFLINE_CITY_GEO,
        )
        val display = AddressFormatter.formatForWatermark(base)
        if (display == AddressFormatter.FALLBACK_UNAVAILABLE) {
            AddressResult.failure("离线区划格式化为空", AddressSource.OFFLINE_CITY_GEO)
        } else {
            base.copy(formattedAddress = display)
        }
    }

    private fun ensureLoaded(): List<CityEntry> {
        entries?.let { return it }
        synchronized(this) {
            entries?.let { return it }
            val loaded = parseJsonStream()
            if (loaded.isNotEmpty()) {
                entries = loaded
            }
            return loaded
        }
    }

    override suspend fun prewarm() {
        withContext(Dispatchers.IO) { ensureLoaded() }
    }

    private fun parseJsonStream(): List<CityEntry> {
        val stream = streamProvider() ?: return emptyList()
        val startMs = System.currentTimeMillis()
        return try {
            val out = stream.bufferedReader(Charsets.UTF_8).use { parseFlatObjects(it) }
            AppLogger.i(TAG, "离线城市数据加载完成：${out.size}条，耗时${System.currentTimeMillis() - startMs}ms")
            out
        } catch (t: Throwable) {
            AppLogger.w(TAG, "离线城市数据 city_geo.json 解析失败", t)
            emptyList()
        }
    }

    /**
     * 单遍流式扫描扁平对象数组（值为字符串或数字），不整体读入字符串、不做正则回溯。
     * 未使用 android.util.JsonReader：其在 JVM 单测中为空实现桩，无法覆盖离线兜底链路。
     */
    private fun parseFlatObjects(reader: Reader): List<CityEntry> {
        val out = ArrayList<CityEntry>(3200)
        val fields = HashMap<String, String>(8)
        var c = reader.read()
        while (c != -1) {
            if (c == '{'.code) {
                fields.clear()
                if (readObjectFields(reader, fields)) {
                    val lat = fields["lat"]?.toDoubleOrNull()
                    val lng = fields["lng"]?.toDoubleOrNull()
                    if (lat != null && lng != null) {
                        out += CityEntry(
                            province = fields["province"].orEmpty().trim(),
                            city = fields["city"].orEmpty().trim(),
                            area = fields["area"].orEmpty().trim(),
                            lat = lat,
                            lng = lng,
                        )
                    }
                }
            }
            c = reader.read()
        }
        return out
    }

    /** 读取当前对象的键值直至 '}'，返回是否完整闭合。 */
    private fun readObjectFields(reader: Reader, fields: MutableMap<String, String>): Boolean {
        while (true) {
            var c = skipWhitespace(reader)
            when (c) {
                -1 -> return false
                '}'.code -> return true
                ','.code -> continue
                '"'.code -> Unit
                else -> return false
            }
            val key = readString(reader) ?: return false
            c = skipWhitespace(reader)
            if (c != ':'.code) return false
            c = skipWhitespace(reader)
            if (c == '"'.code) {
                fields[key] = readString(reader) ?: return false
            } else {
                val sb = StringBuilder()
                while (c != -1 && c != ','.code && c != '}'.code) {
                    sb.append(c.toChar())
                    c = reader.read()
                }
                fields[key] = sb.toString().trim()
                if (c == '}'.code) return true
                if (c == -1) return false
            }
        }
    }

    private fun skipWhitespace(reader: Reader): Int {
        var c = reader.read()
        while (c != -1 && c.toChar().isWhitespace()) c = reader.read()
        return c
    }

    private fun readString(reader: Reader): String? {
        val sb = StringBuilder()
        while (true) {
            val c = reader.read()
            when {
                c == -1 -> return null
                c == '"'.code -> return sb.toString()
                c == '\\'.code -> {
                    when (val e = reader.read()) {
                        -1 -> return null
                        'u'.code -> {
                            val hex = CharArray(4)
                            for (i in 0 until 4) {
                                val h = reader.read()
                                if (h == -1) return null
                                hex[i] = h.toChar()
                            }
                            String(hex).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                        }
                        'n'.code -> sb.append('\n')
                        't'.code -> sb.append('\t')
                        'r'.code -> sb.append('\r')
                        else -> sb.append(e.toChar())
                    }
                }
                else -> sb.append(c.toChar())
            }
        }
    }

    companion object {
        private const val TAG = "OfflineCityGeo"
        const val ASSET_NAME = "city_geo.json"
        const val MAX_MATCH_DISTANCE_METERS = 80_000.0
    }
}
