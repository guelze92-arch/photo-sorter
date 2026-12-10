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

    /** manual=true: '지금 확인하기' 버튼. 10분 대기 없이 방금 찍은 사진도 바로 처리한다. */
    suspend fun run(ctx: Context, manual: Boolean = false): Int = mutex.withLock {
        withContext(Dispatchers.IO) { doRun(ctx, manual) }
    }

    @Suppress("DEPRECATION")
    private suspend fun doRun(ctx: Context, manual: Boolean): Int {
        if (!Environment.isExternalStorageManager()) return 0
        if (!Prefs.migratedV2) Migrator.run(ctx)
        val nowSec = System.currentTimeMillis() / 1000
        Prefs.lastRun = System.currentTimeMillis()

        // 첫 실행: 기존 사진은 건드리지 않고 지금부터 찍는 사진만
        // 첫 실행: 앱 설치 이후에 찍은 사진부터 (그 전 사진은 건드리지 않음)
        if (Prefs.watermark == 0L) {
            val installed = runCatching {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).firstInstallTime / 1000
            }.getOrDefault(nowSec)
            Prefs.watermark = minOf(installed, nowSec)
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
        val args = arrayOf(Prefs.watermark.toString(), (if (manual) nowSec else nowSec - DELAY_SEC).toString())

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
        val rules = Store.rules()
        var n = 0
        Classifier().use { cl ->
            for ((path, addedAt) in rows) {
                if (path !in ignore && File(path).exists()) {
                    val r = cl.classify(path, Prefs.sensitivity, rules)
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
        // 색인은 원래 경로로 넣고, 옮겨지면 Store.remap 이 따라간다
        if (t != null && t.archive) Store.putOcr(path, r.text)
        if (t == Target.PERSON && r.best != null) Store.putBest(BestShot(path, r.best, Actions.takenTime(ctx, path)))
        val sure = r.verdict == Verdict.SURE || (r.verdict == Verdict.UNSURE && Prefs.autoUnsure)
        when {
            t == null || r.verdict == Verdict.OTHER -> Unit
            sure && Prefs.previewMode -> Store.addPending(PendingItem(path, t.name, now))
            sure -> Actions.move(ctx, path, t, auto = true)
            else -> Store.addReview(ReviewItem(path, t.name, r.receipt, now))
        }
    }
}
