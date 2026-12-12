package com.photosorter.app

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * 예전 사진(최근 3년)에서 의료서류를 찾는다.
 * - 얼굴 검사 없이 글자만 읽어서 빠르게 훑는다.
 * - 찾은 사진은 옮기지 않고 후보로만 모은다. 사람이 확인한 뒤 옮긴다.
 * - 이미 훑은 사진은 기록해 두어서 중간에 멈춰도 이어서 한다.
 */
object Backfill {
    data class State(
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val found: Int = 0,
        val message: String = "",
    )

    private val _state = MutableStateFlow(State(found = 0))
    val state: StateFlow<State> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private const val YEARS = 3
    private const val DAY = 24L * 60 * 60 * 1000

    fun start(ctx: Context) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        job = scope.launch { run(app) }
    }

    fun stop() {
        job?.cancel()
        _state.value = _state.value.copy(running = false, message = "멈췄어요. 다시 누르면 이어서 훑어요.")
    }

    @Suppress("DEPRECATION")
    private suspend fun run(ctx: Context) {
        if (!Environment.isExternalStorageManager()) {
            _state.value = State(message = "모든 파일 접근 권한이 필요해요")
            return
        }
        val sinceMs = System.currentTimeMillis() - YEARS * 365L * DAY
        val rp = MediaStore.MediaColumns.RELATIVE_PATH
        val taken = MediaStore.Images.Media.DATE_TAKEN
        val added = MediaStore.MediaColumns.DATE_ADDED
        val data = MediaStore.MediaColumns.DATA
        val where = "($taken >= ? OR ($taken IS NULL AND $added >= ?)) AND (" +
            "$rp LIKE 'DCIM/Camera/%' OR $rp LIKE 'Download/%' OR $rp LIKE '%KakaoTalk%' OR $rp LIKE 'Pictures/서류/%' OR $rp LIKE 'Pictures/보관_%' OR $rp LIKE 'Pictures/2___/%')"
        val args = arrayOf(sinceMs.toString(), (sinceMs / 1000).toString())

        val rows = mutableListOf<Pair<String, Long>>()
        ctx.contentResolver.query(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
            arrayOf(data, taken, added), where, args, "$added DESC",
        )?.use { c ->
            val iP = c.getColumnIndexOrThrow(data)
            val iT = c.getColumnIndexOrThrow(taken)
            val iA = c.getColumnIndexOrThrow(added)
            while (c.moveToNext()) {
                val p = c.getString(iP) ?: continue
                val t = if (c.isNull(iT)) c.getLong(iA) * 1000 else c.getLong(iT)
                rows += p to t
            }
        }

        val scanned = Store.scanned()
        val ignore = Store.ignored()
        val todo = rows.filter { it.first !in scanned && it.first !in ignore && File(it.first).exists() }
        var found = Store.found().size
        var done = rows.size - todo.size
        _state.value = State(running = true, done = done, total = rows.size, found = found, message = "훑는 중")
        if (todo.isEmpty()) {
            _state.value = State(done = done, total = rows.size, found = found, message = "다 훑었어요")
            return
        }

        val batch = mutableListOf<Store.Found>()
        Classifier().use { cl ->
            for ((path, t) in todo) {
                if (!scope.isActive || job?.isActive == false) break
                val score = cl.medicalOnly(path)
                if (score >= Classifier.MED_SURE) {
                    batch += Store.Found(path, score, t)
                    found++
                }
                scanned += path
                done++
                if (done % 25 == 0) {
                    if (batch.isNotEmpty()) { Store.addFound(batch); batch.clear() }
                    Store.saveScanned(scanned)
                }
                _state.value = State(running = true, done = done, total = rows.size, found = found, message = "훑는 중")
            }
        }
        if (batch.isNotEmpty()) Store.addFound(batch)
        Store.saveScanned(scanned)
        val finished = done >= rows.size
        _state.value = State(
            running = false, done = done, total = rows.size, found = Store.found().size,
            message = if (finished) "다 훑었어요" else "멈췄어요. 다시 누르면 이어서 훑어요.",
        )
    }

    /** 후보를 의료서류 폴더로 옮긴다. */
    fun moveFound(ctx: Context, paths: Set<String>): Int {
        var n = 0
        for (p in paths) if (Actions.move(ctx, p, Target.MEDICAL, auto = false)) n++
        Store.removeFound(paths)
        _state.value = _state.value.copy(found = Store.found().size)
        return n
    }

    /** 후보에서 뺀다(의료서류가 아님). 다시 훑지 않는다. */
    fun dismiss(paths: Set<String>) {
        Store.removeFound(paths)
        paths.forEach { Store.addIgnored(it) }
        _state.value = _state.value.copy(found = Store.found().size)
    }
}
