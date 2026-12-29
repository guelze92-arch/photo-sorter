package com.photosorter.app

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    }

    private fun b(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun setB(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()

    var autoEnabled: Boolean
        get() = b("auto", true)
        set(v) = setB("auto", v)

    /** 첫 실행 미리보기 모드: 옮기지 않고 결과만 모음 */
    var previewMode: Boolean
        get() = b("preview", true)
        set(v) = setB("preview", v)

    var srcCamera: Boolean
        get() = b("src_camera", true)
        set(v) = setB("src_camera", v)

    var srcDownload: Boolean
        get() = b("src_download", true)
        set(v) = setB("src_download", v)

    var srcKakao: Boolean
        get() = b("src_kakao", true)
        set(v) = setB("src_kakao", v)

    var notify: Boolean
        get() = b("notify", true)
        set(v) = setB("notify", v)

    /** 1(신중) ~ 5(과감) */
    var sensitivity: Int
        get() = sp.getInt("sensitivity", 4)
        set(v) = sp.edit().putInt("sensitivity", v.coerceIn(1, 5)).apply()

    /** 이 시각(초) 이후에 추가된 사진만 처리. 0이면 첫 실행. */
    var watermark: Long
        get() = sp.getLong("watermark", 0L)
        set(v) = sp.edit().putLong("watermark", v).apply()

    var lastRun: Long
        get() = sp.getLong("last_run", 0L)
        set(v) = sp.edit().putLong("last_run", v).apply()

    var lastSummaryDay: String
        get() = sp.getString("last_summary", "") ?: ""
        set(v) = sp.edit().putString("last_summary", v).apply()

    var reviewMode: String
        get() = sp.getString("review_mode", "swipe") ?: "swipe"
        set(v) = sp.edit().putString("review_mode", v).apply()

    /** 애매한 사진도 AI 추정대로 자동 이동 (철학: 자동화 우선) */
    var autoUnsure: Boolean
        get() = b("auto_unsure", true)
        set(v) = setB("auto_unsure", v)

    /** v1.1 폴더 구조로 이사 완료 여부 */
    var migratedV2: Boolean
        get() = b("migrated_v2", false)
        set(v) = setB("migrated_v2", v)

    var migratedCount: Int
        get() = sp.getInt("migrated_count", 0)
        set(v) = sp.edit().putInt("migrated_count", v).apply()

    /** 동영상 정리 (인물 영상 → 같은 추억-인물 월별 앨범) */
    var videoEnabled: Boolean
        get() = b("video", true)
        set(v) = setB("video", v)

    var videoWatermark: Long
        get() = sp.getLong("video_watermark", 0L)
        set(v) = sp.edit().putLong("video_watermark", v).apply()

    // ---------- 앨범 구조 설정 / 사건 ----------
    var lastRemoteCheck: Long
        get() = sp.getLong("last_remote_check", 0L)
        set(v) = sp.edit().putLong("last_remote_check", v).apply()

    var remoteCfgVersion: Int
        get() = sp.getInt("remote_cfg_version", Albums.SHIPPED_VERSION)
        set(v) = sp.edit().putInt("remote_cfg_version", v).apply()

    /** 구조 설정이 바뀌어 재정리 미리보기가 필요함 */
    var structureChanged: Boolean
        get() = b("structure_changed", false)
        set(v) = setB("structure_changed", v)

    /** 연도 구조(v3)로 첫 재정리를 했는지 */
    var yearLayoutApplied: Boolean
        get() = b("year_layout", false)
        set(v) = setB("year_layout", v)

    var homeConfirmed: Boolean
        get() = b("home_confirmed", false)
        set(v) = setB("home_confirmed", v)

    /** '여행 아님'으로 표시한 장소 (위도,경도;...) */
    var notTripPlaces: String
        get() = sp.getString("not_trip", "") ?: ""
        set(v) = sp.edit().putString("not_trip", v).apply()

    // ---------- 하이라이트 / 위젯 ----------
    /** 하이라이트 후보 준비 알림을 보낸 달 (yyyy-MM) */
    var highlightNotified: String
        get() = sp.getString("hl_notified", "") ?: ""
        set(v) = sp.edit().putString("hl_notified", v).apply()

    /** 위젯이 오늘 보여주는 사진과 그 날짜(dayIndex) */
    var widgetPath: String
        get() = sp.getString("widget_path", "") ?: ""
        set(v) = sp.edit().putString("widget_path", v).apply()

    var widgetDay: Long
        get() = sp.getLong("widget_day", -1L)
        set(v) = sp.edit().putLong("widget_day", v).apply()

    /** 취향 학습용 앨범 (상대 경로). null 이면 이름에 '하이라이트'가 든 폴더를 자동으로 */
    var tasteAlbums: Set<String>?
        get() = if (sp.contains("taste_albums")) sp.getStringSet("taste_albums", emptySet())?.toSet() else null
        set(v) = if (v == null) sp.edit().remove("taste_albums").apply() else sp.edit().putStringSet("taste_albums", v).apply()

    /** 훑어보기를 취향순으로 */
    var tasteSort: Boolean
        get() = b("taste_sort", true)
        set(v) = setB("taste_sort", v)

    /** 보관_신분 앨범을 갤러리·구글 포토 백업에서 숨김 (.nomedia) */
    var hideIdAlbum: Boolean
        get() = b("hide_id_album", false)
        set(v) = setB("hide_id_album", v)

    var layoutVersion: Int
        get() = sp.getInt("layout_version", 1)
        set(v) = sp.edit().putInt("layout_version", v).apply()

    /** 사건 탭 분석 범위: true=전체 사진, false=최근 1년 */
    var analysisAll: Boolean
        get() = b("analysis_all", true)
        set(v) = setB("analysis_all", v)

    /** 분석할 때 아직 분류 안 된 사진도 AI로 분류 */
    var analysisClassify: Boolean
        get() = b("analysis_classify", true)
        set(v) = setB("analysis_classify", v)
}
