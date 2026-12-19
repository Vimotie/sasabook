package com.example.audiobook

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Repo(private val ctx: Context, val dao: LibDao) {
    private val dir = File(ctx.filesDir, "books").apply { mkdirs() }
    fun textFile(id: Long) = File(dir, "$id.txt")

    suspend fun newBook(): Long = dao.insert(Book())

    fun displayName(uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "file"

    suspend fun importText(bookId: Long, uri: Uri): Result<Parsers.Parsed> = withContext(Dispatchers.IO) {
        runCatching {
            val p = Parsers.parse(ctx, uri, displayName(uri))
            require(p.paragraphs.isNotEmpty()) { "В файле не найден текст" }
            val text = p.paragraphs.joinToString("\n")
            textFile(bookId).writeText(text)
            dao.saveTextLen(bookId, text.length + 1)
            dao.deleteAnchors(bookId)
            p
        }
    }

    private val numRe = Regex("\\d+|\\D+")
    private val natural = Comparator<String> { a, b ->
        val x = numRe.findAll(a.lowercase()).map { it.value }.toList()
        val y = numRe.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]; val q = y[i]
            val c = if (p[0].isDigit() && q[0].isDigit()) p.toBigInteger().compareTo(q.toBigInteger()) else p.compareTo(q)
            if (c != 0) return@Comparator c
        }
        x.size - y.size
    }

    suspend fun addAudio(bookId: Long, uris: List<Uri>) = withContext(Dispatchers.IO) {
        var idx = dao.tracksNow(bookId).size
        val named = uris.map { it to displayName(it) }.sortedWith { a, b -> natural.compare(a.second, b.second) }
        for ((u, name) in named) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val mmr = MediaMetadataRetriever()
            val dur = try {
                mmr.setDataSource(ctx, u)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } catch (e: Exception) { 0L } finally { runCatching { mmr.release() } }
            dao.insertTrack(Track(bookId = bookId, idx = idx++, uri = u.toString(), name = name.substringBeforeLast('.'), durMs = dur))
        }
        refreshTotal(bookId)
    }

    private suspend fun refreshTotal(bookId: Long) = dao.saveTotal(bookId, dao.tracksNow(bookId).sumOf { it.durMs })

    suspend fun move(bookId: Long, trackId: Long, delta: Int) {
        val l = dao.tracksNow(bookId)
        val i = l.indexOfFirst { it.id == trackId }
        val j = i + delta
        if (i < 0 || j !in l.indices) return
        dao.updateTrack(l[i].copy(idx = l[j].idx))
        dao.updateTrack(l[j].copy(idx = l[i].idx))
        dao.deleteAnchors(bookId)
    }

    suspend fun removeTrack(bookId: Long, trackId: Long) {
        dao.deleteTrack(trackId)
        dao.tracksNow(bookId).forEachIndexed { i, t -> if (t.idx != i) dao.updateTrack(t.copy(idx = i)) }
        dao.deleteAnchors(bookId)
        refreshTotal(bookId)
    }

    suspend fun deleteBook(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteTracks(id); dao.deleteNotes(id); dao.deleteAnchors(id); dao.deleteSessions(id); dao.deleteBook(id)
        textFile(id).delete()
    }

    // ---------- экспорт ----------
    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "track" }
    private fun js(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\""
    private fun hms(ms: Long): String { val s = ms / 1000; return "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) }

    /** ZIP: audio/ (по порядку), playlist.m3u8, book.txt, sync.json, notes.txt */
    suspend fun exportZip(bookId: Long, out: Uri, progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        val book = dao.book(bookId) ?: error("Книга не найдена")
        val tracks = dao.tracksNow(bookId)
        require(tracks.isNotEmpty()) { "Нет аудиофайлов" }
        val anchors = dao.anchorsNow(bookId)
        val notes = dao.notesNow(bookId)
        val pad = maxOf(2, tracks.size.toString().length)
        val os = ctx.contentResolver.openOutputStream(out) ?: error("Не удалось создать файл")
        ZipOutputStream(os.buffered()).use { z ->
            z.setLevel(0)
            fun put(name: String, text: String) {
                z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray(Charsets.UTF_8)); z.closeEntry()
            }
            val files = ArrayList<String>()
            tracks.forEachIndexed { i, t ->
                progress("Файл ${i + 1} из ${tracks.size}…")
                val u = Uri.parse(t.uri)
                val ext = displayName(u).substringAfterLast('.', "mp3")
                val fname = "%0${pad}d - %s.%s".format(i + 1, safe(t.name), ext)
                files.add(fname)
                z.putNextEntry(ZipEntry("audio/$fname"))
                ctx.contentResolver.openInputStream(u)?.use { it.copyTo(z) }
                z.closeEntry()
            }
            progress("Записываю плейлист и текст…")
            put("playlist.m3u8", "#EXTM3U\n" + tracks.mapIndexed { i, t -> "#EXTINF:${t.durMs / 1000},${t.name}\naudio/${files[i]}" }.joinToString("\n") + "\n")
            textFile(bookId).takeIf { it.exists() }?.let { put("book.txt", it.readText()) }
            val sb = StringBuilder()
            sb.append("{\"title\":").append(js(book.title)).append(",\"author\":").append(js(book.author)).append(",\"tracks\":[")
            var st = 0L
            tracks.forEachIndexed { i, t ->
                if (i > 0) sb.append(',')
                sb.append("{\"file\":").append(js("audio/" + files[i])).append(",\"name\":").append(js(t.name))
                    .append(",\"startMs\":").append(st).append(",\"durationMs\":").append(t.durMs).append('}')
                st += t.durMs
            }
            sb.append("],\"anchors\":[")
            anchors.sortedBy { it.ms }.forEachIndexed { i, a ->
                if (i > 0) sb.append(',')
                sb.append("{\"ms\":").append(a.ms).append(",\"charOffset\":").append(a.charOffset).append('}')
            }
            sb.append("]}")
            put("sync.json", sb.toString())
            if (notes.isNotEmpty()) put("notes.txt", notes.joinToString("\n\n") { n ->
                "[" + hms(n.ms) + "] " + n.quote + (if (n.text.isNotBlank()) "\n  " + n.text else "")
            })
        }
    }

    /** Один MP3: файлы склеиваются по порядку, служебные теги ID3 убираются. */
    suspend fun exportMp3(bookId: Long, out: Uri, progress: (String) -> Unit) = withContext(Dispatchers.IO) {
        val tracks = dao.tracksNow(bookId)
        require(tracks.isNotEmpty()) { "Нет аудиофайлов" }
        require(tracks.all { displayName(Uri.parse(it.uri)).lowercase().endsWith(".mp3") }) {
            "Не все файлы в формате MP3. Выберите экспорт в ZIP."
        }
        val os = ctx.contentResolver.openOutputStream(out) ?: error("Не удалось создать файл")
        os.buffered().use { o ->
            tracks.forEachIndexed { i, t ->
                progress("Файл ${i + 1} из ${tracks.size}…")
                ctx.contentResolver.openInputStream(Uri.parse(t.uri))?.use { copyMp3(it, o) }
            }
        }
    }

    private fun copyMp3(input: InputStream, out: OutputStream) {
        val head = ByteArray(10)
        var n = 0
        while (n < 10) { val r = input.read(head, n, 10 - n); if (r < 0) break; n += r }
        var carry = ByteArray(0)
        if (n == 10 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
            val size = ((head[6].toInt() and 0x7F) shl 21) or ((head[7].toInt() and 0x7F) shl 14) or
                ((head[8].toInt() and 0x7F) shl 7) or (head[9].toInt() and 0x7F)
            val footer = if ((head[5].toInt() and 0x10) != 0) 10 else 0
            var skip = (size + footer).toLong()
            while (skip > 0) {
                val s = input.skip(skip)
                if (s <= 0) { if (input.read() < 0) break else skip-- } else skip -= s
            }
        } else carry = head.copyOf(n)
        val buf = ByteArray(65536)
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            val data = carry + buf.copyOf(r)
            if (data.size > 128) {
                out.write(data, 0, data.size - 128)
                carry = data.copyOfRange(data.size - 128, data.size)
            } else carry = data
        }
        val isTag = carry.size == 128 && carry[0] == 'T'.code.toByte() && carry[1] == 'A'.code.toByte() && carry[2] == 'G'.code.toByte()
        if (!isTag) out.write(carry)
    }
}
