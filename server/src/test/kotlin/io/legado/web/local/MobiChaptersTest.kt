package io.legado.web.local

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobiChaptersTest {

    private fun tmp(suffix: String) = File.createTempFile("mobi-", suffix).apply { deleteOnExit() }

    @Test
    fun kf6WithoutPageBreaks() {
        val file = tmp(".mobi")
        // 正文超过一次读取的长度
        MobiTestBook.writeKf6(file, "<html><head><title>测试</title></head><body>" + "<p>一段正文</p>".repeat(600) + "<p>结尾</p></body></html>")
        val chapters = MobiParser.chapters(file)
        assertEquals(1, chapters.size)
        val text = MobiParser.content(file, chapters[0].url, null)
        assertEquals(600, Regex("一段正文").findAll(text).count())
        assertTrue("结尾" in text)
    }

    @Test
    fun kf6EndingWithPageBreak() {
        val file = tmp(".mobi")
        MobiTestBook.writeKf6(file, "<html><body><p>甲</p><mbp:pagebreak/><p>乙</p><mbp:pagebreak/>")
        val text = MobiParser.content(file, MobiParser.chapters(file)[0].url, null)
        assertEquals(1, Regex("甲").findAll(text).count(), text)
        assertEquals(1, Regex("乙").findAll(text).count(), text)
    }

    @Test
    fun kf8LastChapterBoundary() {
        val file = tmp(".azw3")
        val titles = listOf("第一章", "第二章", "第三章")
        MobiTestBook.write(
            file, "测试", titles.map { it to "<h1>$it</h1><p>${it}的正文</p>" },
            includeNcx = true, lastChapterLeadIn = "<p>上一章的结尾</p>",
        )
        val chapters = MobiParser.chapters(file)
        assertEquals(titles, chapters.takeLast(3).map { it.title })
        val texts = chapters.takeLast(3).mapIndexed { i, c -> MobiParser.content(file, c.url, chapters.takeLast(3).getOrNull(i + 1)?.url) }
        titles.forEachIndexed { i, t ->
            assertTrue("${t}的正文" in texts[i], texts[i])
            assertTrue(titles.none { it != t && it in texts[i] }, texts[i])
        }
        assertTrue("上一章的结尾" in texts[1], texts[1])
        assertFalse("上一章的结尾" in texts[2], texts[2])
        assertFalse(texts.any { '\u0000' in it || "body" in it })
    }
}
