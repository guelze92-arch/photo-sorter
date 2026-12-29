package com.photosorter.app

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import android.util.Base64
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * 취향 학습 (모두 폰 안에서)
 * - 작은 이미지 모델(MobileNet V3 Small)로 사진마다 '분위기 숫자'(임베딩)를 만든다.
 * - 고른 사진(학습용 앨범 + 확정한 하이라이트 + 하트)과 비슷할수록 취향 점수가 높다.
 * - 최근에 찍은 사진일수록 크게 반영해서, 관심사가 바뀌면(예: 출산 뒤 아기) 정렬도 따라간다.
 * - 패스한 사진과 비슷하면 조금 깎는다.
 */
object Taste {
    private const val MODEL = "mobilenet_v3_small.tflite"
    private const val HALF_LIFE_DAYS = 180.0
    private val lock = Any()
    private val runLock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = mutableMapOf<String, MutableMap<String, ByteArray>>()
    private val _progress = MutableStateFlow("")
    val progress: StateFlow<String> = _progress
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    @Volatile var unavailable = false
        private set

    private val MEMORY = setOf(
        Target.PERSON, Target.DAILY, Target.FOOD, Target.SCENERY, Target.PET,
        Target.TRIP, Target.ANNIV, Target.EVENT,
    ).map { it.name }.toSet()

    private val dir: File get() = File(Highlights.dirFile(), "emb").apply { mkdirs() }

    // ---------- 저장: 달마다 한 파일 (경로 → base64 바이트 임베딩), 학습용 앨범은 taste 파일 ----------
    private fun fileKey(path: String, taken: Long?): String =
        if (taken == null) "taste" else Highlights.monthKey(taken)

    private fun map(key: String): MutableMap<String, ByteArray> = synchronized(lock) {
        cache.getOrPut(key) {
            val m = mutableMapOf<String, ByteArray>()
            runCatching {
                val f = File(dir, "e-$key.json")
                if (f.exists()) {
                    val o = JSONObject(f.readText())
                    o.keys().forEach { k -> m[k] = Base64.decode(o.getString(k), Base64.NO_WRAP) }
                }
            }
            m
        }
    }

    private fun save(key: String) = synchronized(lock) {
        val m = cache[key] ?: return@synchronized
        val o = JSONObject()
        m.forEach { (k, v) -> o.put(k, Base64.encodeToString(v, Base64.NO_WRAP)) }
        val tmp = File(dir, "e-$key.json.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(File(dir, "e-$key.json"))) {
            File(dir, "e-$key.json").writeText(o.toString())
            tmp.delete()
        }
    }

    private fun emb(path: String): ByteArray? {
        val e = Catalog.get(path)
        if (e != null) map(Highlights.monthKey(e.taken))[path]?.let { return it }
        return map("taste")[path]
    }

    fun remap(old: String, new: String) = synchronized(lock) {
        val keys = (dir.listFiles()?.mapNotNull { Regex("e-(.+)\\.json").matchEntire(it.name)?.groupValues?.get(1) } ?: emptyList())
        for (k in keys) {
            val m = map(k)
            val v = m.remove(old) ?: continue
            m[new] = v
            save(k)
        }
    }

    // ---------- 학습용 앨범 ----------
    /** 폰의 사진 폴더 목록 (상대 경로, 장수). 이름에 '하이라이트'가 들어간 폴더가 먼저. */
    @Suppress("DEPRECATION")
    fun folders(ctx: Context): List<Pair<String, Int>> {
        val counts = mutableMapOf<String, Int>()
        listOf(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
        ).forEach { uri ->
            runCatching {
                ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val rp = c.getString(0) ?: continue
                        counts[rp] = (counts[rp] ?: 0) + 1
                    }
                }
            }
        }
        return counts.entries.map { it.key to it.value }
            .sortedWith(compareByDescending<Pair<String, Int>> { isHighlightName(it.first) }.thenBy { it.first })
    }

    fun isHighlightName(rp: String): Boolean {
        val n = rp.trimEnd('/').substringAfterLast('/').lowercase()
        return "하이라이트" in n || "highlight" in n || "베스트" in n || "best" in n
    }

    /** 처음엔 이름에 '하이라이트'가 들어간 폴더를 자동으로 고른다 */
    fun albums(ctx: Context): Set<String> {
        val saved = Prefs.tasteAlbums
        if (saved != null) return saved
        return folders(ctx).map { it.first }.filter(::isHighlightName).toSet()
    }

    @Suppress("DEPRECATION")
    private fun albumFiles(ctx: Context, rels: Set<String>): List<String> {
        if (rels.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        listOf(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
        ).forEach { uri ->
            runCatching {
                ctx.contentResolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.RELATIVE_PATH), null, null, null,
                )?.use { c ->
                    while (c.moveToNext()) {
                        val p = c.getString(0) ?: continue
                        val rp = c.getString(1) ?: continue
                        if (rp in rels) out += p
                    }
                }
            }
        }
        return out
    }

    // ---------- 계산 ----------
    private fun open(ctx: Context): ImageEmbedder? = try {
        val opts = ImageEmbedder.ImageEmbedderOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
            .setRunningMode(RunningMode.IMAGE)
            .setQuantize(true)
            .setL2Normalize(true)
            .build()
        ImageEmbedder.createFromOptions(ctx, opts)
    } catch (e: Throwable) {
        unavailable = true
        null
    }

    private fun bitmapOf(path: String): Bitmap? {
        if (!Gallery.isVideo(path)) return Classifier.loadBitmap(path, maxSide = 384)
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val raw = mmr.getScaledFrameAtTime(dur * 500, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 384, 384) ?: return null
            if (raw.config == Bitmap.Config.ARGB_8888) raw else raw.copy(Bitmap.Config.ARGB_8888, false).also { raw.recycle() }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun embedOne(em: ImageEmbedder, path: String): ByteArray? {
        val bmp = bitmapOf(path) ?: return null
        return try {
            val r = em.embed(BitmapImageBuilder(bmp).build())
            r.embeddingResult().embeddings().firstOrNull()?.quantizedEmbedding()
        } catch (e: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

    fun start(ctx: Context) {
        if (_running.value) return
        scope.launch { embedMissing(ctx.applicationContext, Int.MAX_VALUE) }
    }

    /** 학습용 앨범 사진, 그다음 추억 사진(최근 것부터) 중 아직 계산 안 된 것을 limit 장까지 */
    suspend fun embedMissing(ctx: Context, limit: Int): Int = runLock.withLock {
        _running.value = true
        var n = 0
        try {
            val albumTodo = albumFiles(ctx, albums(ctx)).filter { it !in map("taste") && File(it).exists() }
            val memTodo = Catalog.all().filter { it.cat in MEMORY && map(Highlights.monthKey(it.taken))[it.path] == null && File(it.path).exists() }
                .sortedByDescending { it.taken }
            val todo = (albumTodo.map { it to null } + memTodo.map { it.path to it.taken }).take(limit)
            if (todo.isEmpty()) {
                _progress.value = "학습할 사진을 모두 계산했어요"
                return@withLock 0
            }
            val em = open(ctx)
            if (em == null) {
                _progress.value = "이 폰에서 취향 모델을 열 수 없어요"
                return@withLock 0
            }
            try {
                val dirty = mutableSetOf<String>()
                todo.forEachIndexed { i, (path, taken) ->
                    if (i % 10 == 0) _progress.value = "취향 학습 중 ${i + 1} / ${todo.size}"
                    val v = embedOne(em, path) ?: return@forEachIndexed
                    val key = fileKey(path, taken)
                    map(key)[path] = v
                    dirty += key
                    n++
                    if (n % 100 == 0) { dirty.forEach { save(it) }; dirty.clear() }
                }
                dirty.forEach { save(it) }
            } finally {
                runCatching { em.close() }
            }
            _progress.value = "${n}장 학습했어요"
        } finally {
            _running.value = false
        }
        n
    }

    fun learnedCount(ctx: Context): Int = albumFiles(ctx, albums(ctx)).count { it in map("taste") }

    // ---------- 점수 ----------
    private fun cos(a: ByteArray, b: ByteArray): Float {
        val n = minOf(a.size, b.size)
        var dot = 0L; var na = 0L; var nb = 0L
        for (i in 0 until n) {
            val x = a[i].toInt(); val y = b[i].toInt()
            dot += x * y; na += x * x; nb += y * y
        }
        if (na == 0L || nb == 0L) return 0f
        return (dot / (sqrt(na.toDouble()) * sqrt(nb.toDouble()))).toFloat()
    }

    private fun recency(taken: Long): Double {
        val days = (System.currentTimeMillis() - taken) / 86_400_000.0
        return maxOf(0.25, exp(-days / HALF_LIFE_DAYS * Math.log(2.0)))
    }

    private class Ex(val v: ByteArray, val w: Double)

    /** 좋아한 예시(학습 앨범 + 확정 + 하트)와 싫어한 예시(패스) */
    private fun examples(ctx: Context): Pair<List<Ex>, List<Ex>> {
        val pos = mutableListOf<Ex>()
        val taste = map("taste")
        albumFiles(ctx, albums(ctx)).forEach { p ->
            taste[p]?.let { pos += Ex(it, recency(File(p).lastModified())) }
        }
        val chosen = (Highlights.allPicks().values.flatten() + Pick.months().flatMap { Pick.likes(it) }).distinct()
        chosen.forEach { p -> emb(p)?.let { pos += Ex(it, recency(Catalog.get(p)?.taken ?: File(p).lastModified()) * 1.5) } }
        val neg = Pick.months().take(6).flatMap { Pick.passed(it) }.take(400).mapNotNull { p -> emb(p)?.let { Ex(it, 1.0) } }
        return pos to neg
    }

    fun hasExamples(ctx: Context): Boolean = examples(ctx).first.isNotEmpty()

    /** 그 달 사진마다 취향 점수 (계산 안 된 사진은 빠짐). 좋아한 예시 중 가장 비슷한 5개의 가중 평균 − 패스와 닮은 정도 × 0.5 */
    fun scoreMonth(ctx: Context, month: String): Map<String, Float> {
        val (pos, neg) = examples(ctx)
        if (pos.isEmpty()) return emptyMap()
        val m = map(month)
        return m.mapValues { (_, v) ->
            val sims = pos.map { cos(v, it.v) to it.w }.sortedByDescending { it.first }.take(5)
            val wsum = sims.sumOf { it.second }
            val p = if (wsum > 0) sims.sumOf { it.first * it.second } / wsum else 0.0
            val q = neg.map { cos(v, it.v) }.sortedDescending().take(3).let { if (it.isEmpty()) 0.0 else it.average() }
            (p - 0.5 * q).toFloat()
        }
    }
}
