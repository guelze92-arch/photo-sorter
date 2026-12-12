package com.photosorter.app

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun HistoryScreen(tick: Int, refresh: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list = remember(tick) { Store.history().sortedByDescending { it.time } }
    val corr = remember(tick) { Store.corrections() }

    fun exec(op: () -> Boolean) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { op() }
            if (!ok) Toast.makeText(ctx, "옮기지 못했어요 (파일이 없거나 권한 문제)", Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item { ScreenHeader("기록", "최근 30일 이동 내역 · 되돌리기 가능") }
        item { StatsCard(list, corr) }
        if (list.isEmpty()) {
            item {
                Text(
                    "아직 옮긴 사진이 없어요",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
        items(list, key = { it.id }) { rec ->
            HistoryRow(
                rec,
                onUndo = { exec { Actions.undo(ctx, rec) } },
                onChange = { t -> exec { Actions.change(ctx, rec, t) } },
            )
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** 수정 통계: 자동 분류를 내가 몇 번 고쳤는지 보여주고, 민감도 조정은 직접 한다. */
@Composable
fun StatsCard(list: List<MoveRecord>, corr: List<Correction>) {
    val autoFix = corr.filter { it.auto }
    val autoTotal = list.count { it.auto } + autoFix.count { it.to == "기타" }
    val rate = if (autoTotal == 0) 0 else autoFix.size * 100 / autoTotal
    val reviewFix = corr.filter { !it.auto }

    SectionCard {
        Text("분류 정확도 (30일)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text("자동 이동 ${autoTotal}장 중 수정 ${autoFix.size}장 (${rate}%)")
        if (autoFix.isNotEmpty()) {
            val breakdown = autoFix.groupingBy { "${it.from} → ${it.to}" }.eachCount()
                .entries.sortedByDescending { it.value }.take(4)
            breakdown.forEach {
                Text("· ${it.key}: ${it.value}장", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (reviewFix.isNotEmpty()) {
            Text(
                "검토함에서 AI 추정과 다르게 고른 사진: ${reviewFix.size}장",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(8.dp))
        val advice = when {
            autoTotal < 20 -> "아직 표본이 적어요. 20장 이상 쌓이면 판단해요."
            rate >= 15 -> "잘못 옮긴 사진이 많아요. 설정에서 민감도를 한 단계 낮춰보세요."
            reviewFix.size < 5 && Store.review().size > 30 -> "검토함이 많이 쌓여요. 민감도를 한 단계 높여도 괜찮아요."
            else -> "지금 민감도가 적당해 보여요."
        }
        Text(advice, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
fun HistoryRow(rec: MoveRecord, onUndo: () -> Unit, onChange: (Target) -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumb(rec.dest, Modifier.size(64.dp).clickable { Gallery.open(ctx, rec.dest) })
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(Target.labelOf(rec.target), style = MaterialTheme.typography.titleSmall)
            Text(
                "${fmtTime(rec.time)} · ${if (rec.auto) "자동" else "수동"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "${File(rec.dest).parentFile?.name ?: ""} ← ${File(rec.src).parentFile?.name ?: ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            TextButton(onClick = onUndo) { Text("되돌리기") }
            Box {
                TextButton(onClick = { menu = true }) { Text("변경") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    Target.pickable.filter { it.name != rec.target }.forEach { t ->
                        DropdownMenuItem(text = { Text(t.label) }, onClick = { menu = false; onChange(t) })
                    }
                    DropdownMenuItem(text = { Text("기타 (원래 폴더로)") }, onClick = { menu = false; onUndo() })
                }
            }
        }
    }
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}
