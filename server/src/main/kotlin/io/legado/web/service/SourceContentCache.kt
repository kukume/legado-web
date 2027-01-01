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

    /** 换源前：把当前的正文缓存存下来，替换这个书籍地址以前存的。[own] 表示正文来自用户自己的书源 */
    fun save(bookId: Long, bookUrl: String, own: Boolean) {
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
                this[SourceContents.fromOwnSource] = own
            }
            last = rows.last()[ChapterContents.index]
        }
    }

    /**
     * 换源后、新目录已经保存、[ChapterContents] 已清空：填入这个书籍地址以前存的正文。
     * 按章节地址对应，目录增减过章节也不会错位；几章共用一个地址时分不清是哪一章的，不填入。
     *
     * [own] 表示新书源是用户自己的。不是时只填入公共书源写入的正文：自己的书源写入的图片地址可能带脚本，
     * 不能当成公共书源返回的去执行（见 ScriptUrls）
     */
    fun restore(bookId: Long, bookUrl: String, own: Boolean) {
        val indexOf = Chapters.select(Chapters.index, Chapters.url).where { Chapters.bookId eq bookId }
            .groupBy({ it[Chapters.url] }, { it[Chapters.index] })
            .filterValues { it.size == 1 }.mapValues { it.value.single() }
        val address = (SourceContents.bookId eq bookId) and (SourceContents.bookUrl eq bookUrl)
        val saved = if (own) address else address and (SourceContents.fromOwnSource eq false)
        SourceContents.select(SourceContents.index, SourceContents.chapterUrl).where { saved }
            .filter { it[SourceContents.chapterUrl] in indexOf }
            .groupBy({ it[SourceContents.chapterUrl] }, { it[SourceContents.index] })
            .values.mapNotNull { it.singleOrNull() }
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
