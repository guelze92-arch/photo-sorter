package com.photosorter.app

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** 새 사진을 찾아 분류하고 처리한다. 자동(Worker)과 '지금 확인' 버튼이 함께 쓴다. */
object Scanner {
    private val mutex = Mutex()
    private const val DELAY_SEC = 600L // 촬영 10분 뒤부터 처리
    private const val MAX_PER_RUN = 150

    suspend fun run(ctx: Context): Int = mutex.withLock {
        withContext(Dispatchers.IO) { doRun(ctx) }
    }

    @Suppress("DEPRECATION")
    private suspend fun doRun(ctx: Context): Int {
        if (!Environment.isExternalStorageManager()) return 0
        val nowSec = System.currentTimeMillis() / 1000
        Prefs.lastRun = System.currentTimeMillis()

        // 첫 실행: 기존 사진은 건드리지 않고 지금부터 찍는 사진만
        if (Prefs.watermark == 0L) {
            Prefs.watermark = nowSec
            return 0
        }

        val rp = MediaStore.MediaColumns.RELATIVE_PATH
        val clauses = mutableListOf<String>()
        if (Prefs.srcCamera) clauses += "$rp LIKE 'DCIM/Camera/%'"
        if (Prefs.srcDownload) clauses += "$rp LIKE 'Download/%'"
        if (Prefs.srcKakao) clauses += "$rp LIKE '%KakaoTalk%'"
        if (clauses.isEmpty()) return 0

        val added = MediaStore.MediaColumns.DATE_ADDED
        val data = MediaStore.MediaColumns.DATA
        val selection = "$added > ? AND $added <= ? AND (${clauses.joinToString(" OR ")})"
        val args = arrayOf(Prefs.watermark.toString(), (nowSec - DELAY_SEC).toString())

        val rows = mutableListOf<Pair<String, Long>>()
        ctx.contentResolver.query(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(data, added), selection, args, "$added ASC",
        )?.use { c ->
            val iP = c.getColumnIndexOrThrow(data)
            val iA = c.getColumnIndexOrThrow(added)
            while (c.moveToNext() && rows.size < MAX_PER_RUN) {
                val p = c.getString(iP) ?: continue
                rows += p to c.getLong(iA)
            }
        }
        if (rows.isEmpty()) return 0

        val ignore = Store.ignored()
        var n = 0
        Classifier().use { cl ->
            for ((path, addedAt) in rows) {
                if (path !in ignore && File(path).exists()) {
                    val r = cl.classify(path, Prefs.sensitivity)
                    if (r != null) {
                        handle(ctx, path, r)
                        n++
                    }
                }
                Prefs.watermark = addedAt
            }
        }
        return n
    }

    private fun handle(ctx: Context, path: String, r: Classification) {
        val now = System.currentTimeMillis()
        val t = r.target
        when (r.verdict) {
            Verdict.SURE -> if (t != null) {
                if (Prefs.previewMode) Store.addPending(PendingItem(path, t.name, now))
                else Actions.move(ctx, path, t, auto = true)
            }
            Verdict.UNSURE -> Store.addReview(ReviewItem(path, t?.name ?: "", r.receipt, now))
            Verdict.OTHER -> Unit // 기타: 원래 폴더에 그대로
        }
    }
}
