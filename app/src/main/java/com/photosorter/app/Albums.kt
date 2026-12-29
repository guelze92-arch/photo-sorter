package com.photosorter.app

import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class TripCfg(
    val minKm: Double = 20.0,       // 집에서 이만큼 떨어지면 여행 후보
    val minNights: Int = 1,         // 1박 이상
    val minPhotos: Int = 15,
    val gapDayH: Double = 3.0,      // 낮 공백 3시간 넘으면 사건을 끊음
    val gapNightH: Double = 12.0,   // 밤사이 공백 기준 (자는 시간 보정)
    val splitKm: Double = 30.0,     // 1시간 넘는 공백 뒤 30km 넘게 이동하면 끊음
    val holdKm: Double = 20.0,      // 집에서 이만큼 떨어진 사진은 귀가 후 정리
    val settleH: Double = 6.0,      // 귀가 후 6시간 뒤 정리
    val includeArchives: Boolean = true, // 여행 중 서류·영수증도 여행 앨범에 (의료서류 제외)
    val placeLevel: String = "sub", // sub=동·명소, city=시군, province=도
    val topPlaces: Int = 2,
)

data class AnnivCfg(
    val windowDays: Int = 1,
    val minPhotos: Int = 10,
    val holidays: List<String> = listOf("설", "추석", "어린이날", "크리스마스"),
)

data class EventCfg(
    val minPhotos: Int = 15,
    val maxHours: Double = 6.0,
    val minAwayKm: Double = 3.0,
    val personRatio: Double = 0.5,
)

/** name: 앨범 이름, md: MM-dd, birth: yyyy-MM-dd 면 백일·돌도 자동 */
data class Anniv(val name: String, val md: String, val birth: String = "")

data class AlbumConfig(
    val version: Int,
    val templates: Map<String, String>,
    val trip: TripCfg,
    val anniv: AnnivCfg,
    val anniversaries: List<Anniv>,
    val event: EventCfg,
)

/**
 * 앨범 구조 설정 (albums.json).
 * - 앱 설정에서 고치거나, GitHub 의 config/albums.json 버전이 올라가면 자동으로 받아온다.
 * - 의료서류는 보험 청구함 연동 때문에 항상 Pictures/의료서류.
 */
object Albums {
    const val REMOTE_URL = "https://raw.githubusercontent.com/guelze92-arch/photo-sorter/main/config/albums.json"
    const val SHIPPED_VERSION = 4
    private lateinit var file: File
    @Volatile private var cache: AlbumConfig? = null

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "albums.json")
        // 이전 버전 구조로 저장된 설정은 새 기본값으로 (v4: 연도/앨범 2단 구조, 월별 폴더 없음)
        try {
            if (file.exists() && JSONObject(file.readText()).optInt("version", 1) < SHIPPED_VERSION) file.delete()
        } catch (e: Exception) {
            file.delete()
        }
        if (Prefs.layoutVersion < SHIPPED_VERSION) {
            Prefs.layoutVersion = SHIPPED_VERSION
            if (Prefs.remoteCfgVersion < SHIPPED_VERSION) Prefs.remoteCfgVersion = SHIPPED_VERSION
            Prefs.structureChanged = true
        }
    }

    fun defaults(): AlbumConfig = AlbumConfig(
        version = SHIPPED_VERSION,
        templates = Target.entries.associate { it.name to it.rel },
        trip = TripCfg(),
        anniv = AnnivCfg(),
        anniversaries = listOf(
            Anniv("결혼기념일", "09-16"),
            Anniv("내 생일", "10-25"),
            Anniv("아내 생일", "03-12"),
            Anniv("쌍둥이 생일", "10-28", birth = "2026-10-28"),
        ),
        event = EventCfg(),
    )

    fun get(): AlbumConfig {
        cache?.let { return it }
        val c = try {
            if (file.exists()) parse(JSONObject(file.readText())) else defaults()
        } catch (e: Exception) {
            defaults()
        }
        cache = c
        return c
    }

    fun save(c: AlbumConfig) {
        file.writeText(toJson(c).toString(2))
        cache = c
    }

    fun resetToDefaults() = save(defaults())

    // ---------- 경로 ----------
    private val BAD = Regex("[\\\\/:*?\"<>|]")

    fun relFor(t: Target, takenMs: Long, place: String = "", name: String = ""): String {
        if (t == Target.MEDICAL) return Target.MEDICAL.rel
        val tpl = get().templates[t.name]?.takeIf { it.isNotBlank() } ?: t.rel
        val d = Date(takenMs)
        val yyyy = SimpleDateFormat("yyyy", Locale.KOREA).format(d)
        val mm = SimpleDateFormat("MM", Locale.KOREA).format(d)
        // 폴더 구분자(/)는 살리고, 각 칸의 금지 문자만 지운다
        // 장소·이름 안의 띄어쓰기는 밑줄로 (제주 애월 → 제주_애월)
        fun clean(v: String) = BAD.replace(v, " ").trim().replace(Regex("\\s+"), "_")
        return tpl.split('/').joinToString("/") { seg ->
            seg.replace("{yyyy}", yyyy).replace("{MM}", mm)
                .replace("{place}", clean(place)).replace("{name}", clean(name))
                .replace(Regex("\\s+"), " ").replace(Regex("_+"), "_")
                .trim().trim('_').trim()
        }.replace(Regex("/+"), "/").trim('/')
    }

    fun dir(t: Target, takenMs: Long, place: String = "", name: String = ""): File =
        File(Environment.getExternalStorageDirectory(), relFor(t, takenMs, place, name))

    /**
     * 이미 있는 사건 앨범(여행·기념일·행사)을 이름은 그대로 두고 새 구조의 자리로 옮길 때의 경로.
     * 앨범 이름이 연도로 시작하면 그 연도 폴더에 둔다 (해를 넘긴 여행이 둘로 갈라지지 않게).
     */
    fun keepLeafRel(t: Target, takenMs: Long, leaf: String): String {
        val y = leaf.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }?.toIntOrNull()
        val ms = if (y != null) Calendar.getInstance().apply { clear(); set(y, Calendar.JANUARY, 1, 12, 0) }.timeInMillis else takenMs
        val parent = relFor(t, ms).substringBeforeLast('/', "")
        return if (parent.isEmpty()) leaf else "$parent/$leaf"
    }

    fun keepLeafDir(t: Target, takenMs: Long, leaf: String): File =
        File(Environment.getExternalStorageDirectory(), keepLeafRel(t, takenMs, leaf))

    // ---------- 신분 앨범 숨기기 (.nomedia) ----------
    /**
     * 켜면 보관_신분 폴더에 .nomedia 를 둬서 갤러리·구글 포토 백업에서 뺀다. 앱 안 글자 검색은 그대로.
     * 이미 구글 포토에 올라간 사진은 지워지지 않는다.
     */
    fun applyIdHidden(ctx: Context) {
        val d = dir(Target.ID, System.currentTimeMillis())
        val marker = File(d, ".nomedia")
        val hide = Prefs.hideIdAlbum
        if (hide) {
            if (!d.exists()) d.mkdirs()
            if (!marker.exists()) runCatching { marker.createNewFile() }
        } else if (marker.exists()) {
            marker.delete()
        }
        // 갤러리 목록을 새로 고치도록 폴더 안 파일을 다시 등록
        val files = d.listFiles()?.filter { it.isFile }?.map { it.absolutePath }?.toTypedArray() ?: return
        if (files.isNotEmpty()) android.media.MediaScannerConnection.scanFile(ctx, files, null, null)
    }

    /** 비교용: 하이픈·밑줄·띄어쓰기·가운뎃점 무시 */
    private fun norm(x: String) = x.replace(Regex("[-_\\s·]"), "")

    /** 예전 버전 폴더 이름 (정확히 이 모양일 때만 앱 폴더로 인정) */
    private val LEGACY: List<Pair<Regex, Target>> = listOf(
        "인물" to Target.PERSON, "문서" to Target.DOC, "영수증" to Target.RECEIPT,
        "추억인물\\d{6}" to Target.PERSON, "보관영수증\\d{6}" to Target.RECEIPT,
        "추억일상" to Target.DAILY, "추억음식" to Target.FOOD, "추억풍경" to Target.SCENERY, "추억반려동물" to Target.PET,
        "보관문서" to Target.DOC, "보관필기" to Target.NOTE, "보관안내" to Target.NOTICE, "보관화면촬영" to Target.SCREEN,
        "보관명함" to Target.CARD, "보관레시피" to Target.RECIPE, "보관신분" to Target.ID,
        // v1.3 (3단 구조) 이름: 2026_추억_인물_12월 · 2026_추억_일상 · 2026_보관_영수증_12월 · 2026_보관_안내
        "\\d{4}추억인물\\d{2}월" to Target.PERSON, "\\d{4}추억일상" to Target.DAILY, "\\d{4}추억음식" to Target.FOOD,
        "\\d{4}추억풍경" to Target.SCENERY, "\\d{4}추억반려동물" to Target.PET,
        "\\d{4}보관영수증\\d{2}월" to Target.RECEIPT, "\\d{4}보관안내" to Target.NOTICE,
    ).map { (re, t) -> Regex(re) to t }

    /** 템플릿 → 폴더 이름 패턴 ({yyyy}=4자리, {MM}=2자리, {place}/{name}=아무 글자) */
    private fun pattern(tpl: String): Regex {
        val leaf = norm(tpl.substringAfterLast('/'))
        val sb = StringBuilder()
        var i = 0
        while (i < leaf.length) {
            val close = if (leaf[i] == '{') leaf.indexOf('}', i) else -1
            if (close > 0) {
                when (leaf.substring(i + 1, close)) {
                    "yyyy" -> sb.append("\\d{4}")
                    "MM" -> sb.append("\\d{2}")
                    else -> sb.append(".+")
                }
                i = close + 1
            } else {
                sb.append(Regex.escape(leaf[i].toString()))
                i++
            }
        }
        return Regex(sb.toString())
    }

    /**
     * 폴더 이름이 앱이 만든 앨범일 때만 그 분류를 돌려준다.
     * 사용자가 직접 만든 앨범(예: '제주여행', '우리아기')은 null → 앱이 절대 건드리지 않는다.
     */
    fun targetOfFolder(folderName: String): Target? {
        if (folderName == "의료서류") return Target.MEDICAL
        val f = norm(folderName)
        val cfg = get()
        // 여러 분류가 한 앨범을 함께 쓰면 대표 분류가 먼저 걸리게 (문서 > 안내·필기·레시피, 일상은 원래 먼저)
        Target.entries.filter { it != Target.MEDICAL }.sortedBy { if (it == Target.DOC) 0 else 1 }.forEach { t ->
            if (pattern(cfg.templates[t.name] ?: t.rel).matches(f)) return t
            if (pattern(t.rel).matches(f)) return t
        }
        return LEGACY.firstOrNull { it.first.matches(f) }?.second
    }

    /** 앱이 관리하는 폴더 안의 사진인지 (Pictures 아래 + 앱 앨범 이름) */
    fun isAppPath(path: String): Boolean {
        if (!path.contains("/Pictures/")) return false
        val folder = File(path).parentFile?.name ?: return false
        return targetOfFolder(folder) != null
    }

    // ---------- 기념일 ----------
    private val YMD = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA)

    private val HOLIDAYS = mapOf(
        "설" to listOf("2023-01-22", "2024-02-10", "2025-01-29", "2026-02-17", "2027-02-07", "2028-01-27", "2029-02-13", "2030-02-03"),
        "추석" to listOf("2023-09-29", "2024-09-17", "2025-10-06", "2026-09-25", "2027-09-15", "2028-10-03", "2029-09-22", "2030-09-12"),
    )

    /** 그 해의 기념일 목록 (날짜, 이름) */
    fun annivDates(year: Int): List<Pair<Calendar, String>> {
        val cfg = get()
        val out = mutableListOf<Pair<Calendar, String>>()
        fun cal(y: Int, md: String): Calendar? = runCatching {
            Calendar.getInstance().apply { time = YMD.parse("$y-$md")!! }
        }.getOrNull()
        for (a in cfg.anniversaries) {
            if (a.birth.isNotBlank()) {
                val b = runCatching { Calendar.getInstance().apply { time = YMD.parse(a.birth)!! } }.getOrNull() ?: continue
                val by = b.get(Calendar.YEAR)
                if (year == by) out += b to "출생"
                val fifty = (b.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 49) }
                if (fifty.get(Calendar.YEAR) == year) out += fifty to "50일"
                val hundred = (b.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 99) }
                if (hundred.get(Calendar.YEAR) == year) out += hundred to "백일"
                if (year == by + 1) cal(year, a.md)?.let { out += it to "돌" }
                if (year > by + 1) cal(year, a.md)?.let { out += it to a.name }
            } else {
                cal(year, a.md)?.let { out += it to a.name }
            }
        }
        val hs = cfg.anniv.holidays
        HOLIDAYS.forEach { (name, days) ->
            if (name in hs) days.filter { it.startsWith("$year-") }
                .forEach { d -> runCatching { out += Calendar.getInstance().apply { time = YMD.parse(d)!! } to name } }
        }
        if ("어린이날" in hs) cal(year, "05-05")?.let { out += it to "어린이날" }
        if ("크리스마스" in hs) cal(year, "12-25")?.let { out += it to "크리스마스" }
        return out
    }

    /** 이 날짜(촬영 시각)가 기념일 앞뒤 windowDays 안이면 그 이름 */
    fun annivFor(takenMs: Long): String? {
        val c = Calendar.getInstance().apply { timeInMillis = takenMs }
        val y = c.get(Calendar.YEAR)
        val win = get().anniv.windowDays
        val day = dayIndex(takenMs)
        for (yy in listOf(y, y - 1, y + 1)) {
            for ((cal, name) in annivDates(yy)) {
                if (kotlin.math.abs(dayIndex(cal.timeInMillis) - day) <= win) return name
            }
        }
        return null
    }

    fun dayIndex(ms: Long): Long {
        val tz = java.util.TimeZone.getDefault()
        return (ms + tz.getOffset(ms)) / (24L * 3600 * 1000)
    }

    // ---------- 원격 설정 (클로드가 GitHub 에서 수정) ----------
    /** 6시간마다 확인. 버전이 올라갔으면 받아서 저장하고 true. */
    fun checkRemote(): Boolean {
        val now = System.currentTimeMillis()
        if (now - Prefs.lastRemoteCheck < 6L * 3600 * 1000) return false
        Prefs.lastRemoteCheck = now
        return try {
            val conn = (URL(REMOTE_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 8000
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val remote = parse(JSONObject(text))
            if (remote.version > Prefs.remoteCfgVersion) {
                save(remote)
                Prefs.remoteCfgVersion = remote.version
                Prefs.structureChanged = true
                true
            } else false
        } catch (e: Exception) {
            false
        }
    }

    // ---------- JSON ----------
    fun toJson(c: AlbumConfig): JSONObject {
        val t = JSONObject()
        c.templates.forEach { (k, v) -> t.put(k, v) }
        val trip = JSONObject().put("minKm", c.trip.minKm).put("minNights", c.trip.minNights)
            .put("minPhotos", c.trip.minPhotos).put("gapDayH", c.trip.gapDayH).put("gapNightH", c.trip.gapNightH)
            .put("splitKm", c.trip.splitKm).put("holdKm", c.trip.holdKm).put("settleH", c.trip.settleH)
            .put("includeArchives", c.trip.includeArchives).put("placeLevel", c.trip.placeLevel)
            .put("topPlaces", c.trip.topPlaces)
        val an = JSONObject().put("windowDays", c.anniv.windowDays).put("minPhotos", c.anniv.minPhotos)
            .put("holidays", JSONArray(c.anniv.holidays))
        val list = JSONArray()
        c.anniversaries.forEach { list.put(JSONObject().put("name", it.name).put("md", it.md).put("birth", it.birth)) }
        val ev = JSONObject().put("minPhotos", c.event.minPhotos).put("maxHours", c.event.maxHours)
            .put("minAwayKm", c.event.minAwayKm).put("personRatio", c.event.personRatio)
        return JSONObject().put("version", c.version).put("templates", t).put("trip", trip)
            .put("anniv", an).put("anniversaries", list).put("event", ev)
    }

    fun parse(o: JSONObject): AlbumConfig {
        val d = defaults()
        val tj = o.optJSONObject("templates")
        val templates = d.templates.toMutableMap()
        tj?.keys()?.forEach { k -> templates[k] = tj.getString(k) }
        val tr = o.optJSONObject("trip") ?: JSONObject()
        val dt = d.trip
        val trip = TripCfg(
            tr.optDouble("minKm", dt.minKm), tr.optInt("minNights", dt.minNights), tr.optInt("minPhotos", dt.minPhotos),
            tr.optDouble("gapDayH", dt.gapDayH), tr.optDouble("gapNightH", dt.gapNightH), tr.optDouble("splitKm", dt.splitKm),
            tr.optDouble("holdKm", dt.holdKm), tr.optDouble("settleH", dt.settleH),
            tr.optBoolean("includeArchives", dt.includeArchives), tr.optString("placeLevel", dt.placeLevel),
            tr.optInt("topPlaces", dt.topPlaces),
        )
        val aj = o.optJSONObject("anniv") ?: JSONObject()
        val hol = aj.optJSONArray("holidays")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: d.anniv.holidays
        val anniv = AnnivCfg(aj.optInt("windowDays", d.anniv.windowDays), aj.optInt("minPhotos", d.anniv.minPhotos), hol)
        val la = o.optJSONArray("anniversaries")
        val annivs = if (la == null) d.anniversaries else (0 until la.length()).map {
            val x = la.getJSONObject(it)
            Anniv(x.getString("name"), x.getString("md"), x.optString("birth", ""))
        }
        val ej = o.optJSONObject("event") ?: JSONObject()
        val de = d.event
        val ev = EventCfg(
            ej.optInt("minPhotos", de.minPhotos), ej.optDouble("maxHours", de.maxHours),
            ej.optDouble("minAwayKm", de.minAwayKm), ej.optDouble("personRatio", de.personRatio),
        )
        return AlbumConfig(o.optInt("version", d.version), templates, trip, anniv, annivs, ev)
    }
}
