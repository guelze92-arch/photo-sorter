package com.photosorter.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(refresh: () -> Unit) {
    val ctx = LocalContext.current
    var s by remember { mutableFloatStateOf(Prefs.sensitivity.toFloat()) }
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("설정")

        SectionCard {
            Text("분류 민감도 · ${s.roundToInt()}단계", style = MaterialTheme.typography.titleMedium)
            Slider(
                value = s,
                onValueChange = { s = it },
                valueRange = 1f..5f,
                steps = 3,
                onValueChangeFinished = { Prefs.sensitivity = s.roundToInt() },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("신중 · 검토함 많음", style = MaterialTheme.typography.bodySmall)
                Text("과감 · 오분류 늘어남", style = MaterialTheme.typography.bodySmall)
            }
        }

        SectionCard {
            Text("정리할 폴더", style = MaterialTheme.typography.titleMedium)
            ToggleRow("카메라", "DCIM/Camera", Prefs.srcCamera) { Prefs.srcCamera = it }
            ToggleRow("다운로드", "Download", Prefs.srcDownload) { Prefs.srcDownload = it }
            ToggleRow("카카오톡 저장", "KakaoTalk 폴더", Prefs.srcKakao) { Prefs.srcKakao = it }
            Text(
                "스크린샷과 동영상은 정리하지 않아요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        SectionCard {
            ToggleRow("미리보기 모드", "사진을 옮기지 않고 결과만 모아요", Prefs.previewMode) {
                Prefs.previewMode = it
                refresh()
            }
            ToggleRow("하루 요약 알림", "밤 9시 이후 하루 1번", Prefs.notify) { Prefs.notify = it }
        }

        SectionCard {
            Text("저장 위치", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "인물 → Pictures/인물\n서류 → Pictures/서류/문서\n영수증 → Pictures/서류/영수증\n기타 → 원래 폴더에 그대로",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "구글 포토 백업: 위 폴더들도 '기기 폴더 백업'을 켜주세요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        SectionCard {
            Text("버전 $version", style = MaterialTheme.typography.bodySmall)
            Text(
                "사진은 폰 안에서만 분석하고 어디로도 보내지 않아요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}
