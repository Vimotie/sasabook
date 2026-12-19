package com.example.audiobook

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FilterInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteOrder
import java.util.zip.ZipInputStream

/**
 * Автопривязка: берём короткие отрывки аудио по всей книге, распознаём речь офлайн (Vosk)
 * и ищем распознанные слова в тексте. Каждая найденная пара «момент аудио — место в тексте»
 * становится точкой синхронизации.
 */
object AutoSync {
    private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip"
    private val wordRe = Regex("\\p{L}+")
    private val textRe = Regex("\"text\"\\s*:\\s*\"([^\"]*)\"")

    fun modelDir(ctx: Context) = File(ctx.filesDir, "vosk-ru")
    fun modelReady(ctx: Context) = File(modelDir(ctx), "am").exists()

    private fun stem(w: String): String {
        val s = w.lowercase().replace('ё', 'е')
        return if (s.length > 5) s.substring(0, 5) else s
    }

    private fun textOf(json: String): String = textRe.find(json)?.groupValues?.get(1) ?: ""

    // ---------- скачивание модели ----------
    suspend fun downloadModel(ctx: Context, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val dir = modelDir(ctx)
        dir.deleteRecursively()
        dir.mkdirs()
        val c = URL(MODEL_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        val total = c.contentLengthLong.coerceAtLeast(1L)
        var got = 0L
        val counting = object : FilterInputStream(c.inputStream) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) { got += n; onProgress(got.toFloat() / total) }
                return n
            }
        }
        val root = dir.canonicalPath
        ZipInputStream(counting.buffered()).use { z ->
            var e = z.nextEntry
            while (e != null) {
                ensureActive()
                val name = e.name.substringAfter('/', "")
                if (name.isNotEmpty()) {
                    val f = File(dir, name)
                    if (!f.canonicalPath.startsWith(root)) error("Повреждённый архив")
                    if (e.isDirectory) f.mkdirs()
                    else {
                        f.parentFile?.mkdirs()
                        f.outputStream().use { o ->
                            val buf = ByteArray(65536)
                            while (true) { val n = z.read(buf); if (n < 0) break; o.write(buf, 0, n) }
                        }
                    }
                }
                e = z.nextEntry
            }
        }
        if (!modelReady(ctx)) error("Модель распакована неверно")
    }

    // ---------- индекс текста ----------
    private class TextIndex(paragraphs: List<String>, offsets: IntArray) {
        val tokOff = ArrayList<Int>()
        val index = HashMap<String, ArrayList<Int>>()
        init {
            for (pi in paragraphs.indices) {
                for (m in wordRe.findAll(paragraphs[pi])) {
                    tokOff.add(offsets[pi] + m.range.first)
                    if (m.value.length >= 3) index.getOrPut(stem(m.value)) { ArrayList() }.add(tokOff.size - 1)
                }
            }
        }
    }

    /** Ищет место в тексте, где встречаются распознанные слова. Возвращает номер слова или null. */
    private fun locate(words: List<String>, idx: TextIndex): Int? {
        val maxList = maxOf(30, idx.tokOff.size / 800)
        val votes = HashMap<Int, ArrayList<Int>>()
        words.forEachIndexed { j, w ->
            if (w.length >= 3) {
                val lst = idx.index[stem(w)]
                if (lst != null && lst.size <= maxList) {
                    for (q in lst) votes.getOrPut(Math.floorDiv(q - j, 6)) { ArrayList() }.add(q - j)
                }
            }
        }
        var best = Int.MIN_VALUE
        var bestScore = 0
        for ((b, l) in votes) {
            val score = l.size + (votes[b + 1]?.size ?: 0)
            if (score > bestScore) { bestScore = score; best = b }
        }
        if (best == Int.MIN_VALUE) return null
        var second = 0
        for ((b, l) in votes) {
            if (b in (best - 2)..(best + 2)) continue
            val score = l.size + (votes[b + 1]?.size ?: 0)
            if (score > second) second = score
        }
        if (bestScore < maxOf(4, words.size / 6)) return null
        if (second > 0 && bestScore < second * 3 / 2) return null
        val diffs = ArrayList<Int>()
        votes[best]?.let { diffs.addAll(it) }
        votes[best + 1]?.let { diffs.addAll(it) }
        diffs.sort()
        return diffs[diffs.size / 2].coerceIn(0, idx.tokOff.size - 1)
    }

    // ---------- распознавание отрывка ----------
    private fun recognizeWindow(ctx: Context, model: Model, uri: Uri, startMs: Long, durMs: Long): String {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        val rec = Recognizer(model, 16000f)
        val sb = StringBuilder()
        try {
            ex.setDataSource(ctx, uri, null)
            var ti = -1
            for (i in 0 until ex.trackCount) {
                if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { ti = i; break }
            }
            if (ti < 0) return ""
            ex.selectTrack(ti)
            val fmt = ex.getTrackFormat(ti)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return ""
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()
            val startUs = startMs * 1000
            val endUs = (startMs + durMs) * 1000
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var acc = 0L
            var cnt = 0
            var phase = 0
            val pcm = ByteArray(16000)
            var pn = 0
            fun flush() {
                if (pn > 0) {
                    if (rec.acceptWaveForm(pcm, pn)) sb.append(' ').append(textOf(rec.result))
                    pn = 0
                }
            }
            while (!outDone) {
                if (!inDone) {
                    val ib = dec.dequeueInputBuffer(10_000)
                    if (ib >= 0) {
                        val buf = dec.getInputBuffer(ib)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0 || ex.sampleTime > endUs) {
                            dec.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            dec.queueInputBuffer(ib, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val ob = dec.dequeueOutputBuffer(info, 10_000)
                if (ob >= 0) {
                    if (info.size > 0 && info.presentationTimeUs >= startUs) {
                        val out = dec.getOutputBuffer(ob)!!
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        val sh = out.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frames = sh.remaining() / ch
                        for (f in 0 until frames) {
                            var s = 0
                            for (c in 0 until ch) s += sh.get().toInt()
                            acc += (s / ch).toLong()
                            cnt++
                            phase += 16000
                            if (phase >= rate) {
                                phase -= rate
                                val v = (acc / cnt).toInt().coerceIn(-32768, 32767)
                                acc = 0L
                                cnt = 0
                                pcm[pn++] = (v and 0xFF).toByte()
                                pcm[pn++] = ((v shr 8) and 0xFF).toByte()
                                if (pn >= pcm.size) flush()
                            }
                        }
                    }
                    dec.releaseOutputBuffer(ob, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || info.presentationTimeUs > endUs) outDone = true
                } else if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = dec.outputFormat
                    rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
            flush()
            sb.append(' ').append(textOf(rec.finalResult))
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { ex.release() }
            runCatching { rec.close() }
        }
        return sb.toString()
    }

    // ---------- основной проход ----------
    suspend fun run(
        ctx: Context, tracks: List<Track>, cum: LongArray, totalMs: Long,
        paragraphs: List<String>, offsets: IntArray, bookId: Long,
        progress: (Float, String) -> Unit
    ): List<Anchor> = withContext(Dispatchers.Default) {
        progress(0f, "Загружаю модель…")
        val model = Model(modelDir(ctx).absolutePath)
        try {
            val idx = TextIndex(paragraphs, offsets)
            val step = maxOf(180_000L, totalMs / 100)
            val win = 25_000L
            val points = ArrayList<Long>()
            var t = 30_000L
            while (t < totalMs - 10_000) { points.add(t); t += step }
            if (points.isEmpty()) points.add(0L)
            val found = ArrayList<Pair<Long, Int>>()
            points.forEachIndexed { k, g ->
                ensureActive()
                progress(k.toFloat() / points.size, "Распознаю отрывок ${k + 1} из ${points.size}…")
                var ti = 0
                while (ti < cum.size - 1 && g >= cum[ti + 1]) ti++
                var local = g - cum[ti]
                val dur = tracks[ti].durMs
                if (dur > 0 && local + win > dur) local = maxOf(0L, dur - win)
                val text = runCatching { recognizeWindow(ctx, model, Uri.parse(tracks[ti].uri), local, win) }.getOrDefault("")
                val words = wordRe.findAll(text).map { it.value }.toList()
                val pos = locate(words, idx)
                if (pos != null) found.add((cum[ti] + local) to pos)
            }
            // оставляем самую длинную возрастающую цепочку: убирает случайные ложные совпадения
            val n = found.size
            if (n == 0) return@withContext emptyList<Anchor>()
            val len = IntArray(n) { 1 }
            val prev = IntArray(n) { -1 }
            for (i in 0 until n) for (j in 0 until i) {
                if (found[j].second < found[i].second && len[j] + 1 > len[i]) { len[i] = len[j] + 1; prev[i] = j }
            }
            var bi = 0
            for (i in 0 until n) if (len[i] > len[bi]) bi = i
            val keep = ArrayList<Int>()
            var c = bi
            while (c >= 0) { keep.add(c); c = prev[c] }
            keep.reverse()
            progress(1f, "Готово")
            keep.map { Anchor(bookId = bookId, ms = found[it].first, charOffset = idx.tokOff[found[it].second]) }
        } finally {
            runCatching { model.close() }
        }
    }
}
