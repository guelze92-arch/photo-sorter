package com.photosorter.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Period { NONE, MONTH, YEAR }

/**
 * 사진이 옮겨질 목적지. v1.1 구조: 추억-* / 보관-*
 * 의료서류는 보험 청구함 연동(동기화 앱 → Drive)을 위해 경로를 바꾸지 않는다.
 * rel 은 고정 폴더이거나, 기간 폴더의 앞부분이다 (예: 추억-인물 + -2026-12).
 */
enum class Target(val label: String, val rel: String, val archive: Boolean, val period: Period = Period.NONE) {
    PERSON("인물", "Pictures/추억-인물", false, Period.MONTH),
    DAILY("일상", "Pictures/추억-일상", false),
    FOOD("음식", "Pictures/추억-음식", false),
    SCENERY("풍경", "Pictures/추억-풍경", false),
    PET("반려동물", "Pictures/추억-반려동물", false),
    RECEIPT("영수증", "Pictures/보관-영수증", true, Period.MONTH),
    MEDICAL("의료서류", "Pictures/의료서류", true),
    DOC("문서", "Pictures/보관-문서", true),
    NOTE("필기·책", "Pictures/보관-필기", true),
    NOTICE("안내·일정", "Pictures/보관-안내", true),
    SCREEN("화면촬영", "Pictures/보관-화면촬영", true),
    CARD("명함", "Pictures/보관-명함", true),
    RECIPE("레시피·메뉴", "Pictures/보관-레시피", true),
    ID("신분·카드", "Pictures/보관-신분", true);

    /** 촬영 시각에 맞는 실제 폴더 경로 (Pictures/... 상대경로) */
    fun relFor(takenMs: Long): String = when (period) {
        Period.NONE -> rel
        Period.MONTH -> rel + "-" + SimpleDateFormat("yyyy-MM", Locale.KOREA).format(Date(takenMs))
        Period.YEAR -> rel + "-" + SimpleDateFormat("yyyy", Locale.KOREA).format(Date(takenMs))
    }

    companion object {
        fun from(name: String?): Target? = entries.firstOrNull { it.name == name }
        fun labelOf(name: String?): String = from(name)?.label ?: "기타"
        val memories get() = entries.filter { !it.archive }
        val archives get() = entries.filter { it.archive }
    }
}

/** 이동 기록 (되돌리기용, 30일 보관) */
data class MoveRecord(
    val id: String,
    val src: String,
    val dest: String,
    val target: String,
    val time: Long,
    val auto: Boolean,
)

/** 검토함 항목: 이동하지 않고 원래 자리에 둔 애매한 사진 */
data class ReviewItem(
    val path: String,
    val leaning: String, // AI가 기울었던 분류 (Target 이름, 없으면 "")
    val receipt: Boolean,
    val time: Long,
)

/** 미리보기 모드에서 '옮길 예정'으로 모아둔 항목 */
data class PendingItem(
    val path: String,
    val target: String,
    val time: Long,
)

/** 분류 수정 통계 (auto=true: 자동 이동을 사람이 고친 것) */
data class Correction(
    val from: String,
    val to: String,
    val auto: Boolean,
    val time: Long,
)

/** 내 분류 규칙: 사진 속 글자에 keyword 가 있으면 target 으로 */
data class Rule(val keyword: String, val target: String)

/** 베스트 사진 후보 점수 */
data class BestShot(val path: String, val score: Float, val taken: Long)
