package com.photosorter.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
            ToggleRow("동영상 정리", "인물 영상 → 인물 앨범, 나머지 영상 → 일상 앨범 · 충전 중에만 · 촬영 1시간 뒤", Prefs.videoEnabled) {
                Prefs.videoEnabled = it
            }
            Text(
                "스크린샷과 화면 녹화는 정리하지 않아요. 영상도 하이라이트 후보에 들어가요.",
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
            ToggleRow("자동화 우선", "애매한 사진도 AI 추정대로 옮겨요 (기록에서 되돌리기 가능)", Prefs.autoUnsure) {
                Prefs.autoUnsure = it
            }
        }

        RulesCard()
        AlbumConfigCard(refresh)

        SectionCard {
            Text("앨범 구조", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Pictures/2026/2026_인물 · 2026_일상 (음식·풍경·반려동물 포함)\n" +
                    "Pictures/2026/2026_여행_12월_장소 · 2026_기념일_출생 · 2026_행사_…\n" +
                    "Pictures/보관/보관_영수증_2026 · 보관_문서 (필기·안내·레시피 포함) · 화면촬영 · 명함 · 신분\n" +
                    "Pictures/의료서류 (보험 청구 연동, 그대로 유지)\n" +
                    "월별로는 갤러리 사진 탭에서 보면 돼요. 갤러리에는 맨 아래 앨범 이름만 보여요",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "스크린샷은 그대로 둬요. 모든 앨범은 Pictures 폴더 안에 있어요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            ToggleRow(
                "신분증 앨범 숨기기",
                "보관_신분을 갤러리와 구글 포토 백업에서 빼요. 앱의 글자 검색으로는 계속 찾을 수 있어요. 이미 백업된 사진은 구글 포토에 남아요",
                Prefs.hideIdAlbum,
            ) {
                Prefs.hideIdAlbum = it
                Albums.applyIdHidden(ctx)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { Gallery.openApp(ctx) }) { Text("갤러리 열기") }
        }

        SectionCard {
            Text("갤러리에서 '보관' 접어두기", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "1. 갤러리 → 앨범 탭\n2. 보관_ 앨범 하나를 길게 눌러 선택\n3. 나머지 보관_ 앨범도 함께 선택\n" +
                    "4. 아래 메뉴에서 '그룹 만들기'(또는 ⋮ → 그룹) → 이름: 보관\n" +
                    "같은 방법으로 '추억' 그룹도 만들 수 있어요. 메뉴 이름은 One UI 버전마다 조금 달라요.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "구글 포토 백업: 새 앨범이 생기면 홈에서 알려드려요. '기기 폴더 백업'을 켜주세요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (Prefs.migratedCount > 0) {
                Text(
                    "예전 폴더에서 새 구조로 옮긴 사진: ${Prefs.migratedCount}장",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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

/** 내 분류 규칙: 글자에 키워드가 있으면 지정한 앨범으로 */
@Composable
fun RulesCard() {
    var rules by remember { mutableStateOf(Store.rules()) }
    var keyword by remember { mutableStateOf("") }
    var target by remember { mutableStateOf(Target.NOTICE) }
    var menu by remember { mutableStateOf(false) }

    SectionCard {
        Text("내 분류 규칙", style = MaterialTheme.typography.titleMedium)
        Text(
            "사진 속 글자에 키워드가 있으면 그 앨범으로 보내요. 의료서류 판정보다 먼저 적용돼요. (얼굴이 크게 나온 사진은 인물 우선)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        rules.forEach { r ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("'${r.keyword}' → ${Target.labelOf(r.target)}", modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    rules = rules - r
                    Store.saveRules(rules)
                }) { Text("삭제") }
            }
        }
        OutlinedTextField(
            value = keyword,
            onValueChange = { keyword = it },
            singleLine = true,
            label = { Text("키워드 (예: 어린이집)") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { menu = true }) { Text("→ ${target.label} ▾") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    Target.pickable.filter { it != Target.PERSON }.forEach { t ->
                        DropdownMenuItem(text = { Text(t.label) }, onClick = { target = t; menu = false })
                    }
                }
            }
            Button(
                onClick = {
                    rules = rules + Rule(keyword.trim(), target.name)
                    Store.saveRules(rules)
                    keyword = ""
                },
                enabled = keyword.isNotBlank(),
            ) { Text("추가") }
        }
    }
}
