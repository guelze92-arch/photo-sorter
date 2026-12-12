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

    fun addHistoryBatch(list: List<MoveRecord>) = synchronized(lock) {
        if (list.isNotEmpty()) saveHistory(history() + list)
    }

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
    /** person=추억-인물, daily=다른 추억, doc=보관 전체(의료 포함), medical=의료서류 */
    data class Today(val person: Int, val doc: Int, val review: Int, val medical: Int = 0, val daily: Int = 0)

    fun today(): Today {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        val h = history().filter { it.time >= start }
        return Today(
            person = h.count { it.target == Target.PERSON.name },
            doc = h.count { Target.from(it.target)?.archive == true },
            review = review().size,
            medical = h.count { it.target == Target.MEDICAL.name },
            daily = h.count { val t = Target.from(it.target); t != null && !t.archive && t != Target.PERSON },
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

    // ---------- 서류 글자 색인 (앱 안 검색) / 베스트 점수 ----------
    // 경로가 바뀌면 remap 으로 따라간다. 메모리에 두고 파일에 저장한다.
    private var ocrCache: MutableMap<String, String>? = null
    private var bestCache: MutableMap<String, BestShot>? = null
    @Volatile var deferWrites = false
    private var dirty = false

    private fun ocrMap(): MutableMap<String, String> {
        ocrCache?.let { return it }
        val m = mutableMapOf<String, String>()
        read("ocr.json").objs { m[it.getString("p")] = it.getString("t") }
        ocrCache = m
        return m
    }

    private fun bestMap(): MutableMap<String, BestShot> {
        bestCache?.let { return it }
        val m = mutableMapOf<String, BestShot>()
        read("best.json").objs {
            val b = BestShot(it.getString("p"), it.getDouble("s").toFloat(), it.getLong("t"))
            m[b.path] = b
        }
        bestCache = m
        return m
    }

    private fun persist() {
        if (deferWrites) { dirty = true; return }
        ocrCache?.let { m ->
            save("ocr.json", m.entries.toList()) { JSONObject().put("p", it.key).put("t", it.value) }
        }
        bestCache?.let { m ->
            val cut = System.currentTimeMillis() - 60 * DAY
            m.values.removeAll { it.taken < cut }
            save("best.json", m.values.toList()) { JSONObject().put("p", it.path).put("s", it.score.toDouble()).put("t", it.taken) }
        }
        dirty = false
    }

    fun flush() = synchronized(lock) { if (dirty) { val d = deferWrites; deferWrites = false; persist(); deferWrites = d } }

    fun putOcr(path: String, text: String) = synchronized(lock) {
        if (text.isBlank()) return@synchronized
        ocrMap()[path] = text
        persist()
    }

    fun ocrAll(): Map<String, String> = synchronized(lock) { ocrMap().toMap() }

    fun putBest(b: BestShot) = synchronized(lock) {
        bestMap()[b.path] = b
        persist()
    }

    fun bestAll(): List<BestShot> = synchronized(lock) { bestMap().values.toList() }

    /** 파일이 옮겨졌을 때 색인 경로를 바꾼다. */
    fun remap(old: String, new: String) = synchronized(lock) {
        var changed = false
        ocrMap().remove(old)?.let { ocrMap()[new] = it; changed = true }
        bestMap().remove(old)?.let { bestMap()[new] = it.copy(path = new); changed = true }
        if (changed) persist()
    }

    // ---------- 내 분류 규칙 ----------
    fun rules(): List<Rule> = synchronized(lock) {
        read("rules.json").objs { Rule(it.getString("k"), it.getString("t")) }
    }

    fun saveRules(list: List<Rule>) = synchronized(lock) {
        save("rules.json", list) { JSONObject().put("k", it.keyword).put("t", it.target) }
    }

    // ---------- 새로 생긴 앨범 (백업 켜기 안내) ----------
    fun newFolders(): List<String> = synchronized(lock) {
        val arr = read("new_folders.json")
        (0 until arr.length()).map { arr.getString(it) }
    }

    fun addNewFolder(name: String) = synchronized(lock) {
        val list = newFolders()
        if (name !in list) write("new_folders.json", JSONArray(list + name))
    }

    fun clearNewFolders() = synchronized(lock) { write("new_folders.json", JSONArray()) }
}
