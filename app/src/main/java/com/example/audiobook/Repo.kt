package com.example.audiobook

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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
}
