package com.photosorter.app

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val D = SimpleDateFormat("yy.M.d", Locale.KOREA)
private fun range(a: Long, b: Long): String {
    val x = D.format(Date(a)); val y = D.format(Date(b))
    return if (x == y) x else "$x~$y"
}

/** 여행·기념일·행사 앨범: 1년치 분석, 적용, 이름 바꾸기, 해제, 행사 제안 */
@Composable
fun EventsScreen(tick: Int) {
    val ctx = LocalContext.current
    val progress by Events.progress.collectAsState()
    val plan by Events.plan.collectAsState()
    val running by Events.running.collectAsState()
    val events = remember(tick, progress, running) { Catalog.events().sortedByDescending { it.start } }
    var canLoc by remember { mutableStateOf(Geo.canReadLocation(ctx)) }
    val locLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { canLoc = it }
    var anchors by remember { mutableStateOf("집·직장 확인 중…" to "") }
    LaunchedEffect(tick) {
        val (h, w) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Events.anchors(ctx) }
        anchors = h to w
    }
    var renaming by remember { mutableStateOf<EventRec?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("사건", "여행 · 기념일 앨범을 촬영 시간과 위치로 묶어요")

        if (!canLoc) {
            SectionCard {
                Text("사진 위치 읽기 권한이 필요해요", style = MaterialTheme.typography.titleMedium)
                Text(
                    "안드로이드 17은 이 권한이 없으면 사진의 GPS를 지워서 읽어요. 위치는 폰 안에서만 써요.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = { locLauncher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) { Text("권한 허용") }
            }
        }

        SectionCard {
            Text("사진 분석", style = MaterialTheme.typography.titleMedium)
            Text(
                if (Prefs.structureChanged || !Prefs.yearLayoutApplied) "새 앨범 구조(연도·여행)를 적용하려면 먼저 분석하세요."
                else "구조를 바꾸거나 예전 여행을 다시 찾을 때 돌려요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ToggleRow("전체 사진", "끄면 최근 1년만 분석해요", Prefs.analysisAll) { Prefs.analysisAll = it }
            ToggleRow(
                "분류 안 된 사진도 AI로 분류",
                "카메라에 남아 있는 예전 사진까지 인물·일상·보관으로 정리해요. 사진이 많으면 몇 시간 걸려요(충전 권장).",
                Prefs.analysisClassify,
            ) { Prefs.analysisClassify = it }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { Events.startAnalysis(ctx) }, enabled = !running && canLoc) {
                Text(if (running) "진행 중…" else "분석 시작 (사진만 읽고, 옮기지 않아요)")
            }
            if (progress.isNotEmpty()) {
                Text(progress, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
            }
            plan?.let { p ->
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(8.dp))
                Text("미리보기", style = MaterialTheme.typography.titleSmall)
                Text("사진 ${p.scanned}장 확인 · 위치 있는 사진 ${p.withGps}장")
                val trips = p.events.filter { it.type == Target.TRIP }
                val annivs = p.events.filter { it.type == Target.ANNIV }
                Text("여행 ${trips.size}개 · 기념일 ${annivs.size}개 · 행사 제안 ${p.suggestions.size}개")
                p.events.sortedByDescending { it.start }.take(20).forEach {
                    Text(
                        "· ${it.type.label} ${it.name} (${range(it.start, it.end)}, ${it.paths.size}장)",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (p.events.size > 20) Text("외 ${p.events.size - 20}개", style = MaterialTheme.typography.bodySmall)
                Text("옮길 사진 ${p.moves.size}장 (연도 구조 재정리 포함)", modifier = Modifier.padding(top = 6.dp))
                Text(
                    "카메라에 그대로 둘 사진 ${p.untouched}장 (분류 안 함 또는 AI가 애매하다고 본 사진). " +
                        "의료서류는 옮기지 않아요 — 예전 의료서류는 홈의 '의료서류 찾기'로 따로 정리해요. " +
                        "중간에 멈춰도 다시 누르면 이어서 해요.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = { Events.startApply(ctx) }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                    Text("전체 적용")
                }
            }
        }

        SectionCard {
            Text("집 · 직장 (자동 학습)", style = MaterialTheme.typography.titleMedium)
            Text("집: ${anchors.first}")
            Text("직장: ${anchors.second}")
            Text(
                "밤 사진이 가장 많은 곳을 달마다 집으로 봐요(이사해도 기간별로 맞춰요). 직장 근처·단골 장소는 여행에서 빼요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!Prefs.homeConfirmed) {
                TextButton(onClick = { Prefs.homeConfirmed = true }) { Text("맞아요") }
            }
        }

        val active = events.filter { it.status == "active" }
        val suggested = events.filter { it.status == "suggested" }

        if (suggested.isNotEmpty()) {
            SectionCard {
                Text("행사 앨범 제안 ${suggested.size}개", style = MaterialTheme.typography.titleMedium)
                suggested.forEach { ev ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(ev.name, style = MaterialTheme.typography.titleSmall)
                            Text("${range(ev.start, ev.end)} · ${ev.count}장", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { Events.accept(ctx, ev) }) { Text("만들기") }
                        TextButton(onClick = { Events.dismiss(ev); renaming = null }) { Text("무시") }
                    }
                }
            }
        }

        SectionCard {
            Text("만들어진 앨범 ${active.size}개", style = MaterialTheme.typography.titleMedium)
            if (active.isEmpty()) Text("아직 없어요", style = MaterialTheme.typography.bodySmall)
            active.forEach { ev ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${Target.labelOf(ev.type)} · ${ev.name}", style = MaterialTheme.typography.titleSmall)
                        Text("${range(ev.start, ev.end)} · ${ev.count}장", style = MaterialTheme.typography.bodySmall)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = { renaming = ev }) { Text("이름") }
                        TextButton(onClick = { Events.undo(ctx, ev) }) { Text("해제") }
                    }
                }
            }
            Text(
                "해제하면 사진은 원래 분류 앨범으로 돌아가고, 여행이었다면 그 장소는 다음부터 여행으로 보지 않아요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(24.dp))
    }

    renaming?.let { ev ->
        var name by remember(ev.id) { mutableStateOf(ev.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("앨범 이름 바꾸기") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
                    Text(
                        "예: ${Albums.relFor(Target.from(ev.type) ?: Target.TRIP, ev.start, name, name).substringAfterLast('/')}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                Button(onClick = { Events.rename(ctx, ev, name.trim()); renaming = null }, enabled = name.isNotBlank()) { Text("바꾸기") }
            },
            dismissButton = { OutlinedButton(onClick = { renaming = null }) { Text("취소") } },
        )
    }
}
