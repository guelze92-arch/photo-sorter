package com.photosorter.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 하이라이트 탭: 점수 매기기, 월·연 하이라이트 고르기, 위젯 안내 */
@Composable
fun HighlightScreen(tick: Int) {
    var open by remember { mutableStateOf<String?>(null) }
    var local by remember { mutableIntStateOf(0) }
    val key = open
    if (key != null) {
        PickScreen(key) { open = null; local++ }
        return
    }
    val ctx = LocalContext.current
    val running by Highlights.running.collectAsState()
    val progress by Highlights.progress.collectAsState()
    val months = remember(tick, local, running) { Highlights.months() }
    val years = remember(tick, local, running) { Highlights.years() }
    val counts = remember(tick, local, running) { Highlights.scoredCount() to Highlights.eligibleCount() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("추억 하이라이트", "앱이 후보 ${Highlights.CANDIDATES}장을 고르면, 그중 ${Highlights.PICK}장을 골라주세요")

        SectionCard {
            Text("점수 매기기", style = MaterialTheme.typography.titleMedium)
            Text(
                "추억 사진·영상 ${counts.second}장 중 ${counts.first}장 완료. 충전 중일 때 하루 1번 자동으로 이어서 해요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (progress.isNotEmpty()) Text(progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Button(onClick = { Highlights.startScoring(ctx) }, enabled = !running) {
                Text(if (running) "점수 매기는 중…" else "지금 점수 매기기")
            }
        }

        SectionCard {
            Text("홈 화면 위젯 '오늘의 추억'", style = MaterialTheme.typography.titleMedium)
            Text(
                "확정한 하이라이트 중 하루 1장을 보여줘요. 몇 년 전 이번 주 사진이 있으면 먼저 나와요. " +
                    "영상은 첫 장면에 ▶ 표시가 붙고, 누르면 갤러리에서 재생돼요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val mgr = AppWidgetManager.getInstance(ctx)
                    val ok = mgr.isRequestPinAppWidgetSupported &&
                        mgr.requestPinAppWidget(ComponentName(ctx, HighlightWidget::class.java), null, null)
                    if (!ok) Toast.makeText(ctx, "홈 화면을 길게 눌러 위젯 → 사진 정리반에서 추가해주세요", Toast.LENGTH_LONG).show()
                }) { Text("위젯 추가") }
                OutlinedButton(onClick = {
                    Thread { WidgetUpdater.render(ctx.applicationContext, force = true) }.start()
                    Toast.makeText(ctx, "위젯 사진을 바꿨어요", Toast.LENGTH_SHORT).show()
                }) { Text("다른 사진 보기") }
            }
        }

        if (months.isEmpty()) {
            SectionCard {
                Text("아직 점수 매긴 사진이 없어요", style = MaterialTheme.typography.titleMedium)
                Text(
                    "'지금 점수 매기기'를 누르거나 충전하며 하룻밤 기다려 주세요. 사건 탭의 '전체 적용'으로 추억 앨범에 정리된 사진이 대상이에요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        years.forEach { y ->
            val done = remember(tick, local, y) { Highlights.picks(y).size }
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${y}년 하이라이트", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (done > 0) "${done}장 확정" else "월 하이라이트에서 다시 골라요",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { open = y }) { Text(if (done > 0) "다시 고르기" else "고르기") }
                }
                months.filter { it.startsWith("$y-") }.forEach { mk ->
                    val picked = remember(tick, local, mk) { Highlights.picks(mk).size }
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${mk.takeLast(2).toInt()}월", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            if (picked > 0) "${picked}장 확정" else "후보 준비",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (picked > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { open = mk }) { Text(if (picked > 0) "보기" else "고르기") }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 후보 20장 중 최대 10장 고르기. key: yyyy-MM(월) 또는 yyyy(연) */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PickScreen(key: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var cands by remember { mutableStateOf<List<HCand>?>(null) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    androidx.compose.runtime.LaunchedEffect(key) {
        val list = withContext(Dispatchers.IO) {
            if (key.length == 4) Highlights.yearCandidates(key) else Highlights.monthCandidates(key)
        }
        val prev = Highlights.picks(key)
        // 이미 고른 사진이 후보 밖에 있으면 맨 앞에 붙여 보여준다
        val extra = prev.filter { p -> list.none { it.s.path == p } }.mapNotNull { p ->
            Highlights.scores(Highlights.monthKey(Catalog.get(p)?.taken ?: 0L)).firstOrNull { it.path == p }
                ?.let { HCand(it, 0f, 1) }
        }
        cands = extra + list
        selected = if (prev.isNotEmpty()) prev.toSet() else list.take(Highlights.PICK).map { it.s.path }.toSet()
    }
    val title = if (key.length == 4) "${key}년 하이라이트" else "${key.take(4)}년 ${key.takeLast(2).toInt()}월 하이라이트"

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader(title, "눌러서 넣고 빼요 · 길게 누르면 크게 보기 · 최대 ${Highlights.PICK}장")
        val list = cands
        if (list == null) {
            Text("후보 고르는 중…", Modifier.padding(24.dp))
        } else if (list.isEmpty()) {
            Text("후보가 없어요. 점수를 먼저 매겨주세요.", Modifier.padding(24.dp))
        } else {
            Column(Modifier.padding(horizontal = 16.dp)) {
                list.chunked(3).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { c ->
                            val on = c.s.path in selected
                            Box(
                                Modifier.weight(1f).aspectRatio(1f)
                                    .border(
                                        if (on) 3.dp else 0.dp,
                                        if (on) MaterialTheme.colorScheme.primary else Color.Transparent,
                                        RoundedCornerShape(12.dp),
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            selected = when {
                                                on -> selected - c.s.path
                                                selected.size >= Highlights.PICK -> {
                                                    Toast.makeText(ctx, "${Highlights.PICK}장까지 고를 수 있어요", Toast.LENGTH_SHORT).show()
                                                    selected
                                                }
                                                else -> selected + c.s.path
                                            }
                                        },
                                        onLongClick = { Gallery.open(ctx, c.s.path) },
                                    ),
                            ) {
                                Thumb(c.s.path, Modifier.fillMaxSize())
                                val badge = buildString {
                                    if (on) append("✓ ")
                                    if (c.s.video) append("▶ ${c.s.durMs / 1000}초 ")
                                    if (c.similar > 1) append("+${c.similar - 1}")
                                }
                                if (badge.isNotBlank()) {
                                    Text(
                                        badge.trim(),
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.align(Alignment.BottomStart)
                                            .background(Color.Black.copy(alpha = 0.55f))
                                            .padding(horizontal = 4.dp, vertical = 1.dp),
                                    )
                                }
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                Text(
                    "+숫자는 비슷한 컷이 그만큼 더 있다는 뜻이에요. 그중 가장 잘 나온 1장만 후보로 올렸어요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val order = cands?.map { it.s.path } ?: emptyList()
                    Highlights.confirm(key, order.filter { it in selected })
                    Thread { WidgetUpdater.refreshIfNewDay(ctx.applicationContext) }.start()
                    Toast.makeText(ctx, "${selected.size}장 확정했어요", Toast.LENGTH_SHORT).show()
                    onClose()
                },
                enabled = cands != null,
                modifier = Modifier.weight(1f),
            ) { Text("${selected.size}장 확정") }
            OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("닫기") }
        }
        Spacer(Modifier.height(24.dp))
    }
}
