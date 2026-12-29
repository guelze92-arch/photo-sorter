package com.photosorter.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * 사진·동영상 한 장의 하이라이트 점수 재료 (모두 폰 안에서 계산).
 * q: 품질 0~1 (선명도·노출, 동영상은 길이 보정), people: 사람 0~1, hash: 비슷한 장면 묶기용 64비트 지각 해시
 * frameMs: 동영상에서 가장 선명했던 장면 위치 (위젯 썸네일용)
 */
data class HScore(
    val path: String,
    val taken: Long,
    val video: Boolean,
    val q: Float,
    val people: Float,
    val faces: Int,
    val hash: Long,
    val fav: Boolean,
    val frameMs: Long = 0L,
    val durMs: Long = 0L,
)

/** 후보 한 장: 점수와 그 묶음(비슷한 컷) 장수 */
data class HCand(val s: HScore, val total: Float, val similar: Int)

/**
 * 하이라이트
 * - 1차: 앱이 점수(품질 30 + 사람 30 + 의미 25 + 드문 순간 15)로 후보 20장을 고른다.
 * - 2차: 사람이 그중 10장을 확정한다. 월 하이라이트(yyyy-MM)와 연 하이라이트(yyyy).
 * - 파일은 복사하지 않고 목록만 저장한다.
 */
object Highlights {
    private lateinit var dir: File
    private val lock = Any()
    private val cache = mutableMapOf<String, MutableMap<String, HScore>>()
    private val scoring = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _progress = MutableStateFlow("")
    val progress: StateFlow<String> = _progress
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    const val PICK = 10
    const val CANDIDATES = 20

    private val MEMORY = setOf(
        Target.PERSON, Target.DAILY, Target.FOOD, Target.SCENERY, Target.PET,
        Target.TRIP, Target.ANNIV, Target.EVENT,
    ).map { it.name }.toSet()

    fun init(ctx: Context) {
        dir = File(ctx.filesDir, "highlights").apply { mkdirs() }
    }

    fun dirFile(): File = dir

    fun monthKey(ms: Long): String = SimpleDateFormat("yyyy-MM", Locale.KOREA).format(Date(ms))

    // ---------- 저장 ----------
    private fun readArr(name: String): JSONArray = try {
        val f = File(dir, name)
        if (f.exists()) JSONArray(f.readText()) else JSONArray()
    } catch (e: Exception) {
        JSONArray()
    }

    private fun readObj(name: String): JSONObject = try {
        val f = File(dir, name)
        if (f.exists()) JSONObject(f.readText()) else JSONObject()
    } catch (e: Exception) {
        JSONObject()
    }

    private fun writeText(name: String, text: String) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(File(dir, name))) {
            File(dir, name).writeText(text)
            tmp.delete()
        }
    }

    private fun monthMap(month: String): MutableMap<String, HScore> = cache.getOrPut(month) {
        val arr = readArr("s-$month.json")
        val m = mutableMapOf<String, HScore>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            runCatching {
                val s = HScore(
                    o.getString("p"), o.getLong("t"), o.optBoolean("v"),
                    o.optDouble("q", 0.0).toFloat(), o.optDouble("h", 0.0).toFloat(), o.optInt("f"),
                    o.optLong("x"), o.optBoolean("fav"), o.optLong("fm"), o.optLong("d"),
                )
                m[s.path] = s
            }
        }
        m
    }

    private fun saveMonth(month: String) {
        val m = cache[month] ?: return
        val arr = JSONArray()
        m.values.forEach {
            arr.put(
                JSONObject().put("p", it.path).put("t", it.taken).put("v", it.video)
                    .put("q", it.q.toDouble()).put("h", it.people.toDouble()).put("f", it.faces)
                    .put("x", it.hash).put("fav", it.fav).put("fm", it.frameMs).put("d", it.durMs),
            )
        }
        writeText("s-$month.json", arr.toString())
    }

    fun scores(month: String): List<HScore> = synchronized(lock) { monthMap(month).values.toList() }

    private fun put(list: List<HScore>) = synchronized(lock) {
        list.groupBy { monthKey(it.taken) }.forEach { (mk, items) ->
            val m = monthMap(mk)
            items.forEach { m[it.path] = it }
            saveMonth(mk)
        }
    }

    /** 점수가 있는 달 목록 (최근 것부터) */
    fun months(): List<String> = synchronized(lock) {
        (dir.listFiles()?.mapNotNull { f -> Regex("s-(\\d{4}-\\d{2})\\.json").matchEntire(f.name)?.groupValues?.get(1) } ?: emptyList())
            .sortedDescending()
    }

    fun picks(key: String): List<String> = synchronized(lock) {
        val a = readObj("picks.json").optJSONArray(key) ?: return@synchronized emptyList()
        (0 until a.length()).map { a.getString(it) }
    }

    fun allPicks(): Map<String, List<String>> = synchronized(lock) {
        val o = readObj("picks.json")
        o.keys().asSequence().associateWith { k ->
            val a = o.getJSONArray(k)
            (0 until a.length()).map { a.getString(it) }
        }
    }

    fun confirm(key: String, paths: List<String>) = synchronized(lock) {
        val o = readObj("picks.json")
        o.put(key, JSONArray(paths))
        writeText("picks.json", o.toString())
    }

    /** 파일을 옮기면 점수·확정 목록의 경로도 따라간다 */
    fun remap(old: String, new: String) = synchronized(lock) {
        if (!::dir.isInitialized) return@synchronized
        for ((mk, m) in cache) {
            val s = m.remove(old) ?: continue
            m[new] = s.copy(path = new)
            saveMonth(mk)
        }
        // 캐시에 없는 달도 확인
        months().filter { it !in cache }.forEach { mk ->
            val m = monthMap(mk)
            val s = m.remove(old)
            if (s != null) { m[new] = s.copy(path = new); saveMonth(mk) }
        }
        val o = readObj("picks.json")
        var changed = false
        o.keys().asSequence().toList().forEach { k ->
            val a = o.getJSONArray(k)
            val list = (0 until a.length()).map { a.getString(it) }
            if (old in list) {
                o.put(k, JSONArray(list.map { if (it == old) new else it }))
                changed = true
            }
        }
        if (changed) writeText("picks.json", o.toString())
    }

    // ---------- 하루 1장 보기 기록 ----------
    fun shownDays(): Map<String, Long> = synchronized(lock) {
        val o = readObj("shown.json")
        o.keys().asSequence().associateWith { o.getLong(it) }
    }

    fun markShown(path: String, day: Long) = synchronized(lock) {
        val o = readObj("shown.json")
        o.put(path, day)
        writeText("shown.json", o.toString())
    }

    // ---------- 점수 매기기 ----------
    /** 점수를 매길 대상: 앱이 아는 추억 사진·영상 중 점수가 없는 것 (최근 것부터) */
    fun todo(): List<Entry> {
        val have = synchronized(lock) { months().flatMap { monthMap(it).keys }.toSet() }
        return Catalog.all()
            .filter { it.cat in MEMORY && it.path !in have }
            .sortedByDescending { it.taken }
    }

    fun eligibleCount(): Int = Catalog.all().count { it.cat in MEMORY }

    fun scoredCount(): Int = synchronized(lock) { months().sumOf { monthMap(it).size } }

    /** 화면의 '지금 점수 매기기' 버튼: 앱을 켜둔 동안 이어서 한다 */
    fun startScoring(ctx: Context) {
        if (_running.value) return
        scope.launch { scoreMissing(ctx.applicationContext, Int.MAX_VALUE) }
    }

    /** limit 장까지 점수를 매긴다. 중간에 멈춰도 저장된 만큼은 남는다. */
    suspend fun scoreMissing(ctx: Context, limit: Int): Int = scoring.withLock {
        _running.value = true
        var n = 0
        try {
            val list = todo().filter { File(it.path).exists() }.take(limit)
            if (list.isEmpty()) {
                _progress.value = "점수 매길 사진이 없어요"
                return@withLock 0
            }
            val favs = favorites(ctx)
            val buf = mutableListOf<HScore>()
            Scorer().use { sc ->
                list.forEachIndexed { i, e ->
                    if (i % 5 == 0) _progress.value = "점수 매기는 중 ${i + 1} / ${list.size}"
                    val s = runCatching { sc.score(e.path, e.taken, e.path in favs) }.getOrNull()
                    if (s != null) { buf += s; n++ }
                    if (buf.size >= 50) { put(buf.toList()); buf.clear() }
                }
            }
            if (buf.isNotEmpty()) put(buf)
            _progress.value = "${n}장 점수 매김"
        } finally {
            _running.value = false
        }
        n
    }

    /** 갤러리 하트(즐겨찾기) 표시된 사진·영상 경로 */
    @Suppress("DEPRECATION")
    private fun favorites(ctx: Context): Set<String> {
        val out = mutableSetOf<String>()
        listOf(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
        ).forEach { uri ->
            runCatching {
                ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), "${MediaStore.MediaColumns.IS_FAVORITE}=1", null, null)
                    ?.use { c -> while (c.moveToNext()) c.getString(0)?.let { out += it } }
            }
        }
        return out
    }

    // ---------- 후보 고르기 ----------
    private fun dayIdx(ms: Long) = Albums.dayIndex(ms)

    /** 의미 점수 0~25: 사건 앨범 10, 기념일 10, 즐겨찾기 5 */
    private fun meaning(s: HScore, entry: Entry?): Float {
        var m = 0f
        val cat = Target.from(entry?.cat)
        if (cat?.isEvent == true || (entry?.event ?: "").isNotEmpty()) m += 10f
        if (runCatching { Albums.annivFor(s.taken) }.getOrNull() != null) m += 10f
        if (s.fav) m += 5f
        return m
    }

    private fun base(s: HScore, entry: Entry?, perDay: Map<Long, Int>): Float {
        val dayCount = perDay[dayIdx(s.taken)] ?: 1
        val rarity = 15f * (1f - (minOf(dayCount, 40) - 1) / 39f)
        return s.q * 30f + s.people * 30f + meaning(s, entry) + rarity
    }

    private fun similar(a: HScore, b: HScore): Boolean =
        abs(a.taken - b.taken) <= 30_000 && java.lang.Long.bitCount(a.hash xor b.hash) <= 12

    /** 비슷한 컷을 묶어 묶음마다 1등만 남긴다 */
    private fun dedupe(list: List<Pair<HScore, Float>>): List<HCand> {
        val sorted = list.sortedBy { it.first.taken }
        val groups = mutableListOf<MutableList<Pair<HScore, Float>>>()
        for (x in sorted) {
            val g = groups.lastOrNull()
            if (g != null && g.any { similar(it.first, x.first) }) g += x else groups += mutableListOf(x)
        }
        return groups.map { g -> val best = g.maxBy { it.second }; HCand(best.first, best.second, g.size) }
    }

    /** 고르게 뽑기: 하루 최대 2장, 한 사건 최대 3장, 이미 뽑은 것과 너무 비슷하면 건너뜀 */
    private fun spread(cands: List<HCand>, n: Int): List<HCand> {
        val byDay = mutableMapOf<Long, Int>()
        val byEvent = mutableMapOf<String, Int>()
        val out = mutableListOf<HCand>()
        val catalog = cands.associate { it.s.path to Catalog.get(it.s.path) }
        for (c in cands.sortedByDescending { it.total }) {
            if (out.size >= n) break
            val d = dayIdx(c.s.taken)
            val ev = catalog[c.s.path]?.event ?: ""
            if ((byDay[d] ?: 0) >= 2) continue
            if (ev.isNotEmpty() && (byEvent[ev] ?: 0) >= 3) continue
            if (out.any { java.lang.Long.bitCount(it.s.hash xor c.s.hash) <= 8 }) continue
            out += c
            byDay[d] = (byDay[d] ?: 0) + 1
            if (ev.isNotEmpty()) byEvent[ev] = (byEvent[ev] ?: 0) + 1
        }
        // 조건이 빡빡해 모자라면 남은 것 중 점수 순으로 채운다
        if (out.size < n) {
            cands.sortedByDescending { it.total }.filter { c -> out.none { it.s.path == c.s.path } }
                .take(n - out.size).forEach { out += it }
        }
        return out.sortedByDescending { it.total }
    }

    /** 월 후보 (점수 순). 파일이 없어진 것은 뺀다. */
    fun monthCandidates(month: String, n: Int = CANDIDATES): List<HCand> {
        val list = scores(month).filter { File(it.path).exists() }
        if (list.isEmpty()) return emptyList()
        val perDay = list.groupingBy { dayIdx(it.taken) }.eachCount()
        val scored = list.map { it to base(it, Catalog.get(it.path), perDay) }
        return spread(dedupe(scored), n)
    }

    /** 연 후보: 그해 확정한 월 하이라이트(없는 달은 월 후보 상위 5장) 중에서 */
    fun yearCandidates(year: String, n: Int = CANDIDATES): List<HCand> {
        val months = months().filter { it.startsWith("$year-") }
        val pool = mutableListOf<HCand>()
        for (mk in months) {
            val cands = monthCandidates(mk, CANDIDATES)
            val chosen = picks(mk)
            pool += if (chosen.isNotEmpty()) cands.filter { it.s.path in chosen } +
                scores(mk).filter { s -> s.path in chosen && cands.none { it.s.path == s.path } && File(s.path).exists() }
                    .map { HCand(it, it.q * 30f + it.people * 30f, 1) }
            else cands.take(5)
        }
        // 한 달에 몰리지 않게: 한 달 최대 3장
        val perMonth = mutableMapOf<String, Int>()
        val out = mutableListOf<HCand>()
        for (c in pool.sortedByDescending { it.total }) {
            if (out.size >= n) break
            val mk = monthKey(c.s.taken)
            if ((perMonth[mk] ?: 0) >= 3) continue
            out += c
            perMonth[mk] = (perMonth[mk] ?: 0) + 1
        }
        if (out.size < n) pool.sortedByDescending { it.total }.filter { c -> out.none { it.s.path == c.s.path } }
            .take(n - out.size).forEach { out += it }
        return out
    }

    fun years(): List<String> = months().map { it.take(4) }.distinct()

    /** 지난달 후보가 준비됐는데 아직 안 골랐으면 한 번 알린다 */
    fun maybeNotifyMonth(ctx: Context) {
        val cal = Calendar.getInstance().apply { add(Calendar.MONTH, -1) }
        val mk = monthKey(cal.timeInMillis)
        if (Prefs.highlightNotified == mk) return
        if (picks(mk).isNotEmpty()) return
        val n = Pick.items(mk).size
        if (n < PICK) return
        Prefs.highlightNotified = mk
        val label = "${cal.get(Calendar.MONTH) + 1}월"
        Notifier.open(ctx, "$label 하이라이트를 골라볼까요?", "${n}장을 훑어보고 마음에 드는 사진에 하트를 눌러주세요", "HIGHLIGHT")
    }

    // ---------- 점수 계산기 ----------
    class Scorer : AutoCloseable {
        private val faces = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .setMinFaceSize(0.05f)
                .build(),
        )

        suspend fun score(path: String, taken: Long, fav: Boolean): HScore? {
            return if (Gallery.isVideo(path)) scoreVideo(path, taken, fav) else scorePhoto(path, taken, fav)
        }

        private suspend fun scorePhoto(path: String, taken: Long, fav: Boolean): HScore? {
            val bmp = Classifier.loadBitmap(path, maxSide = 960) ?: return null
            return try {
                val q = quality(bmp)
                val (people, n) = people(bmp)
                HScore(path, taken, false, q, people, n, dHash(bmp), fav)
            } finally {
                bmp.recycle()
            }
        }

        private suspend fun scoreVideo(path: String, taken: Long, fav: Boolean): HScore? {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(path)
                val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
                if (dur <= 0) return null
                var bestQ = -1f
                var bestMs = 0L
                var best: Bitmap? = null
                for (frac in listOf(0.25, 0.5, 0.75)) {
                    val ms = (dur * frac).toLong()
                    val raw = mmr.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 960) ?: continue
                    val bmp = if (raw.config == Bitmap.Config.ARGB_8888) raw else (raw.copy(Bitmap.Config.ARGB_8888, false) ?: raw)
                    if (bmp !== raw) raw.recycle()
                    val q = quality(bmp)
                    if (q > bestQ) {
                        best?.recycle()
                        best = bmp; bestQ = q; bestMs = ms
                    } else {
                        bmp.recycle()
                    }
                }
                val frame = best ?: return null
                return try {
                    // 너무 짧거나 너무 긴 영상은 조금 깎는다 (3초~1분이 보기 좋음)
                    val sec = dur / 1000.0
                    val lenFactor = when {
                        sec < 2 -> 0.6f
                        sec <= 60 -> 1f
                        sec <= 180 -> 0.85f
                        else -> 0.7f
                    }
                    val (people, n) = people(frame)
                    HScore(path, taken, true, bestQ * lenFactor, people, n, dHash(frame), fav, bestMs, dur)
                } finally {
                    frame.recycle()
                }
            } catch (e: Exception) {
                return null
            } finally {
                runCatching { mmr.release() }
            }
        }

        /** 사람 점수: 얼굴이 있으면 0.35 + 웃음 0.35 + 눈뜸 0.15 + 여럿 0.15 */
        private suspend fun people(bmp: Bitmap): Pair<Float, Int> {
            val list = runCatching { faces.process(InputImage.fromBitmap(bmp, 0)).await() }.getOrDefault(emptyList())
            if (list.isEmpty()) return 0f to 0
            val smile = list.mapNotNull { it.smilingProbability }.average().let { if (it.isNaN()) 0.3 else it }
            val eyes = list.flatMap { listOfNotNull(it.leftEyeOpenProbability, it.rightEyeOpenProbability) }.average()
                .let { if (it.isNaN()) 0.5 else it }
            val group = if (list.size >= 2) 0.15 else 0.0
            return (0.35 + 0.35 * smile + 0.15 * eyes + group).toFloat().coerceIn(0f, 1f) to list.size
        }

        override fun close() {
            faces.close()
        }
    }

    /** 품질 0~1: 선명도 65% + 노출 35% */
    fun quality(bmp: Bitmap): Float {
        val sharp = Classifier.sharpness(bmp)
        val w = 64
        val h = (bmp.height * w / bmp.width.toFloat()).toInt().coerceAtLeast(8)
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bmp) small.recycle()
        var sum = 0.0
        var clip = 0
        for (c in px) {
            val y = 0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
            sum += y
            if (y < 12 || y > 245) clip++
        }
        val mean = sum / px.size
        val exposure = (1.0 - abs(mean - 125.0) / 125.0).coerceIn(0.0, 1.0) * (1.0 - clip.toDouble() / px.size)
        return (0.65 * sharp + 0.35 * exposure).toFloat().coerceIn(0f, 1f)
    }

    /** 9x8 흑백으로 줄여 옆 칸 밝기 비교 → 64비트 */
    fun dHash(bmp: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(bmp, 9, 8, true)
        val px = IntArray(72)
        small.getPixels(px, 0, 9, 0, 0, 9, 8)
        if (small !== bmp) small.recycle()
        fun lum(c: Int) = 299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)
        var h = 0L
        var bit = 0
        for (y in 0 until 8) for (x in 0 until 8) {
            if (lum(px[y * 9 + x]) > lum(px[y * 9 + x + 1])) h = h or (1L shl bit)
            bit++
        }
        return h
    }

    fun today(): Long = Albums.dayIndex(System.currentTimeMillis())
}
