package com.photosorter.app

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 블로그용 사진 모으기
 * - 블로그 모드: 켜 둔 동안(기본 2시간) 찍은 사진·영상을 블로그 앨범에 '복사'
 * - 공유 메뉴: 갤러리에서 골라 '블로그로 복사'
 * - 복사본은 위치 정보(GPS)를 지운다. 원본은 추억 앨범에 그대로.
 */
object Blog {
    const val DEFAULT_HOURS = 2
    private lateinit var file: File
    private val lock = Any()

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "blog_windows.json")
    }

    // ---------- 블로그 모드 기간 기록 ----------
    private fun windows(): MutableList<Pair<Long, Long>> = synchronized(lock) {
        try {
            if (!file.exists()) return@synchronized mutableListOf()
            val a = JSONArray(file.readText())
            (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getLong("s") to o.getLong("e") } }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun save(list: List<Pair<Long, Long>>) = synchronized(lock) {
        val cut = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        val a = JSONArray()
        list.filter { it.second >= cut }.forEach { a.put(JSONObject().put("s", it.first).put("e", it.second)) }
        file.writeText(a.toString())
    }

    /** 지금 켜져 있으면 끝나는 시각, 아니면 0 */
    fun activeUntil(): Long {
        val now = System.currentTimeMillis()
        return windows().firstOrNull { now in it.first..it.second }?.second ?: 0L
    }

    fun isOn() = activeUntil() > 0L

    fun turnOn(hours: Int = DEFAULT_HOURS) {
        val now = System.currentTimeMillis()
        val list = windows().filter { now !in it.first..it.second }.toMutableList()
        list += now to now + hours * 3600_000L
        save(list)
    }

    fun turnOff() {
        val now = System.currentTimeMillis()
        save(windows().map { if (now in it.first..it.second) it.first to now else it })
    }

    fun inWindow(takenMs: Long): Boolean = windows().any { takenMs in it.first..it.second }

    // ---------- 복사 ----------
    private val EXIF_WRITABLE = setOf("jpg", "jpeg", "png", "webp")
    private val GPS_TAGS = listOf(
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_IMG_DIRECTION, ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_TRACK, ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE, ExifInterface.TAG_GPS_DEST_LONGITUDE,
    )

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        var i = 1
        while (f.exists()) {
            f = File(dir, name.substringBeforeLast('.') + "_$i." + name.substringAfterLast('.', "jpg"))
            i++
        }
        return f
    }

    /** 블로그 앨범에 위치 정보 없는 복사본을 만든다. 만든 경로를 돌려준다. 영상은 위치를 못 지워서 그대로 복사. */
    fun copy(ctx: Context, path: String, takenMs: Long = Actions.takenTime(ctx, path)): String? {
        val src = File(path)
        if (!src.exists()) return null
        val dir = Albums.dir(Target.BLOG, takenMs)
        if (!dir.exists() && !dir.mkdirs()) return null
        val ext = src.extension.lowercase()
        return try {
            val dest: File
            if (ext in EXIF_WRITABLE || Gallery.isVideo(path)) {
                dest = unique(dir, src.name)
                src.copyTo(dest)
                if (ext in EXIF_WRITABLE) {
                    val exif = ExifInterface(dest.absolutePath)
                    GPS_TAGS.forEach { exif.setAttribute(it, null) }
                    exif.saveAttributes()
                }
            } else {
                // HEIC 등 위치를 직접 못 지우는 형식은 JPEG 로 다시 저장 (위치 정보가 빠짐)
                val bmp = Classifier.loadBitmap(path, maxSide = 4000) ?: return null
                dest = unique(dir, src.nameWithoutExtension + ".jpg")
                try {
                    dest.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                } finally {
                    bmp.recycle()
                }
            }
            dest.setLastModified(src.lastModified())
            MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), null, null)
            Store.addIgnored(dest.absolutePath) // 복사본은 다시 분류하지 않음
            dest.absolutePath
        } catch (e: Exception) {
            null
        }
    }

    /** 이번 달 블로그 앨범 사진 수 */
    fun countThisMonth(): Int = Albums.dir(Target.BLOG, System.currentTimeMillis()).listFiles()?.count { it.isFile } ?: 0

    fun refreshTile(ctx: Context) {
        runCatching { TileService.requestListeningState(ctx, ComponentName(ctx, BlogTile::class.java)) }
    }
}

/** 빠른 설정 타일: 블로그 모드 켜기/끄기 (2시간 뒤 자동으로 꺼짐) */
class BlogTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        update()
    }

    override fun onClick() {
        super.onClick()
        if (Blog.isOn()) Blog.turnOff() else Blog.turnOn()
        update()
    }

    private fun update() {
        val t = qsTile ?: return
        val until = Blog.activeUntil()
        t.state = if (until > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "블로그 모드"
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            t.subtitle = if (until > 0) java.text.SimpleDateFormat("H:mm까지", java.util.Locale.KOREA).format(java.util.Date(until)) else "꺼짐"
        }
        t.updateTile()
    }
}
