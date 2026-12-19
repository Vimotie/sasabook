@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.example.audiobook

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Своё меню выделения текста: вместо стандартного показывает панель «В заметки». */
class NoteToolbar : TextToolbar {
    var visible by mutableStateOf(false)
    var copy: (() -> Unit)? = null

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?
    ) {
        copy = onCopyRequested
        visible = true
    }

    override fun hide() { visible = false }

    override val status: TextToolbarStatus
        get() = if (visible) TextToolbarStatus.Shown else TextToolbarStatus.Hidden
}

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
    val anchored = remember(vm.anchors) { vm.anchors.map { vm.parAt(it.charOffset) }.toSet() }
    val state = rememberLazyListState()
    var follow by remember { mutableStateOf(true) }
    var sel by remember { mutableStateOf<Int?>(null) }
    var syncDlg by remember { mutableStateOf(false) }
    var quote by remember { mutableStateOf<String?>(null) }
    var flash by remember { mutableStateOf("") }
    val toolbar = remember { NoteToolbar() }
    val clipboard = LocalClipboardManager.current
    val cur = vm.currentPar()

    LaunchedEffect(cur, follow, toolbar.visible) {
        if (follow && !toolbar.visible && cur >= 0) state.animateScrollToItem((cur - 1).coerceAtLeast(0))
    }
    LaunchedEffect(flash) { if (flash.isNotEmpty()) { delay(1800); flash = "" } }

    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = follow, onClick = { follow = !follow }, label = { Text("Следить") })
            TextButton({ syncDlg = true }) { Text(if (vm.syncMode) "⚓ Синхр. ВКЛ" else "⚓ Синхр.") }
            Spacer(Modifier.weight(1f))
            TextButton({ vm.setFont(vm.fontSize - 1) }) { Text("A−") }
            TextButton({ vm.setFont(vm.fontSize + 1) }) { Text("A+") }
        }
        CompositionLocalProvider(LocalTextToolbar provides toolbar) {
            SelectionContainer(Modifier.weight(1f)) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    itemsIndexed(pars) { i, t ->
                        val hl = i == cur
                        val marker = (if (i in anchored) "⚓" else "") + (if (i in noted) "✎" else "")
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                .background(if (hl) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .45f) else Color.Transparent)
                                .clickable {
                                    if (vm.syncMode) { vm.anchorPar(i); flash = "Привязано к ${fmt(vm.posMs)}" } else sel = i
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp)
                        ) {
                            DisableSelection {
                                Text(marker, Modifier.width(30.dp), color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                            }
                            Text(t, Modifier.weight(1f), fontSize = vm.fontSize.sp, lineHeight = (vm.fontSize * 1.5f).sp,
                                fontFamily = FontFamily.Serif)
                        }
                    }
                }
            }
        }
        if (flash.isNotEmpty()) {
            Text(flash, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary)
        }
        if (toolbar.visible) {
            Surface(tonalElevation = 6.dp) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Button({
                        toolbar.copy?.invoke()
                        val q = clipboard.getText()?.text?.trim().orEmpty()
                        if (q.isNotEmpty()) quote = q
                    }) { Text("В заметки") }
                    TextButton({ toolbar.copy?.invoke(); flash = "Скопировано" }) { Text("Копировать") }
                }
            }
        }
    }

    sel?.let { i ->
        AlertDialog(onDismissRequest = { sel = null }, confirmButton = {},
            title = { Text(pars[i].take(90) + if (pars[i].length > 90) "…" else "", style = MaterialTheme.typography.bodyMedium) },
            text = {
                Column {
                    TextButton({ vm.seekToPar(i); sel = null }) { Text("Слушать отсюда") }
                    TextButton({ vm.anchorPar(i); flash = "Привязано к ${fmt(vm.posMs)}"; sel = null }) { Text("Сейчас звучит это место") }
                    if (i in anchored) TextButton({ vm.removeAnchorsAt(i); sel = null }) { Text("Убрать привязку") }
                }
            })
    }
    quote?.let { q ->
        var txt by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { quote = null }, title = { Text("Заметка") },
            text = {
                Column {
                    Text(q, fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic, style = MaterialTheme.typography.bodySmall,
                        maxLines = 8, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(txt, { txt = it }, Modifier.fillMaxWidth(), minLines = 2, label = { Text("Комментарий (необязательно)") })
                }
            },
            confirmButton = {
                TextButton({
                    vm.addNote(q, txt.trim(), vm.findPar(q, state.firstVisibleItemIndex, cur))
                    quote = null; flash = "Заметка сохранена"
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton({ quote = null }) { Text("Отмена") } })
    }
    if (syncDlg) SyncDialog(vm) { syncDlg = false }
}

@Composable
fun SyncDialog(vm: AppVM, onDismiss: () -> Unit) {
    val chapters = remember(vm.paragraphs) { vm.chapterPars() }
    val m = vm.tracks.size
    var start by remember { mutableStateOf(1) }
    var msg by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, confirmButton = { TextButton(onDismiss) { Text("Закрыть") } },
        title = { Text("Синхронизация") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Точек привязки: ${vm.anchors.size}", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Режим привязки: нажатие на абзац связывает его с моментом, который звучит сейчас",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(vm.syncMode, { vm.syncMode = it })
                }
                HorizontalDivider()
                Text("По главам", style = MaterialTheme.typography.titleSmall)
                Text("Найдено глав: ${chapters.size}, аудиофайлов: $m", style = MaterialTheme.typography.bodySmall)
                if (chapters.isNotEmpty() && m > 0) {
                    val maxStart = (chapters.size - m + 1).coerceAtLeast(1)
                    val s = start.coerceIn(1, maxStart)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Первый файл = глава №", Modifier.weight(1f))
                        TextButton({ start = (s - 1).coerceAtLeast(1) }) { Text("−") }
                        Text("$s")
                        TextButton({ start = (s + 1).coerceAtMost(maxStart) }) { Text("+") }
                    }
                    Text("«" + vm.paragraphs[chapters[s - 1]].take(60) + "»", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button({ msg = "Привязано файлов: " + vm.autoSyncChapters(s - 1) }) { Text("Привязать файлы к главам") }
                } else if (chapters.isEmpty()) {
                    Text("Заголовки глав в тексте не найдены. Используйте режим привязки вручную.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
                Text("Автоматически (распознавание речи)", style = MaterialTheme.typography.titleSmall)
                Text("Приложение офлайн распознаёт короткие отрывки аудио по всей книге и находит их в тексте. Только русский язык. Это займёт несколько минут: держите приложение открытым.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!vm.modelReady) {
                    Button({ vm.downloadModel() }, enabled = !vm.autoRunning) { Text("Скачать модель (≈45 МБ)") }
                } else {
                    Button({ vm.startAutoSync() }, enabled = !vm.autoRunning && vm.tracks.isNotEmpty() && vm.paragraphs.isNotEmpty()) {
                        Text("Определить автоматически")
                    }
                }
                if (vm.autoRunning) {
                    LinearProgressIndicator(progress = { vm.autoProgress }, Modifier.fillMaxWidth())
                    TextButton({ vm.cancelAuto() }) { Text("Остановить") }
                }
                if (vm.autoMsg.isNotEmpty()) Text(vm.autoMsg, color = MaterialTheme.colorScheme.primary)
                HorizontalDivider()
                if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.primary)
                TextButton({ vm.clearAnchors(); msg = "Привязки сброшены" }, enabled = vm.anchors.isNotEmpty()) { Text("Сбросить все привязки") }
            }
        })
}

@Composable
fun NotesTab(vm: AppVM) {
    val id = vm.book!!.id
    val notes by remember(id) { vm.dao.notes(id) }.collectAsState(emptyList())
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (notes.isEmpty()) item {
            Text("Заметок пока нет. Во вкладке «Читать» удерживайте текст, выделите нужный фрагмент и нажмите «В заметки».",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(notes, key = { it.id }) { n ->
            Card(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { vm.seekGlobal(n.ms) },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(fmt(n.ms), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        if (n.quote.isNotBlank()) Text(n.quote, fontFamily = FontFamily.Serif, fontStyle = FontStyle.Italic,
                            style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = TextOverflow.Ellipsis)
                        if (n.text.isNotBlank()) { Spacer(Modifier.height(6.dp)); Text(n.text) }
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

@Composable
fun EditScreen(vm: AppVM, id: Long, onDone: () -> Unit) {
    val book by remember(id) { vm.dao.bookFlow(id) }.collectAsState(null)
    val tracks by remember(id) { vm.dao.tracks(id) }.collectAsState(emptyList())
    var title by remember { mutableStateOf("") }
    var author by remember { mutableStateOf("") }
    var inited by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var renameTr by remember { mutableStateOf<Track?>(null) }
    LaunchedEffect(book) {
        val b = book
        if (b != null && !inited) { title = if (b.title == "Новая книга") "" else b.title; author = b.author; inited = true }
    }
    val t by rememberUpdatedState(title); val a by rememberUpdatedState(author)
    val ready by rememberUpdatedState(inited); val ch by rememberUpdatedState(changed)
    DisposableEffect(id) { onDispose { if (ready) vm.saveMeta(id, t, a); if (ch) vm.invalidate(id) } }

    val order = remember(tracks) { mutableStateListOf<Track>().also { it.addAll(tracks) } }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var dragId by remember { mutableStateOf<Long?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    val headerCount = 4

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
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.exportZip(id, uri)
    }
    val saveMp3 = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/mpeg")) { uri ->
        if (uri != null) vm.exportMp3(id, uri)
    }
    val fileBase = title.ifBlank { "audiobook" }.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    Scaffold(topBar = {
        TopAppBar(title = { Text("Файлы книги") },
            navigationIcon = { TextButton(onDone) { Text("←", fontSize = 22.sp) } },
            actions = { TextButton(onDone) { Text("Готово") } })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).imePadding(), state = listState, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true) }
            item { OutlinedTextField(author, { author = it }, Modifier.fillMaxWidth(), label = { Text("Автор") }, singleLine = true) }
            item {
                Text("Электронная книга: " + if ((book?.textLen ?: 0) > 0) "загружена" else "не загружена", style = MaterialTheme.typography.titleSmall)
                Text("FB2, FB2.ZIP, EPUB, TXT, HTML", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                FilledTonalButton({ pickText.launch(arrayOf("*/*")) }) { Text(if ((book?.textLen ?: 0) > 0) "Заменить текст" else "Выбрать электронную книгу") }
            }
            item {
                Text("Аудио: ${tracks.size} файл(ов)", style = MaterialTheme.typography.titleSmall)
                Text("Чтобы поменять порядок, зажмите строку и перетащите. Нажмите ✎, чтобы переименовать.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                FilledTonalButton({ pickAudio.launch(arrayOf("audio/*", "application/ogg")) }) { Text("Добавить аудиофайлы") }
                if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            itemsIndexed(order, key = { _, tr -> tr.id }) { i, tr ->
                val dragging = dragId == tr.id
                Row(
                    Modifier.fillMaxWidth()
                        .then(if (dragging) Modifier.zIndex(1f).graphicsLayer { translationY = dragDy } else Modifier.animateItem())
                        .background(if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent, RoundedCornerShape(10.dp))
                        .pointerInput(tr.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragId = tr.id; dragDy = 0f },
                                onDrag = { change, amount ->
                                    change.consume()
                                    dragDy += amount.y
                                    val infos = listState.layoutInfo.visibleItemsInfo
                                    val me = infos.firstOrNull { it.key == tr.id }
                                    if (me != null) {
                                        val center = me.offset + me.size / 2f + dragDy
                                        val target = infos.firstOrNull {
                                            it.key != tr.id && it.index >= headerCount && center > it.offset && center < it.offset + it.size
                                        }
                                        if (target != null) {
                                            val from = order.indexOfFirst { it.id == tr.id }
                                            val to = order.indexOfFirst { it.id == target.key }
                                            if (from >= 0 && to >= 0) {
                                                order.add(to, order.removeAt(from))
                                                dragDy -= if (target.index > me.index) target.size else -target.size
                                            }
                                        }
                                        val top = listState.layoutInfo.viewportStartOffset
                                        val bottom = listState.layoutInfo.viewportEndOffset
                                        val pos = me.offset + dragDy
                                        val v = when {
                                            pos < top + 40 -> -24f
                                            pos + me.size > bottom - 40 -> 24f
                                            else -> 0f
                                        }
                                        if (v != 0f) scope.launch { listState.scrollBy(v); dragDy += v }
                                    }
                                },
                                onDragEnd = {
                                    if (order.map { it.id } != tracks.map { it.id }) {
                                        changed = true
                                        vm.reorder(id, order.map { it.id })
                                    }
                                    dragId = null; dragDy = 0f
                                },
                                onDragCancel = { dragId = null; dragDy = 0f }
                            )
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("☰", Modifier.padding(horizontal = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${i + 1}.", Modifier.width(32.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr.name)
                        Text(fmt(tr.durMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({ renameTr = tr }) { Text("✎") }
                    IconButton({ changed = true; vm.removeTrack(id, tr) }) { Text("✕") }
                }
            }
            item {
                Spacer(Modifier.height(12.dp))
                Text("Экспорт аудиокниги", style = MaterialTheme.typography.titleSmall)
                Text("Соберите книгу в файл, который можно открыть в другом приложении.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                FilledTonalButton({ saveZip.launch("$fileBase.zip") }, enabled = tracks.isNotEmpty()) { Text("ZIP: аудио, плейлист, текст, привязки") }
                Spacer(Modifier.height(6.dp))
                FilledTonalButton({ saveMp3.launch("$fileBase.mp3") }, enabled = tracks.isNotEmpty()) { Text("Один MP3-файл (если все файлы MP3)") }
                if (vm.exportMsg.isNotEmpty()) Text(vm.exportMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
    }

    renameTr?.let { tr ->
        var name by remember { mutableStateOf(tr.name) }
        AlertDialog(onDismissRequest = { renameTr = null }, title = { Text("Название файла") },
            text = { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth()) },
            confirmButton = { TextButton({ vm.renameTrack(tr, name.trim()); renameTr = null }) { Text("Сохранить") } },
            dismissButton = { TextButton({ renameTr = null }) { Text("Отмена") } })
    }
}
