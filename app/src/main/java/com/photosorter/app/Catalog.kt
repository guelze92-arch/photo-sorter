package com.photosorter.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 앱이 아는 모든 사진의 목록.
 * cat   : 분류(Target 이름), "" = 아직 분류 안 됨(카메라에 그대로)
 * event : 속한 사건 id, "" = 없음
 * orig  : 앱이 처음 옮기기 전 경로 (사건 해제 시 돌아갈 곳)
 * held  : 집 밖에서 찍어 귀가 후 정리 대기 중
 */
data class Entry(
    val path: String,
    val cat: String,
    val taken: Long,
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    val event: String = "",
    val orig: String = "",
    val held: Boolean = false,
) {
    val hasGps get() = !lat.isNaN() && !lon.isNaN()
}

/** 사건(여행·기념일·행사). status: active / suggested */
data class EventRec(
    val id: String,
    val type: String,
    val name: String,
    val start: Long,
    val end: Long,
    val count: Int,
    val status: String = "active",
)

object Catalog {
    private lateinit var dir: File
    private val lock = Any()
    private var map: MutableMap<String, Entry>? = null
    @Volatile var defer = false
    private var dirty = false

    fun init(ctx: Context) {
        dir = ctx.filesDir
    }

    private fun m(): MutableMap<String, Entry> {
        map?.let { return it }
        val out = mutableMapOf<String, Entry>()
        try {
            val f = File(dir, "catalog.json")
            if (f.exists()) {
                val a = JSONArray(f.readText())
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val e = Entry(
                        o.getString("p"), o.optString("c", ""), o.optLong("t"),
                        o.optDouble("la", Double.NaN), o.optDouble("lo", Double.NaN),
                        o.optString("e", ""), o.optString("o", ""), o.optBoolean("h", false),
                    )
                    out[e.path] = e
                }
            }
        } catch (e: Exception) {
            // 손상 시 빈 목록에서 다시 쌓음
        }
        map = out
        return out
    }

    private fun persist() {
        if (defer) { dirty = true; return }
        val a = JSONArray()
        m().values.forEach { e ->
            val o = JSONObject().put("p", e.path).put("c", e.cat).put("t", e.taken)
            if (e.hasGps) o.put("la", e.lat).put("lo", e.lon)
            if (e.event.isNotEmpty()) o.put("e", e.event)
            if (e.orig.isNotEmpty()) o.put("o", e.orig)
            if (e.held) o.put("h", true)
            a.put(o)
        }
        val tmp = File(dir, "catalog.json.tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(File(dir, "catalog.json"))) {
            File(dir, "catalog.json").writeText(a.toString()); tmp.delete()
        }
        dirty = false
    }

    fun flush() = synchronized(lock) {
        if (dirty) { val d = defer; defer = false; persist(); defer = d }
    }

    fun get(path: String): Entry? = synchronized(lock) { m()[path] }
    fun all(): List<Entry> = synchronized(lock) { m().values.toList() }

    fun put(e: Entry) = synchronized(lock) { m()[e.path] = e; persist() }

    fun remove(path: String) = synchronized(lock) { if (m().remove(path) != null) persist() }

    /** 파일이 옮겨지면 목록도 따라간다 */
    fun remap(old: String, new: String) = synchronized(lock) {
        val e = m().remove(old) ?: return@synchronized
        m()[new] = e.copy(path = new, orig = e.orig.ifEmpty { if (isSource(old)) old else "" })
        persist()
    }

    private fun isSource(p: String) = p.contains("/DCIM/") || p.contains("/Download/") || p.contains("KakaoTalk")

    // ---------- 사건 ----------
    fun events(): List<EventRec> = synchronized(lock) {
        try {
            val f = File(dir, "events.json")
            if (!f.exists()) return@synchronized emptyList()
            val a = JSONArray(f.readText())
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                EventRec(
                    o.getString("id"), o.getString("type"), o.getString("name"), o.getLong("start"),
                    o.getLong("end"), o.getInt("count"), o.optString("status", "active"),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveEvents(list: List<EventRec>) = synchronized(lock) {
        val a = JSONArray()
        list.forEach {
            a.put(
                JSONObject().put("id", it.id).put("type", it.type).put("name", it.name).put("start", it.start)
                    .put("end", it.end).put("count", it.count).put("status", it.status),
            )
        }
        File(dir, "events.json").writeText(a.toString())
    }

    fun upsertEvent(e: EventRec) = saveEvents(events().filter { it.id != e.id } + e)
}
