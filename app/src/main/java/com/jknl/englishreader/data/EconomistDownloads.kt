package com.jknl.englishreader.data

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A public GitHub repository that publishes weekly Economist EPUBs. */
enum class IssueSource(val owner: String, val repo: String, val branch: String) {
    BLLENG("blleng", "The-Economist", "main"),
    MONKFISHARE("Monkfishare", "The_Economist", "main");

    val label get() = owner
    val treeUrl get() = "https://api.github.com/repos/$owner/$repo/git/trees/$branch?recursive=1"
    /** jsDelivr's listing, used when the GitHub API is out of reach or rate limited. */
    val mirrorListUrl get() = "https://data.jsdelivr.com/v1/packages/gh/$owner/$repo@$branch?structure=flat"
    fun urls(path: String) = listOf("https://raw.githubusercontent.com/$owner/$repo/$branch/$path",
        "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path")
}

data class RemoteFile(val source: IssueSource, val path: String, val size: Long)

/** One issue offered for download; [collection] is the name its articles are grouped under on the device. */
data class RemoteIssue(val collection: String, val sortKey: String, val special: Boolean, val files: List<RemoteFile>) {
    /** The smallest copy: both sources carry the same articles, so the cheaper download wins. */
    val best: RemoteFile get() = files.minBy { it.size }
    val label: String get() = collection.substringAfter(" · ").let { if (special) "The World Ahead $it" else it }
}

/** Pure parsing of the repositories' file listings into issues. */
object EconomistCatalog {
    private val weekly = Regex("TE[-_](\\d{4}-\\d{2}-\\d{2})\\.epub$")
    private val worldAhead = Regex("world-ahead-(\\d{4})\\.epub$", RegexOption.IGNORE_CASE)

    /** GitHub `git/trees?recursive=1` response. */
    fun parseTree(source: IssueSource, raw: String): List<RemoteFile> {
        val tree = JSONObject(raw).getJSONArray("tree")
        return (0 until tree.length()).map { tree.getJSONObject(it) }.filter { it.optString("type") == "blob" && it.optString("path").endsWith(".epub", true) }
            .map { RemoteFile(source, it.getString("path"), it.optLong("size")) }
    }

    /** jsDelivr `structure=flat` response. */
    fun parseMirror(source: IssueSource, raw: String): List<RemoteFile> {
        val files = JSONObject(raw).getJSONArray("files")
        return (0 until files.length()).map { files.getJSONObject(it) }.filter { it.optString("name").endsWith(".epub", true) }
            .map { RemoteFile(source, it.getString("name").removePrefix("/"), it.optLong("size")) }
    }

    fun issues(files: List<RemoteFile>): List<RemoteIssue> = files.mapNotNull { f ->
        weekly.find(f.path)?.let { m -> Triple(EconomistIssue.weeklyName(m.groupValues[1]), m.groupValues[1], false) to f }
            ?: worldAhead.find(f.path)?.let { m ->
                val year = m.groupValues[1].toInt()
                // The World Ahead appears in November of the year before its title.
                Triple(EconomistIssue.worldAheadName(year), "${year - 1}-11-15", true) to f
            }
    }.groupBy({ it.first }, { it.second }).map { (key, list) -> RemoteIssue(key.first, key.second, key.third, list) }
        .sortedByDescending { it.sortKey }
}

/** Which parser version produced each issue on the device, to offer re-imports after the parser improves. */
class IssueImports(context: Context) {
    private val prefs = context.getSharedPreferences("economist-imports", Context.MODE_PRIVATE)
    /** Issues imported before versions were recorded count as version 1. */
    fun version(collection: String) = prefs.getInt(collection, 1)
    fun record(collection: String) { prefs.edit().putInt(collection, EconomistIssue.PARSER_VERSION).apply() }
}

/** Network side: listing issues and downloading one EPUB, with progress. Nothing is written to storage here. */
object EconomistDownloads {
    const val MAX_SIZE = 64L * 1024 * 1024

    fun list(): List<RemoteIssue> {
        val errors = mutableListOf<Exception>()
        val files = IssueSource.entries.flatMap { source ->
            try { EconomistCatalog.parseTree(source, get(source.treeUrl, 4 * 1024 * 1024)) }
            catch (e: Exception) {
                try { EconomistCatalog.parseMirror(source, get(source.mirrorListUrl, 4 * 1024 * 1024)) }
                catch (second: Exception) { errors += second; emptyList() }
            }
        }
        if (files.isEmpty()) throw IOException("没能取得期刊列表，请检查网络后重试。", errors.firstOrNull())
        return EconomistCatalog.issues(files)
    }

    /** Tries GitHub first, then the jsDelivr mirror. [progress] receives bytes read and the expected total. */
    fun download(file: RemoteFile, progress: (Long, Long) -> Unit): ByteArray {
        var last: Exception? = null
        for (url in file.source.urls(file.path)) {
            try { return fetch(url, file.size, progress) }
            catch (e: InterruptedException) { throw e }
            catch (e: Exception) { last = e }
        }
        throw IOException("下载没有完成，请检查网络后重试。", last)
    }

    private fun connect(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "ai-reader")
        setRequestProperty("Accept", "application/json, application/epub+zip, */*")
    }

    private fun get(url: String, limit: Int): String {
        val connection = connect(url)
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("HTTP $status")
            return connection.inputStream.use { it.readLimited(limit) }.toString(Charsets.UTF_8)
        } finally { connection.disconnect() }
    }

    private fun fetch(url: String, expected: Long, progress: (Long, Long) -> Unit): ByteArray {
        val connection = connect(url)
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("HTTP $status")
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: expected
            require(total <= MAX_SIZE) { "文件太大" }
            val out = ByteArrayOutputStream(total.coerceIn(1, MAX_SIZE).toInt())
            val buffer = ByteArray(64 * 1024)
            connection.inputStream.use { input ->
                var read = 0L
                while (true) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    val n = input.read(buffer)
                    if (n < 0) break
                    read += n
                    require(read <= MAX_SIZE) { "文件太大" }
                    out.write(buffer, 0, n)
                    progress(read, total)
                }
            }
            val bytes = out.toByteArray()
            // An LFS pointer or an error page is not a zip file.
            if (bytes.size < 4 || bytes[0] != 80.toByte() || bytes[1] != 75.toByte()) throw IOException("不是 EPUB 文件")
            return bytes
        } finally { connection.disconnect() }
    }
}
