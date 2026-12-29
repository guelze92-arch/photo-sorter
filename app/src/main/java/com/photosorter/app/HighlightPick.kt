package com.photosorter.app

import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

/** 훑어보기 한 칸: 비슷한 컷 묶음. rep 이 대표(점수가 있으면 가장 잘 나온 컷, 없으면 첫 컷). */
data class ShotGroup(val rep: String, val members: List<String>, val taken: Long, val video: Boolean)

/** 순간: 시간·장소 간격으로 나눈 사진 묶음 (구글·애플 포토의 '순간'과 같은 생각) */
data class Moment(val id: String, val start: Long, val end: Long, val title: String, val groups: List<ShotGroup>) {
    val count get() = groups.sumOf { it.members.size }
}

/**
 * 직접 고르는 하이라이트
 * 1) 한 달치 전체를 순간별로 훑어보며 하트 (그리드 또는 스와이프)
 * 2) 하트가 10장을 넘으면 2장씩 대결(Elo 점수)로 순위를 낸다
 * 3) 확정은 순위 상위 10장, 한 순간에서 3장까지
 * 4) 연 하이라이트는 그해 월 하이라이트를 Elo 점수 순으로 자동 정렬 (원하면 대결로 다듬기)
 */
object Pick {
    private val lock = Any()
    private const val GAP_MS = 2L * 3600 * 1000   // 2시간 넘게 쉬면 새 순간
    private const val MOVE_KM = 1.0                // 1km 넘게 옮기면 새 순간
    private const val BURST_MS = 2_000L            // 2초 안 연속 촬영은 한 묶음
    const val PER_MOMENT_MAX = 3
    private const val K = 32.0

    private val MEMORY = setOf(
        Target.PERSON, Target.DAILY, Target.FOOD, Target.SCENERY, Target.PET,
        Target.TRIP, Target.ANNIV, Target.EVENT,
    ).map { it.name }.toSet()

    private val dir get() = Highlights.dirFile()

    private fun readObj(name: String): JSONObject = try {
        val f = File(dir, name)
        if (f.exists()) JSONObject(f.readText()) else JSONObject()
    } catch (e: Exception) {
        JSONObject()
    }

    private fun writeObj(name: String, o: JSONObject) {
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(File(dir, name))) {
            File(dir, name).writeText(o.toString())
            tmp.delete()
        }
    }

    private fun readSet(name: String, key: String): Set<String> = synchronized(lock) {
        val a = readObj(name).optJSONArray(key) ?: return@synchronized emptySet()
        (0 until a.length()).map { a.getString(it) }.toSet()
    }

    private fun saveSet(name: String, key: String, s: Set<String>) = synchronized(lock) {
        val o = readObj(name)
        o.put(key, org.json.JSONArray(s.toList()))
        writeObj(name, o)
    }

    // ---------- 하트 / 패스 ----------
    fun likes(month: String): Set<String> = readSet("likes.json", month)
    fun passed(month: String): Set<String> = readSet("passed.json", month)

    fun like(month: String, path: String, on: Boolean) {
        val s = likes(month)
        saveSet("likes.json", month, if (on) s + path else s - path)
        if (on) pass(month, path, false)
    }

    fun pass(month: String, path: String, on: Boolean) {
        val s = passed(month)
        saveSet("passed.json", month, if (on) s + path else s - path)
    }

    // ---------- Elo ----------
    private fun eloObj(): JSONObject = readObj("elo.json")

    fun rating(path: String): Double = synchronized(lock) { eloObj().optJSONObject(path)?.optDouble("r", 1500.0) ?: 1500.0 }

    fun games(path: String): Int = synchronized(lock) { eloObj().optJSONObject(path)?.optInt("g", 0) ?: 0 }

    fun ratings(paths: Collection<String>): Map<String, Pair<Double, Int>> = synchronized(lock) {
        val o = eloObj()
        paths.associateWith { p -> o.optJSONObject(p)?.let { it.optDouble("r", 1500.0) to it.optInt("g", 0) } ?: (1500.0 to 0) }
    }

    /** 대결 결과: 이긴 쪽 점수가 오르고 진 쪽이 내려간다 */
    fun duel(winner: String, loser: String) = synchronized(lock) {
        val o = eloObj()
        val w = o.optJSONObject(winner) ?: JSONObject().put("r", 1500.0).put("g", 0)
        val l = o.optJSONObject(loser) ?: JSONObject().put("r", 1500.0).put("g", 0)
        val rw = w.optDouble("r", 1500.0)
        val rl = l.optDouble("r", 1500.0)
        val ew = 1.0 / (1.0 + 10.0.pow((rl - rw) / 400.0))
        w.put("r", rw + K * (1 - ew)).put("g", w.optInt("g") + 1)
        l.put("r", rl - K * (1 - ew)).put("g", l.optInt("g") + 1)
        o.put(winner, w).put(loser, l)
        writeObj("elo.json", o)
    }

    /** 다음 대결: 덜 겨룬 사진을 먼저, 상대는 점수가 가장 비슷한 사진 (직전 상대 제외) */
    fun nextPair(paths: List<String>, last: Pair<String, String>?): Pair<String, String>? {
        if (paths.size < 2) return null
        val r = ratings(paths)
        val a = paths.minWith(compareBy<String>({ r[it]!!.second }, { it.hashCode() }))
        val b = paths.filter { it != a && !(last != null && setOf(last.first, last.second) == setOf(a, it)) }
            .minByOrNull { abs(r[it]!!.first - r[a]!!.first) + r[it]!!.second * 4 } ?: return null
        return if ((a.hashCode() xor b.hashCode()) and 1 == 0) a to b else b to a
    }

    /** 대결 권장 횟수: 남길 10장을 가리기에 충분한 정도 */
    fun suggestedDuels(n: Int): Int = if (n <= Highlights.PICK) 0 else (n - Highlights.PICK) + n / 2

    /** 순위 상위 n장, 한 순간에서 3장까지 (모자라면 채움) */
    fun top(paths: List<String>, n: Int = Highlights.PICK): List<String> {
        val r = ratings(paths)
        val sorted = paths.sortedByDescending { r[it]!!.first }
        val momentOf = momentIndex(paths)
        val count = mutableMapOf<String, Int>()
        val out = mutableListOf<String>()
        for (p in sorted) {
            if (out.size >= n) break
            val m = momentOf[p] ?: p
            if ((count[m] ?: 0) >= PER_MOMENT_MAX) continue
            out += p
            count[m] = (count[m] ?: 0) + 1
        }
        if (out.size < n) sorted.filter { it !in out }.take(n - out.size).forEach { out += it }
        return out
    }

    /** 파일을 옮기면 하트·패스·Elo 기록도 따라간다 */
    fun remap(old: String, new: String) = synchronized(lock) {
        for (name in listOf("likes.json", "passed.json")) {
            val o = readObj(name)
            var changed = false
            o.keys().asSequence().toList().forEach { k ->
                val a = o.getJSONArray(k)
                val list = (0 until a.length()).map { a.getString(it) }
                if (old in list) { o.put(k, org.json.JSONArray(list.map { if (it == old) new else it })); changed = true }
            }
            if (changed) writeObj(name, o)
        }
        val e = eloObj()
        e.optJSONObject(old)?.let { e.remove(old); e.put(new, it); writeObj("elo.json", e) }
    }

    // ---------- 훑어볼 사진 ----------
    data class Item(val path: String, val taken: Long, val lat: Double, val lon: Double)

    fun items(month: String): List<Item> =
        Catalog.all().asSequence()
            .filter { it.cat in MEMORY && Highlights.monthKey(it.taken) == month && File(it.path).exists() }
            .map { Item(it.path, it.taken, it.lat, it.lon) }
            .sortedBy { it.taken }
            .toList()

    /** 추억 사진이 있는 달 (최근 것부터) */
    fun months(): List<String> =
        Catalog.all().asSequence().filter { it.cat in MEMORY }.map { Highlights.monthKey(it.taken) }.distinct()
            .sortedDescending().toList()

    private fun km(a: Item, b: Item): Double {
        if (a.lat.isNaN() || b.lat.isNaN()) return 0.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val h = Math.sin(dLat / 2).pow(2) + Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.sin(dLon / 2).pow(2)
        return 6371.0 * 2 * Math.atan2(Math.sqrt(h), Math.sqrt(1 - h))
    }

    /** 한 달치를 순간별로, 순간 안에서는 비슷한 컷을 묶는다 */
    fun moments(month: String): List<Moment> {
        val list = items(month)
        if (list.isEmpty()) return emptyList()
        val scores = Highlights.scores(month).associateBy { it.path }
        val chunks = mutableListOf<MutableList<Item>>()
        for (x in list) {
            val cur = chunks.lastOrNull()
            val prev = cur?.lastOrNull()
            if (cur == null || prev == null || x.taken - prev.taken > GAP_MS || km(prev, x) > MOVE_KM) chunks += mutableListOf(x)
            else cur.add(x)
        }
        return chunks.map { items ->
            val groups = mutableListOf<MutableList<Item>>()
            for (x in items) {
                val g = groups.lastOrNull()
                val p = g?.lastOrNull()
                val near = p != null && (x.taken - p.taken <= BURST_MS || run {
                    val a = scores[p.path]; val b = scores[x.path]
                    a != null && b != null && x.taken - p.taken <= 30_000 && java.lang.Long.bitCount(a.hash xor b.hash) <= 12
                })
                if (near && g != null) g.add(x) else groups += mutableListOf(x)
            }
            val shotGroups = groups.map { g ->
                val rep = g.maxByOrNull { (scores[it.path]?.let { s -> s.q + s.people } ?: 0f) }?.path ?: g.first().path
                ShotGroup(rep, g.map { it.path }, g.first().taken, Gallery.isVideo(rep))
            }
            Moment("${items.first().taken}", items.first().taken, items.last().taken, title(items), shotGroups)
        }
    }

    private fun momentIndex(paths: List<String>): Map<String, String> {
        val out = mutableMapOf<String, String>()
        paths.map { Highlights.monthKey(Catalog.get(it)?.taken ?: 0L) }.distinct().forEach { mk ->
            moments(mk).forEach { m -> m.groups.flatMap { it.members }.forEach { out[it] = m.id } }
        }
        return out
    }

    private fun title(items: List<Item>): String {
        val d = Date(items.first().taken)
        val day = SimpleDateFormat("M월 d일 (E)", Locale.KOREA).format(d)
        val h = Calendar.getInstance().apply { time = d }.get(Calendar.HOUR_OF_DAY)
        val part = when (h) { in 5..11 -> "오전"; in 12..17 -> "오후"; in 18..21 -> "저녁"; else -> "밤" }
        val ev = items.firstNotNullOfOrNull { Catalog.get(it.path)?.event?.takeIf { e -> e.isNotEmpty() } }
            ?.let { id -> Catalog.events().firstOrNull { it.id == id }?.name?.replace('_', ' ') }
        val anniv = runCatching { Albums.annivFor(items.first().taken) }.getOrNull()
        return listOfNotNull("$day $part", anniv, ev).distinct().joinToString(" · ")
    }

    // ---------- 아기 나이 ----------
    /** 설정의 출생일 기준 '생후 N일'(1년 미만) 또는 '생후 N개월'(2년 미만). 태어난 날이 1일. */
    fun babyAge(taken: Long): String? {
        val birth = Albums.get().anniversaries.firstOrNull { it.birth.isNotBlank() }?.birth ?: return null
        val b = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).parse(birth) }.getOrNull() ?: return null
        val days = Albums.dayIndex(taken) - Albums.dayIndex(b.time)
        if (days < 0) return null
        if (days < 365) return "생후 ${days + 1}일"
        val cb = Calendar.getInstance().apply { time = b }
        val ct = Calendar.getInstance().apply { timeInMillis = taken }
        var months = (ct.get(Calendar.YEAR) - cb.get(Calendar.YEAR)) * 12 + ct.get(Calendar.MONTH) - cb.get(Calendar.MONTH)
        if (ct.get(Calendar.DAY_OF_MONTH) < cb.get(Calendar.DAY_OF_MONTH)) months--
        return if (months < 24) "생후 ${months}개월" else null
    }
}
