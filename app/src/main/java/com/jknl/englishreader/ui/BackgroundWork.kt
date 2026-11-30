package com.jknl.englishreader.ui

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.*
import com.jknl.englishreader.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.android.asCoroutineDispatcher

// Built from the main Looper directly instead of Dispatchers.Main, which is found by name at run time (see ChatSessions).
private val mainScope = CoroutineScope(SupervisorJob() + android.os.Handler(android.os.Looper.getMainLooper()).asCoroutineDispatcher().immediate)

/** Translation of one article. Lives outside the reader, so leaving an article never throws away a paid request. */
@Stable
internal class TranslationState(val id: String, paragraphs: Map<String, String>) {
    var paragraphs by mutableStateOf(paragraphs)
    var done by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)
    var running by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

/** Whole-issue translation progress, by collection. */
@Stable
internal class IssueTranslation(val total: Int) {
    var done by mutableIntStateOf(0)
    var running by mutableStateOf(true)
    var error by mutableStateOf<String?>(null)
}

internal object TranslationJobs {
    private val states = mutableStateMapOf<String, TranslationState>()
    val issues = mutableStateMapOf<String, IssueTranslation>()

    fun state(context: Context, book: Book): TranslationState = states.getOrPut(book.id) {
        TranslationState(book.id, ArticleTranslations(context.applicationContext).read(book.id))
    }

    fun complete(book: Book, state: TranslationState) = ArticleTranslations.missing(book, state.paragraphs).isEmpty()

    /** Starts translating what [book] is missing, unless that is already under way. */
    fun start(context: Context, book: Book) {
        val state = state(context, book)
        if (state.running || complete(book, state)) return
        mainScope.launch { run(context.applicationContext, book, state) }
    }

    private suspend fun run(context: Context, book: Book, state: TranslationState) {
        if (state.running) return
        state.running = true; state.error = null; state.done = 0; state.total = 0
        try {
            withContext(Dispatchers.IO) {
                ArticleTranslator(context).translate(book) { all, done, total ->
                    mainScope.launch { state.paragraphs = all; state.done = done; state.total = total }
                }
            }.let { state.paragraphs = it }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { state.error = e.message ?: "翻译没有完成，请重试。" }
        finally { state.running = false }
    }

    /** Translates every article of an issue in order, one article at a time. */
    fun startIssue(context: Context, store: LibraryStore, collection: String, articles: List<ShelfBook>) {
        if (issues[collection]?.running == true) return
        val app = context.applicationContext
        val list = articles.filter { ArticleTranslations.eligible(it) }.sortedBy { it.importedAt }
        val progress = IssueTranslation(list.size).also { issues[collection] = it }
        mainScope.launch {
            try {
                for (shelf in list) {
                    val book = withContext(Dispatchers.IO) { store.open(shelf.id) }
                    val state = state(app, book)
                    if (!complete(book, state)) {
                        run(app, book, state)
                        state.error?.let { throw IllegalStateException(it) }
                    }
                    progress.done++
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { progress.error = e.message ?: "翻译没有完成，请重试。" }
            finally { progress.running = false }
        }
    }

    fun forget(ids: Collection<String>) { ids.forEach { states.remove(it) } }
}

/** Downloading Economist issues from the public repositories, one at a time, in a queue. */
@Stable
internal class EconomistUpdates(private val context: Context) {
    var issues by mutableStateOf<List<RemoteIssue>?>(null)
    var listing by mutableStateOf(false)
    var listError by mutableStateOf<String?>(null)
    /** Issue being downloaded; download progress 0..1 (null when the size is unknown), then [parsing]. */
    var current by mutableStateOf<RemoteIssue?>(null)
    var fraction by mutableStateOf<Float?>(0f)
    var parsing by mutableStateOf(false)
    var received by mutableLongStateOf(0L)
    val queue = mutableStateListOf<RemoteIssue>()
    val results = mutableStateMapOf<String, String>()
    val failures = mutableStateMapOf<String, String>()
    private var worker: Job? = null
    private var autoChecked = false
    /** Saves an imported issue and returns how many articles were new. */
    var onImported: suspend (ImportResult.Issue) -> Int = { 0 }

    fun metered(): Boolean = runCatching {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    }.getOrDefault(true)

    /** Fetches the list; on the first check, queues the newest weekly issue when it is missing and the network is not metered. */
    fun refresh(onDevice: () -> Set<String>) {
        if (listing) return
        listing = true; listError = null
        mainScope.launch {
            try {
                val list = withContext(Dispatchers.IO) { EconomistDownloads.list() }
                issues = list
                if (!autoChecked) {
                    autoChecked = true
                    val newest = list.firstOrNull { !it.special }
                    if (newest != null && newest.collection !in onDevice() && !metered()) enqueue(newest)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { listError = e.message ?: "没能取得期刊列表" }
            finally { listing = false }
        }
    }

    fun enqueue(issue: RemoteIssue) {
        if (current?.collection == issue.collection || queue.any { it.collection == issue.collection }) return
        failures.remove(issue.collection); results.remove(issue.collection)
        queue += issue
        if (worker?.isActive != true) worker = mainScope.launch { drain() }
    }

    fun cancel(issue: RemoteIssue) {
        // Only the running download stops; issues queued after it still follow.
        if (current?.collection == issue.collection) currentJob?.cancel() else queue.removeAll { it.collection == issue.collection }
    }

    private var currentJob: Job? = null

    private suspend fun drain() {
        try {
            while (queue.isNotEmpty()) {
                val issue = queue.removeAt(0)
                current = issue; fraction = 0f; received = 0; parsing = false
                val job = mainScope.launch { fetch(issue) }
                currentJob = job
                job.join()
            }
        } finally { current = null; currentJob = null; fraction = 0f; parsing = false }
    }

    private suspend fun fetch(issue: RemoteIssue) {
        try {
            val bytes = withContext(Dispatchers.IO) {
                runInterruptible {
                    EconomistDownloads.download(issue.best) { read, total ->
                        mainScope.launch {
                            if (current?.collection == issue.collection && !parsing) {
                                received = read; fraction = if (total > 0) (read.toFloat() / total).coerceIn(0f, 1f) else null
                            }
                        }
                    }
                }
            }
            parsing = true
            val parsed = withContext(Dispatchers.Default) {
                EconomistIssue.readWithImages(bytes, collection = issue.collection) ?: error("这个文件不是经济学人")
            }
            val added = onImported(ImportResult.Issue(parsed.articles, parsed.images))
            IssueImports(context).record(issue.collection)
            results[issue.collection] = if (added > 0) "新增 $added 篇" else "已是最新"
        } catch (e: CancellationException) { if (current?.collection == issue.collection) failures[issue.collection] = "已取消" }
        catch (e: Exception) { failures[issue.collection] = e.message ?: "没有完成" }
    }
}
