package com.jknl.englishreader

import com.jknl.englishreader.data.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MarkdownPackTest {
    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> files.forEach { (name, data) -> z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() } }
    }.toByteArray()

    private val summary = """
        # 考研英语大作文 · 分类总表（2题）

        ## 1. 图画·心态与品质类（1题）

        | 卷 | 题意 |
        |---|---|
        | 英一 2020 | 习惯：一人“尽早完成才放心” |
    """.trimIndent()

    private val category = """
        # 考研英语大作文 · 第1类：图画·心态与品质类（1题）

        ## 一、这一类怎么构思

        1. **看清图里有几个人**。第一段写清楚。
        - 学生备考：提前复习

        ```
        As is vividly depicted in the drawing, ___.

        In my opinion, ___.
        ```

        ## 三、真题与范文

        ### 1. 2020 英语一

        **题目**

        > Write an essay of 160-200 words.
        > 1) describe the pictures briefly,

        ![[2020-英语一-大作文.png|620]]

        #### 范文（普通版，197词）

        As is vividly depicted in the pictures, two students are facing the same task.
        The title is "Habits".

        ---

        ## 四、本类必须会拼写的词和用法

        | 词 | 意思 |
        |---|---|
        | procrastinate | 拖延 |
    """.trimIndent()

    @Test fun splitsQuestionsAndKeepsMethodPicturesAndSummaries() {
        val png = byteArrayOf(1, 2, 3)
        val pack = MarkdownPack.read(zip("写作/大作文00-分类总表.md" to summary.toByteArray(), "写作/大作文01-图画.md" to category.toByteArray(),
            "附件/2020-英语一-大作文.png" to png, "__MACOSX/._x.md" to byteArrayOf(0)), "范文.zip")!!
        assertEquals(listOf("分类总表", "图画·心态与品质类：构思与模板", "2020 英语一"), pack.articles.map { it.title })
        assertTrue(pack.articles.all { it.collection == "考研英语大作文" && it.sourceFormat == Articles.NOTES && it.isArticle })
        assertEquals(listOf("分类总表", "图画·心态与品质类", "图画·心态与品质类"), pack.articles.map { it.section })
        assertEquals(pack.articles.sortedBy { it.importedAt }, pack.articles)

        val essay = pack.articles.last()
        assertEquals("习惯：一人“尽早完成才放心”", essay.subtitle)
        assertArrayEquals(png, pack.images[essay.id])
        val body = essay.chapters.single().paragraphs.drop(1)
        assertEquals("题目", body[0].text)
        assertEquals(listOf(Mark(0, 2, "bold")), body[0].marks)
        assertEquals("Write an essay of 160-200 words.\n1) describe the pictures briefly,", body[1].text)
        assertTrue(body[2].heading && body[2].text == "范文（普通版，197词）")
        assertEquals("As is vividly depicted in the pictures, two students are facing the same task.\nThe title is \"Habits\".", body[3].text)
        assertEquals(4, body.size)

        val method = pack.articles[1].chapters.single().paragraphs.drop(1).map { it.text }
        assertEquals(listOf("一、这一类怎么构思", "1. 看清图里有几个人。第一段写清楚。", "• 学生备考：提前复习",
            "As is vividly depicted in the drawing, ___.", "In my opinion, ___.",
            "四、本类必须会拼写的词和用法", "词 · 意思", "procrastinate · 拖延"), method)
        assertNull(pack.images[pack.articles[1].id])
    }

    @Test fun eachKindOfArticleHasItsOwnShelf() {
        val single = Articles.fromText("Why cities matter\n\nCities are where most people now live.")
        fun shelf(b: Book) = com.jknl.englishreader.ui.ArticleShelf.of(ShelfBook.from(b))
        assertEquals(com.jknl.englishreader.ui.ArticleShelf.SINGLE, shelf(single))
        assertEquals(com.jknl.englishreader.ui.ArticleShelf.NOTES, shelf(single.copy(collection = "c", sourceFormat = Articles.NOTES)))
        assertEquals(com.jknl.englishreader.ui.ArticleShelf.EXAM, shelf(single.copy(collection = "c", sourceFormat = ExamPaper.FORMAT)))
        assertEquals(com.jknl.englishreader.ui.ArticleShelf.ECONOMIST, shelf(single.copy(collection = "c", sourceFormat = Articles.ECONOMIST)))
    }

    @Test fun zipWithoutMarkdownIsNotAPack() {
        assertNull(MarkdownPack.read(zip("a.png" to byteArrayOf(1))))
        assertFalse(MarkdownPack.looksLike("plain".toByteArray()))
    }

    /** ESSAY_ZIP: the user's own essay folder; not committed. */
    @Test fun readsTheUsersEssayPack() {
        val path = System.getenv("ESSAY_ZIP")
        assumeTrue(path != null)
        val pack = MarkdownPack.read(File(path!!).readBytes(), "范文.zip")!!
        val byCollection = pack.articles.groupBy { it.collection }
        byCollection.forEach { (c, list) -> println("$c: ${list.size} 篇, ${list.count { pack.images[it.id] != null }} 张图") }
        pack.articles.forEach { println("${it.collection} | ${it.section} | ${it.title} | ${it.subtitle} | ${it.wordCount}") }
        val questions = pack.articles.filter { Regex("^\\d{4} 英语[一二]$").matches(it.title) }
        assertEquals(83, questions.size)
        assertEquals(44, pack.images.size)
        assertTrue(questions.all { it.subtitle.isNotBlank() })
        assertEquals(pack.articles.size, pack.articles.map { it.collection to EconomistIssue.titleKey(it.title) }.toSet().size)
    }
}
