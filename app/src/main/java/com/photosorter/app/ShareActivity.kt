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
        val paths = uris.mapNotNull { resolvePath(this, it) }
        val hasAll = Environment.isExternalStorageManager()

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

    companion object {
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
