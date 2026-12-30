package com.photosorter.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val start = intent?.getStringExtra("tab")
        setContent { AppTheme { Root(start) } }
    }
}

enum class Tab(val label: String, val icon: ImageVector) {
    HOME("홈", Icons.Filled.Home),
    HIGHLIGHT("추억", Icons.Filled.Star),
    REVIEW("검토함", Icons.Filled.CheckCircle),
    EVENTS("사건", Icons.Filled.DateRange),
    SEARCH("검색", Icons.Filled.Search),
    HISTORY("기록", Icons.AutoMirrored.Filled.List),
    SETTINGS("설정", Icons.Filled.Settings),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Root(startTab: String? = null) {
    var hasAll by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasAll = Environment.isExternalStorageManager()
        tick++
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33) {
            permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION))
        }
    }

    if (!hasAll) {
        PermissionScreen()
        return
    }

    var tab by rememberSaveable { mutableStateOf(Tab.entries.firstOrNull { it.name == startTab } ?: Tab.HOME) }
    val refresh: () -> Unit = { tick++ }
    val reviewCount = remember(tick) { Store.review().size }

    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t; tick++ },
                        icon = {
                            if (t == Tab.REVIEW && reviewCount > 0) {
                                BadgedBox(badge = { Badge { Text("$reviewCount") } }) { Icon(t.icon, contentDescription = null) }
                            } else {
                                Icon(t.icon, contentDescription = null)
                            }
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                Tab.HOME -> HomeScreen(tick, refresh) { tab = Tab.EVENTS }
                Tab.HIGHLIGHT -> HighlightScreen(tick)
                Tab.REVIEW -> ReviewScreen(tick, refresh)
                Tab.EVENTS -> EventsScreen(tick)
                Tab.SEARCH -> SearchScreen(tick)
                Tab.HISTORY -> HistoryScreen(tick, refresh)
                Tab.SETTINGS -> SettingsScreen(refresh)
            }
        }
    }
}

@Composable
fun PermissionScreen() {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("모든 파일 접근 권한이 필요해요", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(
            "사진을 팝업 없이 인물·서류 폴더로 옮기려면 이 권한이 필요해요. 사진은 폰 밖으로 나가지 않아요.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = {
            val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            runCatching { ctx.startActivity(i) }.onFailure {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }) { Text("권한 허용하러 가기") }
    }
}

@Composable
fun HomeScreen(tick: Int, refresh: () -> Unit, goEvents: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var auto by remember { mutableStateOf(Prefs.autoEnabled) }
    val preview = remember(tick) { Prefs.previewMode }
    val pending = remember(tick) { Store.pending() }
    val today = remember(tick) { Store.today() }
    val lastRun = remember(tick) { Prefs.lastRun }
    var running by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("사진 정리반", "새 사진을 추억 · 보관 앨범으로 자동 정리해요")

        SectionCard {
            Text("오늘 정리한 사진", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            Row {
                StatBox("인물", today.person, Modifier.weight(1f))
                StatBox("일상", today.daily, Modifier.weight(1f))
                StatBox("보관", today.doc - today.medical, Modifier.weight(1f))
                StatBox("의료", today.medical, Modifier.weight(1f))
            }
            if (today.review > 0) {
                Text(
                    "검토 대기 ${today.review}장",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }

        if (!Prefs.yearLayoutApplied || Prefs.structureChanged) {
            SectionCard {
                Text("새 앨범 구조 적용하기", style = MaterialTheme.typography.titleMedium)
                Text(
                    "연도 폴더와 여행·기념일 앨범으로 정리하려면 '사건' 탭에서 1년치 분석 후 적용하세요.",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = goEvents) { Text("사건 탭으로") }
            }
        }
        val holding = remember(tick) { Catalog.all().count { it.held } }
        if (holding > 0) {
            Text(
                "집 밖에서 찍은 사진 ${holding}장은 귀가 후 여행 여부를 판단해서 정리해요",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            )
        }
        BlogCard(tick)
        MigrationCard()
        NewFoldersCard(tick, refresh)
        BestCard(tick)


        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("자동 정리", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (auto) "켜짐 · 촬영 10분 뒤부터, 15분마다 확인" else "꺼짐",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = auto, onCheckedChange = {
                    auto = it
                    Prefs.autoEnabled = it
                    App.schedule(ctx)
                })
            }
        }

        if (preview) {
            SectionCard {
                Text("미리보기 모드", style = MaterialTheme.typography.titleMedium)
                Text(
                    "아직 사진을 옮기지 않고, 옮길 예정인 결과만 모으고 있어요. 결과를 확인한 뒤 적용하세요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                val person = pending.count { it.target == Target.PERSON.name }
                val medical = pending.count { it.target == Target.MEDICAL.name }
                val archive = pending.count { Target.from(it.target)?.archive == true } - medical
                val memory = pending.size - person - archive - medical
                Text("인물 ${person}장 · 일상 등 ${memory}장 · 보관 ${archive}장 · 의료 ${medical}장", style = MaterialTheme.typography.titleSmall)
                if (pending.isNotEmpty()) {
                    TextButton(onClick = { showPreview = !showPreview }) {
                        Text(if (showPreview) "결과 접기" else "결과 보기")
                    }
                    if (showPreview) PreviewGrid(pending)
                }
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        scope.launch {
                            running = true
                            val n = withContext(Dispatchers.IO) { Actions.applyPending(ctx) }
                            running = false
                            Toast.makeText(ctx, "${n}장 정리 완료. 이제부터 자동으로 옮겨요.", Toast.LENGTH_SHORT).show()
                            refresh()
                        }
                    },
                    enabled = !running,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("확인했어요 · 적용하고 자동 이동 시작") }
            }
        }

        OutlinedButton(
            onClick = {
                scope.launch {
                    running = true
                    val n = Scanner.run(ctx, manual = true)
                    running = false
                    val msg = when {
                        n == 0 -> "새로 정리할 사진이 없어요"
                        Prefs.previewMode -> "${n}장 확인했어요 · 미리보기 결과와 검토함에 담았어요"
                        else -> "${n}장 확인하고 정리했어요"
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                    refresh()
                }
            },
            enabled = !running,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text(if (running) "확인 중…" else "지금 확인하기") }

        Text(
            (if (lastRun > 0) "마지막 확인 ${fmtTime(lastRun)} · " else "") + "자동 정리는 촬영 10분 뒤부터, 이 버튼은 바로 정리해요",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        Spacer(Modifier.height(8.dp))
        MedicalSyncCard(tick)
        BackfillCard(tick, refresh)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun StatBox(label: String, value: Int, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$value", style = MaterialTheme.typography.headlineMedium)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun PreviewGrid(items: List<PendingItem>) {
    items.take(40).chunked(4).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            row.forEach { p ->
                Box(Modifier.weight(1f).aspectRatio(1f)) {
                    Thumb(p.path, Modifier.fillMaxSize())
                    Text(
                        Target.labelOf(p.target),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }
            repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (items.size > 40) {
        Text("외 ${items.size - 40}장", style = MaterialTheme.typography.bodySmall)
    }
}
