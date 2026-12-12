package com.photosorter.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 사진 분류. 실제 폴더 경로는 Albums(설정 파일 albums.json)의 템플릿으로 정한다.
 * rel 은 기본 템플릿이다. 의료서류는 보험 청구함 연동 때문에 경로가 고정이다.
 * 템플릿 변수: {yyyy} {MM} {place} {name}
 */
enum class Target(val label: String, val rel: String, val archive: Boolean) {
    PERSON("인물", "Pictures/{yyyy}/{yyyy} 추억-인물 {MM}월", false),
    DAILY("일상", "Pictures/{yyyy}/{yyyy} 추억-일상", false),
    FOOD("음식", "Pictures/{yyyy}/{yyyy} 추억-음식", false),
    SCENERY("풍경", "Pictures/{yyyy}/{yyyy} 추억-풍경", false),
    PET("반려동물", "Pictures/{yyyy}/{yyyy} 추억-반려동물", false),
    TRIP("여행", "Pictures/{yyyy}/{yyyy} 여행-{MM}월 {place}", false),
    ANNIV("기념일", "Pictures/{yyyy}/{yyyy} 기념일-{name}", false),
    EVENT("행사", "Pictures/{yyyy}/{yyyy} 행사-{MM}월 {place}", false),
    RECEIPT("영수증", "Pictures/{yyyy}/{yyyy} 보관-영수증 {MM}월", true),
    NOTICE("안내·일정", "Pictures/{yyyy}/{yyyy} 보관-안내", true),
    MEDICAL("의료서류", "Pictures/의료서류", true),
    DOC("문서", "Pictures/보관-문서", true),
    NOTE("필기·책", "Pictures/보관-필기", true),
    SCREEN("화면촬영", "Pictures/보관-화면촬영", true),
    CARD("명함", "Pictures/보관-명함", true),
    RECIPE("레시피·메뉴", "Pictures/보관-레시피", true),
    ID("신분·카드", "Pictures/보관-신분", true);

    /** 사건 앨범(여행·기념일·행사)인지 */
    val isEvent get() = this == TRIP || this == ANNIV || this == EVENT

    /** 분류로 고를 수 있는 목적지 (사건 제외) */
    companion object {
        fun from(name: String?): Target? = entries.firstOrNull { it.name == name }
        fun labelOf(name: String?): String = from(name)?.label ?: "기타"
        val memories get() = entries.filter { !it.archive && !it.isEvent }
        val archives get() = entries.filter { it.archive }
        val pickable get() = entries.filter { !it.isEvent }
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
