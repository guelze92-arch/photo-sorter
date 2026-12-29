package com.photosorter.app

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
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
    val text: String = "",     // 서류 글자 검색용
    val best: Float? = null,   // 인물 사진 베스트 점수 (0~1)
)

/**
 * 분류 규칙 (모두 기기 안에서 처리)
 * 1) 얼굴이 기준 이상이면 추억-인물 (인물 우선). 웃음·눈뜸·선명도로 베스트 점수.
 * 2) 내 키워드 규칙 → 의료서류 → 작은 얼굴(인물 쪽 애매) 순서.
 * 3) 글자가 많으면 보관-*: 신분 > 화면촬영 > 영수증 > 명함 > 레시피 > 안내(QR 포함) > 필기 > 문서
 * 4) 글자가 적으면 추억-*: 반려동물 / 음식 / 풍경 / 일상 (사물 인식)
 * 민감도(1~5)가 높을수록 기준이 낮아져 과감하게 분류한다.
 */
class Classifier : AutoCloseable {
    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setMinFaceSize(0.03f)
            .build()
    )
    private val textRecognizer = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    private val labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
    private val barcode = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE, Barcode.FORMAT_AZTEC, Barcode.FORMAT_PDF417)
            .build()
    )

    suspend fun classify(path: String, sensitivity: Int, rules: List<Rule> = emptyList()): Classification? {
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
                val smile = faces.mapNotNull { it.smilingProbability }.average().orZero()
                val eyes = faces.flatMap { listOfNotNull(it.leftEyeOpenProbability, it.rightEyeOpenProbability) }
                    .average().orZero(0.5)
                val sharp = sharpness(bmp)
                val best = (0.4 * smile + 0.3 * eyes + 0.3 * sharp).toFloat()
                return Classification(Verdict.SURE, Target.PERSON, false, faces.size, 0, 0f, best = best)
            }

            val ocr = textRecognizer.process(image).await()
            val raw = ocr.text
            val chars = raw.count { !it.isWhitespace() }
            var boxArea = 0f
            for (block in ocr.textBlocks) {
                val r = block.boundingBox ?: continue
                boxArea += r.width().toFloat() * r.height().toFloat()
            }
            val textArea = (boxArea / area).coerceAtMost(1f)
            val receipt = RECEIPT_WORDS.count { raw.contains(it, ignoreCase = true) } >= 2
            val keepText = raw.take(3000)

            fun make(v: Verdict, t: Target?) =
                Classification(v, t, receipt, faces.size, chars, textArea, text = keepText)

            // 내 키워드 규칙 (글자가 조금이라도 있을 때)
            if (chars > 0) {
                val flat = raw.replace(Regex("\\s"), "")
                for (rule in rules) {
                    val k = rule.keyword.replace(Regex("\\s"), "")
                    if (k.isNotEmpty() && flat.contains(k, ignoreCase = true)) {
                        Target.from(rule.target)?.let { return make(Verdict.SURE, it) }
                    }
                }
            }

            // 의료서류: 보험 청구 연동 — 기존 규칙 그대로
            val med = medicalScore(raw)
            if (med >= MED_SURE) return make(Verdict.SURE, Target.MEDICAL)
            if (med >= MED_UNSURE && chars >= CHAR_T[s] / 2) return make(Verdict.UNSURE, Target.MEDICAL)

            // 작은 얼굴: 인물 쪽으로 애매
            if (faces.isNotEmpty()) return make(Verdict.UNSURE, Target.PERSON)

            val labels = labeler.process(image).await().map { it.text to it.confidence }
            val codes = runCatching { barcode.process(image).await() }.getOrDefault(emptyList())

            val isDoc = chars >= CHAR_T[s] && textArea >= AREA_T[s]
            val maybeDoc = chars >= CHAR_T[s] / 2 && textArea >= AREA_T[s] / 2
            if (isDoc || maybeDoc || codes.isNotEmpty()) {
                val sub = docType(raw, labels, receipt, codes.isNotEmpty())
                return make(if (isDoc || codes.isNotEmpty()) Verdict.SURE else Verdict.UNSURE, sub)
            }
            // 얼굴 감지가 놓친 인물 사진(옆모습·뒷모습·아기 등)을 사물 라벨로 한 번 더 잡는다
            if (has(labels, PERSON_LABELS, 0.75f) > 0f) return make(Verdict.UNSURE, Target.PERSON)
            return make(Verdict.SURE, memoryType(labels))
        } finally {
            bmp.recycle()
        }
    }

    /**
     * 동영상: 영상 전체에서 고르게 장면 5개를 뽑아 얼굴을 찾는다.
     * 절반 이상 장면에 얼굴 → 인물 확실, 1장면 이상 → 인물 애매, 없으면 가운데 장면 사물로 일상(음식·풍경 포함).
     */
    suspend fun classifyVideo(path: String, sensitivity: Int): Classification? {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(path)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            if (durMs <= 0) return null
            val s = sensitivity.coerceIn(1, 5) - 1
            val count = 5
            var frames = 0
            var faceFrames = 0
            var anyFace = 0
            var labels: List<Pair<String, Float>> = emptyList()
            for (i in 0 until count) {
                val tUs = durMs * 1000L * (2 * i + 1) / (2 * count)
                val raw = mmr.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 960, 960) ?: continue
                val bmp = if (raw.config == Bitmap.Config.ARGB_8888) raw else (raw.copy(Bitmap.Config.ARGB_8888, false) ?: raw)
                try {
                    frames++
                    val area = (bmp.width.toFloat() * bmp.height.toFloat()).coerceAtLeast(1f)
                    val faces = faceDetector.process(InputImage.fromBitmap(bmp, 0)).await()
                    val maxFace = faces.maxOfOrNull {
                        it.boundingBox.width().toFloat() * it.boundingBox.height().toFloat() / area
                    } ?: 0f
                    if (faces.isNotEmpty()) anyFace++
                    if (faces.isNotEmpty() && maxFace >= FACE_SURE[s]) faceFrames++
                    // 가운데 장면의 사물 라벨: 사람이 없는 영상의 추억 종류 판정용
                    if (i == count / 2) {
                        labels = runCatching { labeler.process(InputImage.fromBitmap(bmp, 0)).await().map { it.text to it.confidence } }
                            .getOrDefault(emptyList())
                    }
                } finally {
                    if (bmp !== raw) bmp.recycle()
                    raw.recycle()
                }
            }
            if (frames == 0) return null
            return when {
                faceFrames * 2 >= frames -> Classification(Verdict.SURE, Target.PERSON, false, faceFrames, 0, 0f)
                anyFace >= 1 -> Classification(Verdict.UNSURE, Target.PERSON, false, anyFace, 0, 0f)
                // 사람이 없는 영상도 추억(일상)으로 정리
                else -> Classification(Verdict.SURE, memoryType(labels), false, 0, 0, 0f)
            }
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { mmr.release() }
        }
    }

    /** 서류 종류만 다시 판정 (구조 이사용). 얼굴 검사 생략. */
    suspend fun docOnly(path: String): Pair<Target, String> {
        val bmp = loadBitmap(path) ?: return Target.DOC to ""
        return try {
            val image = InputImage.fromBitmap(bmp, 0)
            val raw = textRecognizer.process(image).await().text
            if (medicalScore(raw) >= MED_SURE) return Target.MEDICAL to raw.take(3000)
            val labels = labeler.process(image).await().map { it.text to it.confidence }
            val codes = runCatching { barcode.process(image).await() }.getOrDefault(emptyList())
            val receipt = RECEIPT_WORDS.count { raw.contains(it, ignoreCase = true) } >= 2
            docType(raw, labels, receipt, codes.isNotEmpty()) to raw.take(3000)
        } catch (e: Exception) {
            Target.DOC to ""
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
        labeler.close()
        barcode.close()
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

        // ---- 서류 종류 ----
        private val ID_WORDS = listOf("주민등록증", "운전면허", "여권", "PASSPORT", "외국인등록", "신분증", "학생증", "사원증")
        private val ID_NUM = Regex("\\d{6}\\s?-\\s?[1-4]\\d{6}")
        private val CARD_NUM = Regex("\\d{4}[- ]\\d{4}[- ]\\d{4}[- ]\\d{4}")
        private val PHONE = Regex("0\\d{1,2}[-. ]\\d{3,4}[-. ]\\d{4}")
        private val EMAIL = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        private val CARD_HINT = listOf("Tel", "TEL", "T.", "M.", "E.", "Mobile", "대표", "팀장", "과장", "부장", "이사", "주임", "대리")
        private val RECIPE_WORDS = listOf("재료", "조리", "큰술", "작은술", "레시피", "분량", "인분", "메뉴", "볶", "끓", "양념", "MENU")
        private val NOTICE_WORDS = listOf(
            "일시", "장소", "안내", "공지", "행사", "초대", "예약", "티켓", "입장", "좌석", "신청", "접수",
            "마감", "일정", "가정통신문", "어린이집", "유치원", "알림장", "예방접종", "공연", "출발", "도착",
        )
        private val DATE_PAT = Regex("(\\d{1,2}\\s?월\\s?\\d{1,2}\\s?일)|(\\d{4}[./-]\\d{1,2}[./-]\\d{1,2})")
        private val TIME_PAT = Regex("\\d{1,2}:\\d{2}")
        private val SCREEN_LABELS = setOf("Monitor", "Screen", "Computer", "Television", "Laptop", "Display device", "Computer monitor")
        private val NOTE_LABELS = setOf("Whiteboard", "Blackboard", "Book", "Handwriting", "Notebook", "Chalk", "Paper")

        // ---- 추억 종류 (ML Kit 기본 사물 라벨) ----
        private val PERSON_LABELS = setOf(
            "Person", "Baby", "Child", "Toddler", "Infant", "Selfie", "Smile", "Girl", "Boy", "Face", "Eyelash", "Beard",
        )
        private val PET_LABELS = setOf("Dog", "Cat", "Pet", "Bird", "Rabbit", "Hamster", "Fish")
        private val FOOD_LABELS = setOf(
            "Food", "Cuisine", "Dish", "Meal", "Dessert", "Cake", "Bread", "Fruit", "Vegetable", "Pizza",
            "Noodle", "Soup", "Sushi", "Coffee", "Drink", "Cookie", "Pasta", "Hamburger", "Salad", "Rice",
        )
        private val SCENERY_LABELS = setOf(
            "Sky", "Mountain", "Beach", "Sea", "Lake", "River", "Sunset", "Cloud", "Waterfall", "Forest",
            "Snow", "Field", "Landscape", "Ocean", "Cliff", "Park", "Garden", "Flower",
        )

        private fun has(labels: List<Pair<String, Float>>, set: Set<String>, min: Float) =
            labels.filter { it.first in set && it.second >= min }.maxOfOrNull { it.second } ?: 0f

        fun docType(raw: String, labels: List<Pair<String, Float>>, receipt: Boolean, hasCode: Boolean): Target {
            val flat = raw.replace(Regex("\\s"), "")
            if (ID_NUM.containsMatchIn(raw) || ID_WORDS.any { flat.contains(it, ignoreCase = true) } ||
                (CARD_NUM.containsMatchIn(raw) && !receipt)
            ) return Target.ID
            if (has(labels, SCREEN_LABELS, 0.6f) > 0f) return Target.SCREEN
            if (receipt) return Target.RECEIPT
            val chars = flat.length
            if (chars in 1..250 && PHONE.containsMatchIn(raw) &&
                (EMAIL.containsMatchIn(raw) || CARD_HINT.any { raw.contains(it) })
            ) return Target.CARD
            if (RECIPE_WORDS.count { flat.contains(it, ignoreCase = true) } >= 2) return Target.RECIPE
            var notice = NOTICE_WORDS.count { flat.contains(it) }
            if (DATE_PAT.containsMatchIn(raw)) notice++
            if (TIME_PAT.containsMatchIn(raw)) notice++
            if (hasCode || notice >= 3) return Target.NOTICE
            if (has(labels, NOTE_LABELS - "Paper", 0.6f) > 0f) return Target.NOTE
            return Target.DOC
        }

        fun memoryType(labels: List<Pair<String, Float>>): Target {
            val pet = has(labels, PET_LABELS, 0.7f)
            val food = has(labels, FOOD_LABELS, 0.7f)
            val scenery = has(labels, SCENERY_LABELS, 0.7f)
            val top = maxOf(pet, food, scenery)
            return when {
                top <= 0f -> Target.DAILY
                top == pet -> Target.PET
                top == food -> Target.FOOD
                else -> Target.SCENERY
            }
        }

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

        private fun Double.orZero(def: Double = 0.0): Double = if (isNaN()) def else this

        /** 선명도 0~1: 축소 흑백 이미지의 라플라시안 분산 */
        fun sharpness(src: Bitmap): Double {
            val w = 256
            val h = (src.height * w / src.width.toFloat()).toInt().coerceAtLeast(8)
            val small = Bitmap.createScaledBitmap(src, w, h, true)
            val px = IntArray(w * h)
            small.getPixels(px, 0, w, 0, 0, w, h)
            if (small != src) small.recycle()
            val g = DoubleArray(px.size) { i ->
                val c = px[i]
                0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)
            }
            var sum = 0.0
            var sq = 0.0
            var n = 0
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                val lap = g[i - 1] + g[i + 1] + g[i - w] + g[i + w] - 4 * g[i]
                sum += lap; sq += lap * lap; n++
            }
            if (n == 0) return 0.0
            val mean = sum / n
            val variance = sq / n - mean * mean
            return variance / (variance + 300.0)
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
