package com.photosorter.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File

private data class Hit(val path: String, val target: Target?, val snippet: String)

/** 보관 사진의 글자로 찾기 (사진은 폰 안 색인만 사용) */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(tick: Int) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var cat by rememberSaveable { mutableStateOf("") }
    val index = remember(tick) { Store.ocrAll().filterKeys { File(it).exists() } }

    val hits = remember(index, query, cat) {
        val q = query.replace(Regex("\\s"), "")
        index.entries.asSequence()
            .map { (p, t) -> Triple(p, t, targetOfPath(p)) }
            .filter { cat.isEmpty() || it.third?.name == cat }
            .filter { q.isEmpty() || it.second.replace(Regex("\\s"), "").contains(q, ignoreCase = true) }
            .map { (p, t, tg) -> Hit(p, tg, snippet(t, query)) }
            .sortedByDescending { File(it.path).lastModified() }
            .take(200)
            .toList()
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("검색", "보관 사진 속 글자로 찾아요 · ${index.size}장 색인됨")
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text("예: 어린이집, 약국, 계약서") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyRow(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            item {
                FilterChip(selected = cat.isEmpty(), onClick = { cat = "" }, label = { Text("전체") })
                Spacer(Modifier.width(6.dp))
            }
            items(Target.archives) { t ->
                FilterChip(selected = cat == t.name, onClick = { cat = t.name }, label = { Text(t.label) })
                Spacer(Modifier.width(6.dp))
            }
        }
        if (hits.isEmpty()) {
            Text(
                if (index.isEmpty()) "아직 색인된 서류가 없어요. 새로 정리되는 보관 사진부터 쌓여요." else "찾는 글자가 있는 사진이 없어요",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(hits, key = { it.path }) { h ->
                Row(
                    Modifier.fillMaxWidth().clickable { Gallery.open(ctx, h.path) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Thumb(h.path, Modifier.size(64.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.target?.label ?: "보관", style = MaterialTheme.typography.titleSmall)
                        Text(
                            h.snippet,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}

/** 경로의 폴더 이름으로 분류를 알아낸다 (월별 폴더 포함) */
fun targetOfPath(path: String): Target? {
    val folder = File(path).parentFile?.absolutePath ?: return null
    return Target.entries.firstOrNull { t ->
        val base = "/" + t.rel
        folder.endsWith(base) || (t.period != Period.NONE && folder.substringAfterLast('/').startsWith(t.rel.substringAfterLast('/') + "-"))
    }
}

private fun snippet(text: String, query: String): String {
    val one = text.replace('\n', ' ')
    if (query.isBlank()) return one.take(60)
    val i = one.indexOf(query.trim(), ignoreCase = true)
    if (i < 0) return one.take(60)
    val start = (i - 20).coerceAtLeast(0)
    return (if (start > 0) "…" else "") + one.substring(start, (i + query.length + 40).coerceAtMost(one.length))
}
