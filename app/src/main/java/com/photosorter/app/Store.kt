package com.photosorter.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/** 작은 JSON 파일 저장소. 데이터 양이 적어서(수천 건) DB 없이 충분하다. */
object Store {
    private lateinit var dir: File
    private val lock = Any()
    private const val DAY = 24L * 60 * 60 * 1000
    private const val KEEP_DAYS = 30

    fun init(ctx: Context) {
        dir = ctx.filesDir
    }

    private fun read(name: String): JSONArray = try {
        val f = File(dir, name)
        if (f.exists()) JSONArray(f.readText()) else JSONArray()
    } catch (e: Exception) {
        JSONArray()
    }

    private fun write(name: String, arr: JSONArray) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(File(dir, name))) {
            File(dir, name).writeText(arr.toString())
            tmp.delete()
        }
    }

    private fun <T> JSONArray.objs(f: (JSONObject) -> T): List<T> =
        (0 until length()).mapNotNull { i -> runCatching { f(getJSONObject(i)) }.getOrNull() }

    private fun <T> save(name: String, list: List<T>, f: (T) -> JSONObject) {
        val arr = JSONArray()
        list.forEach { arr.put(f(it)) }
        write(name, arr)
    }

    private fun cutoff() = System.currentTimeMillis() - KEEP_DAYS * DAY

    // ---------- 이동 기록 ----------
    private fun recToJson(r: MoveRecord) = JSONObject()
        .put("id", r.id).put("src", r.src).put("dest", r.dest)
        .put("target", r.target).put("time", r.time).put("auto", r.auto)

    private fun jsonToRec(o: JSONObject) = MoveRecord(
        o.getString("id"), o.getString("src"), o.getString("dest"),
        o.getString("target"), o.getLong("time"), o.getBoolean("auto"),
    )

    fun history(): List<MoveRecord> = synchronized(lock) {
        val c = cutoff()
        read("history.json").objs(this::jsonToRec).filter { it.time >= c }
    }

    private fun saveHistory(list: List<MoveRecord>) = save("history.json", list, this::recToJson)

    fun addHistory(r: MoveRecord) = synchronized(lock) { saveHistory(history() + r) }

    fun removeHistory(id: String) = synchronized(lock) { saveHistory(history().filter { it.id != id }) }

    fun updateHistory(r: MoveRecord) = synchronized(lock) {
        saveHistory(history().map { if (it.id == r.id) r else it })
    }

    // ---------- 검토함 ----------
    fun review(): List<ReviewItem> = synchronized(lock) {
        read("review.json").objs {
            ReviewItem(it.getString("path"), it.optString("leaning", ""), it.optBoolean("receipt"), it.getLong("time"))
        }
    }

    private fun saveReview(list: List<ReviewItem>) = save("review.json", list) {
        JSONObject().put("path", it.path).put("leaning", it.leaning)
            .put("receipt", it.receipt).put("time", it.time)
    }

    fun addReview(item: ReviewItem) = synchronized(lock) {
        saveReview(review().filter { it.path != item.path } + item)
    }

    fun removeReview(path: String) = synchronized(lock) { saveReview(review().filter { it.path != path }) }

    // ---------- 미리보기 대기 ----------
    fun pending(): List<PendingItem> = synchronized(lock) {
        read("pending.json").objs { PendingItem(it.getString("path"), it.getString("target"), it.getLong("time")) }
    }

    fun addPending(item: PendingItem) = synchronized(lock) {
        val list = pending().filter { it.path != item.path } + item
        save("pending.json", list) {
            JSONObject().put("path", it.path).put("target", it.target).put("time", it.time)
        }
    }

    fun clearPending() = synchronized(lock) { write("pending.json", JSONArray()) }

    // ---------- 다시 처리하지 않을 경로 ----------
    fun ignored(): Set<String> = synchronized(lock) {
        val arr = read("ignore.json")
        (0 until arr.length()).map { arr.getString(it) }.toSet()
    }

    fun addIgnored(path: String) = synchronized(lock) {
        val list = (ignored().toList() + path).distinct().takeLast(3000)
        write("ignore.json", JSONArray(list))
    }

    // ---------- 수정 통계 ----------
    fun corrections(): List<Correction> = synchronized(lock) {
        val c = cutoff()
        read("corrections.json").objs {
            Correction(it.getString("from"), it.getString("to"), it.getBoolean("auto"), it.getLong("time"))
        }.filter { it.time >= c }
    }

    fun addCorrection(x: Correction) = synchronized(lock) {
        save("corrections.json", corrections() + x) {
            JSONObject().put("from", it.from).put("to", it.to).put("auto", it.auto).put("time", it.time)
        }
    }

    // ---------- 오늘 통계 ----------
    data class Today(val person: Int, val doc: Int, val review: Int, val medical: Int = 0)

    fun today(): Today {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        val h = history().filter { it.time >= start }
        return Today(
            person = h.count { it.target == Target.PERSON.name },
            doc = h.count { it.target != Target.PERSON.name },
            review = review().size,
            medical = h.count { it.target == Target.MEDICAL.name },
        )
    }

    // ---------- 예전 사진 훑기 (의료서류 후보) ----------
    data class Found(val path: String, val score: Int, val taken: Long)

    fun found(): List<Found> = synchronized(lock) {
        read("bf_found.json").objs { Found(it.getString("path"), it.getInt("score"), it.getLong("taken")) }
    }

    fun addFound(items: List<Found>) = synchronized(lock) {
        val old = found().associateBy { it.path }.toMutableMap()
        items.forEach { old[it.path] = it }
        save("bf_found.json", old.values.sortedByDescending { it.taken }) {
            JSONObject().put("path", it.path).put("score", it.score).put("taken", it.taken)
        }
    }

    fun removeFound(paths: Set<String>) = synchronized(lock) {
        save("bf_found.json", found().filter { it.path !in paths }) {
            JSONObject().put("path", it.path).put("score", it.score).put("taken", it.taken)
        }
    }

    fun scanned(): MutableSet<String> = synchronized(lock) {
        val arr = read("bf_scanned.json")
        (0 until arr.length()).map { arr.getString(it) }.toMutableSet()
    }

    fun saveScanned(set: Set<String>) = synchronized(lock) { write("bf_scanned.json", JSONArray(set.toList())) }

    fun resetBackfill() = synchronized(lock) {
        write("bf_scanned.json", JSONArray())
        write("bf_found.json", JSONArray())
    }
}
