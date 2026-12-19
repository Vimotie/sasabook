@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.example.audiobook

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlin.math.roundToInt

fun fmt(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
fun fmtLeft(ms: Long): String { val m = ms.coerceAtLeast(0) / 60000; return if (m >= 60) "${m / 60} ч ${m % 60} мин" else "$m мин" }
fun fmtSpeed(s: Float): String {
    val r = (s * 100).roundToInt()
    return when { r % 100 == 0 -> "${r / 100}"; r % 10 == 0 -> "${r / 100},${(r % 100) / 10}"; else -> "${r / 100},${"%02d".format(r % 100)}" } + "×"
}

@Composable
fun UpdateDialogs(vm: AppVM) {
    val offer = vm.updateOffer
    if (offer != null) {
        AlertDialog(
            onDismissRequest = { if (vm.updProgress < 0f) vm.dismissOffer() },
            title = { Text("Доступно обновление") },
            text = {
                Column {
                    Text(offer.msg)
                    if (vm.updProgress >= 0f) {
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(progress = { vm.updProgress }, Modifier.fillMaxWidth())
                        Text("Скачиваю…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton({ offer.apkUrl?.let { vm.downloadUpdate(it) } }, enabled = vm.updProgress < 0f) { Text("Обновить") } },
            dismissButton = { TextButton({ vm.dismissOffer() }, enabled = vm.updProgress < 0f) { Text("Позже") } })
    } else if (vm.updStatus.isNotEmpty()) {
        AlertDialog(onDismissRequest = { vm.clearUpdStatus() }, title = { Text("Обновления") }, text = { Text(vm.updStatus) },
            confirmButton = { TextButton({ vm.clearUpdStatus() }) { Text("OK") } })
    }
}

@Composable
fun AppNav(vm: AppVM = viewModel()) {
    val nav = rememberNavController()
    LaunchedEffect(Unit) { vm.checkUpdate(false) }
    NavHost(nav, "library") {
        composable("library") {
            LibraryScreen(vm, onOpen = { nav.navigate("book/$it") },
                onNew = { vm.newBook { id -> nav.navigate("edit/$id") } },
                onEdit = { nav.navigate("edit/$it") })
        }
        composable("book/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
            val id = e.arguments!!.getLong("id")
            BookScreen(vm, id, onBack = { nav.popBackStack() }, onEdit = { nav.navigate("edit/$it") })
        }
        composable("edit/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { e ->
            EditScreen(vm, e.arguments!!.getLong("id"), onDone = { nav.popBackStack() })
        }
    }
    UpdateDialogs(vm)
}

@Composable
fun CoverBox(title: String, size: Dp) {
    val hue = Math.floorMod(title.hashCode(), 360).toFloat()
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size / 6))
            .background(Brush.linearGradient(listOf(Color.hsv(hue, .45f, .80f), Color.hsv((hue + 40) % 360, .55f, .55f)))),
        contentAlignment = Alignment.Center
    ) { Text(title.trim().take(1).uppercase(), color = Color.White, fontSize = (size.value / 2.2f).sp, fontWeight = FontWeight.Bold) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(vm: AppVM, onOpen: (Long) -> Unit, onNew: () -> Unit, onEdit: (Long) -> Unit) {
    val books by vm.books.collectAsState()
    var menu by remember { mutableStateOf<Book?>(null) }
    val ctx = LocalContext.current
    Scaffold(
        topBar = { TopAppBar(title = { Text("Библиотека") }, actions = { TextButton({ vm.checkUpdate(true) }) { Text("Обновления") } }) },
        floatingActionButton = { FloatingActionButton(onClick = onNew) { Icon(Icons.Default.Add, "Добавить книгу") } }
    ) { pad ->
        if (books.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad).padding(32.dp), Alignment.Center) {
                Text("Здесь пока пусто.\nНажмите «+», чтобы добавить аудиокнигу.", textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(books, key = { it.id }) { b ->
                val frac = if (b.totalMs > 0) (b.posMs.toFloat() / b.totalMs).coerceIn(0f, 1f) else 0f
                Card(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).combinedClickable(onClick = { onOpen(b.id) }, onLongClick = { menu = b }),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CoverBox(b.title, 72.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(b.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (b.author.isNotBlank()) Text(b.author, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(progress = { frac }, Modifier.fillMaxWidth())
                            Spacer(Modifier.height(4.dp))
                            Text(if (b.totalMs > 0) "${(frac * 100).toInt()}% · осталось ${fmtLeft(b.totalMs - b.posMs)}" else "Нет аудио",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    menu?.let { b ->
        AlertDialog(onDismissRequest = { menu = null }, confirmButton = {}, title = { Text(b.title, maxLines = 2) }, text = {
            Column {
                TextButton({ onEdit(b.id); menu = null }) { Text("Файлы и название") }
                TextButton({ vm.deleteBook(b.id); menu = null }) { Text("Удалить книгу") }
            }
        })
    }
}

@Composable
fun PlayPause(playing: Boolean, size: Dp, tint: Color) {
    Box(Modifier.size(size), Alignment.Center) {
        if (!playing) Icon(Icons.Default.PlayArrow, "Играть", Modifier.size(size), tint = tint)
        else Row(horizontalArrangement = Arrangement.spacedBy(size / 6)) {
            repeat(2) { Box(Modifier.width(size / 5).height(size * 0.6f).clip(RoundedCornerShape(2.dp)).background(tint)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookScreen(vm: AppVM, id: Long, onBack: () -> Unit, onEdit: (Long) -> Unit) {
    LaunchedEffect(id, vm.loadedId) { if (vm.loadedId != id) vm.open(id) }
    val view = LocalView.current
    DisposableEffect(vm.autoRunning) { view.keepScreenOn = vm.autoRunning; onDispose { view.keepScreenOn = false } }
    val b = vm.book
    var tab by rememberSaveable { mutableStateOf(0) }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(b?.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { TextButton(onBack) { Text("←", fontSize = 22.sp) } },
            actions = { TextButton({ onEdit(id) }) { Text("Файлы") } })
    }) { pad ->
        Column(Modifier.padding(pad)) {
            TabRow(selectedTabIndex = tab) {
                listOf("Слушать", "Читать", "Заметки", "История").forEachIndexed { i, t ->
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t, maxLines = 1) })
                }
            }
            if (vm.loadedId != id || b == null) return@Column
            Box(Modifier.weight(1f)) {
                when (tab) { 0 -> PlayerTab(vm); 1 -> ReaderTab(vm); 2 -> NotesTab(vm); else -> HistoryTab(vm) }
            }
            if (tab != 0) MiniBar(vm)
        }
    }
}

@Composable
fun MiniBar(vm: AppVM) {
    var speedDlg by remember { mutableStateOf(false) }
    Surface(tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.toggle() }) { PlayPause(vm.playing, 28.dp, MaterialTheme.colorScheme.primary) }
            Text("${fmt(vm.posMs)} / ${fmt(vm.totalMs)}", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            TextButton({ vm.skip(-15_000) }) { Text("−15") }
            TextButton({ vm.skip(15_000) }) { Text("+15") }
            TextButton({ speedDlg = true }) { Text(fmtSpeed(vm.speed)) }
        }
    }
    if (speedDlg) SpeedDialog(vm) { speedDlg = false }
}

@Composable
fun SpeedDialog(vm: AppVM, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, confirmButton = { TextButton(onDismiss) { Text("Готово") } },
        title = { Text("Скорость: ${fmtSpeed(vm.speed)}") }, text = {
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf(0.8f, 1f, 1.25f, 1.5f, 2f).forEach { s ->
                        FilterChip(selected = vm.speed == s, onClick = { vm.changeSpeed(s) }, label = { Text(fmtSpeed(s).removeSuffix("×")) })
                    }
                }
                Slider(value = vm.speed, onValueChange = { vm.changeSpeed((it * 20).roundToInt() / 20f) }, valueRange = 0.5f..3f, steps = 49)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Пропускать паузы", Modifier.weight(1f))
                    Switch(vm.skipSilence, { vm.changeSkipSilence(it) })
                }
            }
        })
}

@Composable
fun PlayerTab(vm: AppVM) {
    val b = vm.book ?: return
    var drag by remember { mutableStateOf<Float?>(null) }
    var speedDlg by remember { mutableStateOf(false) }
    val shown = drag?.toLong() ?: vm.posMs
    val ti = vm.trackIndexAt(shown)
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        CoverBox(b.title, 190.dp)
        Spacer(Modifier.height(24.dp))
        Text(b.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (b.author.isNotBlank()) Text(b.author, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        if (vm.tracks.isNotEmpty())
            Text("${ti + 1}/${vm.tracks.size} · ${vm.tracks[ti].name}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else Text("Добавьте аудиофайлы в разделе «Файлы»", color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(20.dp))
        Slider(value = (drag ?: vm.posMs.toFloat()).coerceAtMost(maxOf(1f, vm.totalMs.toFloat())),
            onValueChange = { drag = it },
            onValueChangeFinished = { drag?.let { vm.seekGlobal(it.toLong()) }; drag = null },
            valueRange = 0f..maxOf(1f, vm.totalMs.toFloat()))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmt(shown), style = MaterialTheme.typography.labelMedium)
            Text("−" + fmt(vm.totalMs - shown), style = MaterialTheme.typography.labelMedium)
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton({ vm.prevTrack() }) { Text("⏮", fontSize = 20.sp) }
            TextButton({ vm.skip(-15_000) }) { Text("−15", fontSize = 16.sp) }
            FilledIconButton({ vm.toggle() }, Modifier.size(72.dp)) { PlayPause(vm.playing, 34.dp, MaterialTheme.colorScheme.onPrimary) }
            TextButton({ vm.skip(15_000) }) { Text("+15", fontSize = 16.sp) }
            TextButton({ vm.nextTrack() }) { Text("⏭", fontSize = 20.sp) }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton({ speedDlg = true }) { Text("Скорость ${fmtSpeed(vm.speed)}") }
        Spacer(Modifier.weight(1f))
    }
    if (speedDlg) SpeedDialog(vm) { speedDlg = false }
}
