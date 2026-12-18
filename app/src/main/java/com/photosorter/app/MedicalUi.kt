package com.photosorter.app

import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 홈: 의료서류 → Drive 보험서류 연동 안내 */
@Composable
fun MedicalSyncCard(tick: Int) {
    val count = remember(tick) {
        File(Environment.getExternalStorageDirectory(), Target.MEDICAL.rel).listFiles()?.count { it.isFile } ?: 0
    }
    SectionCard {
        Text("보험 서류 연동", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text(
            "병원·약국 서류는 '의료서류' 앨범(Pictures/의료서류)에 모아요. " +
                "동기화 앱이 이 앨범을 Google Drive '보험서류/_받은함'으로 올리면, " +
                "보험 청구함이 가져가서 사람·사건별로 정리하고 청구할 것을 분석해요.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text("의료서류 폴더: ${count}개 (사진·PDF)", style = MaterialTheme.typography.titleSmall)
        Text(
            "병원에서 받은 PDF는 공유 → '의료서류로 보내기'를 누르면 같은 폴더에 들어가요. " +
                "10MB 넘는 파일은 보험 청구함이 원본을 받을 수 있게 줄여요: 사진은 해상도를 낮추고, " +
                    "PDF는 한 파일 그대로 가볍게 다시 만들어요(원본은 보관_의료원본에 보관).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 홈: 최근 3년 사진에서 의료서류 찾기 */
@Composable
fun BackfillCard(tick: Int, refresh: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by Backfill.state.collectAsState()
    var local by remember { mutableIntStateOf(0) }
    val found = remember(tick, local, st.found, st.running) { Store.found().filter { File(it.path).exists() } }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var showAll by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    SectionCard {
        Text("예전 사진에서 의료서류 찾기", style = MaterialTheme.typography.titleMedium)
        Text(
            "최근 3년 사진(카메라·다운로드·카톡·서류 폴더)을 글자로 훑어 병원 영수증·진단서를 찾아요. " +
                "찾은 사진은 바로 옮기지 않고 아래에서 확인한 뒤 옮겨요. 사진은 폰 밖으로 나가지 않아요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        if (st.total > 0) {
            LinearProgressIndicator(
                progress = { if (st.total == 0) 0f else st.done.toFloat() / st.total },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "${st.done} / ${st.total}장 확인 · 후보 ${found.size}장" + if (st.message.isNotEmpty()) " · ${st.message}" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (st.running) {
                OutlinedButton(onClick = { Backfill.stop() }) { Text("멈추기") }
            } else {
                Button(onClick = { Backfill.start(ctx) }) { Text(if (st.done > 0) "이어서 훑기" else "훑기 시작") }
            }
        }
        if (st.running) {
            Text(
                "앱을 켜 둔 동안 진행돼요. 화면을 꺼도 되지만 앱을 완전히 닫으면 멈추고, 다음에 이어서 해요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (found.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("의료서류 후보 ${found.size}장 · 눌러서 선택", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            val shown = if (showAll) found else found.take(24)
            shown.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { f ->
                        val on = f.path in selected
                        Box(
                            Modifier.weight(1f).aspectRatio(1f)
                                .border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(12.dp))
                                .clickable { selected = if (on) selected - f.path else selected + f.path },
                        ) {
                            Thumb(f.path, Modifier.fillMaxSize())
                            Text(
                                (if (on) "✓ " else "") + DAY_FMT.format(Date(f.taken)),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.align(Alignment.BottomStart)
                                    .background(Color.Black.copy(alpha = 0.55f))
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (found.size > 24) {
                TextButton(onClick = { showAll = !showAll }) { Text(if (showAll) "접기" else "전체 ${found.size}장 보기") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size}장 선택", modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    selected = if (selected.size == found.size) emptySet() else found.map { it.path }.toSet()
                }) { Text(if (selected.size == found.size) "선택 해제" else "전체 선택") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val pick = selected
                        scope.launch {
                            busy = true
                            val n = withContext(Dispatchers.IO) { Backfill.moveFound(ctx, pick) }
                            busy = false
                            selected = emptySet(); local++
                            Toast.makeText(ctx, "${n}장을 의료서류 앨범으로 옮겼어요", Toast.LENGTH_SHORT).show()
                            refresh()
                        }
                    },
                    enabled = selected.isNotEmpty() && !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("의료서류로 옮기기") }
                OutlinedButton(
                    onClick = {
                        val pick = selected
                        scope.launch {
                            withContext(Dispatchers.IO) { Backfill.dismiss(pick) }
                            selected = emptySet(); local++
                        }
                    },
                    enabled = selected.isNotEmpty() && !busy,
                    modifier = Modifier.weight(1f),
                ) { Text("아니에요 (빼기)") }
            }
        }
    }
}

private val DAY_FMT = SimpleDateFormat("yy.MM.dd", Locale.KOREA)
