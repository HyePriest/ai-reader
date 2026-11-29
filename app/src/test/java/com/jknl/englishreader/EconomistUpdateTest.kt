package com.jknl.englishreader

import androidx.test.core.app.ApplicationProvider
import com.jknl.englishreader.data.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EconomistUpdateTest {
    @Test fun calibreLayoutIsReadByStructure() {
        val imported = EconomistIssue.readWithImages(calibreIssue())!!
        val articles = imported.articles
        assertEquals(listOf("Cartoon: Three presidents", "Deeper collusion between hostile powers threatens the West"), articles.map { it.title })
        val leader = articles[1]
        assertEquals("The Economist · 2026-11-21", leader.collection)
        assertEquals("Leaders", leader.section)
        assertEquals("China, Russia, Iran and North Korea are bent on making a world safe for autocrats", leader.subtitle)
        assertEquals("The Economist · Nov 19, 2026", leader.author)
        val body = leader.chapters.single().paragraphs.filterNot { it.heading }.map { it.text }
        assertTrue(body.first(), body.first().startsWith("IN FEBRUARY 1945 Winston Churchill"))
        // Internal-link dots, navigation bars and the download link are gone; the date is not a paragraph.
        assertTrue(body.none { "·" in it || "Next" in it || "economist.com" in it || it.startsWith("Nov 19") })
        assertTrue(body.any { it.contains("welcoming squabbling foreigners to his villa.") })
        val cartoon = articles[0]
        assertEquals("The world this week", cartoon.section)
        val links = cartoon.chapters.single().paragraphs.filterNot { it.heading }.map { it.text }
        assertTrue(links.toString(), "The incredible shrinking legacy of Donald J. Trump" in links && "Iran is functioning without a supreme leader" in links)
        assertEquals(setOf(cartoon.id, leader.id), imported.images.keys)
    }

    @Test fun issueNamesFromBothSources() {
        assertEquals("The Economist · 2026-11-21", EconomistIssue.issueName("The Economist 2026-11-21"))
        assertEquals("The Economist · 2026-11-21", EconomistIssue.issueName("The Economist [November 21st 2026]"))
        assertEquals("The Economist · 2026-01-03", EconomistIssue.issueName("The Economist [Jan 3rd 2026]"))
        assertEquals("The World Ahead · 2027", EconomistIssue.issueName("The Economist [the-world-ahead-2027]"))
        assertEquals(EconomistIssue.titleKey("America’s neglect of global science"), EconomistIssue.titleKey("America's neglect of global  science"))
    }

    @Test fun catalogGroupsCopiesAndPicksTheSmaller() {
        val tree = JSONObject().put("tree", JSONArray()
            .put(JSONObject().put("type", "blob").put("path", "TE/2026/2026-11-21/TE_2026-11-21.epub").put("size", 17_603_308))
            .put(JSONObject().put("type", "blob").put("path", "TE/2026/2026-11-28/TE_2026-11-28.epub").put("size", 15_909_365))
            .put(JSONObject().put("type", "blob").put("path", "TE/2026/2026-11-28/TE_2026-11-28.pdf").put("size", 1))
            .put(JSONObject().put("type", "blob").put("path", "World_Ahead/TE_the-world-ahead-2027.epub").put("size", 16_887_888))).toString()
        val mirror = JSONObject().put("files", JSONArray()
            .put(JSONObject().put("name", "/TE-2026-11-21/TE-2026-11-21.epub").put("size", 6_307_206))
            .put(JSONObject().put("name", "/TE-2026-11-21/TE-2026-11-21.mobi").put("size", 1))).toString()
        val files = EconomistCatalog.parseTree(IssueSource.MONKFISHARE, tree) + EconomistCatalog.parseMirror(IssueSource.BLLENG, mirror)
        val issues = EconomistCatalog.issues(files)
        assertEquals(listOf("The Economist · 2026-11-28", "The Economist · 2026-11-21", "The World Ahead · 2027"), issues.map { it.collection })
        val both = issues[1]
        assertEquals(IssueSource.BLLENG, both.best.source)
        assertEquals("TE-2026-11-21/TE-2026-11-21.epub", both.best.path)
        assertEquals("https://raw.githubusercontent.com/blleng/The-Economist/main/TE-2026-11-21/TE-2026-11-21.epub", both.best.source.urls(both.best.path).first())
        assertTrue(issues[2].special)
        assertEquals("The World Ahead 2027", issues[2].label)
    }

    @Test fun translationChunksRequestAndReply() {
        val long = (1..500).joinToString(" ") { "word" }
        val items = listOf("p1" to long, "p2" to long, "p3" to "Short one.")
        val chunks = ArticleTranslationFormat.chunks(items)
        assertEquals(listOf(listOf("p1"), listOf("p2", "p3")), chunks.map { c -> c.map { it.first } })
        val body = JSONObject(ArticleTranslationFormat.body("deepseek-flash", "A title", chunks[1]))
        assertEquals("json_object", body.getJSONObject("response_format").getString("type"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("json"))
        val reply = JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
            .put("content", "```json\n{\"p2\":\"第二段\",\"p3\":\"  \",\"p9\":\"多余\"}\n```")))).toString()
        assertEquals(mapOf("p2" to "第二段"), ArticleTranslationFormat.parse(reply, listOf("p2", "p3")))
    }

    /** Runs against a real issue from Monkfishare/The_Economist when ECONOMIST_CALIBRE_EPUB points at one. */
    @Test fun realCalibreIssueWhenAvailable() {
        val path = System.getenv("ECONOMIST_CALIBRE_EPUB")
        assumeTrue(path != null && File(path).exists())
        val imported = EconomistIssue.readWithImages(File(path!!).readBytes())!!
        val articles = imported.articles
        println("calibre articles=${articles.size} issue=${articles.first().collection} sections=${articles.map { it.section }.distinct()}")
        articles.take(4).forEach { println("${it.section} | ${it.title} | ${it.subtitle} | ${it.author} | ${it.wordCount} words | ${it.chapters.single().paragraphs[1].text.take(80)}") }
        assertTrue(articles.size > 40)
        assertEquals(articles.size, articles.map { it.id }.distinct().size)
        assertTrue(articles.all { a -> a.chapters.single().paragraphs.none { "calibre" in it.text || it.text.endsWith("·") } })
        assertTrue(articles.count { it.subtitle.isNotBlank() } > articles.size / 2)
        assertTrue(imported.images.size > articles.size / 2)
        // The same issue from the weekly packaging yields the same articles.
        val other = System.getenv("ECONOMIST_EPUB")?.let { File(it) }?.takeIf { it.exists() } ?: return
        val weekly = EconomistIssue.read(other.readBytes())!!
        if (weekly.first().collection != articles.first().collection) return
        val keys = weekly.map { EconomistIssue.titleKey(it.title) }.toSet()
        val shared = articles.count { EconomistIssue.titleKey(it.title) in keys }
        println("weekly=${weekly.size} calibre=${articles.size} sameTitles=$shared")
        val calibreKeys = articles.map { EconomistIssue.titleKey(it.title) }.toSet()
        println("only in weekly: " + weekly.filter { EconomistIssue.titleKey(it.title) !in calibreKeys }.map { "${it.title} (${it.wordCount})" })
        assertTrue(shared >= minOf(weekly.size, articles.size) * 9 / 10)
    }

    @Test fun realWorldAheadWhenAvailable() {
        val path = System.getenv("WORLD_AHEAD_EPUB")
        assumeTrue(path != null && File(path).exists())
        val articles = EconomistIssue.read(File(path!!).readBytes())!!
        println("world ahead articles=${articles.size} issue=${articles.first().collection} sections=${articles.map { it.section }.distinct().take(8)}")
        assertEquals("The World Ahead · 2027", articles.first().collection)
        assertTrue(articles.size > 40)
    }

    companion object {
        fun calibreIssue(title: String = "The Economist [November 21st 2026]"): ByteArray {
            val nav = """<div class="calibre_navbar">| <a href="../article_1/index_u38.html" rel="articlenextlink">Next</a> | <a href="../index_u46.html#article_0">Section menu</a> | <hr class="calibre6"/></div>"""
            val words = (1..60).joinToString(" ") { "word$it" }
            val leader = """<html><body class="calibre">$nav<div class="calibre-nuked-tag-article"><div class="calibre8">Our cover</div>
                <h1 class="calibre9">Deeper collusion between hostile powers threatens the West</h1>
                <div class="calibre18">China, Russia, Iran and North Korea are bent on making a world safe for autocrats</div>
                <p class="calibre10">Nov 19, 2026 04:49 PM</p><div class="calibre-nuked-tag-article"><img src="images/img1_u37.jpg" title="" class="calibre11"/></div><div class="calibre12"></div>
                <p class="calibre13"><span data-caps="initial" class="calibre14">I</span><span class="calibre15">N FEBRUARY 1945</span> Winston Churchill met in Yalta. $words</p>
                <p class="calibre13">China's leader is happy to appear as the gracious emperor <a href="../../feed_14/article_0/index_u1.html" rel="nofollow">welcoming squabbling foreigners to his villa·</a>. $words</p>
                </div><div class="calibre_navbar"><hr class="calibre6"/><p class="calibre17"><a href="https://www.economist.com/leaders/x" rel="calibre-downloaded-from">https://www.economist.com/leaders/x</a></p></div></body></html>"""
            val cartoon = """<html><body class="calibre">$nav<div class="calibre-nuked-tag-article"><div class="calibre8">The world this week</div>
                <h1 class="calibre9">Cartoon: Three presidents</h1><div class="calibre18">A lighter take on the news</div><p class="calibre10">Nov 19, 2026 05:35 PM</p>
                <div class="calibre-nuked-tag-article"><img src="images/img1_u10.jpg" class="calibre11"/></div>
                <p class="calibre13"><a href="../../feed_2/article_0/index_u79.html">Deeper collusion between hostile powers threatens the West<br class="calibre-nuked-tag-article"/></a>T<a href="../../feed_14/article_0/index_u1.html">he incredible shrinking legacy of Donald J. Trump<br class="calibre-nuked-tag-article"/></a><a href="../../feed_10/article_2/index_u52.html">Iran is functioning without a supreme leader·</a></p>
                </div></body></html>"""
            val ncx = """<?xml version="1.0"?><ncx><navMap>
                <navPoint><navLabel><text>The world this week</text></navLabel><content src="feed_0/index_u35.html"/>
                  <navPoint><navLabel><text>Cartoon: Three presidents | Nov 21st 2026 Edition</text></navLabel><content src="feed_0/article_2/index_u23.html"/></navPoint></navPoint>
                <navPoint><navLabel><text>Leaders</text></navLabel><content src="feed_2/index_u46.html"/>
                  <navPoint><navLabel><text>Deeper collusion between hostile powers threatens the West</text></navLabel><content src="feed_2/article_0/index_u79.html"/></navPoint></navPoint>
                </navMap></ncx>"""
            val manifest = """<item id="a" href="feed_0/article_2/index_u23.html" media-type="application/xhtml+xml"/>
                <item id="b" href="feed_2/article_0/index_u79.html" media-type="application/xhtml+xml"/>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>"""
            val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title><dc:creator>The Economist</dc:creator></metadata>
                <manifest>$manifest</manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>"""
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                fun put(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes) }
                put("mimetype", "application/epub+zip".toByteArray())
                put("META-INF/container.xml", """<?xml version="1.0"?><container><rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray())
                put("content.opf", opf.toByteArray()); put("toc.ncx", ncx.toByteArray())
                put("feed_0/article_2/index_u23.html", cartoon.toByteArray()); put("feed_2/article_0/index_u79.html", leader.toByteArray())
                put("feed_0/article_2/images/img1_u10.jpg", byteArrayOf(1, 2, 3)); put("feed_2/article_0/images/img1_u37.jpg", byteArrayOf(4, 5, 6))
            }
            return out.toByteArray()
        }
    }
}

/** Storage behaviour that needs an Android context. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EconomistStorageTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test fun reimportOnlyAddsMissingArticlesMatchedByTitle() {
        val store = LibraryStore(context)
        val first = EconomistIssue.read(EconomistUpdateTest.calibreIssue())!!
        assertEquals(1, store.saveNew(first.take(1)).size)
        // The same issue again, with a changed body (as a newer parser or another source would give): only the missing article is added.
        val again = EconomistIssue.read(EconomistUpdateTest.calibreIssue())!!.map { a ->
            a.copy(id = contentId(a.id + "changed"))
        }
        val added = store.saveNew(again)
        assertEquals(listOf(again[1].title), added.map { it.title })
        assertEquals(2, store.shelf().books.count { it.collection == "The Economist · 2026-11-21" })
    }

    @Test fun translationsAreStoredBesideTheArticleAndRemovedWithIt() {
        val store = LibraryStore(context)
        val article = Articles.fromText("A title\n\nFirst paragraph here.\n\nSecond paragraph here.")
        store.save(article)
        val translations = ArticleTranslations(context)
        assertEquals(listOf("p1", "p2"), ArticleTranslations.missing(article, emptyMap()).map { it.first })
        translations.merge(article.id, mapOf("p1" to "第一段"))
        assertEquals(listOf("p2"), ArticleTranslations.missing(article, translations.read(article.id)).map { it.first })
        assertEquals(mapOf("p1" to "第一段", "p2" to "第二段"), translations.merge(article.id, mapOf("p2" to "第二段")))
        store.delete(article.id)
        assertTrue(translations.read(article.id).isEmpty())
    }
}
