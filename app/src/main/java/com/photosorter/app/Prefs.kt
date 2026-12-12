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
}
