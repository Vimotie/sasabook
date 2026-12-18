package com.example.audiobook

import android.content.Context
import android.net.Uri
import android.text.Html
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

/** Форматы: FB2, FB2.ZIP, EPUB, TXT, HTML. Результат — список абзацев. */
object Parsers {
    class Parsed(val title: String, val author: String, val paragraphs: List<String>)

    private const val BR = "\uE000"
    private val ws = Regex("[\\s\\u00A0]+")
    private val pTags = setOf("p", "v", "subtitle", "text-author")

    fun parse(ctx: Context, uri: Uri, name: String): Parsed {
        val n = name.lowercase()
        fun open(): InputStream = ctx.contentResolver.openInputStream(uri) ?: error("Не удалось открыть файл")
        return when {
            n.endsWith(".fb2") -> open().use { fb2(it.buffered()) }
            n.endsWith(".zip") -> open().use { raw ->
                val z = ZipInputStream(raw.buffered())
                var e = z.nextEntry
                while (e != null && !e.name.lowercase().endsWith(".fb2")) e = z.nextEntry
                if (e == null) error("В архиве нет FB2")
                fb2(z.readBytes().inputStream())
            }
            n.endsWith(".epub") -> epub(open())
            n.endsWith(".txt") -> txt(open().use { it.readBytes() }, name.substringBeforeLast('.'))
            n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml") ->
                Parsed(name.substringBeforeLast('.'), "", html(open().use { String(it.readBytes(), Charsets.UTF_8) }))
            else -> error("Формат не поддерживается. Используйте FB2, EPUB, TXT или HTML")
        }
    }

    private fun fb2(input: InputStream): Parsed {
        val p = Xml.newPullParser()
        p.setInput(input, null)
        val stack = ArrayDeque<String>()
        val sb = StringBuilder()
        val author = StringBuilder()
        val out = ArrayList<String>()
        var title = ""
        var authorDone = false
        var skipBody = false
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val nm = p.name
                    stack.addLast(nm)
                    if (nm == "body" && p.getAttributeValue(null, "name") == "notes") skipBody = true
                    if (nm in pTags) sb.setLength(0)
                }
                XmlPullParser.TEXT -> {
                    val t = p.text ?: ""
                    if (stack.contains("title-info")) {
                        when (stack.last()) {
                            "book-title" -> title += t
                            "first-name", "middle-name", "last-name" ->
                                if (!authorDone && stack.contains("author")) author.append(t).append(' ')
                        }
                    } else if (!skipBody && stack.contains("body")) sb.append(t)
                }
                XmlPullParser.END_TAG -> {
                    val nm = p.name
                    if (nm in pTags && !skipBody && stack.contains("body")) {
                        val s = sb.toString().replace(ws, " ").trim()
                        if (s.isNotEmpty()) out.add(s)
                        sb.setLength(0)
                    }
                    if (nm == "author" && stack.contains("title-info")) authorDone = true
                    if (nm == "body") skipBody = false
                    stack.removeLast()
                }
            }
            ev = p.next()
        }
        return Parsed(title.trim().ifEmpty { "Книга" }, author.toString().trim(), out)
    }

    private fun epub(input: InputStream): Parsed {
        val files = HashMap<String, ByteArray>()
        input.use { ins ->
            ZipInputStream(ins.buffered()).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    val l = e.name.lowercase()
                    if (!e.isDirectory && (l.endsWith(".opf") || l.endsWith(".xhtml") || l.endsWith(".html") ||
                            l.endsWith(".htm") || l.endsWith(".xml") || l.endsWith(".ncx"))) files[e.name] = z.readBytes()
                    e = z.nextEntry
                }
            }
        }
        val container = String(files["META-INF/container.xml"] ?: error("Повреждённый EPUB"))
        val opfPath = Regex("full-path\\s*=\\s*\"([^\"]+)\"").find(container)?.groupValues?.get(1) ?: error("Повреждённый EPUB")
        val opf = String(files[opfPath] ?: error("Повреждённый EPUB"))
        val base = opfPath.substringBeforeLast('/', "")
        val manifest = Regex("<item\\b[^>]*>").findAll(opf).mapNotNull {
            val id = attr(it.value, "id"); val href = attr(it.value, "href")
            if (id != null && href != null) id to href else null
        }.toMap()
        val spine = Regex("<itemref\\b[^>]*>").findAll(opf).mapNotNull { attr(it.value, "idref") }.toList()
        val title = Regex("<dc:title[^>]*>(.*?)</dc:title>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1)
            ?.let { html(it).joinToString(" ") }?.ifBlank { null } ?: "Книга"
        val author = Regex("<dc:creator[^>]*>(.*?)</dc:creator>", RegexOption.DOT_MATCHES_ALL).find(opf)?.groupValues?.get(1)
            ?.let { html(it).joinToString(" ") } ?: ""
        val out = ArrayList<String>()
        for (ref in spine) {
            val href = manifest[ref] ?: continue
            val path = norm(if (base.isEmpty()) href.substringBefore('#') else "$base/${href.substringBefore('#')}")
            val bytes = files[path] ?: files[java.net.URLDecoder.decode(path, "UTF-8")] ?: continue
            out += html(String(bytes, Charsets.UTF_8))
        }
        return Parsed(title, author, out)
    }

    private fun norm(path: String): String {
        val parts = ArrayList<String>()
        for (s in path.split('/')) {
            if (s.isEmpty() || s == ".") continue
            if (s == "..") {
                if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            } else {
                parts.add(s)
            }
        }
        return parts.joinToString("/")
    }

    private fun attr(tag: String, name: String): String? =
        Regex("\\b$name\\s*=\\s*[\"']([^\"']*)[\"']").find(tag)?.groupValues?.get(1)

    private fun txt(bytes: ByteArray, name: String): Parsed {
        var s = String(bytes, Charsets.UTF_8)
        if (s.contains('\uFFFD')) s = String(bytes, Charset.forName("windows-1251"))
        val pars = s.split('\n').map { it.replace(ws, " ").trim() }.filter { it.isNotEmpty() }
        return Parsed(name, "", pars)
    }

    fun html(src: String): List<String> {
        val s = src.replace(Regex("(?is)<(script|style|head)\\b.*?</\\1>"), " ")
            .replace(Regex("(?i)</(p|div|h[1-6]|li|tr|blockquote)>|<br\\s*/?>"), BR)
            .replace(Regex("<[^>]+>"), "")
        return Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().split(BR)
            .map { it.replace(ws, " ").trim() }.filter { it.isNotEmpty() }
    }
}
