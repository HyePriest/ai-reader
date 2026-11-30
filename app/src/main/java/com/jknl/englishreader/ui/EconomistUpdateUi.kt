package com.jknl.englishreader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jknl.englishreader.data.*

internal fun megabytes(bytes: Long) = if (bytes <= 0) "" else "%.1f MB".format(bytes / 1024f / 1024f)

/** Issues available from the public repositories, what is already on the device, and the running download. */
@Composable
internal fun EconomistUpdateScreen(updates: EconomistUpdates, articles: List<ShelfBook>, onBack: () -> Unit, onOpen: (String) -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current.applicationContext
    val imports = remember { IssueImports(context) }
    val onDevice = remember(articles) { articles.filter { it.sourceFormat == Articles.ECONOMIST }.groupBy { it.collection } }
    val latestDevice by rememberUpdatedState(onDevice.keys)
    LaunchedEffect(Unit) { if (updates.issues == null) updates.refresh { latestDevice } }
    var confirm by remember { mutableStateOf<RemoteIssue?>(null) }
    fun request(issue: RemoteIssue) { if (updates.metered()) confirm = issue else updates.enqueue(issue) }
    val issues = updates.issues.orEmpty()
    LazyColumn(Modifier.fillMaxSize().testTag("economist-updates"), contentPadding = PaddingValues(
        top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 4.dp, bottom = 24.dp, start = 12.dp, end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "header") {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GlyphButton("back", "返回", onBack)
                    Text("更新经济学人", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (!updates.listing) TextButton(onClick = { updates.refresh { latestDevice } }) { Text("刷新") }
                }
                Text("从 GitHub 上 blleng 和 Monkfishare 的公开仓库下载 EPUB，同一期取较小的文件，导入后不保留。",
                    fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
        updates.current?.let { issue -> item(key = "current") { DownloadCard(updates, issue) } }
        when {
            updates.listing && issues.isEmpty() -> item(key = "listing") {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("正在取得期刊列表…", fontSize = 14.sp)
                }
            }
            updates.listError != null && issues.isEmpty() -> item(key = "list-error") {
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(updates.listError!!, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                    TextButton(onClick = { updates.refresh { latestDevice } }) { Text("重试") }
                }
            }
        }
        val (special, weekly) = issues.partition { it.special }
        if (weekly.isNotEmpty()) item(key = "weekly") { UpdateLabel("每周") }
        items(weekly, key = { it.collection }) { issue -> IssueRow(issue, updates, onDevice[issue.collection], imports, ::request, onOpen) }
        if (special.isNotEmpty()) item(key = "special") { UpdateLabel("特刊") }
        items(special, key = { it.collection }) { issue -> IssueRow(issue, updates, onDevice[issue.collection], imports, ::request, onOpen) }
    }
    confirm?.let { issue ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("正在使用流量") },
            text = { Text(megabytes(issue.best.size).let { if (it.isBlank()) "下载「${issue.label}」？" else "下载「${issue.label}」约 $it。" }) },
            confirmButton = { TextButton(onClick = { updates.enqueue(issue); confirm = null }) { Text("下载") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }
}

@Composable
private fun DownloadCard(updates: EconomistUpdates, issue: RemoteIssue) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .6f), modifier = Modifier.fillMaxWidth().testTag("download-progress")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(issue.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { updates.cancel(issue) }) { Text("取消") }
            }
            val fraction = updates.fraction
            if (fraction == null || updates.parsing) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
            val total = megabytes(issue.best.size).let { if (it.isBlank()) "" else " / $it" }
            Text(if (updates.parsing) "正在拆分文章…" else "正在下载 ${megabytes(updates.received).ifBlank { "0 MB" }}$total · ${issue.best.source.label}",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (updates.queue.isNotEmpty()) Text("之后：${updates.queue.joinToString("、") { it.label }}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun IssueRow(issue: RemoteIssue, updates: EconomistUpdates, local: List<ShelfBook>?, imports: IssueImports,
    onRequest: (RemoteIssue) -> Unit, onOpen: (String) -> Unit) {
    val busy = updates.current?.collection == issue.collection
    val queued = updates.queue.any { it.collection == issue.collection }
    val outdated = local != null && imports.version(issue.collection) < EconomistIssue.PARSER_VERSION
    Card(Modifier.fillMaxWidth().testTag("remote-${issue.collection}"), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(issue.label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                val status = updates.failures[issue.collection] ?: updates.results[issue.collection]
                    ?: if (local != null) "已在本机 · ${local.size} 篇" else megabytes(issue.best.size)
                Text(status, fontSize = 12.sp, color = if (updates.failures.containsKey(issue.collection)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when {
                busy -> CircularProgressIndicator(Modifier.padding(12.dp).size(18.dp), strokeWidth = 2.dp)
                queued -> TextButton(onClick = { updates.cancel(issue) }) { Text("排队中") }
                local == null -> FilledTonalButton(onClick = { onRequest(issue) }, modifier = Modifier.testTag("download-${issue.collection}")) { Text("下载") }
                outdated && !updates.results.containsKey(issue.collection) -> OutlinedButton(onClick = { onRequest(issue) }) { Text("补全") }
                else -> TextButton(onClick = { onOpen(issue.collection) }) { Text("打开") }
            }
        }
    }
}

@Composable
private fun UpdateLabel(text: String) {
    Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp))
}
