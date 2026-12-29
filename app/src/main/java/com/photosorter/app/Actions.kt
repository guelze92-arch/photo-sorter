package com.photosorter.app

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.util.UUID

/** 실제 파일 이동과 기록. '모든 파일 접근' 권한으로 팝업 없이 동작한다. */
object Actions {

    /** 촬영 시각에 맞는 폴더 (월별·연도별 폴더 포함) */
    fun dirFor(t: Target, takenMs: Long = System.currentTimeMillis()): File = Albums.dir(t, takenMs)

    /** 촬영 시각: 갤러리 DB 의 DATE_TAKEN, 없으면 파일 수정 시각 */
    @Suppress("DEPRECATION")
    fun takenTime(ctx: Context, path: String): Long {
        try {
            ctx.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                arrayOf(MediaStore.MediaColumns.DATE_TAKEN),
                "${MediaStore.MediaColumns.DATA}=?", arrayOf(path), null,
            )?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) {
                    val t = c.getLong(0)
                    if (t > 0) return t
                }
            }
        } catch (e: Exception) {
            // 파일 시각으로
        }
        val lm = File(path).lastModified()
        return if (lm > 0) lm else System.currentTimeMillis()
    }

    /** 파일을 dir로 옮기고 새 경로를 돌려준다. 같은 이름이 있으면 _1, _2 를 붙인다. */
    fun moveFile(ctx: Context, srcPath: String, dir: File): String? {
        val src = File(srcPath)
        if (!src.exists()) return null
        val isNew = !dir.exists()
        if (isNew && !dir.mkdirs()) return null
        if (isNew && dir.absolutePath.contains("/Pictures/")) Store.addNewFolder(dir.name)
        if (Prefs.hideIdAlbum && dir.absolutePath == Albums.dir(Target.ID, System.currentTimeMillis()).absolutePath) {
            runCatching { File(dir, ".nomedia").let { if (!it.exists()) it.createNewFile() } }
        }
        var dest = File(dir, src.name)
        var i = 1
        while (dest.exists()) {
            val ext = if (src.extension.isEmpty()) "" else ".${src.extension}"
            dest = File(dir, "${src.nameWithoutExtension}_$i$ext")
            i++
        }
        val ok = src.renameTo(dest) || runCatching {
            src.copyTo(dest)
            dest.setLastModified(src.lastModified())
            src.delete()
        }.getOrDefault(false)
        if (!ok) return null
        // 옛 경로는 갤러리에서 지우고, 새 경로는 등록
        MediaScannerConnection.scanFile(ctx, arrayOf(src.absolutePath, dest.absolutePath), null, null)
        Store.remap(src.absolutePath, dest.absolutePath)
        Catalog.remap(src.absolutePath, dest.absolutePath)
        runCatching { Highlights.remap(src.absolutePath, dest.absolutePath) }
        runCatching { Pick.remap(src.absolutePath, dest.absolutePath) }
        runCatching { Taste.remap(src.absolutePath, dest.absolutePath) }
        return dest.absolutePath
    }

    private fun record(src: String, dest: String, t: Target, auto: Boolean) {
        Store.addHistory(MoveRecord(UUID.randomUUID().toString(), src, dest, t.name, System.currentTimeMillis(), auto))
    }

    fun move(ctx: Context, path: String, t: Target, auto: Boolean): Boolean {
        val dest = moveFile(ctx, path, dirFor(t, takenTime(ctx, path))) ?: return false
        record(path, dest, t, auto)
        return true
    }

    /** 미리보기 결과를 실제로 적용하고 자동 이동을 시작한다. */
    fun applyPending(ctx: Context): Int {
        var n = 0
        for (p in Store.pending()) {
            val t = Target.from(p.target) ?: continue
            if (move(ctx, p.path, t, auto = true)) n++
        }
        Store.clearPending()
        Prefs.previewMode = false
        return n
    }

    /** 검토함 결정. t == null 이면 기타(그대로 둠). */
    fun resolveReview(ctx: Context, item: ReviewItem, t: Target?) {
        if (t != null) {
            if (!move(ctx, item.path, t, auto = false)) {
                if (!File(item.path).exists()) Store.removeReview(item.path)
                return
            }
        } else {
            Store.addIgnored(item.path)
        }
        val leaning = Target.labelOf(item.leaning)
        val chosen = t?.label ?: "기타"
        if (leaning != chosen) {
            Store.addCorrection(Correction(leaning, chosen, false, System.currentTimeMillis()))
        }
        Store.removeReview(item.path)
    }

    /** 검토함 선택 → 목적지. kind 는 PERSON/DOC/MEDICAL/OTHER 또는 Target 이름. */
    fun targetFor(item: ReviewItem, kind: String): Target? {
        Target.from(kind)?.let { if (kind != "PERSON" && kind != "DOC" && kind != "MEDICAL") return it }
        return when (kind) {
            "PERSON" -> Target.PERSON
            "DOC" -> {
                val lean = Target.from(item.leaning)
                when {
                    lean != null && lean.archive && lean != Target.MEDICAL -> lean
                    item.receipt -> Target.RECEIPT
                    else -> Target.DOC
                }
            }
            "MEDICAL" -> Target.MEDICAL
            "OTHER" -> Target.DAILY // 기타 → 추억-일상
            else -> null
        }
    }

    /** 원래 폴더로 되돌린다. 되돌린 사진은 다시 자동 정리하지 않는다. */
    fun undo(ctx: Context, rec: MoveRecord): Boolean {
        val back = File(rec.src).parentFile ?: return false
        val p = moveFile(ctx, rec.dest, back) ?: return false
        Store.addIgnored(p)
        Store.removeHistory(rec.id)
        if (rec.auto) {
            Store.addCorrection(Correction(Target.labelOf(rec.target), "기타", true, System.currentTimeMillis()))
        }
        return true
    }

    /** 다른 분류 폴더로 바꾼다. */
    fun change(ctx: Context, rec: MoveRecord, t: Target): Boolean {
        if (t.name == rec.target) return true
        val p = moveFile(ctx, rec.dest, dirFor(t, takenTime(ctx, rec.dest))) ?: return false
        Store.updateHistory(rec.copy(dest = p, target = t.name))
        if (rec.auto) {
            Store.addCorrection(Correction(Target.labelOf(rec.target), t.label, true, System.currentTimeMillis()))
        }
        return true
    }
}
