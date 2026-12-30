package com.photosorter.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 사진 분류. 실제 폴더 경로는 Albums(설정 파일 albums.json)의 템플릿으로 정한다.
 * rel 은 기본 템플릿이다. 의료서류는 보험 청구함 연동 때문에 경로가 고정이다.
 * 템플릿 변수: {yyyy} {MM} {place} {name}
 * v4(2단): 여러 분류가 한 앨범을 함께 쓸 수 있다 (일상·음식·풍경·반려동물 → 일상, 문서·필기·안내·레시피 → 문서).
 * 함께 쓰는 앨범은 폴더 이름만으로 분류를 알 수 없어서, Albums.targetOfFolder 가 대표 분류(일상·문서)로 본다.
 */
enum class Target(val label: String, val rel: String, val archive: Boolean) {
    PERSON("인물", "Pictures/{yyyy}/{yyyy}_인물", false),
    DAILY("일상", "Pictures/{yyyy}/{yyyy}_일상", false),
    FOOD("음식", "Pictures/{yyyy}/{yyyy}_일상", false),
    SCENERY("풍경", "Pictures/{yyyy}/{yyyy}_일상", false),
    PET("반려동물", "Pictures/{yyyy}/{yyyy}_일상", false),
    BLOG("블로그", "Pictures/{yyyy}/{yyyy}_블로그_{MM}월", false), // 복사본만 (블로그 모드·공유)
    TRIP("여행", "Pictures/{yyyy}/{yyyy}_여행_{MM}월_{place}", false),
    ANNIV("기념일", "Pictures/{yyyy}/{yyyy}_기념일_{name}", false),
    EVENT("행사", "Pictures/{yyyy}/{yyyy}_행사_{MM}월_{place}", false),
    RECEIPT("영수증", "Pictures/보관/보관_영수증_{yyyy}", true),
    NOTICE("안내·일정", "Pictures/보관/보관_문서", true),
    MEDICAL("의료서류", "Pictures/의료서류", true),
    DOC("문서", "Pictures/보관/보관_문서", true),
    NOTE("필기·책", "Pictures/보관/보관_문서", true),
    SCREEN("화면촬영", "Pictures/보관/보관_화면촬영", true),
    CARD("명함", "Pictures/보관/보관_명함", true),
    RECIPE("레시피·메뉴", "Pictures/보관/보관_문서", true),
    ID("신분·카드", "Pictures/보관/보관_신분", true);

    /** 사건 앨범(여행·기념일·행사)인지 */
    val isEvent get() = this == TRIP || this == ANNIV || this == EVENT

    /** 분류로 고를 수 있는 목적지 (사건 제외) */
    companion object {
        fun from(name: String?): Target? = entries.firstOrNull { it.name == name }
        fun labelOf(name: String?): String = from(name)?.label ?: "기타"
        val memories get() = entries.filter { !it.archive && !it.isEvent && it != BLOG }
        val archives get() = entries.filter { it.archive }
        val pickable get() = entries.filter { !it.isEvent && it != BLOG }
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
