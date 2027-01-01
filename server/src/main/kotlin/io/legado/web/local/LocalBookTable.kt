package io.legado.web.local

import org.jsoup.nodes.Element
import org.jsoup.select.Elements

/**
 * EPUB / MOBI 里的简单表格，移植自 App 的 LocalBookTable。
 * 每行转成一段文字，单元格之间用 │ 分隔（表头行用 ┃），如 │姓名│年龄│；阅读页按列显示（见 web 的 utils/content）。
 * 结构复杂的表格（合并多行、嵌套、单元格里有图片等）不处理。
 */
internal object LocalBookTable {
    private const val CANDIDATES = "table, div[style*=table], span[style*=table]"
    private const val CELL = '│'
    private const val HEADER = '┃'
    private const val MAX_COLUMNS = 8
    private const val MAX_LENGTH = 4096
    private val layoutRoles = setOf("presentation", "none")
    private val inlineTags = setOf("span", "a", "strong", "em", "b", "i", "u", "small", "sup", "sub")

    /** 只认明确的行内 display 声明，其他写法需要完整的 CSS 解析 */
    private fun inlineDisplay(element: Element): String? {
        val style = element.attr("style")
        if (style.any { it in "'\"\\/(){}[]" }) return null
        var display: String? = null
        for (declaration in style.split(';')) {
            if (!declaration.substringBefore(':').trim().equals("display", true)) continue
            if (display != null) return null
            display = declaration.substringAfter(':', "").trim().lowercase()
        }
        return display
    }

    fun preserve(root: Element) {
        val candidates = root.select(CANDIDATES)
        if (candidates.isEmpty()) return
        val tables = linkedSetOf<Element>()
        val displays = mutableMapOf<Element, String>()
        for (element in candidates) {
            if (element.normalName() == "table") {
                tables.add(element)
                continue
            }
            when (val display = inlineDisplay(element) ?: continue) {
                "table" -> tables.add(element)
                "table-row", "table-cell" -> displays[element] = display
            }
        }
        // 嵌套的表格内外都不处理，避免丢失文字
        val nested = mutableSetOf<Element>()
        for (table in tables) {
            val outer = table.parents().firstOrNull { it in tables } ?: continue
            nested.add(outer)
            nested.add(table)
        }
        for (table in tables) {
            // 排版用的表格、单元格里有图片或多段内容的，仍按普通段落显示
            if (table in nested || table.attr("role").trim().lowercase() in layoutRoles) continue
            val html = table.normalName() == "table"
            val rows = if (html) {
                if (table.selectFirst(
                        "img, image, svg, br, hr, pre, ul, ol, audio, video, dl, article, h1, h2, h3, h4, h5, h6"
                    ) != null) continue
                table.select("tr")
            } else {
                if (table.normalName() != "div" || table.ownText().isNotBlank()) continue
                table.children()
            }
            val text = encodeRows(rows, if (html) null else displays) ?: continue
            rows.forEachIndexed { index, row -> row.replaceWith(Element("div").text(text[index])) }
        }
    }

    private fun encodeRows(rows: Elements, displays: Map<Element, String>?): List<String>? {
        // 只有一个单元格的行可以横跨整行，但不能用来确定列数
        val count = rows.firstOrNull { it.childrenSize() > 1 }?.childrenSize() ?: return null
        if (count !in 2..MAX_COLUMNS) return null
        return rows.map { row ->
            val cells = row.children()
            if (displays != null) {
                if (row.normalName() != "div" || displays[row] != "table-row") return null
                if (row.ownText().isNotBlank() || cells.size != count) return null
            } else if (cells.size != 1 && cells.size != count) return null
            val expectedSpan = if (cells.size == 1) count.toString() else "1"
            val values = cells.map { cell ->
                if (displays != null) {
                    if (displays[cell] != "table-cell") return null
                    if (cell.childrenSize() > 0) {
                        for (child in cell.getAllElements()) {
                            if (child === cell) continue
                            if (child.normalName() !in inlineTags || child in displays) return null
                        }
                    }
                } else if (cell.normalName() != "td" && cell.normalName() != "th") return null
                val span = if (cell.hasAttr("colspan")) cell.attr("colspan").trim() else "1"
                if (span != expectedSpan) return null
                if (cell.hasAttr("rowspan") && cell.attr("rowspan") != "1") return null
                val value = cell.text()
                if (displays == null) {
                    val blocks = cell.select("p, div")
                    if (blocks.isNotEmpty() && blocks.singleOrNull()?.text() != value) return null
                }
                if (CELL in value || HEADER in value || "\\n" in value || "\\r" in value) return null
                value
            }
            val header = cells.all { it.normalName() == "th" } || row.parent()?.normalName() == "thead"
            val separator = (if (header) HEADER else CELL).toString()
            values.joinToString(separator, prefix = separator, postfix = separator)
                .takeIf { it.length <= MAX_LENGTH } ?: return null
        }
    }
}
