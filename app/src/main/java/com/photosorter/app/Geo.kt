package com.photosorter.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Place(val countryCode: String, val country: String, val city: String, val sub: String)

/** 사진의 GPS 읽기, 거리 계산, 지역 이름 (구글 주소 서비스) */
object Geo {
    private val placeCache = mutableMapOf<String, Place?>()

    fun canReadLocation(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** 사진·영상의 촬영 위치. 없으면 null */
    fun latLon(ctx: Context, path: String): Pair<Double, Double>? {
        val r = if (Gallery.isVideo(path)) videoLatLon(path) else photoLatLon(ctx, path)
        return r?.takeIf { !(it.first == 0.0 && it.second == 0.0) }
    }

    private fun photoLatLon(ctx: Context, path: String): Pair<Double, Double>? {
        // 안드로이드 10+ (특히 17) 은 원본 요청(setRequireOriginal) 없이는 위치를 지운다
        if (canReadLocation(ctx)) {
            try {
                val uri = Gallery.uriOf(ctx, path)
                if (uri != null) {
                    ctx.contentResolver.openInputStream(MediaStore.setRequireOriginal(uri))?.use { input ->
                        ExifInterface(input).latLong?.let { return it[0] to it[1] }
                    }
                }
            } catch (e: Exception) {
                // 파일 직접 읽기로
            }
        }
        return try {
            ExifInterface(path).latLong?.let { it[0] to it[1] }
        } catch (e: Exception) {
            null
        }
    }

    private val ISO6709 = Regex("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)")

    private fun videoLatLon(path: String): Pair<Double, Double>? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            val loc = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) ?: return null
            val m = ISO6709.find(loc) ?: return null
            m.groupValues[1].toDouble() to m.groupValues[2].toDouble()
        } catch (e: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun km(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /** 대표 좌표 1개만 보낸다 (사진은 보내지 않음) */
    suspend fun place(ctx: Context, lat: Double, lon: Double): Place? {
        val key = "%.3f,%.3f".format(Locale.US, lat, lon)
        placeCache[key]?.let { return it }
        if (!Geocoder.isPresent()) return null
        val g = Geocoder(ctx, Locale.KOREA)
        val addr: Address? = try {
            if (Build.VERSION.SDK_INT >= 33) {
                suspendCancellableCoroutine { cont ->
                    g.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) {
                            if (cont.isActive) cont.resume(addresses.firstOrNull())
                        }

                        override fun onError(errorMessage: String?) {
                            if (cont.isActive) cont.resume(null)
                        }
                    })
                }
            } else {
                @Suppress("DEPRECATION")
                g.getFromLocation(lat, lon, 1)?.firstOrNull()
            }
        } catch (e: Exception) {
            null
        }
        val p = addr?.let { toPlace(it) }
        placeCache[key] = p
        return p
    }

    private fun short(city: String) = city
        .replace("특별자치도", "").replace("특별자치시", "").replace("광역시", "").replace("특별시", "")
        .trim()

    private fun toPlace(a: Address): Place {
        val city = short(a.locality ?: a.subAdminArea ?: a.adminArea ?: "")
        val sub = listOfNotNull(a.thoroughfare, a.subLocality, a.featureName?.takeIf { f -> f.none { it.isDigit() } })
            .firstOrNull { it.isNotBlank() && it != city } ?: ""
        return Place(a.countryCode ?: "", a.countryName ?: "", city, sub)
    }

    /** 여행 이름: 국내 '제주 애월·성산' / 해외 '일본 오사카·교토' */
    fun label(places: List<Place>, level: String): String {
        if (places.isEmpty()) return ""
        val first = places.first()
        if (first.countryCode.isNotEmpty() && first.countryCode != "KR") {
            val cities = places.map { it.city }.filter { it.isNotBlank() }.distinct()
            return (first.country + " " + cities.joinToString("·")).trim()
        }
        return when (level) {
            "province", "city" -> places.map { it.city }.filter { it.isNotBlank() }.distinct().joinToString("·")
            else -> {
                val cities = places.map { it.city }.distinct()
                if (cities.size == 1) {
                    val subs = places.map { it.sub }.filter { it.isNotBlank() }.distinct()
                    (cities[0] + " " + subs.joinToString("·")).trim()
                } else {
                    places.joinToString("·") { (it.city + " " + it.sub).trim() }
                }
            }
        }
    }
}
