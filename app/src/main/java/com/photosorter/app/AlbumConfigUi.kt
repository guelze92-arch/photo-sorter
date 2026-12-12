package com.photosorter.app

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val ANNIV_LINE = Regex("^(.+?)\\s+(\\d{2}-\\d{2})(?:\\s+(\\d{4}-\\d{2}-\\d{2}))?$")

/** 앨범 구조(이름 규칙)·기념일 편집. 저장하면 '사건' 탭에서 미리보기 후 재정리. */
@Composable
fun AlbumConfigCard(refresh: () -> Unit) {
    val ctx = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val cfg = remember(expanded) { Albums.get() }
    val edits = remember(expanded) { mutableStateMapOf<String, String>().apply { putAll(cfg.templates) } }
    var annivText by remember(expanded) {
        mutableStateOf(cfg.anniversaries.joinToString("\n") { a -> listOf(a.name, a.md, a.birth).filter { it.isNotBlank() }.joinToString(" ") })
    }

    SectionCard {
        Text("앨범 구조 편집", style = MaterialTheme.typography.titleMedium)
        Text(
            "칸: {yyyy} 연도 · {MM} 월 · {place} 장소 · {name} 기념일 이름. '/'로 폴더를 나눠요.\n" +
                "클로드에게 말로 요청해도 돼요: GitHub 설정 파일(config/albums.json)을 고치면 6시간 안에 자동 반영되고, " +
                "그때는 여기서 고친 내용 위에 덮어써요. (현재 원격 설정 버전 ${Prefs.remoteCfgVersion})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "접기" else "펼쳐서 편집") }
        if (expanded) {
            Target.entries.forEach { t ->
                if (t == Target.MEDICAL) {
                    Text(
                        "의료서류: Pictures/의료서류 (보험 청구 연동 때문에 고정)",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                } else {
                    OutlinedTextField(
                        value = edits[t.name] ?: t.rel,
                        onValueChange = { edits[t.name] = it },
                        label = { Text(t.label) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = annivText,
                onValueChange = { annivText = it },
                label = { Text("기념일 (한 줄에 하나: 이름 MM-DD [출생일 YYYY-MM-DD])") },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "출생일을 넣으면 출생·백일·돌을 자동으로 계산해요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val annivs = annivText.lines().mapNotNull { line ->
                        ANNIV_LINE.find(line.trim())?.let { m -> Anniv(m.groupValues[1].trim(), m.groupValues[2], m.groupValues[3]) }
                    }
                    Albums.save(cfg.copy(templates = edits.toMap(), anniversaries = annivs))
                    Prefs.structureChanged = true
                    Toast.makeText(ctx, "저장했어요. '사건' 탭에서 분석 후 적용하세요.", Toast.LENGTH_LONG).show()
                    expanded = false
                    refresh()
                }) { Text("저장") }
                OutlinedButton(onClick = {
                    Albums.resetToDefaults()
                    Prefs.structureChanged = true
                    expanded = false
                    refresh()
                }) { Text("기본값으로") }
            }
        }
    }
}
