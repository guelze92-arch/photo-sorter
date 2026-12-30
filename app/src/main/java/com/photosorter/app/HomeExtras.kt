package com.photosorter.app

import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 구조 이사 진행 상황 */
@Composable
fun MigrationCard() {
    val msg by Migrator.state.collectAsState()
    if (msg.isEmpty()) return
    SectionCard {
        Text("폴더 구조 업데이트", style = MaterialTheme.typography.titleMedium)
        Text(msg, style = MaterialTheme.typography.bodyMedium)
        Text(
            "옮긴 사진은 '기록' 탭에서 되돌릴 수 있어요. 의료서류 앨범은 보험 청구 연동 때문에 그대로 둬요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 새 앨범이 생기면 구글 포토 백업을 켜라고 알려준다 (월별 폴더는 매달 새로 생김) */
@Composable
fun NewFoldersCard(tick: Int, refresh: () -> Unit) {
    val list = remember(tick) { Store.newFolders() }
    if (list.isEmpty()) return
    SectionCard {
        Text("새 앨범 ${list.size}개가 생겼어요", style = MaterialTheme.typography.titleMedium)
        Text(list.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "구글 포토 → 프로필 → 포토 설정 → 백업 → 기기 폴더 백업에서 켜야 백업돼요. " +
                "월별 앨범은 매달 새로 생겨서 그때마다 알려드려요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { Store.clearNewFolders(); refresh() }) { Text("켰어요") }
    }
}

/** 최근 7일 인물 사진 중 웃음·눈뜸·선명도가 좋은 사진 */
@Composable
fun BestCard(tick: Int) {
    val ctx = LocalContext.current
    val shots = remember(tick) {
        val since = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        Store.bestAll()
            .filter { it.taken >= since && File(it.path).exists() }
            .groupBy { DAY.format(Date(it.taken)) }
            .flatMap { (_, v) -> v.sortedByDescending { it.score }.take(2) }
            .sortedByDescending { it.taken }
            .take(9)
    }
    if (shots.isEmpty()) return
    var selected by remember { mutableStateOf(setOf<String>()) }
    val favLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == android.app.Activity.RESULT_OK) {
            Toast.makeText(ctx, "즐겨찾기로 표시했어요", Toast.LENGTH_SHORT).show()
            selected = emptySet()
        }
    }

    SectionCard {
        Text("이번 주 베스트 사진", style = MaterialTheme.typography.titleMedium)
        Text(
            "하루 2장씩, 웃는 얼굴·뜬 눈·선명도로 골랐어요. 눌러서 선택하세요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        shots.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { b ->
                    val on = b.path in selected
                    Box(
                        Modifier.weight(1f).aspectRatio(1f)
                            .border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(12.dp))
                            .clickable { selected = if (on) selected - b.path else selected + b.path },
                    ) {
                        Thumb(b.path, Modifier.fillMaxSize())
                        Text(
                            (if (on) "✓ " else "") + SHORT.format(Date(b.taken)),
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
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val uris = selected.mapNotNull { Gallery.uriOf(ctx, it) }
                    if (uris.isEmpty()) return@Button
                    runCatching {
                        val pi = MediaStore.createFavoriteRequest(ctx.contentResolver, uris, true)
                        favLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    }.onFailure { Toast.makeText(ctx, "즐겨찾기 요청을 열 수 없어요", Toast.LENGTH_SHORT).show() }
                },
                enabled = selected.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) { Text("즐겨찾기로 표시") }
            OutlinedButton(
                onClick = { selected.firstOrNull()?.let { Gallery.open(ctx, it) } },
                enabled = selected.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) { Text("갤러리에서 보기") }
        }
    }
}

private val DAY = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA)
private val SHORT = SimpleDateFormat("M.d", Locale.KOREA)

/** 블로그 모드: 켜 둔 동안 찍은 사진은 위치 지운 복사본이 블로그 앨범에 들어간다 */
@Composable
fun BlogCard(tick: Int) {
    val ctx = LocalContext.current
    var until by remember(tick) { mutableStateOf(Blog.activeUntil()) }
    val count = remember(tick, until) { Blog.countThisMonth() }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                Text("블로그 모드", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (until > 0) "켜짐 · ${SimpleDateFormat("H:mm", Locale.KOREA).format(Date(until))}까지 찍은 사진을 블로그 앨범에 복사"
                    else "꺼짐 · 켜면 ${Blog.DEFAULT_HOURS}시간 동안 찍은 사진을 블로그 앨범에 복사",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            androidx.compose.material3.Switch(checked = until > 0, onCheckedChange = { on ->
                if (on) Blog.turnOn() else Blog.turnOff()
                until = Blog.activeUntil()
                Blog.refreshTile(ctx)
            })
        }
        Text(
            "이번 달 블로그 앨범 ${count}장 · 복사본은 위치 정보를 지우고, 원본은 추억 앨범에 그대로 둬요. " +
                "빠른 설정에 '블로그 모드' 타일을 추가하면 카메라 켜기 전에 한 번에 켤 수 있어요. " +
                "이미 찍은 사진은 갤러리 공유 → '사진 정리반으로 분류' → '블로그로 복사'.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
