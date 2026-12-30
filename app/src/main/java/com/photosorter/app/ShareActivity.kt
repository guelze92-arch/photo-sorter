package com.photosorter.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 갤러리 → 공유 → '사진 정리반으로 분류' 로 바로 옮기기 */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            else -> emptyList()
        }
        val hasAll = Environment.isExternalStorageManager()
        // PDF는 의료서류 폴더로 복사만 한다 (분류 화면 없이)
        val pdfs = uris.filter { isPdf(it) }
        if (uris.isNotEmpty() && pdfs.size == uris.size) {
            showPdfDialog(pdfs, hasAll)
            return
        }
        val paths = uris.mapNotNull { resolvePath(this, it) }

        setContent {
            AppTheme {
                val scope = rememberCoroutineScope()
                var busy by remember { mutableStateOf(false) }

                fun go(t: Target) {
                    busy = true
                    scope.launch {
                        val n = withContext(Dispatchers.IO) { paths.count { Actions.move(this@ShareActivity, it, t, auto = false) } }
                        Toast.makeText(this@ShareActivity, "${n}장을 ${t.label}(으)로 옮겼어요", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }

                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text(if (paths.isEmpty()) "사진을 찾지 못했어요" else "${paths.size}장 분류") },
                    text = {
                        when {
                            !hasAll -> Text("사진 정리반 앱을 열어 '모든 파일 접근' 권한을 먼저 허용해주세요.")
                            paths.isEmpty() -> Text("이 앱에서 공유한 사진은 위치를 알 수 없어요. 갤러리 앱에서 공유해주세요.")
                            else -> Column(
                                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Button(
                                    onClick = {
                                        busy = true
                                        scope.launch {
                                            val n = withContext(Dispatchers.IO) { paths.count { Blog.copy(this@ShareActivity, it) != null } }
                                            Toast.makeText(this@ShareActivity, "${n}장을 블로그 앨범에 복사했어요 (위치 정보 지움)", Toast.LENGTH_SHORT).show()
                                            finish()
                                        }
                                    },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("블로그로 복사 (위치 지움 · 원본 그대로)") }
                                Target.pickable.forEach { t ->
                                    Button(onClick = { go(t) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                        Text(t.label)
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { TextButton(onClick = { finish() }) { Text("취소") } },
                )
            }
        }
    }

    private fun isPdf(uri: Uri): Boolean {
        val t = intent?.type ?: ""
        val mt = runCatching { contentResolver.getType(uri) }.getOrNull() ?: ""
        return mt == "application/pdf" || t == "application/pdf" || (uri.lastPathSegment ?: "").endsWith(".pdf", true)
    }

    private fun showPdfDialog(pdfs: List<Uri>, hasAll: Boolean) {
        setContent {
            AppTheme {
                val scope = rememberCoroutineScope()
                var busy by remember { mutableStateOf(false) }
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("의료서류로 보내기") },
                    text = {
                        Text(
                            if (!hasAll) "사진 정리반 앱을 열어 '모든 파일 접근' 권한을 먼저 허용해주세요."
                            else "PDF ${pdfs.size}개를 의료서류 폴더(Pictures/의료서류)에 넣어요. " +
                                "동기화 앱이 Drive '보험서류/_받은함'으로 올리면 보험 청구함이 가져가요.",
                        )
                    },
                    confirmButton = {
                        Button(
                            enabled = hasAll && !busy,
                            onClick = {
                                busy = true
                                scope.launch {
                                    val n = withContext(Dispatchers.IO) {
                                        val c = pdfs.count { copyPdf(this@ShareActivity, it) != null }
                                        runCatching { MedicalSize.sweep(this@ShareActivity) }
                                        c
                                    }
                                    Toast.makeText(
                                        this@ShareActivity,
                                        if (n > 0) "PDF ${n}개를 의료서류에 넣었어요" else "PDF를 넣지 못했어요",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                    finish()
                                }
                            },
                        ) { Text("보내기") }
                    },
                    dismissButton = { TextButton(onClick = { finish() }) { Text("취소") } },
                )
            }
        }
    }

    companion object {
        /** 공유된 PDF를 Pictures/의료서류 에 복사. 같은 이름이 있으면 _1, _2. 수정 시각은 지금(동기화 앱이 새 파일로 인식). */
        fun copyPdf(ctx: Context, uri: Uri): String? = try {
            var name: String? = null
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) name = c.getString(0)
            }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.KOREA).format(java.util.Date())
            var base = (name ?: "의료서류_$stamp").replace(Regex("[\\\\/:*?\"<>|]"), "_")
            if (!base.endsWith(".pdf", ignoreCase = true)) base += ".pdf"
            val dir = File(Environment.getExternalStorageDirectory(), Target.MEDICAL.rel)
            dir.mkdirs()
            var dest = File(dir, base)
            var i = 1
            while (dest.exists()) {
                dest = File(dir, base.removeSuffix(".pdf").removeSuffix(".PDF") + "_$i.pdf")
                i++
            }
            val input = ctx.contentResolver.openInputStream(uri) ?: throw IllegalStateException("열 수 없음")
            input.use { inp -> dest.outputStream().use { out -> inp.copyTo(out) } }
            if (dest.length() == 0L) { dest.delete(); null } else {
                android.media.MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), arrayOf("application/pdf"), null)
                dest.absolutePath
            }
        } catch (e: Exception) {
            null
        }

        /** 공유된 URI를 실제 파일 경로로 바꾼다. 실패하면 파일명+크기로 MediaStore에서 찾는다. */
        @Suppress("DEPRECATION")
        fun resolvePath(ctx: Context, uri: Uri): String? {
            if (uri.scheme == "file") return uri.path
            val data = MediaStore.MediaColumns.DATA
            try {
                ctx.contentResolver.query(uri, arrayOf(data), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(data)
                        if (i >= 0) {
                            val p = c.getString(i)
                            if (!p.isNullOrEmpty() && File(p).exists()) return p
                        }
                    }
                }
            } catch (e: Exception) {
                // 다음 방법으로
            }

            var name: String? = null
            var size = -1L
            try {
                ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { c ->
                        if (c.moveToFirst()) {
                            name = c.getString(0)
                            if (!c.isNull(1)) size = c.getLong(1)
                        }
                    }
            } catch (e: Exception) {
                return null
            }
            val n = name ?: return null
            val sel: String
            val args: Array<String>
            if (size > 0) {
                sel = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.SIZE}=?"
                args = arrayOf(n, size.toString())
            } else {
                sel = "${MediaStore.MediaColumns.DISPLAY_NAME}=?"
                args = arrayOf(n)
            }
            try {
                ctx.contentResolver.query(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL),
                    arrayOf(data), sel, args, "${MediaStore.MediaColumns.DATE_ADDED} DESC",
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val p = c.getString(0)
                        if (!p.isNullOrEmpty() && File(p).exists()) return p
                    }
                }
            } catch (e: Exception) {
                return null
            }
            return null
        }
    }
}
