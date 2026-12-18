@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.example.audiobook

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ReaderTab(vm: AppVM) {
    val pars = vm.paragraphs
    if (pars.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
            Text("Электронная книга не загружена.\nДобавьте её в разделе «Файлы».", textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val id = vm.book!!.id
    val notes by remember(id) { vm.dao.notes(id) }.collectAsState(emptyList())
    val noted = remember(notes) { notes.map { vm.parAt(it.charOffset) }.toSet() }
    val state = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    var sel by remember { mutableStateOf<Int?>(null) }
    var noteFor by remember { mutableStateOf<Int?>(null) }
    val cur = vm.currentPar()
    LaunchedEffect(cur, follow) { if (follow && cur >= 0) state.animateScrollToItem((cur - 1).coerceAtLeast(0)) }

    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = follow, onClick = { follow = !follow }, label = { Text("Следить за аудио") })
            Spacer(Modifier.weight(1f))
            TextButton({ vm.setFont(vm.fontSize - 1) }) { Text("A−") }
            TextButton({ vm.setFont(vm.fontSize + 1) }) { Text("A+") }
        }
        LazyColumn(state = state, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            itemsIndexed(pars) { i, t ->
                val hl = i == cur
                Text(
                    (if (i in noted) "✎ " else "") + t,
                    fontSize = vm.fontSize.sp, lineHeight = (vm.fontSize * 1.5f).sp, fontFamily = FontFamily.Serif,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (hl) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .45f) else Color.Transparent)
                        .clickable { sel = i }.padding(horizontal = 8.dp, vertical = 6.dp))
            }
        }
    }
    sel?.let { i ->
        AlertDialog(onDismissRequest = { sel = null }, confirmButton = {},
            title = { Text(pars[i].take(90) + if (pars[i].length > 90) "…" else "", style = MaterialTheme.typography.bodyMedium) },
            text = {
                Column {
                    TextButton({ vm.seekToPar(i); sel = null }) { Text("Слушать отсюда") }
                    TextButton({ vm.anchorPar(i); sel = null }) { Text("Сейчас звучит это место") }
                    TextButton({ noteFor = i; sel = null }) { Text("Добавить заметку") }
                }
            })
    }
    noteFor?.let { i ->
        var txt by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { noteFor = null }, title = { Text("Заметка") },
            text = { OutlinedTextField(txt, { txt = it }, Modifier.fillMaxWidth(), minLines = 3) },
            confirmButton = { TextButton({ if (txt.isNotBlank()) vm.addNote(i, txt.trim()); noteFor = null }) { Text("Сохранить") } },
            dismissButton = { TextButton({ noteFor = null }) { Text("Отмена") } })
    }
}

@Composable
fun NotesTab(vm: AppVM) {
    val id = vm.book!!.id
    val notes by remember(id) { vm.dao.notes(id) }.collectAsState(emptyList())
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.padding(12.dp)) {
                    Text("Точек синхронизации: ${vm.anchors.size}", style = MaterialTheme.typography.titleSmall)
                    Text("Привязка текста к аудио приблизительная. Чтобы уточнить: во время прослушивания откройте фрагмент во вкладке «Читать» и выберите «Сейчас звучит это место».",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (vm.anchors.isNotEmpty()) TextButton({ vm.clearAnchors() }) { Text("Сбросить точки") }
                }
            }
        }
        if (notes.isEmpty()) item {
            Text("Заметок пока нет. Откройте фрагмент текста и выберите «Добавить заметку».",
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
        items(notes, key = { it.id }) { n ->
            val par = vm.paragraphs.getOrNull(vm.parAt(n.charOffset)) ?: ""
            Card(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { vm.seekGlobal(n.ms) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(fmt(n.ms), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        if (par.isNotEmpty()) Text(par, maxLines = 2, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Serif,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Text(n.text)
                    }
                    TextButton({ vm.deleteNote(n) }) { Text("✕") }
                }
            }
        }
    }
}

@Composable
fun HistoryTab(vm: AppVM) {
    val id = vm.book!!.id
    val list by remember(id) { vm.dao.sessions(id) }.collectAsState(emptyList())
    val df = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }
    if (list.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
            Text("История прослушивания появится здесь.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Всего прослушано: ${fmtLeft(list.sumOf { it.durMs })}", style = MaterialTheme.typography.titleSmall) }
        items(list, key = { it.id }) { s ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { vm.seekGlobal(s.fromMs) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(df.format(Date(s.start)))
                    Text("${fmt(s.fromMs)} → ${fmt(s.toMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(fmtLeft(s.durMs), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(vm: AppVM, id: Long, onDone: () -> Unit) {
    val book by remember(id) { vm.dao.bookFlow(id) }.collectAsState(null)
    val tracks by remember(id) { vm.dao.tracks(id) }.collectAsState(emptyList())
    var title by remember { mutableStateOf("") }
    var author by remember { mutableStateOf("") }
    var inited by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(book) {
        val b = book
        if (b != null && !inited) { title = if (b.title == "Новая книга") "" else b.title; author = b.author; inited = true }
    }
    val t by rememberUpdatedState(title); val a by rememberUpdatedState(author)
    val ready by rememberUpdatedState(inited); val ch by rememberUpdatedState(changed)
    DisposableEffect(id) { onDispose { if (ready) vm.saveMeta(id, t, a); if (ch) vm.invalidate(id) } }

    val pickText = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            msg = "Загружаю текст…"
            vm.importText(id, uri) { r ->
                r.onSuccess { m -> changed = true; if (title.isBlank()) title = m.title; if (author.isBlank()) author = m.author; msg = "Текст загружен" }
                    .onFailure { msg = it.message ?: "Ошибка загрузки" }
            }
        }
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) { msg = "Добавляю аудио…"; vm.addAudio(id, uris) { changed = true; msg = "Добавлено файлов: ${uris.size}" } }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Файлы книги") },
            navigationIcon = { TextButton(onDone) { Text("←", fontSize = 22.sp) } },
            actions = { TextButton(onDone) { Text("Готово") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).imePadding(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true) }
            item { OutlinedTextField(author, { author = it }, Modifier.fillMaxWidth(), label = { Text("Автор") }, singleLine = true) }
            item {
                Text("Электронная книга: " + if ((book?.textLen ?: 0) > 0) "загружена" else "не загружена", style = MaterialTheme.typography.titleSmall)
                Text("FB2, FB2.ZIP, EPUB, TXT, HTML", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                FilledTonalButton({ pickText.launch(arrayOf("*/*")) }) { Text(if ((book?.textLen ?: 0) > 0) "Заменить текст" else "Выбрать электронную книгу") }
            }
            item {
                Text("Аудио: ${tracks.size} файл(ов), порядок — сверху вниз", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                FilledTonalButton({ pickAudio.launch(arrayOf("audio/*", "application/ogg")) }) { Text("Добавить аудиофайлы") }
                if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            itemsIndexed(tracks, key = { _, tr -> tr.id }) { i, tr ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}.", Modifier.width(30.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(fmt(tr.durMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ changed = true; vm.moveTrack(id, tr, -1) }, enabled = i > 0) { Text("▲") }
                    IconButton({ changed = true; vm.moveTrack(id, tr, 1) }, enabled = i < tracks.size - 1) { Text("▼") }
                    IconButton({ changed = true; vm.removeTrack(id, tr) }) { Text("✕") }
                }
            }
        }
    }
}
