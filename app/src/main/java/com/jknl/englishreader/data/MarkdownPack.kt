package com.jknl.englishreader.data

import java.util.zip.ZipInputStream

/**
 * A zip of Markdown notes with their pictures, such as a folder of model essays exported from Obsidian.
 *
 * Each file's first heading names the collection and the section: `# 考研英语大作文 · 第1类：图画·心态与品质类（6题）`
 * goes to collection 「考研英语大作文」, section 「图画·心态与品质类」. Numbered level-3 headings (`### 1. 2020 英语一`)
 * each become one article; the rest of the file (method, template, word lists) becomes one more article.
 * The first picture an article embeds (`![[x.png|620]]` or `![](x.png)`) is its lead image.
 */
object MarkdownPack {
    private val question = Regex("^###\\s+\\d+[.、]\\s*(.+)$")
    private val image = Regex("!\\[\\[([^\\]|]+)(?:\\|[^\\]]*)?]]|!\\[[^\\]]*]\\(([^)\\s]+)[^)]*\\)")
    private val count = Regex("[（(]\\s*\\d+\\s*[题篇][）)]\\s*$")

    fun looksLike(bytes: ByteArray): Boolean = runCatching { unzip(bytes).keys.any { it.endsWith(".md", true) } }.getOrDefault(false)

    /** Returns null when the zip holds no Markdown file. */
    fun read(bytes: ByteArray, packName: String = "", now: Long = System.currentTimeMillis()): EconomistIssue.Imported? {
        val files = unzip(bytes)
        val notes = files.keys.filter { it.endsWith(".md", true) || it.endsWith(".markdown", true) }.sorted()
        if (notes.isEmpty()) return null
        val pictures = files.filterKeys { Regex("\\.(jpe?g|png|webp|gif)$", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        val byName = pictures.entries.associate { fileName(it.key) to it.value }
        val texts = notes.associateWith { DocumentImporter.decode(files.getValue(it)).replace("\r\n", "\n").replace('\r', '\n') }
        val summaries = texts.values.flatMap { summaryRows(it) }.toMap()
        val books = mutableListOf<Book>()
        val images = mutableMapOf<String, ByteArray>()
        val fallback = packName.substringBeforeLast('.').ifBlank { "Markdown 合集" }
        notes.forEach { path ->
            val lines = texts.getValue(path).lines()
            val h1 = lines.firstOrNull { it.startsWith("# ") }?.removePrefix("# ")?.trim().orEmpty()
            val collection = h1.substringBefore(" · ", "").trim().ifBlank { fallback }
            val section = cleanSection(h1.substringAfter(" · ", fileName(path).substringBeforeLast('.')))
            val pieces = split(lines.filterNot { it.startsWith("# ") })
            pieces.forEach { (heading, body) ->
                val title = heading ?: if (pieces.size > 1) "$section：构思与模板" else section
                val subtitle = heading?.let { summaries[questionKey(section, it)] }.orEmpty()
                val picture = body.firstNotNullOfOrNull { line -> image.find(line)?.let { m -> m.groupValues[1].ifBlank { m.groupValues[2] } } }
                val paragraphs = paragraphs(body.map { it.replace(image, "") })
                if (paragraphs.isEmpty()) return@forEach
                val book = build(title, subtitle, paragraphs, collection, section, path, now + books.size)
                books += book
                picture?.let { pictureBytes(it, path, pictures, byName) }?.let { images[book.id] = it }
            }
        }
        if (books.isEmpty()) return null
        return EconomistIssue.Imported(books, images)
    }

    /** Text before the first question, plus everything after the questions, forms the method article. */
    private fun split(lines: List<String>): List<Pair<String?, List<String>>> {
        val method = mutableListOf<String>()
        val result = mutableListOf<Pair<String?, MutableList<String>>>()
        var current: MutableList<String>? = null
        var fence = false
        lines.forEach { line ->
            if (line.trimStart().startsWith("```")) fence = !fence
            val match = if (fence) null else question.find(line.trim())
            when {
                match != null -> { current = mutableListOf(); result += match.groupValues[1].trim() to current!! }
                !fence && line.startsWith("## ") -> { current = null; method += line }
                else -> (current ?: method) += line
            }
        }
        val methodPiece = if (method.any { it.isNotBlank() }) listOf<Pair<String?, List<String>>>(null to method) else emptyList()
        return methodPiece + result
    }

    /** Rows like `| 英一 2020 | 习惯：… |` under `## 1. 图画·心态与品质类（6题）` give each question a one-line summary. */
    private fun summaryRows(text: String): List<Pair<String, String>> {
        var section = ""
        return text.lines().mapNotNull { line ->
            if (line.startsWith("## ")) { section = cleanSection(line.removePrefix("## ").replace(Regex("^\\d+[.、]\\s*"), "")); return@mapNotNull null }
            val cells = tableCells(line) ?: return@mapNotNull null
            if (cells.size < 2) return@mapNotNull null
            val m = Regex("^(英[一二])\\s*(\\d{4})$").find(cells[0]) ?: return@mapNotNull null
            "$section|${m.groupValues[1]}${m.groupValues[2]}" to stripInline(cells[1]).first
        }
    }

    private fun questionKey(section: String, heading: String): String {
        val m = Regex("(\\d{4})\\s*英语([一二])").find(heading) ?: return ""
        return "$section|英${m.groupValues[2]}${m.groupValues[1]}"
    }

    private fun cleanSection(text: String) = text.replace(Regex("^第\\d+类[：:]"), "").replace(count, "").trim()

    private fun tableCells(line: String): List<String>? {
        val t = line.trim()
        if (!t.startsWith("|")) return null
        return t.trim('|').split('|').map { it.trim() }
    }

    private class Block(val text: String, val heading: Boolean = false, val marks: List<Mark> = emptyList())

    private fun paragraphs(lines: List<String>): List<Block> {
        val out = mutableListOf<Block>()
        val buffer = mutableListOf<String>()
        var quote = false
        fun flush() {
            if (buffer.isNotEmpty()) {
                val (text, marks) = stripInline(buffer.joinToString("\n"))
                if (text.isNotBlank()) out += Block(text.trim('\n'), marks = marks)
            }
            buffer.clear(); quote = false
        }
        var fence = false
        val code = mutableListOf<String>()
        for (raw in lines) {
            val line = raw.trimEnd()
            if (line.trimStart().startsWith("```")) {
                flush()
                if (fence) { code.joinToString("\n").split(Regex("\n\\s*\n")).map { it.trim('\n') }.filter { it.isNotBlank() }.forEach { out += Block(it) }; code.clear() }
                fence = !fence
                continue
            }
            if (fence) { code += line; continue }
            val t = line.trim()
            when {
                t.isEmpty() -> flush()
                Regex("^([-*_])(\\s*\\1){2,}$").matches(t) -> flush()
                t.startsWith("#") -> { flush(); val (text, _) = stripInline(t.trimStart('#').trim()); if (text.isNotBlank()) out += Block(text, heading = true) }
                t.startsWith(">") -> {
                    if (!quote) flush()
                    quote = true
                    val inner = t.removePrefix(">").removePrefix(" ")
                    if (inner.isBlank()) { flush(); quote = true } else buffer += inner
                }
                t.startsWith("|") -> {
                    flush()
                    val cells = tableCells(t) ?: continue
                    if (cells.all { Regex("^:?-{2,}:?$").matches(it) }) continue
                    val (text, marks) = stripInline(cells.joinToString(" · "))
                    out += Block(text, marks = marks)
                }
                Regex("^([-*+]|\\d+[.)])\\s+").containsMatchIn(t) -> {
                    flush()
                    val bullet = Regex("^[-*+]\\s+").containsMatchIn(t)
                    buffer += if (bullet) "• " + t.replace(Regex("^[-*+]\\s+"), "") else t
                }
                else -> buffer += t
            }
        }
        flush()
        if (code.isNotEmpty()) out += Block(code.joinToString("\n"))
        // Headings left without body (an empty section) are dropped.
        return out.filterIndexed { i, b -> !b.heading || out.getOrNull(i + 1)?.heading == false }
    }

    /** Removes inline Markdown and records bold and italic spans. */
    internal fun stripInline(source: String): Pair<String, List<Mark>> {
        val text = source.replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1").replace(Regex("`([^`]+)`"), "$1")
        val out = StringBuilder()
        val marks = mutableListOf<Mark>()
        var i = 0
        var boldStart = -1
        var italicStart = -1
        while (i < text.length) {
            when {
                text.startsWith("**", i) || text.startsWith("__", i) -> {
                    if (boldStart < 0) boldStart = out.length else { if (out.length > boldStart) marks += Mark(boldStart, out.length, "bold"); boldStart = -1 }
                    i += 2
                }
                text[i] == '*' && (italicStart >= 0 || (i + 1 < text.length && !text[i + 1].isWhitespace() && text.indexOf('*', i + 1) > i)) -> {
                    if (italicStart < 0) italicStart = out.length else { if (out.length > italicStart) marks += Mark(italicStart, out.length, "italic"); italicStart = -1 }
                    i += 1
                }
                else -> { out.append(text[i]); i++ }
            }
        }
        return out.toString() to marks
    }

    private fun build(title: String, subtitle: String, blocks: List<Block>, collection: String, section: String, path: String, importedAt: Long): Book {
        val paragraphs = listOf(Paragraph("@title", title, heading = true)) + blocks.mapIndexed { i, b -> Paragraph("p${i + 1}", b.text, b.heading, b.marks) }
        val id = contentId("${Articles.NOTES}:$collection:$section:$title\u0000" + blocks.joinToString("\u0000") { it.text })
        return Book(id, title, collection, listOf(Chapter("article", title, paragraphs, emptyList())), importedAt, Articles.NOTES,
            collection = collection, section = section, subtitle = subtitle, source = path)
    }

    private fun pictureBytes(reference: String, notePath: String, pictures: Map<String, ByteArray>, byName: Map<String, ByteArray>): ByteArray? {
        val name = runCatching { java.net.URLDecoder.decode(reference, "UTF-8") }.getOrDefault(reference).trim()
        val folder = notePath.substringBeforeLast('/', "")
        val relative = (if (folder.isEmpty()) name else "$folder/$name").split('/').fold(mutableListOf<String>()) { parts, p ->
            when (p) { ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex); ".", "" -> {}; else -> parts += p }; parts
        }.joinToString("/")
        return pictures[relative] ?: pictures[name] ?: byName[fileName(name)]
    }

    private fun fileName(path: String) = path.substringAfterLast('/')

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val files = linkedMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(bytes.inputStream()).use { zip ->
            var entries = 0
            var entry = zip.nextEntry
            while (entry != null) {
                require(++entries <= 4000) { "压缩包内文件过多" }
                val name = entry.name
                require(!name.startsWith('/') && name.split('/').none { it == ".." }) { "压缩包包含无效路径" }
                val wanted = !entry.isDirectory && !name.split('/').any { it.startsWith(".") || it == "__MACOSX" } &&
                    Regex("\\.(md|markdown|jpe?g|png|webp|gif)$", RegexOption.IGNORE_CASE).containsMatchIn(name)
                if (wanted) {
                    val data = zip.readLimited(16 * 1024 * 1024)
                    total += data.size
                    require(total <= 100L * 1024 * 1024) { "压缩包解压后过大" }
                    files[name] = data
                }
                entry = zip.nextEntry
            }
        }
        return files
    }
}
