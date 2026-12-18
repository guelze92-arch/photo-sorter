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
 * 의료서류 용량 맞추기
 * - 보험 청구함(Drive 도구)은 10MB 넘는 원본을 못 받고, 무료 동기화 앱은 20MB 넘으면 안 올린다.
 * - 사진: 긴 변을 줄여 JPEG 로 다시 저장 (서류 글자는 충분히 선명)
 * - PDF : 한 파일 그대로 다시 만든다 (쪽마다 JPEG 로 넣은 가벼운 PDF).
 *         보험 청구함이 묶음 PDF 를 서류별로 나누므로 쪽을 흩뜨리지 않는다.
 *         10MB 아래가 안 되면 20MB 아래라도 맞추고(청구함은 Drive 글자로 처리), 그것도 안 되면 쪽별 사진으로 나눈다.
 * - 원본은 Pictures/보관/보관_의료원본 에 그대로 보관 (지우지 않음)
 * - 비밀번호 걸린 PDF 는 열 수 없어서 원본 그대로 두고 알림
 */
object MedicalSize {
    const val LIMIT = 9L * 1024 * 1024 + 512 * 1024   // 보험 청구함 원본 보관 기준 (10MB 미만)
    const val SYNC_LIMIT = 19L * 1024 * 1024          // 무료 동기화 앱 기준 (20MB 미만)

    private val root get() = Environment.getExternalStorageDirectory()
    private val medDir get() = File(root, Target.MEDICAL.rel)
    private val keepDir get() = File(root, "Pictures/보관/보관_의료원본")

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "heic", "heif", "webp")

    /** 의료서류 폴더를 훑어 큰 파일을 줄인다. 처리한 개수와 못 한 파일 이름을 돌려준다. */
    fun sweep(ctx: Context): Pair<Int, List<String>> {
        val skip = Store.ignored()
        val big = medDir.listFiles()?.filter { it.isFile && it.length() > LIMIT && it.absolutePath !in skip }
            ?: return 0 to emptyList()
        var done = 0
        val failed = mutableListOf<String>()
        for (f in big) {
            val ok = when (f.extension.lowercase()) {
                in IMAGE_EXT -> shrinkImage(ctx, f)
                "pdf" -> compressPdf(ctx, f) || splitPdf(ctx, f)
                else -> false
            }
            if (ok) done++ else failed += f.name
        }
        if (failed.isNotEmpty()) Notifier.simple(
            ctx, "의료서류가 너무 커요",
            "${failed.joinToString(", ")} — 용량을 못 줄였어요(비밀번호 PDF 등). 20MB가 넘으면 Drive 앱으로 직접 올려주세요.",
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
                Store.addIgnored(out.absolutePath)
                return true
            }
        }
        return false
    }

    /** 쪽마다 JPEG 로 그려 한 PDF 로 다시 만든다. 10MB 아래 → 안 되면 20MB 아래. */
    private fun compressPdf(ctx: Context, f: File): Boolean {
        val tmp = File(ctx.cacheDir, "compressed.pdf")
        var best: Long = Long.MAX_VALUE
        for ((dpi, q) in listOf(150f to 75, 120f to 65, 100f to 55, 80f to 50)) {
            val size = try {
                renderToPdf(f, tmp, dpi, q)
            } catch (e: Exception) {
                tmp.delete(); return false // 비밀번호 PDF 등
            }
            best = size
            if (size in 1..LIMIT) break
        }
        if (best !in 1..SYNC_LIMIT) { tmp.delete(); return false }
        val orig = keepOriginal(ctx, f) ?: run { tmp.delete(); return false }
        val out = unique(medDir, orig.name)
        tmp.copyTo(out, overwrite = true)
        tmp.delete()
        out.setLastModified(System.currentTimeMillis())
        MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), arrayOf("application/pdf"), null)
        Store.addIgnored(out.absolutePath) // 다시 줄이지 않음
        return true
    }

    /** PDF 쪽들을 지정 dpi·품질의 JPEG 로 그려 새 PDF 를 쓴다. 쪽 크기(가로·세로)는 원본 그대로. */
    private fun renderToPdf(src: File, out: File, dpi: Float, quality: Int): Long {
        ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                JpegPdfWriter(out).use { w ->
                    for (i in 0 until r.pageCount) {
                        r.openPage(i).use { page ->
                            var scale = dpi / 72f
                            val longSide = maxOf(page.width, page.height) * scale
                            if (longSide > 2600f) scale *= 2600f / longSide
                            val pw = (page.width * scale).toInt().coerceAtLeast(1)
                            val ph = (page.height * scale).toInt().coerceAtLeast(1)
                            val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                            Canvas(bmp).drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val bytes = java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
                            bmp.recycle()
                            w.addPage(bytes, pw, ph, page.width.toFloat(), page.height.toFloat())
                        }
                    }
                }
            }
        }
        return out.length()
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

/** JPEG 이미지를 쪽마다 그대로 담는 최소 PDF 작성기 (DCTDecode, 다시 압축하지 않음) */
private class JpegPdfWriter(file: File) : java.io.Closeable {
    private val out = java.io.BufferedOutputStream(file.outputStream())
    private var pos = 0L
    private val offsets = mutableMapOf<Int, Long>()
    private val kids = mutableListOf<Int>()
    private var next = 3 // 1=Catalog, 2=Pages

    init {
        write("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n")
    }

    private fun write(s: String) = write(s.toByteArray(Charsets.ISO_8859_1))
    private fun write(b: ByteArray) { out.write(b); pos += b.size }
    private fun num(f: Float) = String.format(java.util.Locale.US, "%.2f", f)

    private fun obj(id: Int, body: () -> Unit) {
        offsets[id] = pos
        write("$id 0 obj\n")
        body()
        write("\nendobj\n")
    }

    fun addPage(jpeg: ByteArray, wPx: Int, hPx: Int, wPt: Float, hPt: Float) {
        val img = next++; val content = next++; val page = next++
        obj(img) {
            write("<< /Type /XObject /Subtype /Image /Width $wPx /Height $hPx /ColorSpace /DeviceRGB " +
                "/BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n")
            write(jpeg)
            write("\nendstream")
        }
        val cs = "q ${num(wPt)} 0 0 ${num(hPt)} 0 0 cm /Im0 Do Q"
        obj(content) { write("<< /Length ${cs.length} >>\nstream\n$cs\nendstream") }
        obj(page) {
            write("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${num(wPt)} ${num(hPt)}] " +
                "/Resources << /XObject << /Im0 $img 0 R >> >> /Contents $content 0 R >>")
        }
        kids += page
    }

    override fun close() {
        obj(1) { write("<< /Type /Catalog /Pages 2 0 R >>") }
        obj(2) { write("<< /Type /Pages /Kids [${kids.joinToString(" ") { "$it 0 R" }}] /Count ${kids.size} >>") }
        val xref = pos
        val size = next
        val sb = StringBuilder("xref\n0 $size\n0000000000 65535 f \n")
        for (i in 1 until size) {
            val off = offsets[i] ?: 0L
            sb.append(String.format(java.util.Locale.US, "%010d 00000 %s \n", off, if (offsets.containsKey(i)) "n" else "f"))
        }
        sb.append("trailer\n<< /Size $size /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        write(sb.toString())
        out.close()
    }
}
