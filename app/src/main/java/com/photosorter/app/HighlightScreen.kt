package com.photosorter.app

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private sealed class HlNav {
    data object Home : HlNav()
    data class Browse(val month: String) : HlNav()
    data class Duel(val key: String, val paths: List<String>) : HlNav()
    data class Year(val year: String) : HlNav()
}

/** 추억 탭: 한 달치를 훑어보며 하트 → 10장 넘으면 대결로 순위 → 확정. 연 하이라이트는 자동 순위. */
@Composable
fun HighlightScreen(tick: Int) {
    var nav by remember { mutableStateOf<HlNav>(HlNav.Home) }
    var local by remember { mutableIntStateOf(0) }
    when (val n = nav) {
        is HlNav.Browse -> BrowseScreen(n.month, onRank = { nav = HlNav.Duel(n.month, it) }) { nav = HlNav.Home; local++ }
        is HlNav.Duel -> DuelScreen(n.key, n.paths) { nav = HlNav.Home; local++ }
        is HlNav.Year -> YearScreen(n.year, onRank = { nav = HlNav.Duel(n.year, it) }) { nav = HlNav.Home; local++ }
        HlNav.Home -> HighlightHome(tick + local, open = { nav = HlNav.Browse(it) }, openYear = { nav = HlNav.Year(it) })
    }
}

@Composable
private fun HighlightHome(tick: Int, open: (String) -> Unit, openYear: (String) -> Unit) {
    val ctx = LocalContext.current
    val running by Highlights.running.collectAsState()
    val progress by Highlights.progress.collectAsState()
    var months by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(tick, running) { months = withContext(Dispatchers.IO) { Pick.months() } }
    val years = months.map { it.take(4) }.distinct()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("추억 하이라이트", "한 달치를 훑어보며 하트를 누르고, 10장이 넘으면 2장씩 대결로 추려요")

        SectionCard {
            Text("홈 화면 위젯 '오늘의 추억'", style = MaterialTheme.typography.titleMedium)
            Text(
                "확정한 하이라이트 중 순위가 높은 사진부터 하루 1장씩 보여줘요. 몇 년 전 이번 주 사진이 있으면 먼저 나오고, " +
                    "쌍둥이 사진에는 '생후 N일'이 붙어요. 영상은 ▶ 표시 후 눌러서 재생해요.",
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
                Text("아직 추억 앨범에 정리된 사진이 없어요", style = MaterialTheme.typography.titleMedium)
                Text(
                    "사건 탭에서 '전체 적용'을 하면 추억 앨범의 사진이 여기에 달별로 나와요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        years.forEach { y ->
            val done = remember(tick, y) { Highlights.picks(y).size }
            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${y}년 하이라이트", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (done > 0) "${done}장 확정" else "월 하이라이트에서 순위대로 자동으로 골라요",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { openYear(y) }) { Text("보기") }
                }
                months.filter { it.startsWith("$y-") }.forEach { mk ->
                    val picked = remember(tick, mk) { Highlights.picks(mk).size }
                    val liked = remember(tick, mk) { Pick.likes(mk).size }
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${mk.takeLast(2).toInt()}월", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            when {
                                picked > 0 -> "${picked}장 확정"
                                liked > 0 -> "하트 ${liked}장"
                                else -> "아직 안 봄"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (picked > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { open(mk) }) { Text(if (picked > 0) "다시 보기" else "훑어보기") }
                    }
                }
            }
        }

        TasteCard(tick)

        SectionCard {
            Text("사진 분석 (선택)", style = MaterialTheme.typography.titleMedium)
            Text(
                "비슷한 컷을 묶고 묶음의 대표 컷을 고를 때 써요. 충전 중일 때 하루 1번 자동으로 해요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (progress.isNotEmpty()) Text(progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { Highlights.startScoring(ctx) }, enabled = !running) {
                Text(if (running) "분석 중…" else "지금 분석하기")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun monthTitle(key: String) =
    if (key.length == 4) "${key}년" else "${key.take(4)}년 ${key.takeLast(2).toInt()}월"

/** 그리드에 보이는 한 줄: 순간 제목 또는 사진 칸들 */
private sealed class Row4 {
    data class Header(val m: Moment) : Row4()
    data class Cells(val groups: List<ShotGroup>, val expanded: Boolean) : Row4()
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun BrowseScreen(month: String, onRank: (List<String>) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var moments by remember { mutableStateOf<List<Moment>?>(null) }
    var likes by remember { mutableStateOf(Pick.likes(month)) }
    var passed by remember { mutableStateOf(Pick.passed(month)) }
    var swipe by remember { mutableStateOf(false) }
    var expand by remember { mutableStateOf(false) }
    var taste by remember { mutableStateOf<Map<String, Float>>(emptyMap()) }
    var byTaste by remember { mutableStateOf(Prefs.tasteSort) }
    LaunchedEffect(month) {
        moments = withContext(Dispatchers.IO) { Pick.moments(month) }
        taste = withContext(Dispatchers.IO) { runCatching { Taste.scoreMonth(ctx, month) }.getOrDefault(emptyMap()) }
    }
    val useTaste = byTaste && taste.isNotEmpty()
    fun groupTaste(g: ShotGroup): Float = g.members.maxOfOrNull { taste[it] ?: -1f } ?: -1f

    fun toggle(path: String) {
        val on = path !in likes
        Pick.like(month, path, on)
        likes = Pick.likes(month)
        passed = Pick.passed(month)
    }

    Column(Modifier.fillMaxSize()) {
        val ms = moments
        val total = ms?.sumOf { it.count } ?: 0
        ScreenHeader(monthTitle(month), "사진·영상 ${total}장 · 순간 ${ms?.size ?: 0}개 · 하트 ${likes.size}장")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !swipe, onClick = { swipe = false }, label = { Text("그리드") })
            FilterChip(selected = swipe, onClick = { swipe = true }, label = { Text("스와이프") })
            if (taste.isNotEmpty()) FilterChip(selected = byTaste, onClick = { byTaste = !byTaste; Prefs.tasteSort = byTaste }, label = { Text("취향순") })
            if (!swipe) FilterChip(selected = expand, onClick = { expand = !expand }, label = { Text("펼치기") })
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                ms == null -> Text("사진 모으는 중…", Modifier.padding(24.dp))
                ms.isEmpty() -> Text("이 달에는 추억 사진이 없어요", Modifier.padding(24.dp))
                swipe -> SwipePane(month, ms, likes, passed, if (useTaste) taste else null, onChange = { likes = Pick.likes(month); passed = Pick.passed(month) })
                else -> {
                    val rows = remember(ms, expand, useTaste, taste) {
                        fun cellsOf(gs: List<ShotGroup>) =
                            if (expand) gs.flatMap { g -> g.members.map { p -> ShotGroup(p, listOf(p), g.taken, Gallery.isVideo(p)) } } else gs
                        if (useTaste) {
                            // 취향순: 순간 구분 없이 마음에 들 만한 사진부터
                            val all = cellsOf(ms.flatMap { it.groups }).sortedByDescending { groupTaste(it) }
                            val head = Moment("taste", 0, 0, "취향순 · 고르신 사진과 비슷한 순서", emptyList())
                            listOf<Row4>(Row4.Header(head)) + all.chunked(4).map { Row4.Cells(it, expand) }
                        } else {
                            ms.flatMap { m -> listOf<Row4>(Row4.Header(m)) + cellsOf(m.groups).chunked(4).map { Row4.Cells(it, expand) } }
                        }
                    }
                    val recommend = remember(useTaste, taste, ms) {
                        if (!useTaste) emptySet() else {
                            val gs = ms.flatMap { it.groups }.sortedByDescending { groupTaste(it) }
                            gs.take(maxOf(3, gs.size / 10)).flatMap { it.members }.toSet()
                        }
                    }
                    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                        items(rows) { r ->
                            when (r) {
                                is Row4.Header -> Text(
                                    if (r.m.id == "taste") r.m.title else "${r.m.title} · ${r.m.count}장",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp, start = 4.dp),
                                )
                                is Row4.Cells -> Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    r.groups.forEach { g ->
                                        val on = g.members.any { it in likes }
                                        Box(
                                            Modifier.weight(1f).aspectRatio(1f)
                                                .border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(12.dp))
                                                .combinedClickable(
                                                    onClick = { toggle(g.members.firstOrNull { it in likes } ?: g.rep) },
                                                    onLongClick = { Gallery.open(ctx, g.rep) },
                                                ),
                                        ) {
                                            Thumb(g.rep, Modifier.fillMaxSize())
                                            val badge = buildString {
                                                if (on) append("♥ ")
                                                if (!on && g.members.any { it in recommend }) append("추천 ")
                                                if (g.video) append("▶ ")
                                                if (!r.expanded && g.members.size > 1) append("+${g.members.size - 1}")
                                            }.trim()
                                            if (badge.isNotEmpty()) {
                                                Text(
                                                    badge, color = Color.White, style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.55f))
                                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                    repeat(4 - r.groups.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                        item {
                            Text(
                                "누르면 하트, 길게 누르면 크게 보기. +숫자는 비슷한 컷이 더 있다는 뜻이에요.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val n = likes.size
            Button(
                onClick = {
                    val chosen = likes.toList().sortedBy { Catalog.get(it)?.taken ?: 0L }
                    if (n <= Highlights.PICK) {
                        Highlights.confirm(month, chosen)
                        Thread { WidgetUpdater.refreshIfNewDay(ctx.applicationContext) }.start()
                        Toast.makeText(ctx, "${n}장 확정했어요", Toast.LENGTH_SHORT).show()
                        onClose()
                    } else {
                        onRank(chosen)
                    }
                },
                enabled = n > 0,
                modifier = Modifier.weight(1f),
            ) { Text(if (n <= Highlights.PICK) "${n}장 확정" else "순위 정하기 (${n}장)") }
            OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("닫기") }
        }
    }
}

/** 한 장씩: 오른쪽으로 밀면 하트, 왼쪽은 패스. 아직 안 본 묶음만 순서대로. */
@Composable
private fun SwipePane(
    month: String, moments: List<Moment>, likes: Set<String>, passed: Set<String>, taste: Map<String, Float>?, onChange: () -> Unit,
) {
    val ctx = LocalContext.current
    val queue = remember(moments, likes, passed, taste) {
        val q = moments.flatMap { m -> m.groups.map { m to it } }
            .filter { (_, g) -> g.members.none { it in likes || it in passed } }
        // 취향순이면 마음에 들 만한 사진부터 보여준다
        if (taste == null) q else q.sortedByDescending { (_, g) -> g.members.maxOfOrNull { taste[it] ?: -1f } ?: -1f }
    }
    var undo by remember { mutableStateOf<List<Pair<String, Boolean>>>(emptyList()) }
    var dx by remember { mutableFloatStateOf(0f) }

    fun act(path: String, like: Boolean) {
        if (like) Pick.like(month, path, true) else Pick.pass(month, path, true)
        undo = undo + (path to like)
        dx = 0f
        onChange()
    }

    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val cur = queue.firstOrNull()
        if (cur == null) {
            Text("이 달은 다 봤어요. 하트 ${likes.size}장", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(24.dp))
        } else {
            val (m, g) = cur
            Text("${m.title} · 남은 ${queue.size}장", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .graphicsLayer { translationX = dx; rotationZ = dx / 40f }
                    .pointerInput(g.rep) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                when {
                                    dx > 220f -> act(g.rep, true)
                                    dx < -220f -> act(g.rep, false)
                                    else -> dx = 0f
                                }
                            },
                            onDragCancel = { dx = 0f },
                        ) { change, amount -> change.consume(); dx += amount }
                    }
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { Gallery.open(ctx, g.rep) },
            ) {
                AsyncImage(model = File(g.rep), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                if (g.video) Text("▶", color = Color.White, fontSize = 40.sp, modifier = Modifier.align(Alignment.Center))
                val hint = when {
                    dx > 80f -> "♥ 하트"
                    dx < -80f -> "패스"
                    else -> ""
                }
                if (hint.isNotEmpty()) {
                    Text(
                        hint, color = Color.White, fontSize = 22.sp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(16.dp).background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                if (g.members.size > 1) {
                    Text(
                        "비슷한 컷 ${g.members.size}장 중 대표", color = Color.White, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { act(g.rep, false) }) { Text("✕ 패스") }
                OutlinedButton(
                    onClick = {
                        val last = undo.lastOrNull()
                        if (last != null) {
                            if (last.second) Pick.like(month, last.first, false) else Pick.pass(month, last.first, false)
                            undo = undo.dropLast(1)
                            onChange()
                        }
                    },
                    enabled = undo.isNotEmpty(),
                ) { Text("↶") }
                Button(onClick = { act(g.rep, true) }) { Text("♥ 하트") }
            }
            Text(
                "오른쪽으로 밀면 하트, 왼쪽은 패스, 누르면 크게 보기",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** 2장씩 대결. 누른 쪽이 이겨요. 언제든 지금 순위로 10장 확정. */
@Composable
private fun DuelScreen(key: String, paths: List<String>, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var count by remember { mutableIntStateOf(0) }
    var last by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pair by remember { mutableStateOf(Pick.nextPair(paths, null)) }
    val goal = Pick.suggestedDuels(paths.size)

    fun win(w: String, l: String) {
        Pick.duel(w, l)
        count++
        last = w to l
        pair = Pick.nextPair(paths, last)
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("${monthTitle(key)} 순위 정하기", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 24.dp))
        Text(
            "더 마음에 드는 쪽을 누르세요 · ${count}번째 / 권장 ${goal}번" + if (count >= goal) " (충분해요)" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        val p = pair
        if (p == null) {
            Text("비교할 사진이 모자라요", Modifier.padding(24.dp))
            Spacer(Modifier.weight(1f))
        } else {
            listOf(p.first to p.second, p.second to p.first).forEach { (me, other) ->
                Box(
                    Modifier.weight(1f).fillMaxWidth().padding(vertical = 4.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { win(me, other) },
                ) {
                    AsyncImage(model = File(me), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    if (Gallery.isVideo(me)) Text("▶", color = Color.White, fontSize = 32.sp, modifier = Modifier.align(Alignment.Center))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val top = Pick.top(paths)
                    Highlights.confirm(key, top)
                    Thread { WidgetUpdater.refreshIfNewDay(ctx.applicationContext) }.start()
                    Toast.makeText(ctx, "순위 상위 ${top.size}장을 확정했어요", Toast.LENGTH_SHORT).show()
                    onClose()
                },
                modifier = Modifier.weight(1f),
            ) { Text("지금 순위로 ${minOf(Highlights.PICK, paths.size)}장 확정") }
            OutlinedButton(onClick = onClose, modifier = Modifier.weight(1f)) { Text("닫기") }
        }
    }
}

/** 연 하이라이트: 그해 월 하이라이트를 Elo 순위대로. 원하면 대결로 다듬기. */
@Composable
private fun YearScreen(year: String, onRank: (List<String>) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val pool = remember(year) {
        Highlights.allPicks().filterKeys { it.startsWith("$year-") }.values.flatten().distinct().filter { File(it).exists() }
    }
    val confirmed = remember(year) { Highlights.picks(year) }
    val shown = remember(pool, confirmed) { if (confirmed.isNotEmpty()) confirmed.filter { File(it).exists() } else Pick.top(pool) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader(
            "${year}년 하이라이트",
            if (confirmed.isNotEmpty()) "확정한 ${confirmed.size}장" else "월 하이라이트 ${pool.size}장 중 순위 상위 ${shown.size}장",
        )
        if (pool.isEmpty() && confirmed.isEmpty()) {
            Text("월 하이라이트를 먼저 확정해 주세요", Modifier.padding(24.dp))
        } else {
            Column(Modifier.padding(horizontal = 16.dp)) {
                shown.chunked(3).forEachIndexed { ri, row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEachIndexed { ci, path ->
                            Box(Modifier.weight(1f).aspectRatio(1f).clickable { Gallery.open(ctx, path) }) {
                                Thumb(path, Modifier.fillMaxSize())
                                Text(
                                    "${ri * 3 + ci + 1}위" + if (Gallery.isVideo(path)) " ▶" else "",
                                    color = Color.White, style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.55f))
                                        .padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    Highlights.confirm(year, shown)
                    Toast.makeText(ctx, "${shown.size}장 확정했어요", Toast.LENGTH_SHORT).show()
                    onClose()
                },
                enabled = shown.isNotEmpty() && confirmed.isEmpty(),
                modifier = Modifier.weight(1f),
            ) { Text("이대로 확정") }
            OutlinedButton(onClick = { onRank(pool) }, enabled = pool.size > 1, modifier = Modifier.weight(1f)) { Text("대결로 다듬기") }
        }
        TextButton(onClick = onClose, modifier = Modifier.padding(horizontal = 16.dp)) { Text("닫기") }
        Spacer(Modifier.height(24.dp))
    }
}

/** 취향 학습: 학습용 앨범 고르기와 학습 진행 */
@Composable
private fun TasteCard(tick: Int) {
    val ctx = LocalContext.current
    val running by Taste.running.collectAsState()
    val progress by Taste.progress.collectAsState()
    var picking by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<Pair<Set<String>, Int>?>(null) }
    LaunchedEffect(tick, running, picking) {
        info = withContext(Dispatchers.IO) { Taste.albums(ctx) to Taste.learnedCount(ctx) }
    }
    SectionCard {
        Text("취향 학습", style = MaterialTheme.typography.titleMedium)
        val albums = info?.first ?: emptySet()
        Text(
            if (albums.isEmpty()) "학습용 앨범을 골라주세요. 2024·2025 하이라이트 앨범처럼 직접 고른 사진이 모인 앨범이면 돼요."
            else "앨범: " + albums.joinToString(", ") { it.trimEnd('/').substringAfterLast('/') } + " · 학습한 사진 ${info?.second ?: 0}장",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "고르신 사진과 비슷한 사진이 훑어보기 위쪽에 와요. 최근에 고른 사진일수록 크게 반영해서, 관심사가 바뀌면 정렬도 따라가요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (progress.isNotEmpty()) Text(progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { picking = true }) { Text("앨범 고르기") }
            Button(onClick = { Taste.start(ctx) }, enabled = !running) { Text(if (running) "학습 중…" else "지금 학습하기") }
        }
    }
    if (picking) AlbumPicker { picking = false }
}

@Composable
private fun AlbumPicker(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var folders by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    LaunchedEffect(Unit) {
        val (f, a) = withContext(Dispatchers.IO) { Taste.folders(ctx) to Taste.albums(ctx) }
        folders = f
        chosen = a
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("학습용 앨범") },
        text = {
            val list = folders
            if (list == null) Text("앨범 찾는 중…")
            else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(list) { (rp, n) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { chosen = if (rp in chosen) chosen - rp else chosen + rp },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = rp in chosen, onCheckedChange = { chosen = if (it) chosen + rp else chosen - rp })
                        Column {
                            Text(rp.trimEnd('/').substringAfterLast('/'), style = MaterialTheme.typography.bodyLarge)
                            Text("${rp.trimEnd('/')} · ${n}장", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Prefs.tasteAlbums = chosen
                Taste.start(ctx)
                onDone()
            }) { Text("저장하고 학습") }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("닫기") } },
    )
}
