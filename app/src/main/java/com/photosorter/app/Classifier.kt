package com.photosorter.app

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import kotlinx.coroutines.tasks.await
import java.io.File

enum class Verdict { SURE, UNSURE, OTHER }

data class Classification(
    val verdict: Verdict,
    val target: Target?,
    val receipt: Boolean,
    val faces: Int,
    val chars: Int,
    val textArea: Float,
)

/**
 * 분류 규칙 (모두 기기 안에서 처리)
 * 1) 얼굴이 있으면 인물 우선. 얼굴이 기준보다 작으면 검토함.
 * 2) 얼굴이 없고 글자가 충분히 많고 넓게 퍼져 있으면 서류.
 *    영수증 키워드가 2개 이상이면 서류/영수증.
 * 3) 기준의 절반 이상이면 검토함, 그보다 적으면 기타(그대로 둠).
 * 민감도(1~5)가 높을수록 기준이 낮아져 과감하게 분류한다.
 */
class Classifier : AutoCloseable {
    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f)
            .build()
    )
    private val textRecognizer = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())

    suspend fun classify(path: String, sensitivity: Int): Classification? {
        val bmp = loadBitmap(path) ?: return null
        try {
            val s = sensitivity.coerceIn(1, 5) - 1
            val image = InputImage.fromBitmap(bmp, 0)
            val area = (bmp.width.toFloat() * bmp.height.toFloat()).coerceAtLeast(1f)

            val faces = faceDetector.process(image).await()
            val maxFace = faces.maxOfOrNull {
                it.boundingBox.width().toFloat() * it.boundingBox.height().toFloat() / area
            } ?: 0f
            if (faces.isNotEmpty() && maxFace >= FACE_SURE[s]) {
                return Classification(Verdict.SURE, Target.PERSON, false, faces.size, 0, 0f)
            }

            val text = textRecognizer.process(image).await()
            val chars = text.text.count { !it.isWhitespace() }
            var boxArea = 0f
            for (block in text.textBlocks) {
                val r = block.boundingBox ?: continue
                boxArea += r.width().toFloat() * r.height().toFloat()
            }
            val textArea = (boxArea / area).coerceAtMost(1f)
            val hits = RECEIPT_WORDS.count { text.text.contains(it, ignoreCase = true) }
            val receipt = hits >= 2
            val docTarget = if (receipt) Target.RECEIPT else Target.DOC

            // 의료서류: 병원·약국 서류 단어 점수가 높으면 인물/서류보다 우선
            val med = medicalScore(text.text)
            if (med >= MED_SURE) {
                return Classification(Verdict.SURE, Target.MEDICAL, receipt, faces.size, chars, textArea)
            }
            if (med >= MED_UNSURE && chars >= CHAR_T[s] / 2) {
                return Classification(Verdict.UNSURE, Target.MEDICAL, receipt, faces.size, chars, textArea)
            }

            if (faces.isNotEmpty()) {
                return Classification(Verdict.UNSURE, Target.PERSON, receipt, faces.size, chars, textArea)
            }
            return when {
                chars >= CHAR_T[s] && textArea >= AREA_T[s] ->
                    Classification(Verdict.SURE, docTarget, receipt, 0, chars, textArea)
                chars >= CHAR_T[s] / 2 && textArea >= AREA_T[s] / 2 ->
                    Classification(Verdict.UNSURE, docTarget, receipt, 0, chars, textArea)
                else ->
                    Classification(Verdict.OTHER, null, receipt, 0, chars, textArea)
            }
        } finally {
            bmp.recycle()
        }
    }

    /** 예전 사진 훑기용: 얼굴 검사 없이 글자만 읽어 의료서류 점수를 낸다. */
    suspend fun medicalOnly(path: String): Int {
        val bmp = loadBitmap(path, maxSide = 1600) ?: return 0
        return try {
            val text = textRecognizer.process(InputImage.fromBitmap(bmp, 0)).await()
            medicalScore(text.text)
        } catch (e: Exception) {
            0
        } finally {
            bmp.recycle()
        }
    }

    override fun close() {
        faceDetector.close()
        textRecognizer.close()
    }

    companion object {
        // 민감도 1..5 별 기준값 (실사용하며 조정 예정)
        private val FACE_SURE = floatArrayOf(0.02f, 0.01f, 0.004f, 0.001f, 0f)
        private val CHAR_T = intArrayOf(80, 60, 40, 30, 20)
        private val AREA_T = floatArrayOf(0.15f, 0.12f, 0.08f, 0.06f, 0.04f)

        private val RECEIPT_WORDS = listOf(
            "영수증", "합계", "결제", "승인", "카드", "부가세", "과세", "금액",
            "가맹점", "거래일시", "사업자", "TOTAL", "VAT",
        )

        const val MED_SURE = 4
        const val MED_UNSURE = 2

        // 2점: 병원·약국 서류에만 거의 나오는 말 / 1점: 자주 같이 나오는 말
        private val MED_STRONG = listOf(
            "진료비", "진단서", "소견서", "입퇴원", "요양기관", "본인부담", "공단부담", "비급여",
            "처방전", "약제비", "조제", "세부산정", "세부내역", "진료기간", "질병분류", "상병",
            "수술확인서", "통원확인서", "진료확인서", "건강보험", "의료급여",
        )
        private val MED_WEAK = listOf(
            "병원", "의원", "약국", "치과", "한의원", "환자", "진료과", "외래", "입원", "급여",
            "수납", "영수증", "주치의", "의사", "면허번호",
        )
        private val KCD = Regex("\\b[A-Z][0-9]{2}\\.[0-9]")

        fun medicalScore(raw: String): Int {
            val t = raw.replace(Regex("\\s"), "")
            var score = MED_STRONG.count { t.contains(it) } * 2 + MED_WEAK.count { t.contains(it) }
            if (KCD.containsMatchIn(raw)) score += 2
            return score
        }

        fun loadBitmap(path: String, maxSide: Int = 1280): Bitmap? = try {
            val src = ImageDecoder.createSource(File(path))
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = maxSide.toFloat() / maxOf(w, h)
                if (scale < 1f) {
                    decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: Exception) {
            null
        }
    }
}
