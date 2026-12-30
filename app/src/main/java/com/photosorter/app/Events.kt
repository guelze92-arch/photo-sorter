package com.photosorter.app

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Calendar
import java.util.UUID
import kotlin.math.roundToInt

/** 한 장의 이동 계획. leaf: 비어 있지 않으면 이미 있는 사건 앨범을 이름 그대로 새 구조 자리로 옮긴다 */
data class Move(
    val path: String,
    val target: Target,
    val place: String = "",
    val name: String = "",
    val eventId: String = "",
    val leaf: String = "",
)

/** 사건 하나 (계획 단계) */
data class PlannedEvent(val id: String, val type: Target, val name: String, val start: Long, val end: Long, val paths: List<String>)

data class Plan(
    val events: List<PlannedEvent>,      // 여행·기념일 (적용 대상)
    val suggestions: List<PlannedEvent>, // 행사 제안 (적용 안 함)
    val moves: List<Move>,
    val scanned: Int,
    val withGps: Int,
    val untouched: Int,                  // 분류 안 된 카메라 사진 중 사건이 아닌 것
)

/**
 * 사건 엔진
 * 1) 집: 월별로 밤(22~06시) 사진이 가장 많이 찍힌 곳 (기간별 집 기록)
 * 2) 자르기: 낮 3시간 / 밤 12시간 공백, 또는 1시간+ 공백 뒤 30km 이동
 * 3) 판정: 여행(집에서 20km+, 1박+, 15장+) > 기념일(앞뒤 1일, 10장+) > 행사 제안 > 나머지
 * 4) 직장·단골 장소·'여행 아님' 장소 근처 사건은 여행에서 제외
 */
object Events {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _progress = MutableStateFlow("")
    val progress: StateFlow<String> = _progress
    private val _plan = MutableStateFlow<Plan?>(null)
    val plan: StateFlow<Plan?> = _plan
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val root get() = Environment.getExternalStorageDirectory()
    private const val H = 3600_000L
    private const val DAY = 24 * H

    // ======================= 1년치 분석 =======================

    /** 분석·적용은 화면을 꺼도 계속되도록 포그라운드 작업(AnalysisWorker)으로 돌린다 */
    fun startAnalysis(ctx: Context) {
        if (_running.value) return
        _running.value = true
        _progress.value = "준비 중…"
        AnalysisWorker.enqueue(ctx, AnalysisWorker.MODE_ANALYZE)
    }

    fun startApply(ctx: Context) {
        if (_plan.value == null || _running.value) return
        _running.value = true
        AnalysisWorker.enqueue(ctx, AnalysisWorker.MODE_APPLY)
    }

    /** 범위: 전체 또는 최근 1년. classify=true 면 아직 분류 안 된 카메라 사진도 AI로 분류한다. */
    suspend fun analyze(ctx: Context, all: Boolean, classify: Boolean, onProgress: (String) -> Unit = {}) {
        _running.value = true
        val sub = progress
        try {
            mutex.withLock {
                val since = if (all) 0L else System.currentTimeMillis() - 365 * DAY
                var entries = gather(ctx, since)
                if (classify) entries = classifyUnsorted(ctx, entries)
                _plan.value = buildPlan(ctx, entries)
                _progress.value = "분석 완료 · 아래 미리보기를 확인하세요"
            }
        } catch (e: Exception) {
            _progress.value = "분석 실패: ${e.message}"
        } finally {
            _running.value = false
            onProgress(sub.value)
        }
    }

    suspend fun applyCurrent(ctx: Context) {
        val p = _plan.value ?: run { _running.value = false; return }
        _running.value = true
        try {
            mutex.withLock {
                val n = apply(ctx, p, notify = false)
                Prefs.structureChanged = false
                Prefs.yearLayoutApplied = true
                _plan.value = null
                _progress.value = "${n}장 정리 완료 · 사건 ${p.events.size}개"
            }
        } catch (e: Exception) {
            _progress.value = "적용 실패: ${e.message}"
        } finally {
            _running.value = false
        }
    }

    private fun isSource(p: String) = p.contains("/DCIM/Camera/") || p.contains("/Download/") || p.contains("KakaoTalk")

    /**
     * 아직 분류 안 된 카메라·다운로드·카톡 사진을 AI로 분류해 목록에 적어둔다 (옮기지는 않음).
     * 결과는 바로 저장돼서, 중간에 멈춰도 다시 누르면 이어서 한다.
     * 의료서류로 보이는 예전 사진은 여기서 옮기지 않는다 (의료서류 찾기 기능이 따로 있음).
     */
    private suspend fun classifyUnsorted(ctx: Context, entries: List<Entry>): List<Entry> {
        val todo = entries.filter { it.cat.isEmpty() && isSource(it.path) }
        if (todo.isEmpty()) return entries
        val ignore = Store.ignored()
        val rules = Store.rules()
        val done = mutableMapOf<String, Entry>()
        Catalog.defer = true
        Store.deferWrites = true
        try {
            Classifier().use { cl ->
                todo.forEachIndexed { i, e ->
                    if (i % 10 == 0) _progress.value = "AI 분류 중 ${i + 1} / ${todo.size} (화면을 꺼도 계속돼요)"
                    if (i % 100 == 0) { Catalog.flush(); Store.flush() }
                    if (e.path in ignore || !File(e.path).exists()) return@forEachIndexed
                    val r = if (Gallery.isVideo(e.path)) cl.classifyVideo(e.path, Prefs.sensitivity)
                    else cl.classify(e.path, Prefs.sensitivity, rules)
                    val t = r?.target
                    val ok = r != null && t != null && t != Target.MEDICAL && r.verdict != Verdict.OTHER &&
                        (r.verdict == Verdict.SURE || Prefs.autoUnsure)
                    if (r != null && t != null && t.archive) Store.putOcr(e.path, r.text)
                    if (r != null && t == Target.PERSON && r.best != null) Store.putBest(BestShot(e.path, r.best, e.taken))
                    val ne = e.copy(cat = if (ok) t!!.name else "OTHER")
                    Catalog.put(ne)
                    done[e.path] = ne
                }
            }
        } finally {
            Catalog.defer = false
            Catalog.flush()
            Store.deferWrites = false
            Store.flush()
        }
        return entries.map { done[it.path] ?: it }
    }

    /** 사진을 목록(Catalog)에 올린다. 위치는 이때 한 번 읽는다. */
    @Suppress("DEPRECATION")
    private fun gather(ctx: Context, sinceMs: Long): List<Entry> {
        val rp = MediaStore.MediaColumns.RELATIVE_PATH
        val sel = "(${MediaStore.Files.FileColumns.MEDIA_TYPE}=${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE} OR " +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE}=${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}) AND " +
            "($rp LIKE 'DCIM/Camera/%' OR $rp LIKE 'Download/%' OR $rp LIKE '%KakaoTalk%' OR $rp LIKE 'Pictures/%') AND " +
            "$rp NOT LIKE 'Pictures/Screenshots%' AND $rp NOT LIKE 'DCIM/Screenshots%'"
        val rows = mutableListOf<Triple<String, Long, Long>>()
        ctx.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED),
            sel, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val p = c.getString(0) ?: continue
                val taken = if (!c.isNull(1) && c.getLong(1) > 0) c.getLong(1) else c.getLong(2) * 1000
                if (taken >= sinceMs) rows += Triple(p, taken, 0L)
            }
        }
        val out = mutableListOf<Entry>()
        Catalog.defer = true
        try {
            rows.forEachIndexed { i, (path, taken, _) ->
                if (i % 50 == 0) _progress.value = "사진 정보 읽는 중 ${i + 1} / ${rows.size}"
                if (!File(path).exists()) return@forEachIndexed
                val old = Catalog.get(path)
                val e = if (old != null && (old.hasGps || old.taken > 0)) {
                    if (old.hasGps) old else withGps(ctx, old)
                } else {
                    val folder = File(path).parentFile?.name ?: ""
                    val managed = path.contains("/Pictures/")
                    val cat = if (managed) Albums.targetOfFolder(folder)?.name ?: "" else ""
                    withGps(ctx, Entry(path, cat, taken))
                }
                Catalog.put(e)
                out += e
            }
        } finally {
            Catalog.defer = false
            Catalog.flush()
        }
        return out
    }

    private fun withGps(ctx: Context, e: Entry): Entry {
        val ll = Geo.latLon(ctx, e.path) ?: return e
        return e.copy(lat = ll.first, lon = ll.second)
    }

    // ======================= 집 · 직장 · 단골 =======================

    data class Spot(val lat: Double, val lon: Double)

    private fun cell(lat: Double, lon: Double, size: Double) =
        "${(lat / size).roundToInt()},${(lon / size).roundToInt()}"

    private fun centroid(list: List<Entry>): Spot =
        Spot(list.map { it.lat }.average(), list.map { it.lon }.average())

    private fun hour(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.HOUR_OF_DAY)
    private fun monthKey(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { it.get(Calendar.YEAR) * 12 + it.get(Calendar.MONTH) }

    /** 월별 집 위치 (밤 사진 최빈 지점). 사진이 없는 달은 가까운 달로 채운다. */
    fun homes(all: List<Entry>): Map<Int, Spot> {
        val night = all.filter { it.hasGps && (hour(it.taken) >= 22 || hour(it.taken) < 6) }
        val byMonth = night.groupBy { monthKey(it.taken) }
        val found = mutableMapOf<Int, Spot>()
        byMonth.forEach { (mk, list) ->
            val best = list.groupBy { cell(it.lat, it.lon, 0.01) }.maxByOrNull { it.value.size }?.value ?: return@forEach
            if (best.size >= 3) found[mk] = centroid(best)
        }
        return found
    }

    fun homeAt(homes: Map<Int, Spot>, ms: Long): Spot? {
        if (homes.isEmpty()) return null
        val mk = monthKey(ms)
        return homes[mk] ?: homes.minByOrNull { kotlin.math.abs(it.key - mk) }?.value
    }

    /** 직장: 평일 9~18시 최빈 지점 (집에서 2km 밖, 10일 이상) */
    fun work(all: List<Entry>, homes: Map<Int, Spot>): Spot? {
        val day = all.filter {
            it.hasGps && hour(it.taken) in 9..17 &&
                Calendar.getInstance().apply { timeInMillis = it.taken }.get(Calendar.DAY_OF_WEEK) in Calendar.MONDAY..Calendar.FRIDAY
        }.filter { e -> homeAt(homes, e.taken)?.let { Geo.km(e.lat, e.lon, it.lat, it.lon) > 2.0 } ?: true }
        val best = day.groupBy { cell(it.lat, it.lon, 0.01) }.maxByOrNull { g ->
            g.value.map { Albums.dayIndex(it.taken) }.distinct().size
        }?.value ?: return null
        return if (best.map { Albums.dayIndex(it.taken) }.distinct().size >= 10) centroid(best) else null
    }

    /** 단골 장소: 집 밖에서 서로 다른 3개월 이상 찍은 곳 (본가·처가 등) */
    fun frequent(all: List<Entry>, homes: Map<Int, Spot>): List<Spot> =
        all.filter { e -> e.hasGps && (homeAt(homes, e.taken)?.let { Geo.km(e.lat, e.lon, it.lat, it.lon) > 5.0 } ?: false) }
            .groupBy { cell(it.lat, it.lon, 0.02) }
            .filter { g -> g.value.map { monthKey(it.taken) }.distinct().size >= 3 }
            .map { centroid(it.value) }

    private fun notTripSpots(): List<Spot> = Prefs.notTripPlaces.split(';').mapNotNull {
        val p = it.split(',')
        if (p.size == 2) runCatching { Spot(p[0].toDouble(), p[1].toDouble()) }.getOrNull() else null
    }

    // ======================= 사건 자르기 · 판정 =======================

    private fun crossesNight(a: Long, b: Long): Boolean {
        val c = Calendar.getInstance().apply {
            timeInMillis = a; set(Calendar.HOUR_OF_DAY, 3); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }
        if (c.timeInMillis <= a) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis < b
    }

    fun segments(sorted: List<Entry>, cfg: TripCfg): List<List<Entry>> {
        val out = mutableListOf<MutableList<Entry>>()
        var cur = mutableListOf<Entry>()
        var lastGps: Entry? = null
        for (e in sorted) {
            val prev = cur.lastOrNull()
            if (prev != null) {
                val gapH = (e.taken - prev.taken).toDouble() / H
                val limit = if (crossesNight(prev.taken, e.taken)) cfg.gapNightH else cfg.gapDayH
                val jump = e.hasGps && lastGps != null && gapH > 1.0 &&
                    Geo.km(e.lat, e.lon, lastGps!!.lat, lastGps!!.lon) > cfg.splitKm
                if (gapH > limit || jump) {
                    out += cur; cur = mutableListOf(); lastGps = null
                }
            }
            cur += e
            if (e.hasGps) lastGps = e
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /**
     * 늦잠·오후 촬영으로 여행이 밤사이에 끊긴 경우를 다시 잇는다:
     * 둘 다 집에서 멀고, 공백 36시간 이내, 서로 100km 이내면 같은 사건.
     */
    private fun mergeAway(segs: List<List<Entry>>, homes: Map<Int, Spot>, cfg: TripCfg): List<List<Entry>> {
        val out = mutableListOf<MutableList<Entry>>()
        for (s in segs) {
            val prev = out.lastOrNull()
            if (prev != null) {
                val gap = s.first().taken - prev.last().taken
                val pg = prev.filter { it.hasGps }
                val sg = s.filter { it.hasGps }
                val close = pg.isNotEmpty() && sg.isNotEmpty() &&
                    centroid(pg).let { a -> centroid(sg).let { b -> Geo.km(a.lat, a.lon, b.lat, b.lon) <= 100.0 } }
                if (gap <= 36 * H && close && awayKm(prev, homes) >= cfg.minKm && awayKm(s, homes) >= cfg.minKm) {
                    prev += s
                    continue
                }
            }
            out += s.toMutableList()
        }
        return out
    }

    private fun nights(seg: List<Entry>): Int =
        seg.map { Albums.dayIndex(it.taken - 5 * H) }.distinct().size - 1

    private fun nearAny(list: List<Entry>, spots: List<Spot>, km: Double): Boolean {
        val g = list.filter { it.hasGps }
        if (g.isEmpty() || spots.isEmpty()) return false
        val near = g.count { e -> spots.any { Geo.km(e.lat, e.lon, it.lat, it.lon) <= km } }
        return near * 2 >= g.size
    }

    private fun awayKm(seg: List<Entry>, homes: Map<Int, Spot>): Double {
        val d = seg.filter { it.hasGps }.mapNotNull { e ->
            homeAt(homes, e.taken)?.let { Geo.km(e.lat, e.lon, it.lat, it.lon) }
        }.sorted()
        return if (d.isEmpty()) 0.0 else d[d.size / 2]
    }

    private fun eligible(e: Entry, cfg: TripCfg): Boolean {
        // 카메라·다운로드·카톡 사진과 앱이 만든 앨범만. 직접 만든 앨범·다른 앱 폴더는 절대 옮기지 않는다.
        if (!isSource(e.path) && !Albums.isAppPath(e.path)) return false
        val t = Target.from(e.cat)
        if (t == Target.MEDICAL || t == Target.BLOG) return false // 블로그 복사본은 사건에 넣지 않음
        if (t != null && t.archive && !cfg.includeArchives) return false
        return true
    }

    private fun isTrip(seg: List<Entry>, homes: Map<Int, Spot>, excl: List<Spot>, cfg: TripCfg): Boolean =
        seg.size >= cfg.minPhotos && nights(seg) >= cfg.minNights &&
            awayKm(seg, homes) >= cfg.minKm && !nearAny(seg, excl, 5.0)

    private suspend fun tripName(ctx: Context, seg: List<Entry>, cfg: TripCfg): String {
        val gps = seg.filter { it.hasGps }
        val top = gps.groupBy { cell(it.lat, it.lon, 0.02) }.values.sortedByDescending { it.size }
            .take(cfg.topPlaces.coerceAtLeast(1))
        val places = top.mapNotNull { g -> val c = centroid(g); Geo.place(ctx, c.lat, c.lon) }
        return Geo.label(places, cfg.placeLevel).ifBlank { "여행" }
    }

    private fun id(type: Target, start: Long) = "${type.name}-${Albums.dayIndex(start)}"

    /** 사건 판정 → 이동 계획 */
    private suspend fun buildPlan(ctx: Context, entries: List<Entry>): Plan {
        val cfg = Albums.get()
        _progress.value = "사건 찾는 중…"
        val all = Catalog.all()
        val homes = homes(all)
        val excl = listOfNotNull(work(all, homes)) + frequent(all, homes) + notTripSpots()
        val pool = entries.filter { eligible(it, cfg.trip) }.sortedBy { it.taken }
        val segs = mergeAway(segments(pool, cfg.trip), homes, cfg.trip)

        val events = mutableListOf<PlannedEvent>()
        val suggestions = mutableListOf<PlannedEvent>()
        val inEvent = mutableMapOf<String, Pair<PlannedEvent, Target>>()
        val usedNames = mutableSetOf<String>()

        fun unique(type: Target, start: Long, name: String): String {
            var n = name
            var k = 2
            while (!usedNames.add(Albums.relFor(type, start, n, n))) n = "$name $k".also { k++ }
            return n
        }

        for (seg in segs) {
            if (isTrip(seg, homes, excl, cfg.trip)) {
                _progress.value = "여행 이름 찾는 중… (${events.size + 1})"
                val name = unique(Target.TRIP, seg.first().taken, tripName(ctx, seg, cfg.trip))
                val ev = PlannedEvent(id(Target.TRIP, seg.first().taken), Target.TRIP, name, seg.first().taken, seg.last().taken, seg.map { it.path })
                events += ev
                seg.forEach { inEvent[it.path] = ev to Target.TRIP }
            }
        }
        // 기념일 (여행 우선)
        val rest = pool.filter { it.path !in inEvent }
        rest.filter { Target.from(it.cat)?.archive != true }
            .groupBy { e -> Albums.annivFor(e.taken)?.let { n -> Calendar.getInstance().apply { timeInMillis = e.taken }.get(Calendar.YEAR) to n } }
            .forEach { (key, list) ->
                if (key == null || list.size < cfg.anniv.minPhotos) return@forEach
                val sorted = list.sortedBy { it.taken }
                val name = unique(Target.ANNIV, sorted.first().taken, key.second)
                val ev = PlannedEvent(id(Target.ANNIV, sorted.first().taken), Target.ANNIV, name, sorted.first().taken, sorted.last().taken, sorted.map { it.path })
                events += ev
                sorted.forEach { inEvent[it.path] = ev to Target.ANNIV }
            }
        // 행사 제안: 집 밖, 짧고, 사람 많은 묶음
        for (seg in segs) {
            if (seg.any { it.path in inEvent }) continue
            val hours = (seg.last().taken - seg.first().taken).toDouble() / H
            val people = seg.count { it.cat == Target.PERSON.name }.toDouble() / seg.size
            if (seg.size >= cfg.event.minPhotos && hours <= cfg.event.maxHours &&
                awayKm(seg, homes) >= cfg.event.minAwayKm && people >= cfg.event.personRatio && !nearAny(seg, excl, 2.0)
            ) {
                val name = tripName(ctx, seg, cfg.trip.copy(topPlaces = 1)).ifBlank { "모임" }
                suggestions += PlannedEvent(id(Target.EVENT, seg.first().taken), Target.EVENT, name, seg.first().taken, seg.last().taken, seg.map { it.path })
            }
        }

        // 이동 계획: 사건 → 사건 앨범, 나머지 분류된 사진 → 현재 구조(연도 폴더)
        val moves = mutableListOf<Move>()
        var untouched = 0
        for (e in entries) {
            if (!isSource(e.path) && !Albums.isAppPath(e.path)) continue
            val ev = inEvent[e.path]
            val mv = when {
                ev != null -> Move(e.path, ev.second, place = ev.first.name, name = ev.first.name, eventId = ev.first.id)
                // 이미 사건 앨범: 이번 분석 범위 밖이면 이름은 그대로, 구조가 바뀌었으면 새 자리로만 옮김
                Target.from(e.cat)?.isEvent == true ->
                    if (Albums.isAppPath(e.path)) Move(e.path, Target.from(e.cat)!!, eventId = e.event, leaf = File(e.path).parentFile?.name ?: "")
                    else null
                Target.from(e.cat) != null -> Move(e.path, Target.from(e.cat)!!)
                else -> { untouched++; null }
            } ?: continue
            if (!samePlace(e, mv)) moves += mv
        }
        return Plan(events, suggestions, moves, entries.size, entries.count { it.hasGps }, untouched)
    }

    private fun relOf(path: String) = path.removePrefix(root.absolutePath + "/").substringBeforeLast('/')

    private fun samePlace(e: Entry, m: Move): Boolean =
        relOf(e.path) == (if (m.leaf.isNotEmpty()) Albums.keepLeafRel(m.target, e.taken, m.leaf) else Albums.relFor(m.target, e.taken, m.place, m.name))

    // ======================= 적용 =======================

    private fun apply(ctx: Context, p: Plan, notify: Boolean): Int {
        var n = 0
        val records = mutableListOf<MoveRecord>()
        Catalog.defer = true
        Store.deferWrites = true
        try {
            p.moves.forEachIndexed { i, m ->
                if (i % 20 == 0) _progress.value = "옮기는 중 ${i + 1} / ${p.moves.size}"
                val e = Catalog.get(m.path) ?: return@forEachIndexed
                val dir = if (m.leaf.isNotEmpty()) Albums.keepLeafDir(m.target, e.taken, m.leaf) else Albums.dir(m.target, e.taken, m.place, m.name)
                val dest = Actions.moveFile(ctx, m.path, dir) ?: return@forEachIndexed
                Catalog.get(dest)?.let { Catalog.put(it.copy(event = m.eventId, held = false)) }
                records += MoveRecord(UUID.randomUUID().toString(), m.path, dest, m.target.name, System.currentTimeMillis(), true)
                n++
            }
        } finally {
            Catalog.defer = false
            Catalog.flush()
            Store.deferWrites = false
            Store.flush()
        }
        Store.addHistoryBatch(records)
        cleanupEmptyDirs(records.map { File(it.src).parentFile })
        // 사건 기록
        val keep = Catalog.events().filter { old -> p.events.none { it.id == old.id } && p.suggestions.none { it.id == old.id } }
        Catalog.saveEvents(
            keep + p.events.map { EventRec(it.id, it.type.name, it.name, it.start, it.end, it.paths.size) } +
                p.suggestions.map { EventRec(it.id, it.type.name, it.name, it.start, it.end, it.paths.size, "suggested") },
        )
        if (notify) p.events.forEach { Notifier.event(ctx, it) }
        return n
    }

    /** 옮긴 뒤 비어 버린 앱 폴더(와 그 위의 빈 연도·종류 폴더)만 지운다. 카메라 등 원래 폴더는 건드리지 않음. */
    private fun cleanupEmptyDirs(dirs: List<File?>) {
        val pictures = File(root, "Pictures").absolutePath
        dirs.filterNotNull().distinct().forEach { start ->
            var d: File? = start
            while (d != null && d.absolutePath.startsWith("$pictures/") && d.absolutePath != pictures) {
                val appOwned = Albums.targetOfFolder(d.name) != null || d.name.matches(Regex("\\d{4}")) ||
                    d.name in setOf("추억", "여행", "기념일", "행사", "보관")
                if (!appOwned || d.name == "의료서류" || d.listFiles()?.isEmpty() != true || !d.delete()) break
                d = d.parentFile
            }
        }
    }

    // ======================= 새 사진: 귀가 후 정리 =======================

    /** 집에서 holdKm 이상 떨어진 사진이면 true (정리 보류) */
    fun shouldHold(lat: Double, lon: Double, taken: Long): Boolean {
        val homes = homes(Catalog.all())
        val home = homeAt(homes, taken) ?: return false
        return Geo.km(lat, lon, home.lat, home.lon) >= Albums.get().trip.holdKm
    }

    /** Scanner 가 매번 부른다: 보류 사진 정리 + 지난 기념일 묶기 */
    suspend fun settle(ctx: Context) = mutex.withLock {
        val cfg = Albums.get()
        val now = System.currentTimeMillis()
        val all = Catalog.all()
        val held = all.filter { it.held }
        if (held.isNotEmpty()) {
            val homes = homes(all)
            val lastHeld = held.maxOf { it.taken }
            val back = all.filter { e ->
                e.hasGps && e.taken > lastHeld &&
                    (homeAt(homes, e.taken)?.let { Geo.km(e.lat, e.lon, it.lat, it.lon) < cfg.trip.holdKm } ?: false)
            }.minByOrNull { it.taken }
            val ready = (back != null && now - back.taken >= (cfg.trip.settleH * H).toLong()) || now - lastHeld >= 2 * DAY
            if (ready) {
                val from = held.minOf { it.taken } - 6 * H
                val window = all.filter { it.taken in from..(lastHeld + 6 * H) && eligible(it, cfg.trip) }.sortedBy { it.taken }
                val excl = listOfNotNull(work(all, homes)) + frequent(all, homes) + notTripSpots()
                val plan = mutableListOf<Move>()
                val evs = mutableListOf<PlannedEvent>()
                for (seg in mergeAway(segments(window, cfg.trip), homes, cfg.trip)) {
                    if (seg.none { it.held }) continue
                    if (isTrip(seg, homes, excl, cfg.trip)) {
                        val name = tripName(ctx, seg, cfg.trip)
                        val ev = PlannedEvent(id(Target.TRIP, seg.first().taken), Target.TRIP, name, seg.first().taken, seg.last().taken, seg.map { it.path })
                        evs += ev
                        seg.forEach { plan += Move(it.path, Target.TRIP, name, name, ev.id) } // 위치 없는 사진도 시간으로 포함
                    } else {
                        seg.filter { it.held }.forEach { e ->
                            val t = Target.from(e.cat) ?: Target.DAILY
                            plan += Move(e.path, t)
                        }
                    }
                }
                apply(ctx, Plan(evs, emptyList(), plan, window.size, 0, 0), notify = true)
                // 정리 못 한 보류 표시는 해제
                Catalog.all().filter { it.held }.forEach { Catalog.put(it.copy(held = false)) }
            }
        }
        settleAnniversaries(ctx, now)
    }

    /** 기념일 창(앞뒤 1일)이 끝난 뒤, 그날 사진이 충분하면 기념일 앨범으로 */
    private suspend fun settleAnniversaries(ctx: Context, now: Long) {
        val cfg = Albums.get()
        val win = cfg.anniv.windowDays
        val today = Albums.dayIndex(now)
        val y = Calendar.getInstance().get(Calendar.YEAR)
        val done = Catalog.events().map { it.id }.toSet()
        for (yy in listOf(y - 1, y)) for ((cal, name) in Albums.annivDates(yy)) {
            val d = Albums.dayIndex(cal.timeInMillis)
            if (today <= d + win || today > d + win + 7) continue
            val evId = "${Target.ANNIV.name}-$d"
            if (evId in done) continue
            val list = Catalog.all().filter {
                kotlin.math.abs(Albums.dayIndex(it.taken) - d) <= win && it.event.isEmpty() && !it.held &&
                    Target.from(it.cat)?.let { t -> !t.archive } ?: false
            }.sortedBy { it.taken }
            if (list.size < cfg.anniv.minPhotos) continue
            val ev = PlannedEvent(evId, Target.ANNIV, name, list.first().taken, list.last().taken, list.map { it.path })
            apply(ctx, Plan(listOf(ev), emptyList(), list.map { Move(it.path, Target.ANNIV, name, name, evId) }, list.size, 0, 0), notify = true)
        }
    }

    // ======================= 사건 관리 =======================

    private fun membersOf(id: String) = Catalog.all().filter { it.event == id }

    fun rename(ctx: Context, ev: EventRec, newName: String) = scope.launch {
        mutex.withLock {
            val t = Target.from(ev.type) ?: return@withLock
            val moves = membersOf(ev.id).map { Move(it.path, t, newName, newName, ev.id) }
            apply(ctx, Plan(emptyList(), emptyList(), moves, moves.size, 0, 0), notify = false)
            Catalog.upsertEvent(ev.copy(name = newName))
        }
    }

    /** 사건 해제: 원래 분류 앨범(또는 카메라)으로. 여행이었다면 그 장소는 다음부터 여행 아님. */
    fun undo(ctx: Context, ev: EventRec) = scope.launch {
        mutex.withLock {
            val members = membersOf(ev.id)
            if (ev.type == Target.TRIP.name) {
                val g = members.filter { it.hasGps }
                if (g.isNotEmpty()) {
                    val c = centroid(g)
                    Prefs.notTripPlaces = (Prefs.notTripPlaces.split(';').filter { it.isNotBlank() } + "${c.lat},${c.lon}").joinToString(";")
                }
            }
            var n = 0
            for (e in members) {
                val t = Target.from(e.cat)
                val dest = when {
                    t != null && !t.isEvent -> Actions.moveFile(ctx, e.path, Albums.dir(t, e.taken))
                    e.orig.isNotEmpty() -> File(e.orig).parentFile?.let { Actions.moveFile(ctx, e.path, it) }
                    else -> Actions.moveFile(ctx, e.path, Albums.dir(Target.DAILY, e.taken))
                }
                if (dest != null) {
                    Catalog.get(dest)?.let { Catalog.put(it.copy(event = "")) }
                    if (t == null) Store.addIgnored(dest)
                    n++
                }
            }
            Catalog.saveEvents(Catalog.events().filter { it.id != ev.id })
            _progress.value = "'${ev.name}' 해제: ${n}장 되돌림"
        }
    }

    /** 행사 제안 수락 */
    fun accept(ctx: Context, ev: EventRec) = scope.launch {
        mutex.withLock {
            val list = Catalog.all().filter { it.taken in ev.start..ev.end && it.event.isEmpty() && eligible(it, Albums.get().trip) }
            val moves = list.map { Move(it.path, Target.EVENT, ev.name, ev.name, ev.id) }
            apply(ctx, Plan(emptyList(), emptyList(), moves, moves.size, 0, 0), notify = false)
            Catalog.upsertEvent(ev.copy(status = "active", count = moves.size))
        }
    }

    fun dismiss(ev: EventRec) = Catalog.saveEvents(Catalog.events().filter { it.id != ev.id })

    /** 설정 화면용: 학습된 현재 집·직장 이름 */
    suspend fun anchors(ctx: Context): Pair<String, String> {
        val all = Catalog.all()
        val homes = homes(all)
        val home = homeAt(homes, System.currentTimeMillis())
        val work = work(all, homes)
        val hn = home?.let { Geo.place(ctx, it.lat, it.lon) }?.let { (it.city + " " + it.sub).trim() } ?: "아직 학습 전"
        val wn = work?.let { Geo.place(ctx, it.lat, it.lon) }?.let { (it.city + " " + it.sub).trim() } ?: "아직 학습 전"
        return hn to wn
    }
}
