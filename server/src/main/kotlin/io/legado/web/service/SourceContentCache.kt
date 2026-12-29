package io.legado.web.service

import io.legado.web.db.ChapterContents
import io.legado.web.db.Chapters
import io.legado.web.db.SourceContents
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll

/** 换源后保留之前书源的正文缓存（[SourceContents]），换回来时不用重新获取。都在换源的事务中调用 */
object SourceContentCache {

    /** 一次读写的章节数：整本书的正文可能有几十 MB，不一次读进内存 */
    private const val BATCH = 100

    /** 换源前：把当前的正文缓存存下来，替换这个书籍地址以前存的 */
    fun save(bookId: Long, bookUrl: String) {
        SourceContents.deleteWhere { (SourceContents.bookId eq bookId) and (SourceContents.bookUrl eq bookUrl) }
        var last = -1
        while (true) {
            val rows = ChapterContents.selectAll()
                .where { (ChapterContents.bookId eq bookId) and (ChapterContents.index greater last) }
                .orderBy(ChapterContents.index, SortOrder.ASC).limit(BATCH).toList()
            if (rows.isEmpty()) break
            SourceContents.batchInsert(rows, shouldReturnGeneratedValues = false) { r ->
                this[SourceContents.bookId] = bookId
                this[SourceContents.bookUrl] = bookUrl
                this[SourceContents.index] = r[ChapterContents.index]
                this[SourceContents.chapterUrl] = r[ChapterContents.chapterUrl]
                this[SourceContents.content] = r[ChapterContents.content]
                this[SourceContents.authorSay] = r[ChapterContents.authorSay]
                this[SourceContents.updatedAt] = r[ChapterContents.updatedAt]
            }
            last = rows.last()[ChapterContents.index]
        }
    }

    /**
     * 换源后、新目录已经保存、[ChapterContents] 已清空：填入这个书籍地址以前存的正文。
     * 按章节地址对应，目录增减过章节也不会错位
     */
    fun restore(bookId: Long, bookUrl: String) {
        val indexOf = Chapters.select(Chapters.index, Chapters.url).where { Chapters.bookId eq bookId }
            .associate { it[Chapters.url] to it[Chapters.index] }
        val saved = (SourceContents.bookId eq bookId) and (SourceContents.bookUrl eq bookUrl)
        SourceContents.select(SourceContents.index, SourceContents.chapterUrl).where { saved }
            .filter { it[SourceContents.chapterUrl] in indexOf }
            .distinctBy { it[SourceContents.chapterUrl] }
            .map { it[SourceContents.index] }
            .chunked(BATCH).forEach { part ->
                val rows = SourceContents.selectAll().where { saved and (SourceContents.index inList part) }.toList()
                ChapterContents.batchInsert(rows, shouldReturnGeneratedValues = false) { r ->
                    this[ChapterContents.bookId] = bookId
                    this[ChapterContents.index] = indexOf.getValue(r[SourceContents.chapterUrl])
                    this[ChapterContents.chapterUrl] = r[SourceContents.chapterUrl]
                    this[ChapterContents.content] = r[SourceContents.content]
                    this[ChapterContents.authorSay] = r[SourceContents.authorSay]
                    this[ChapterContents.updatedAt] = r[SourceContents.updatedAt]
                }
            }
    }
}
