package io.legado.web

import io.legado.web.service.ChineseConvert
import io.legado.web.service.ReplaceRuleService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 正文处理：删除重复标题、重新分段 */
class ContentProcessTest {

    private val service = ReplaceRuleService()

    @Test
    fun removeSameTitle() {
        val book = "测试书"
        // 完全相同
        assertEquals("正文。", service.removeSameTitle(book, "第一章 开始", "第一章 开始\n正文。"))
        // 空白多少不同、前面有缩进和标点、带书名
        assertEquals("正文。", service.removeSameTitle(book, "第一章 开始", "　　第一章  开始\n\n正文。"))
        assertEquals("正文。", service.removeSameTitle(book, "第一章 开始", "【测试书】第一章开始\n正文。"))
        // 章节名在正文里被拆成两行（每行带全角空格缩进）
        assertEquals("　　The Caterpillar…", service.removeSameTitle(book, "CHAPTER V. Advice from a Caterpillar", "　　　　CHAPTER V.\n　　Advice from a Caterpillar\n　　The Caterpillar…"))
        // 章节名里的正则符号按字面匹配
        assertEquals("正文。", service.removeSameTitle(book, "第1章 (上)", "第1章 (上)\n正文。"))
        // 首行只是以章节名开头，不是同一行：不删除
        val text = "第一章 开始的时候，他还在睡觉。"
        assertEquals(text, service.removeSameTitle(book, "第一章 开始", text))
        // 正文中间出现章节名：不删除
        val mid = "前言\n第一章 开始\n正文。"
        assertEquals(mid, service.removeSameTitle(book, "第一章 开始", mid))
    }

    @Test
    fun reSegment() {
        // 一段话被拆成很多短行：重新黏合
        val broken = "他走进房间，\n看见桌上放着一封信。\n信是母亲写的，\n字迹有些潦草。"
        val out = service.reSegment(broken, "第一章")
        val lines = out.split('\n').filter { it.isNotBlank() }
        assertTrue(lines.size < 4, out)
        assertTrue(out.replace("\n", "").contains("他走进房间，看见桌上放着一封信。"), out)
        // 对话：引号前后分段
        val dialog = "他说：“你来了。”她点点头：“嗯。”然后两人沉默了。"
        val d = service.reSegment(dialog, "第一章").split('\n').filter { it.isNotBlank() }
        assertTrue(d.size >= 2, d.toString())
        // 图片标签保持原样、单独成段
        val img = "<img src=\"/api/shelf/1/local/image?p=a b.jpg\">\n第一段，\n接着第一段。"
        val i = service.reSegment(img, "第一章").split('\n')
        assertEquals("<img src=\"/api/shelf/1/local/image?p=a b.jpg\">", i.first())
        assertTrue(i.drop(1).joinToString("").contains("第一段，接着第一段。"), i.toString())
    }

    /** 换源时按目录里的原名找章节，不能用转换后的 */
    @Test
    fun originalTitle() {
        assertEquals("意外发现", ChineseConvert.originalTitle("意外發現", "意外发现"))
        assertEquals("意外發現", ChineseConvert.originalTitle("意外发现", "意外發現\n"))
        assertEquals("意外发现", ChineseConvert.originalTitle("意外发现", "意外发现"))
        // 目录更新后同一序号是另一章：用进度里的
        assertEquals("意外發現", ChineseConvert.originalTitle("意外發現", "离开"))
        assertEquals("意外發現", ChineseConvert.originalTitle("意外發現", null))
        // 没有保存章节名时用目录里的
        assertEquals("离开", ChineseConvert.originalTitle(null, "离开"))

        val toc = (0..9).map { io.legado.app.data.entities.BookChapter(title = "别的$it", index = it) }.toMutableList()
        toc[6] = io.legado.app.data.entities.BookChapter(title = "意外发现", index = 6)
        val find = { title: String? -> io.legado.app.help.book.BookHelp.getDurChapter(4, title, toc, 10) }
        assertEquals(6, find(ChineseConvert.originalTitle("意外發現", "意外发现")))
    }

    @Test
    fun chineseConvert() {
        assertEquals(ChineseConvert.OFF, ChineseConvert.parse(null))
        assertEquals(ChineseConvert.T2S, ChineseConvert.parse("1"))
        assertEquals(ChineseConvert.S2T, ChineseConvert.parse("2"))
        assertEquals(ChineseConvert.OFF, ChineseConvert.parse("9"))

        assertEquals("发现这里的头发", ChineseConvert.T2S.convert("發現這裡的頭髮"))
        assertEquals("發現頭髮", ChineseConvert.S2T.convert("发现头发"))
        assertEquals("發現头发", ChineseConvert.OFF.convert("發現头发"))
        // 图片地址和参数不转换
        val img = """<img src="https://a.test/图/发.png,{'click':'打开()'}">"""
        assertEquals("發現\n$img\n這裏".length, ChineseConvert.S2T.convert("发现\n$img\n这里").length)
        assertTrue(ChineseConvert.S2T.convert("发现\n$img\n这里").contains(img))
        assertEquals(img, ChineseConvert.S2T.convert(img))
        assertEquals("", ChineseConvert.S2T.convert(""))
    }
}
