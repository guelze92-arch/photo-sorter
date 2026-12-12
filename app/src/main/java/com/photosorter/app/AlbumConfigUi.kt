package com.photosorter.app

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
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

    var minKm by remember(expanded) { mutableStateOf(fmt(cfg.trip.minKm)) }
    var minNights by remember(expanded) { mutableStateOf(cfg.trip.minNights.toString()) }
    var tripPhotos by remember(expanded) { mutableStateOf(cfg.trip.minPhotos.toString()) }
    var settleH by remember(expanded) { mutableStateOf(fmt(cfg.trip.settleH)) }
    var annivWin by remember(expanded) { mutableStateOf(cfg.anniv.windowDays.toString()) }
    var annivPhotos by remember(expanded) { mutableStateOf(cfg.anniv.minPhotos.toString()) }

    SectionCard {
        Text("앨범 구조 · 기준 편집", style = MaterialTheme.typography.titleMedium)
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
            Text("여행 · 기념일 기준", style = MaterialTheme.typography.titleSmall)
            NumField("여행: 집에서 최소 거리(km)", minKm) { minKm = it }
            NumField("여행: 최소 박 수", minNights) { minNights = it }
            NumField("여행: 최소 사진 수", tripPhotos) { tripPhotos = it }
            NumField("귀가 후 정리까지 대기(시간)", settleH) { settleH = it }
            NumField("기념일: 앞뒤 며칠 포함", annivWin) { annivWin = it }
            NumField("기념일: 최소 사진 수", annivPhotos) { annivPhotos = it }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val annivs = annivText.lines().mapNotNull { line ->
                        ANNIV_LINE.find(line.trim())?.let { m -> Anniv(m.groupValues[1].trim(), m.groupValues[2], m.groupValues[3]) }
                    }
                    Albums.save(
                        cfg.copy(
                            templates = edits.toMap(),
                            anniversaries = annivs,
                            trip = cfg.trip.copy(
                                minKm = minKm.toDoubleOrNull() ?: cfg.trip.minKm,
                                minNights = minNights.toIntOrNull() ?: cfg.trip.minNights,
                                minPhotos = tripPhotos.toIntOrNull() ?: cfg.trip.minPhotos,
                                settleH = settleH.toDoubleOrNull() ?: cfg.trip.settleH,
                            ),
                            anniv = cfg.anniv.copy(
                                windowDays = annivWin.toIntOrNull() ?: cfg.anniv.windowDays,
                                minPhotos = annivPhotos.toIntOrNull() ?: cfg.anniv.minPhotos,
                            ),
                        ),
                    )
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

private fun fmt(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

@Composable
private fun NumField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() || it == '.' }) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
    )
}
