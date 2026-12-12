package com.photosorter.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(tick: Int, refresh: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val list = remember(tick) { Store.review().filter { File(it.path).exists() } }
    var mode by remember { mutableStateOf(Prefs.reviewMode) }

    // kind: "PERSON" / "DOC" / "OTHER"
    val decide: (List<ReviewItem>, String) -> Unit = { chosen, kind ->
        scope.launch {
            withContext(Dispatchers.IO) {
                chosen.forEach { Actions.resolveReview(ctx, it, Actions.targetFor(it, kind)) }
            }
            refresh()
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("검토함", "AI가 애매하다고 본 사진 ${list.size}장")
        Row(Modifier.padding(horizontal = 16.dp)) {
            FilterChip(
                selected = mode == "swipe",
                onClick = { mode = "swipe"; Prefs.reviewMode = "swipe" },
                label = { Text("한 장씩") },
            )
            Spacer(Modifier.width(8.dp))
            FilterChip(
                selected = mode == "grid",
                onClick = { mode = "grid"; Prefs.reviewMode = "grid" },
                label = { Text("여러 장 한 번에") },
            )
        }
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("검토할 사진이 없어요", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else if (mode == "swipe") {
            SwipeReview(list.first(), list.size) { kind -> decide(listOf(list.first()), kind) }
        } else {
            GridReview(list, decide)
        }
    }
}

@Composable
fun SwipeReview(item: ReviewItem, remaining: Int, onDecide: (String) -> Unit) {
    val decide by rememberUpdatedState(onDecide)
    var offset by remember(item.path) { mutableStateOf(Offset.Zero) }
    val thr = with(LocalDensity.current) { 110.dp.toPx() }
    val hint = when {
        offset.x < -thr / 2 -> "인물"
        offset.x > thr / 2 -> "서류"
        offset.y > thr / 2 -> "일상"
        offset.y < -thr / 2 -> "의료서류"
        else -> null
    }

    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            "← 인물   서류 →   ↑ 의료   ↓ 일상",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = offset.x
                    translationY = offset.y
                    rotationZ = offset.x / 40f
                }
                .pointerInput(item.path) {
                    detectDragGestures(
                        onDragEnd = {
                            val o = offset
                            when {
                                o.x < -thr -> decide("PERSON")
                                o.x > thr -> decide("DOC")
                                o.y > thr -> decide("OTHER")
                                o.y < -thr -> decide("MEDICAL")
                                else -> offset = Offset.Zero
                            }
                        },
                        onDragCancel = { offset = Offset.Zero },
                    ) { change, drag ->
                        change.consume()
                        offset += drag
                    }
                },
        ) {
            AsyncImage(
                model = File(item.path),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(24.dp)),
            )
            if (hint != null) {
                Text(
                    hint,
                    color = MaterialTheme.colorScheme.onPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(16.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "AI 추정: ${Target.labelOf(item.leaning)} · 남은 사진 ${remaining}장",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { decide("PERSON") }, modifier = Modifier.weight(1f)) { Text("인물") }
            OutlinedButton(onClick = { decide("DOC") }, modifier = Modifier.weight(1f)) { Text("서류") }
            OutlinedButton(onClick = { decide("MEDICAL") }, modifier = Modifier.weight(1f)) { Text("의료") }
            OutlinedButton(onClick = { decide("OTHER") }, modifier = Modifier.weight(1f)) { Text("일상") }
        }
        Box {
            var menu by remember { mutableStateOf(false) }
            TextButton(onClick = { menu = true }) { Text("다른 앨범 고르기 ▾") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                Target.pickable.forEach { t ->
                    DropdownMenuItem(text = { Text(t.label) }, onClick = { menu = false; decide(t.name) })
                }
                DropdownMenuItem(text = { Text("그대로 두기") }, onClick = { menu = false; decide("KEEP") })
            }
        }
    }
}

@Composable
fun GridReview(list: List<ReviewItem>, onDecide: (List<ReviewItem>, String) -> Unit) {
    var selected by remember { mutableStateOf(setOf<String>()) }
    val chosen = list.filter { it.path in selected }

    Column(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(list, key = { it.path }) { item ->
                val sel = item.path in selected
                Box(
                    Modifier
                        .aspectRatio(1f)
                        .clickable { selected = if (sel) selected - item.path else selected + item.path },
                ) {
                    Thumb(item.path, Modifier.fillMaxSize())
                    if (sel) {
                        Box(
                            Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        )
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                        )
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${chosen.size}장 선택", modifier = Modifier.weight(1f))
                OutlinedButton(onClick = {
                    selected = if (selected.size == list.size) emptySet() else list.map { it.path }.toSet()
                }) { Text(if (selected.size == list.size) "선택 해제" else "전체 선택") }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("PERSON" to "인물", "DOC" to "서류", "MEDICAL" to "의료", "OTHER" to "일상").forEach { (kind, label) ->
                    Button(
                        onClick = { onDecide(chosen, kind); selected = emptySet() },
                        enabled = chosen.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    ) { Text(label) }
                }
            }
        }
    }
}
