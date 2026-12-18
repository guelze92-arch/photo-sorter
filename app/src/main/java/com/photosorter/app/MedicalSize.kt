package com.photosorter.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * 무료 동기화 앱의 20MB 제한 대응: 의료서류 폴더의 큰 파일을 올릴 수 있는 크기로 바꾼다.
 * - 사진: 긴 변 4000px JPEG 로 다시 저장 (서류 글자는 충분히 선명)
 * - PDF : 페이지마다 JPEG 사진으로 나눔 (이름_p1.jpg, _p2.jpg …) — 보험 청구함은 사진도 읽음
 * - 원본은 Pictures/보관/보관_의료원본 에 그대로 보관 (지우지 않음)
 * - 비밀번호 걸린 PDF 는 열 수 없어서 원본 그대로 두고 알림
 */
object MedicalSize {
    const val LIMIT = 19L * 1024 * 1024 // 20MB 보다 살짝 작게

    private val root get() = Environment.getExternalStorageDirectory()
    private val medDir get() = File(root, Target.MEDICAL.rel)
    private val keepDir get() = File(root, "Pictures/보관/보관_의료원본")

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "heic", "heif", "webp")

    /** 의료서류 폴더를 훑어 큰 파일을 줄인다. 처리한 개수와 못 한 파일 이름을 돌려준다. */
    fun sweep(ctx: Context): Pair<Int, List<String>> {
        val big = medDir.listFiles()?.filter { it.isFile && it.length() > LIMIT } ?: return 0 to emptyList()
        var done = 0
        val failed = mutableListOf<String>()
        for (f in big) {
            val ok = when (f.extension.lowercase()) {
                in IMAGE_EXT -> shrinkImage(ctx, f)
                "pdf" -> splitPdf(ctx, f)
                else -> false
            }
            if (ok) done++ else failed += f.name
        }
        if (failed.isNotEmpty()) Notifier.simple(
            ctx, "의료서류가 너무 커요",
            "${failed.joinToString(", ")} — 20MB가 넘어 자동으로 못 올려요. 비밀번호 PDF면 Drive 앱으로 직접 올려주세요.",
        )
        return done to failed
    }

    private fun unique(dir: File, name: String): File {
        var f = File(dir, name)
        var i = 1
        while (f.exists()) {
            f = File(dir, name.substringBeforeLast('.') + "_$i." + name.substringAfterLast('.', "jpg"))
            i++
        }
        return f
    }

    /** 원본을 보관_의료원본으로 옮겨 두고, 줄인 파일을 의료서류에 둔다. */
    private fun keepOriginal(ctx: Context, f: File): File? {
        keepDir.mkdirs()
        val dest = unique(keepDir, f.name)
        val ok = f.renameTo(dest) || runCatching { f.copyTo(dest); f.delete() }.getOrDefault(false)
        if (!ok) return null
        MediaScannerConnection.scanFile(ctx, arrayOf(f.absolutePath, dest.absolutePath), null, null)
        Store.addIgnored(dest.absolutePath)
        return dest
    }

    private fun writeJpeg(bmp: Bitmap, out: File, quality: Int): Long {
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        return out.length()
    }

    private fun shrinkImage(ctx: Context, f: File): Boolean {
        for ((side, q) in listOf(4000 to 85, 3000 to 80, 2400 to 75)) {
            val bmp = Classifier.loadBitmap(f.absolutePath, maxSide = side) ?: return false
            val tmp = File(ctx.cacheDir, "shrink.jpg")
            val size = try { writeJpeg(bmp, tmp, q) } finally { bmp.recycle() }
            if (size in 1..LIMIT) {
                val orig = keepOriginal(ctx, f) ?: return false
                val out = unique(medDir, orig.nameWithoutExtension + ".jpg")
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
                out.setLastModified(System.currentTimeMillis())
                MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), null, null)
                return true
            }
        }
        return false
    }

    private fun splitPdf(ctx: Context, f: File): Boolean {
        val pages = mutableListOf<File>()
        try {
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { r ->
                    for (i in 0 until r.pageCount) {
                        r.openPage(i).use { page ->
                            // 200dpi (PDF 단위는 1/72 인치), 긴 변 최대 3500px
                            var scale = 200f / 72f
                            val longSide = maxOf(page.width, page.height) * scale
                            if (longSide > 3500f) scale *= 3500f / longSide
                            val w = (page.width * scale).toInt().coerceAtLeast(1)
                            val h = (page.height * scale).toInt().coerceAtLeast(1)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            Canvas(bmp).drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val tmp = File(ctx.cacheDir, "pdf_p${i + 1}.jpg")
                            try { writeJpeg(bmp, tmp, 85) } finally { bmp.recycle() }
                            pages += tmp
                        }
                    }
                }
            }
        } catch (e: Exception) {
            // 비밀번호 PDF 등: 열 수 없음
            pages.forEach { it.delete() }
            return false
        }
        if (pages.isEmpty() || pages.any { it.length() > LIMIT }) {
            pages.forEach { it.delete() }
            return false
        }
        val orig = keepOriginal(ctx, f) ?: run { pages.forEach { it.delete() }; return false }
        val now = System.currentTimeMillis()
        val outs = pages.mapIndexed { i, tmp ->
            val out = unique(medDir, "${orig.nameWithoutExtension}_p${i + 1}.jpg")
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
            out.setLastModified(now)
            out.absolutePath
        }
        MediaScannerConnection.scanFile(ctx, outs.toTypedArray(), null, null)
        outs.forEach { Store.addIgnored(it) }
        return true
    }
}
