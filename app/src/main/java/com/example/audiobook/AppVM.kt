package com.example.audiobook

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class UpdateInfo(val msg: String, val url: String?, val apkUrl: String?)

class AppVM(app: Application) : AndroidViewModel(app) {
    private val appCtx: Application = app
    private val repo = (app as App).repo
    val dao = repo.dao
    private val player get() = PlayerHolder.player
    private val prefs = app.getSharedPreferences("p", 0)

    val books = dao.books().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    var loadedId by mutableStateOf<Long?>(null); private set
    var book by mutableStateOf<Book?>(null); private set
    var tracks by mutableStateOf<List<Track>>(emptyList()); private set
    var paragraphs by mutableStateOf<List<String>>(emptyList()); private set
    var anchors by mutableStateOf<List<Anchor>>(emptyList()); private set
    var posMs by mutableLongStateOf(0L); private set
    var totalMs by mutableLongStateOf(0L); private set
    var playing by mutableStateOf(false); private set
    var speed by mutableFloatStateOf(1f); private set
    var fontSize by mutableIntStateOf(prefs.getInt("fs", 18)); private set
    var skipSilence by mutableStateOf(prefs.getBoolean("ss", false)); private set
    var syncMode by mutableStateOf(false)
    var exportMsg by mutableStateOf(""); private set
    var autoRunning by mutableStateOf(false); private set
    var autoProgress by mutableFloatStateOf(0f); private set
    var autoMsg by mutableStateOf(""); private set
    var modelReady by mutableStateOf(AutoSync.modelReady(app)); private set
    private var autoJob: Job? = null

    private var offsets = IntArray(0)
    private var cum = LongArray(0)
    private var textLen = 0
    private var anchorJob: Job? = null
    private var tickJob: Job? = null
    private var sessStart = 0L
    private var sessFrom = 0L
    private var pending: Pair<Long, Long>? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playing = isPlaying
            if (isPlaying) {
                sessStart = System.currentTimeMillis(); sessFrom = currentGlobal()
                tickJob?.cancel()
                tickJob = viewModelScope.launch {
                    var n = 0
                    while (true) {
                        delay(500)
                        posMs = currentGlobal()
                        if (++n % 10 == 0) saveProgress()
                    }
                }
            } else {
                tickJob?.cancel()
                posMs = currentGlobal()
                endSession(); saveProgress()
            }
        }
    }

    init {
        player.addListener(listener)
        player.skipSilenceEnabled = skipSilence
    }

    override fun onCleared() { player.removeListener(listener) }

    // ---------- библиотека ----------
    fun newBook(cb: (Long) -> Unit) { viewModelScope.launch { cb(repo.newBook()) } }

    fun deleteBook(id: Long) {
        viewModelScope.launch {
            if (loadedId == id) { player.stop(); player.clearMediaItems(); loadedId = null; book = null }
            repo.deleteBook(id)
        }
    }

    fun importText(id: Long, uri: Uri, cb: (Result<Parsers.Parsed>) -> Unit) {
        viewModelScope.launch { cb(repo.importText(id, uri)) }
    }
    fun addAudio(id: Long, uris: List<Uri>, cb: () -> Unit) { viewModelScope.launch { repo.addAudio(id, uris); cb() } }
    fun moveTrack(bookId: Long, t: Track, delta: Int) { viewModelScope.launch { repo.move(bookId, t.id, delta) } }
    fun removeTrack(bookId: Long, t: Track) { viewModelScope.launch { repo.removeTrack(bookId, t.id) } }

    fun saveMeta(id: Long, title: String, author: String) {
        viewModelScope.launch {
            val b = dao.book(id) ?: return@launch
            val nb = b.copy(title = title.ifBlank { "Без названия" }, author = author)
            dao.update(nb)
            if (loadedId == id) book = book?.copy(title = nb.title, author = nb.author)
        }
    }

    /** Файлы книги изменились — при следующем открытии перезагрузить. */
    fun invalidate(id: Long) {
        if (loadedId == id) {
            val p = currentGlobal()
            player.pause(); endSession(); saveProgress()
            pending = id to p
            loadedId = null
        }
    }

    // ---------- открытие книги ----------
    fun open(id: Long) {
        if (loadedId == id) return
        viewModelScope.launch {
            if (loadedId != null) { player.pause(); endSession(); saveProgress() }
            val b = dao.book(id) ?: return@launch
            val ts = dao.tracksNow(id)
            val txt = withContext(Dispatchers.IO) { repo.textFile(id).let { if (it.exists()) it.readText() else "" } }
            val start = pending?.takeIf { it.first == id }?.second ?: b.posMs
            pending = null

            book = b; tracks = ts; speed = b.speed
            var s = 0L
            cum = LongArray(ts.size).also { a -> ts.forEachIndexed { i, t -> a[i] = s; s += t.durMs } }
            totalMs = s
            paragraphs = if (txt.isEmpty()) emptyList() else txt.split("\n")
            textLen = if (txt.isEmpty()) 0 else txt.length + 1
            var o = 0
            offsets = IntArray(paragraphs.size) { val r = o; o += paragraphs[it].length + 1; r }

            anchorJob?.cancel()
            anchorJob = viewModelScope.launch { dao.anchors(id).collect { anchors = it } }

            player.setMediaItems(ts.map {
                MediaItem.Builder().setMediaId(it.id.toString()).setUri(it.uri)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(it.name).setArtist(b.title).build()).build()
            })
            player.prepare()
            player.setPlaybackSpeed(b.speed)
            loadedId = id
            seekGlobal(start)
            dao.savePos(id, start, System.currentTimeMillis())
        }
    }

    // ---------- воспроизведение ----------
    private fun currentGlobal(): Long {
        if (tracks.isEmpty() || cum.isEmpty()) return 0
        val i = player.currentMediaItemIndex.coerceIn(0, cum.size - 1)
        return cum[i] + player.currentPosition.coerceAtLeast(0)
    }

    fun trackIndexAt(ms: Long): Int {
        var i = 0
        while (i < cum.size - 1 && ms >= cum[i + 1]) i++
        return i
    }

    fun seekGlobal(ms: Long) {
        if (tracks.isEmpty()) return
        val t = ms.coerceIn(0, maxOf(0L, totalMs))
        val i = trackIndexAt(t)
        player.seekTo(i, t - cum[i])
        posMs = t
    }

    fun toggle() {
        if (tracks.isEmpty()) return
        if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) seekGlobal(0)
            player.play()
        }
    }
    fun skip(deltaMs: Long) = seekGlobal(currentGlobal() + deltaMs)
    fun nextTrack() { val i = player.currentMediaItemIndex; if (i < tracks.size - 1) { player.seekTo(i + 1, 0); posMs = currentGlobal() } }
    fun prevTrack() {
        val i = player.currentMediaItemIndex
        if (player.currentPosition > 3000 || i == 0) player.seekTo(i, 0) else player.seekTo(i - 1, 0)
        posMs = currentGlobal()
    }

    fun changeSpeed(s: Float) {
        speed = s; player.setPlaybackSpeed(s)
        loadedId?.let { id -> viewModelScope.launch { dao.saveSpeed(id, s) } }
    }
    fun changeSkipSilence(v: Boolean) { skipSilence = v; player.skipSilenceEnabled = v; prefs.edit().putBoolean("ss", v).apply() }
    fun setFont(n: Int) { fontSize = n.coerceIn(12, 32); prefs.edit().putInt("fs", fontSize).apply() }

    private fun saveProgress() {
        val id = loadedId ?: return
        val p = currentGlobal()
        viewModelScope.launch { dao.savePos(id, p, System.currentTimeMillis()) }
    }

    private fun endSession() {
        val id = loadedId ?: return
        if (sessStart == 0L) return
        val now = System.currentTimeMillis()
        val d = now - sessStart
        val from = sessFrom
        val to = currentGlobal()
        sessStart = 0
        if (d > 5000) viewModelScope.launch { dao.insertSession(Session(bookId = id, start = now - d, durMs = d, fromMs = from, toMs = to)) }
    }

    // ---------- текст ↔ аудио ----------
    fun parAt(ch: Int): Int {
        if (offsets.isEmpty()) return -1
        val i = offsets.binarySearch(ch)
        return (if (i >= 0) i else -i - 2).coerceIn(0, offsets.size - 1)
    }
    fun currentPar(): Int = if (paragraphs.isEmpty()) -1 else parAt(Sync.msToChar(posMs, anchors, totalMs, textLen))
    fun seekToPar(i: Int) { if (i in offsets.indices) seekGlobal(Sync.charToMs(offsets[i], anchors, totalMs, textLen)) }

    fun anchorPar(i: Int) {
        val id = loadedId ?: return
        if (i !in offsets.indices) return
        val ms = currentGlobal()
        viewModelScope.launch { dao.insertAnchor(Anchor(bookId = id, ms = ms, charOffset = offsets[i])) }
    }
    fun clearAnchors() { loadedId?.let { id -> viewModelScope.launch { dao.deleteAnchors(id) } } }

    fun addNote(quote: String, text: String, i: Int) {
        val id = loadedId ?: return
        if (i !in offsets.indices) return
        val ms = Sync.charToMs(offsets[i], anchors, totalMs, textLen)
        viewModelScope.launch { dao.insertNote(Note(bookId = id, charOffset = offsets[i], ms = ms, text = text, quote = quote)) }
    }

    fun findPar(quote: String, from: Int, fallback: Int): Int {
        val key = quote.lines().firstOrNull { it.isNotBlank() }?.trim()?.take(40) ?: return fallback.coerceAtLeast(0)
        for (i in maxOf(0, from - 2) until paragraphs.size) if (paragraphs[i].contains(key)) return i
        val j = paragraphs.indexOfFirst { it.contains(key) }
        return if (j >= 0) j else fallback.coerceAtLeast(0)
    }

    fun removeAnchorsAt(par: Int) {
        val list = anchors.filter { parAt(it.charOffset) == par }
        viewModelScope.launch { list.forEach { dao.deleteAnchor(it.id) } }
    }

    // ---------- автопривязка по главам ----------
    private val chapRe = Regex("^(глава|часть|книга|раздел|пролог|эпилог|предисловие|послесловие|chapter|part|prologue|epilogue)\\b.{0,60}$", RegexOption.IGNORE_CASE)
    private val chapNum = Regex("^([0-9]{1,3}|[IVXLCivxlc]{1,7})[.)]?$")

    fun chapterPars(): List<Int> = paragraphs.indices.filter {
        val t = paragraphs[it]
        t.length <= 70 && (chapRe.matches(t) || chapNum.matches(t))
    }

    /** Начало i-го аудиофайла привязывается к главе first+i. Возвращает число привязок. */
    fun autoSyncChapters(first: Int): Int {
        val id = loadedId ?: return 0
        val ch = chapterPars()
        val list = ArrayList<Anchor>()
        for (i in tracks.indices) {
            val c = first + i
            if (c !in ch.indices) break
            list.add(Anchor(bookId = id, ms = cum[i], charOffset = offsets[ch[c]]))
        }
        viewModelScope.launch { dao.deleteAnchors(id); list.forEach { dao.insertAnchor(it) } }
        return list.size
    }

    // ---------- автоматическая привязка ----------
    fun downloadModel() {
        if (autoRunning) return
        autoRunning = true; autoMsg = "Скачиваю модель…"; autoProgress = 0f
        autoJob = viewModelScope.launch {
            autoMsg = runCatching {
                AutoSync.downloadModel(appCtx) { p -> autoProgress = p.coerceIn(0f, 1f) }
                modelReady = AutoSync.modelReady(appCtx)
                "Модель установлена. Теперь можно запустить определение."
            }.getOrElse { if (it is CancellationException) "Остановлено" else "Не удалось скачать модель: ${it.message}" }
            autoRunning = false
        }
    }

    fun startAutoSync() {
        val id = loadedId ?: return
        if (autoRunning || paragraphs.isEmpty() || tracks.isEmpty()) return
        val ts = tracks; val c = cum; val tot = totalMs; val pars = paragraphs; val offs = offsets
        autoRunning = true; autoProgress = 0f; autoMsg = "Запуск…"
        autoJob = viewModelScope.launch {
            autoMsg = runCatching {
                val list = AutoSync.run(appCtx, ts, c, tot, pars, offs, id) { p, m -> autoProgress = p; autoMsg = m }
                if (list.size >= 3) {
                    dao.deleteAnchors(id)
                    list.forEach { dao.insertAnchor(it) }
                    "Готово: найдено точек привязки — ${list.size}"
                } else "Найдено слишком мало совпадений (${list.size}). Попробуйте привязку по главам или вручную."
            }.getOrElse { if (it is CancellationException) "Остановлено" else "Ошибка: ${it.message}" }
            autoRunning = false
        }
    }

    fun cancelAuto() { autoJob?.cancel() }

    // ---------- файлы и экспорт ----------
    fun reorder(bookId: Long, ids: List<Long>) {
        viewModelScope.launch {
            val m = dao.tracksNow(bookId)
            if (ids == m.map { it.id }) return@launch
            val byId = m.associateBy { it.id }
            ids.forEachIndexed { i, tid -> byId[tid]?.let { if (it.idx != i) dao.updateTrack(it.copy(idx = i)) } }
            dao.deleteAnchors(bookId)
        }
    }

    fun renameTrack(t: Track, name: String) {
        viewModelScope.launch { dao.updateTrack(t.copy(name = name.ifBlank { t.name })) }
    }

    fun exportZip(id: Long, uri: Uri) {
        viewModelScope.launch {
            exportMsg = "Подготовка…"
            exportMsg = runCatching { repo.exportZip(id, uri) { m -> exportMsg = m }; "Готово: ZIP сохранён" }
                .getOrElse { "Ошибка экспорта: ${it.message}" }
        }
    }

    fun exportMp3(id: Long, uri: Uri) {
        viewModelScope.launch {
            exportMsg = "Подготовка…"
            exportMsg = runCatching { repo.exportMp3(id, uri) { m -> exportMsg = m }; "Готово: MP3 сохранён" }
                .getOrElse { "Ошибка экспорта: ${it.message}" }
        }
    }
    fun deleteNote(n: Note) { viewModelScope.launch { dao.deleteNote(n.id) } }

    // ---------- обновления через GitHub ----------
    private fun newer(a: String, b: String): Boolean {
        val x = a.split('.').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    var updateOffer by mutableStateOf<UpdateInfo?>(null); private set
    var updStatus by mutableStateOf(""); private set
    var updProgress by mutableFloatStateOf(-1f); private set

    fun dismissOffer() { updateOffer = null }
    fun clearUpdStatus() { updStatus = "" }

    private fun fetchLatest(): UpdateInfo {
        val repoName = BuildConfig.GITHUB_REPO
        if (repoName == "OWNER/REPO") return UpdateInfo("Репозиторий не указан в сборке", null, null)
        val c = URL("https://api.github.com/repos/$repoName/releases/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (c.responseCode == 404) return UpdateInfo("Релизов пока нет. Репозиторий должен быть публичным.", null, null)
        val body = c.inputStream.bufferedReader().use { it.readText() }
        val tag = Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1) ?: ""
        val page = Regex("\"html_url\"\\s*:\\s*\"([^\"]+/releases/tag/[^\"]+)\"").find(body)?.groupValues?.get(1)
        val apk = Regex("\"browser_download_url\"\\s*:\\s*\"([^\"]+\\.apk)\"").find(body)?.groupValues?.get(1)
        return if (tag.isNotEmpty() && newer(tag.removePrefix("v"), BuildConfig.VERSION_NAME))
            UpdateInfo("Доступна версия $tag (у вас ${BuildConfig.VERSION_NAME}).", page, apk)
        else UpdateInfo("У вас последняя версия (${BuildConfig.VERSION_NAME}).", null, null)
    }

    /** manual = нажали кнопку; иначе проверка при запуске, не чаще раза в 6 часов. */
    fun checkUpdate(manual: Boolean) {
        if (!manual && System.currentTimeMillis() - prefs.getLong("upd", 0L) < 6 * 3600_000L) return
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { fetchLatest() }.getOrNull() }
            prefs.edit().putLong("upd", System.currentTimeMillis()).apply()
            when {
                r == null -> if (manual) updStatus = "Не удалось проверить обновления"
                r.apkUrl != null -> updateOffer = r
                manual -> updStatus = r.msg
            }
        }
    }

    fun downloadUpdate(url: String) {
        if (updProgress >= 0f) return
        updProgress = 0f
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(appCtx.cacheDir, "updates").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
                    val f = File(dir, "update.apk")
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 15000; c.readTimeout = 30000; c.instanceFollowRedirects = true
                    val total = c.contentLengthLong.coerceAtLeast(1L)
                    c.inputStream.use { ins ->
                        f.outputStream().use { o ->
                            val buf = ByteArray(65536)
                            var got = 0L
                            while (true) {
                                val n = ins.read(buf)
                                if (n < 0) break
                                o.write(buf, 0, n)
                                got += n
                                updProgress = (got.toFloat() / total).coerceIn(0f, 1f)
                            }
                        }
                    }
                    f
                }
            }
            updProgress = -1f
            res.onSuccess { updateOffer = null; installApk(it) }
                .onFailure { updStatus = "Не удалось скачать обновление: ${it.message}" }
        }
    }

    private fun installApk(f: File) {
        if (Build.VERSION.SDK_INT >= 26 && !appCtx.packageManager.canRequestPackageInstalls()) {
            updStatus = "Разрешите приложению устанавливать обновления (откроются настройки), затем снова нажмите «Обновления»."
            appCtx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + appCtx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val uri = FileProvider.getUriForFile(appCtx, appCtx.packageName + ".fileprovider", f)
        appCtx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
