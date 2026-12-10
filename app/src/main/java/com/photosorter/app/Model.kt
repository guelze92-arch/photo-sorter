package com.photosorter.app

/** 사진이 옮겨질 수 있는 목적지. "기타"는 옮기지 않으므로 여기에 없다. */
enum class Target(val label: String, val rel: String) {
    PERSON("인물", "Pictures/인물"),
    DOC("서류·문서", "Pictures/서류/문서"),
    RECEIPT("서류·영수증", "Pictures/서류/영수증"),
    MEDICAL("의료서류", "Pictures/의료서류");

    companion object {
        fun from(name: String?): Target? = entries.firstOrNull { it.name == name }
        fun labelOf(name: String?): String = from(name)?.label ?: "기타"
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
