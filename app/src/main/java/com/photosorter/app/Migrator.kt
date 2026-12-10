package com.photosorter.app

import android.content.Context
import android.os.Environment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID

/**
 * v1.0 폴더(Pictures/인물, Pictures/서류/문서, Pictures/서류/영수증)를
 * v1.1 구조(추억-인물-YYYY-MM, 보관-*)로 한 번 옮긴다.
 * - Pictures/의료서류 는 보험 청구함 연동 때문에 건드리지 않는다.
 * - 기록을 남겨서 '기록' 탭에서 되돌릴 수 있다.
 */
object Migrator {
    private val _state = MutableStateFlow("")
    val state: StateFlow<String> = _state

    private val root get() = Environment.getExternalStorageDirectory()

    suspend fun run(ctx: Context) {
        if (!Environment.isExternalStorageManager()) return
        val jobs = mutableListOf<Pair<File, Target?>>() // null = 서류 종류 다시 판정
        listFiles("Pictures/인물").forEach { jobs += it to Target.PERSON }
        listFiles("Pictures/서류/영수증").forEach { jobs += it to Target.RECEIPT }
        listFiles("Pictures/서류/문서").forEach { jobs += it to null }

        if (jobs.isEmpty()) {
            Prefs.migratedV2 = true
            return
        }

        val history = Store.history()
        var done = 0
        Store.deferWrites = true
        try {
            Classifier().use { cl ->
                for ((file, fixed) in jobs) {
                    _state.value = "새 구조로 옮기는 중 ${done + 1} / ${jobs.size}"
                    val old = file.absolutePath
                    var text = ""
                    val t = fixed ?: cl.docOnly(old).let { (tt, tx) -> text = tx; tt }
                    val taken = Actions.takenTime(ctx, old)
                    val new = Actions.moveFile(ctx, old, Actions.dirFor(t, taken)) ?: continue
                    if (text.isNotBlank()) Store.putOcr(new, text)
                    val rec = history.firstOrNull { it.dest == old }
                    if (rec != null) {
                        Store.updateHistory(rec.copy(dest = new, target = t.name))
                    } else {
                        Store.addHistory(MoveRecord(UUID.randomUUID().toString(), old, new, t.name, System.currentTimeMillis(), false))
                    }
                    done++
                }
            }
        } finally {
            Store.deferWrites = false
            Store.flush()
        }

        // 비어 있는 옛 폴더만 정리
        listOf("Pictures/서류/문서", "Pictures/서류/영수증", "Pictures/서류", "Pictures/인물").forEach { rel ->
            val d = File(root, rel)
            if (d.isDirectory && (d.listFiles()?.isEmpty() == true)) d.delete()
        }
        Prefs.migratedCount = Prefs.migratedCount + done
        Prefs.migratedV2 = true
        _state.value = "새 구조로 ${done}장 옮겼어요"
    }

    private fun listFiles(rel: String): List<File> =
        File(root, rel).listFiles()?.filter { it.isFile && !it.name.startsWith(".") } ?: emptyList()
}
