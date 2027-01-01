package io.legado.web.service

import io.legado.web.security.ScriptUrls
import io.legado.app.constant.BookType
import io.legado.app.data.entities.AuthorSay
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.model.webBook.BookContent
import io.legado.app.model.webBook.WebBook
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.ignoreErrors
import io.legado.web.auth.BadRequestException
import io.legado.web.auth.ForbiddenException
import io.legado.web.auth.NotFoundException
import io.legado.web.auth.UserPrincipal
import io.legado.web.config.AppSettings
import io.legado.web.db.AiSummaries
import io.legado.web.db.BookGroups
import io.legado.web.db.Bookmarks
import io.legado.web.db.Books
import io.legado.web.db.ChapterContents
import io.legado.web.db.Chapters
import io.legado.web.db.SourceContents
import io.legado.web.db.dbQuery
import io.legado.web.engine.runEngine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import java.util.concurrent.ConcurrentHashMap

data class BookDto(
    val id: Long,
    val bookUrl: String,
    val tocUrl: String,
    val origin: String,
    val originName: String,
    val name: String,
    val author: String,
    val kind: String?,
    val coverUrl: String?,
    val intro: String?,
    val type: Int,
    val groupId: Long,
    val inShelf: Boolean,
    val latestChapterTitle: String?,
    val latestChapterTime: Long,
    val lastCheckTime: Long,
    val lastCheckCount: Int,
    val totalChapterNum: Int,
    val durChapterTitle: String?,
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTime: Long,
    val wordCount: String?,
    val canUpdate: Boolean,
    val order: Int,
    val customCoverUrl: String?,
    val customIntro: String?,
    /** 书源是否仍然可用 */
    var sourceId: Long? = null,
    /** 书源是否提供段评（ruleReview） */
    var hasReview: Boolean = false,
    /** 本地书籍（用户上传的 EPUB / TXT） */
    val isLocal: Boolean = false,
    /** 音频书籍（来自音频书源，正文是音频地址） */
    val isAudio: Boolean = false,
    /** 视频（短剧等，来自视频书源，正文是视频地址） */
    val isVideo: Boolean = false,
    /** 图片（漫画，来自图片书源，正文是图片） */
    val isImage: Boolean = false,
    /** 正文处理（按书保存，与 App 的 readConfig 相同）：重新分段、删除重复标题、替换净化 */
    val reSegment: Boolean = false,
    val removeSameTitle: Boolean = true,
    val useReplaceRule: Boolean = true,
    /** 导入本地书籍时：更新了书架上已有的同一本书（而不是新增） */
    var updated: Boolean = false,
)

data class ChapterDto(
    val index: Int,
    val title: String,
    val isVolume: Boolean,
    val isVip: Boolean,
    val isPay: Boolean,
    val tag: String?,
    val cached: Boolean,
)

/** 书内搜索结果中关键字前后各保留的字数 */
private const val SNIPPET = 24

/** 书内搜索的一条结果 */
data class BookSearchHit(
    val chapterIndex: Int,
    val chapterTitle: String,
    /** 关键字前后的一小段文字 */
    val snippet: String,
    /** 关键字在 snippet 中的位置 */
    val matchStart: Int,
    val matchLength: Int,
    /** 章内位置（比例，0..10000） */
    val pos: Int,
)

data class BookSearchResult(
    /** 章节总数（不含卷名） */
    val total: Int,
    /** 实际搜索的章节数（在线书籍只搜已缓存的章节） */
    val searched: Int,
    val hits: List<BookSearchHit>,
    /** 结果太多，只返回了前面一部分 */
    val truncated: Boolean,
)

data class ContentDto(
    val index: Int,
    val title: String,
    val content: String,
    val isVolume: Boolean,
    val cached: Boolean,
    /** 正文实际上是视频地址（如聚合书源的“短剧”），前端改用视频播放页 */
    val video: Boolean = false,
    /** 分页正文的后续页面获取失败，内容不完整（末尾带有提示，未缓存） */
    val incomplete: Boolean = false,
    /** 作家说：不属于正文，不应用替换规则 */
    val authorSay: AuthorSay? = null,
)

/** 从书源获取的正文和作家说 */
private data class FetchedContent(val content: String, val authorSay: AuthorSay?)

/**
 * 文本书源返回的正文实际上是视频地址时（聚合书源的短剧、影视等，App 中多靠书源自己打开网页播放器），取出该地址。
 * 判断：正文很短，只有一个网址，且网址是视频文件 / m3u8，或正文带有“播放直链”等提示
 */
fun detectVideoUrl(content: String): String? {
    if (content.length > 3000) return null
    val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty() || lines.size > 8) return null
    val urls = lines.filter { it.startsWith("http", true) && it.none { c -> c == ' ' || c == '<' } }
    if (urls.size != 1) return null
    val url = urls[0]
    val path = url.substringBefore(",{").substringBefore('#').substringBefore('?').lowercase()
    val isVideoFile = Regex("""\.(m3u8|mp4|flv|webm|mov|mkv|m4v|ts)$""").containsMatchIn(path) ||
        url.substringBefore(",{").contains(".m3u8", true)
    val hinted = Regex("播放直链|视频直链|开启播放|播放地址").containsMatchIn(content)
    return url.takeIf { isVideoFile || hinted }
}

data class GroupDto(val id: Long, val name: String, val order: Int)

/** 加入书架 / 打开书籍的请求 */
data class OpenBookRequest(
    val bookUrl: String = "",
    val origin: String = "",
    val sourceId: Long? = null,
    val name: String = "",
    val author: String = "",
    val kind: String? = null,
    val coverUrl: String? = null,
    val intro: String? = null,
    val wordCount: String? = null,
    val latestChapterTitle: String? = null,
    val tocUrl: String? = null,
    val type: Int? = null,
    val variable: String? = null,
    val inShelf: Boolean = false,
    val groupId: Long? = null,
)

/**
 * 章数没变但部分章节换了地址（如防盗章替换成正文）：返回换掉的章数，书架据此提示更新。
 * 地址全部变化一般是网站改了地址格式，或地址里带有每次不同的参数，不算更新
 */
internal fun replacedChapters(oldUrls: List<String>, chapters: List<BookChapter>): Int {
    val content = chapters.filter { !it.isVolume }
    if (content.size != oldUrls.size) return 0
    val old = oldUrls.toHashSet()
    return content.count { it.url !in old }.takeIf { it < content.size } ?: 0
}

class ShelfService(
    private val sourceService: SourceService,
    private val replaceService: ReplaceRuleService,
    private val settings: AppSettings,
) {
    /** 本地书籍（EPUB / TXT），由 Application 设置 */
    lateinit var localBooks: LocalBookService

    private val bookLocks = ConcurrentHashMap<Long, Mutex>()
    private fun lock(bookId: Long) = bookLocks.getOrPut(bookId) { Mutex() }

    /** 正在打开（获取详情、目录）的书：同一用户同一地址同时只打开一次，避免连点或多个页面同时打开时存成两本 */
    private val openLocks = ConcurrentHashMap<String, Mutex>()

    private fun ResultRow.toDto() = BookDto(
        id = this[Books.id].value,
        bookUrl = this[Books.bookUrl],
        tocUrl = this[Books.tocUrl],
        origin = this[Books.origin],
        originName = this[Books.originName],
        name = this[Books.name],
        author = this[Books.author],
        kind = this[Books.kind],
        coverUrl = this[Books.coverUrl],
        intro = this[Books.intro],
        type = this[Books.type],
        groupId = this[Books.groupId],
        inShelf = this[Books.inShelf],
        latestChapterTitle = this[Books.latestChapterTitle],
        latestChapterTime = this[Books.latestChapterTime],
        lastCheckTime = this[Books.lastCheckTime],
        lastCheckCount = this[Books.lastCheckCount],
        totalChapterNum = this[Books.totalChapterNum],
        durChapterTitle = this[Books.durChapterTitle],
        durChapterIndex = this[Books.durChapterIndex],
        durChapterPos = this[Books.durChapterPos],
        durChapterTime = this[Books.durChapterTime],
        wordCount = this[Books.wordCount],
        canUpdate = this[Books.canUpdate],
        order = this[Books.order],
        customCoverUrl = this[Books.customCoverUrl],
        customIntro = this[Books.customIntro],
        isLocal = LocalBookService.isLocal(this[Books.origin]),
        isAudio = this[Books.type] and io.legado.app.constant.BookType.audio != 0,
        isVideo = this[Books.type] and io.legado.app.constant.BookType.video != 0,
        isImage = this[Books.type] and io.legado.app.constant.BookType.image != 0,
    ).let { dto ->
        val rc = readConfigOf(this)
        // 替换净化没设置时：漫画关闭、其他开启（与 ReplaceRuleService.useReplaceRule 相同）
        val replace = rc?.useReplaceRule ?: !dto.isImage
        if (rc == null) dto.copy(useReplaceRule = replace)
        else dto.copy(reSegment = rc.reSegment, removeSameTitle = rc.removeSameTitle, useReplaceRule = replace)
    }

    private fun readConfigOf(row: ResultRow): Book.ReadConfig? =
        row[Books.readConfig]?.let { GSON.fromJsonObject<Book.ReadConfig>(it).getOrNull() }

    private fun ResultRow.toEngineBook() = Book(
        bookUrl = this[Books.bookUrl],
        tocUrl = this[Books.tocUrl],
        origin = this[Books.origin],
        originName = this[Books.originName],
        name = this[Books.name],
        author = this[Books.author],
        kind = this[Books.kind],
        coverUrl = this[Books.coverUrl],
        intro = this[Books.intro],
        type = this[Books.type],
        latestChapterTitle = this[Books.latestChapterTitle],
        latestChapterTime = this[Books.latestChapterTime],
        lastCheckTime = this[Books.lastCheckTime],
        lastCheckCount = this[Books.lastCheckCount],
        totalChapterNum = this[Books.totalChapterNum],
        durChapterTitle = this[Books.durChapterTitle],
        durChapterIndex = this[Books.durChapterIndex],
        durChapterPos = this[Books.durChapterPos],
        wordCount = this[Books.wordCount],
        variable = this[Books.variable],
        readConfig = readConfigOf(this),
    )

    private fun ResultRow.toChapter(bookUrl: String) = BookChapter(
        url = this[Chapters.url],
        title = this[Chapters.title],
        isVolume = this[Chapters.isVolume],
        baseUrl = this[Chapters.baseUrl],
        bookUrl = bookUrl,
        index = this[Chapters.index],
        isVip = this[Chapters.isVip],
        isPay = this[Chapters.isPay],
        tag = this[Chapters.tag],
        wordCount = this[Chapters.wordCount],
        variable = this[Chapters.variable],
    )

    private suspend fun bookRow(user: UserPrincipal, bookId: Long): ResultRow = dbQuery {
        Books.selectAll().where { (Books.id eq bookId) and (Books.userId eq user.id) }.firstOrNull()
    } ?: throw NotFoundException("书籍不存在")

    // ---------------- 书架 ----------------

    suspend fun shelf(user: UserPrincipal): List<BookDto> = dbQuery {
        Books.selectAll().where { (Books.userId eq user.id) and (Books.inShelf eq true) }
            .orderBy(Books.durChapterTime, SortOrder.DESC)
            .map { it.toDto() }
    }

    suspend fun getBook(user: UserPrincipal, bookId: Long): BookDto {
        val dto = bookRow(user, bookId).toDto()
        val stored = sourceService.findByUrl(user, dto.origin)
        dto.sourceId = stored?.id
        dto.hasReview = ReviewService.hasReview(stored?.source)
        return dto
    }

    /**
     * 打开一本书：已存在则直接返回，否则获取详情和目录后保存
     */
    suspend fun open(user: UserPrincipal, req: OpenBookRequest): BookDto {
        if (req.bookUrl.isBlank()) throw BadRequestException("bookUrl 不能为空")
        val key = "${user.id}|${req.bookUrl}"
        val m = openLocks.computeIfAbsent(key) { Mutex() }
        try {
            return m.withLock { openLocked(user, req) }
        } finally {
            if (!m.isLocked) openLocks.remove(key, m)
        }
    }

    private suspend fun openLocked(user: UserPrincipal, req: OpenBookRequest): BookDto {
        val existing = dbQuery {
            Books.selectAll().where { (Books.userId eq user.id) and (Books.bookUrl eq req.bookUrl) }.firstOrNull()
        }
        if (existing != null) {
            val id = existing[Books.id].value
            if (req.inShelf && !existing[Books.inShelf]) {
                dbQuery {
                    Books.update({ Books.id eq id }) {
                        it[inShelf] = true
                        req.groupId?.let { g -> it[groupId] = g }
                    }
                }
            }
            if (existing[Books.totalChapterNum] == 0) {
                ignoreErrors { refreshToc(user, id) }
            }
            return getBook(user, id)
        }
        val stored = (req.sourceId?.let { runCatching { sourceService.get(user, it) }.getOrNull() }
            ?: sourceService.findByUrl(user, req.origin))
            ?: throw NotFoundException("书源不存在或已被删除")
        sourceService.requireTrustedUrls(user, stored, req.bookUrl, req.tocUrl, req.coverUrl)
        val source = stored.source
        val book = Book(
            bookUrl = req.bookUrl,
            origin = source.bookSourceUrl,
            originName = source.bookSourceName,
            name = req.name,
            author = req.author,
            kind = req.kind,
            coverUrl = req.coverUrl,
            intro = req.intro,
            wordCount = req.wordCount,
            latestChapterTitle = req.latestChapterTitle,
            tocUrl = req.tocUrl ?: "",
            type = req.type ?: 8,
            variable = req.variable,
        )
        val chapters = runEngine(user.id, 180_000) {
            WebBook.getBookInfoAwait(source, book)
            WebBook.getChapterListAwait(source, book).getOrThrow()
        }
        book.lastCheckCount = 0
        val now = System.currentTimeMillis()
        val id = dbQuery {
            // 获取目录期间别处已经保存了这本书（换源等）：不再重复保存
            Books.selectAll().where { (Books.userId eq user.id) and (Books.bookUrl eq req.bookUrl) }.firstOrNull()?.let { row ->
                val id = row[Books.id].value
                if (req.inShelf && !row[Books.inShelf]) Books.update({ Books.id eq id }) { it[inShelf] = true }
                return@dbQuery id
            }
            val id = Books.insertAndGetId {
                it[userId] = user.id
                it[createdAt] = now
                it[inShelf] = req.inShelf
                it[groupId] = req.groupId ?: 0
                it[durChapterTime] = now
                it[fromOwnSource] = stored.readableBy(user)
                writeBook(it, book)
            }.value
            saveChapters(id, chapters)
            id
        }
        return getBook(user, id)
    }

    /** 本地书籍的 bookUrl（不是本地书籍时报错） */
    suspend fun localBookUrl(user: UserPrincipal, bookId: Long): String {
        val row = bookRow(user, bookId)
        if (!LocalBookService.isLocal(row[Books.origin])) throw NotFoundException("不是本地书籍")
        return row[Books.bookUrl]
    }

    /** 本地书籍保存了封面文件后，书籍的封面指向封面接口（PDF 的封面由浏览器渲染第一页后上传） */
    suspend fun setLocalCover(user: UserPrincipal, bookId: Long): BookDto {
        bookRow(user, bookId)
        dbQuery { Books.update({ (Books.id eq bookId) and (Books.userId eq user.id) }) { it[coverUrl] = localBooks.coverUrl(bookId) + "?v=" + System.currentTimeMillis() } }
        return getBook(user, bookId)
    }

    /** 保存上传的本地书籍（章节由 LocalBookService 解析） */
    suspend fun addLocalBook(user: UserPrincipal, book: Book, chapters: List<BookChapter>, groupId: Long, coverPath: String?): BookDto {
        val now = System.currentTimeMillis()
        book.totalChapterNum = chapters.size
        book.latestChapterTitle = chapters.lastOrNull()?.title?.trim()
        book.latestChapterTime = now
        book.lastCheckTime = now
        val id = dbQuery {
            val id = Books.insertAndGetId {
                it[userId] = user.id
                it[createdAt] = now
                it[inShelf] = true
                it[Books.groupId] = groupId
                it[durChapterTime] = now
                writeBook(it, book)
            }.value
            saveChapters(id, chapters)
            if (coverPath != null) Books.update({ Books.id eq id }) { it[coverUrl] = localBooks.coverUrl(id) }
            id
        }
        return getBook(user, id)
    }

    /**
     * 书架上与要导入的文件对应的本地书：原文件名相同的优先，其次书名和作者都相同（[name] 为 null 时只按文件名找）。
     * 返回 (书籍 id, bookUrl)，有多本时取最近添加的
     */
    suspend fun findLocalBook(userId: Long, originName: String, name: String?, author: String?): Pair<Long, String>? = dbQuery {
        fun find(cond: Op<Boolean>) = Books.select(Books.id, Books.bookUrl)
            .where { (Books.userId eq userId) and (Books.origin eq BookType.localTag) and cond }
            .orderBy(Books.id, SortOrder.DESC).limit(1).firstOrNull()
            ?.let { it[Books.id].value to it[Books.bookUrl] }
        find(Books.originName eq originName)
            ?: if (name.isNullOrBlank()) null else find((Books.name eq name.take(255)) and (Books.author eq (author ?: "").take(255)))
    }

    /** 已导入的本地书的原文件名（WebDAV 选书时标出已导入的文件） */
    suspend fun localOriginNames(userId: Long): Set<String> = dbQuery {
        Books.select(Books.originName).where { (Books.userId eq userId) and (Books.origin eq BookType.localTag) }
            .map { it[Books.originName] }.toSet()
    }

    /**
     * 重新导入已有的本地书：换成新文件（[book] 的 bookUrl）并替换目录。保留书名、作者（可能被用户改过）、分组、
     * 阅读进度（章节超出新目录时退到最后一章）、书签和标注；返回的书籍 [BookDto.updated] 为 true。
     * 旧文件由调用方删除
     */
    suspend fun replaceLocalBook(user: UserPrincipal, bookId: Long, book: Book, chapters: List<BookChapter>, coverPath: String?): BookDto {
        val now = System.currentTimeMillis()
        lock(bookId).withLock {
            dbQuery {
                val row = Books.selectAll().where { (Books.id eq bookId) and (Books.userId eq user.id) }.firstOrNull()
                    ?: throw NotFoundException("书籍不存在")
                val last = (chapters.size - 1).coerceAtLeast(0)
                val dur = row[Books.durChapterIndex]
                val newDur = dur.coerceAtMost(last)
                Books.update({ Books.id eq bookId }) {
                    it[bookUrl] = book.bookUrl
                    it[tocUrl] = book.tocUrl
                    it[originName] = book.originName
                    it[type] = book.type
                    if (book.intro != null) it[intro] = book.intro
                    if (book.kind != null) it[kind] = book.kind
                    // 封面地址带上时间：浏览器缓存了旧封面
                    it[coverUrl] = if (coverPath != null) localBooks.coverUrl(bookId) + "?v=$now" else null
                    it[wordCount] = book.wordCount?.take(64)
                    it[totalChapterNum] = chapters.size
                    it[latestChapterTitle] = chapters.lastOrNull()?.title?.trim()
                    it[latestChapterTime] = now
                    it[lastCheckTime] = now
                    it[lastCheckCount] = 0
                    if (newDur != dur) {
                        it[durChapterIndex] = newDur
                        it[durChapterPos] = 0
                    }
                    it[durChapterTitle] = chapters.getOrNull(newDur)?.title?.trim() ?: row[durChapterTitle]
                }
                saveChapters(bookId, chapters)
            }
        }
        return getBook(user, bookId).also { it.updated = true }
    }

    /** progress：是否写入阅读进度（更新目录时不写：更新期间用户可能已经读到别的章节） */
    private fun writeBook(it: org.jetbrains.exposed.v1.core.statements.UpdateBuilder<*>, book: Book, progress: Boolean = true) {
        it[Books.bookUrl] = book.bookUrl
        it[Books.tocUrl] = book.tocUrl
        it[Books.origin] = book.origin
        it[Books.originName] = book.originName
        it[Books.name] = book.name.ifBlank { "未知书名" }.take(255)
        it[Books.author] = book.author.take(255)
        it[Books.kind] = book.kind
        it[Books.coverUrl] = book.coverUrl
        it[Books.intro] = book.intro
        it[Books.type] = book.type
        it[Books.latestChapterTitle] = book.latestChapterTitle
        it[Books.latestChapterTime] = book.latestChapterTime
        it[Books.lastCheckTime] = book.lastCheckTime
        it[Books.lastCheckCount] = book.lastCheckCount
        it[Books.totalChapterNum] = book.totalChapterNum
        if (progress) it[Books.durChapterTitle] = book.durChapterTitle
        it[Books.wordCount] = book.wordCount?.take(64)
        it[Books.variable] = book.variable
    }

    private fun saveChapters(bookId: Long, chapters: List<BookChapter>) {
        Chapters.deleteWhere { Chapters.bookId eq bookId }
        Chapters.batchInsert(chapters, shouldReturnGeneratedValues = false) { c ->
            this[Chapters.bookId] = bookId
            this[Chapters.index] = c.index
            this[Chapters.url] = c.url
            this[Chapters.title] = c.title
            this[Chapters.isVolume] = c.isVolume
            this[Chapters.baseUrl] = c.baseUrl
            this[Chapters.tag] = c.tag
            this[Chapters.isVip] = c.isVip
            this[Chapters.isPay] = c.isPay
            this[Chapters.wordCount] = c.wordCount?.take(64)
            this[Chapters.variable] = c.variable
        }
        // 章节地址变化后缓存的正文可能错位，按 url 校验，不匹配的删除
        val valid = chapters.associate { it.index to it.url }
        ChapterContents.selectAll().where { ChapterContents.bookId eq bookId }
            .map { it[ChapterContents.index] to it[ChapterContents.chapterUrl] }
            .filter { (i, url) -> valid[i] != url }
            .forEach { (i, _) ->
                ChapterContents.deleteWhere { (ChapterContents.bookId eq bookId) and (ChapterContents.index eq i) }
            }
    }

    /**
     * 刷新详情 + 目录
     */
    suspend fun refreshToc(user: UserPrincipal, bookId: Long, refreshInfo: Boolean = false, txtTocUrl: String? = null): BookDto {
        lock(bookId).withLock {
            val row = bookRow(user, bookId)
            val book = row.toEngineBook()
            if (LocalBookService.isLocal(book.origin)) {
                // PDF 的目录按页数生成：页数取自当前目录最后一章
                val pdfPages = if (book.bookUrl.endsWith(".pdf")) dbQuery {
                    Chapters.select(Chapters.url).where { Chapters.bookId eq bookId }
                        .orderBy(Chapters.index, SortOrder.DESC).limit(1).firstOrNull()?.get(Chapters.url)
                }?.let { io.legado.web.local.PdfParser.pagesOf(it) } else null
                val parsed = localBooks.reparse(user.id, book, txtTocUrl, pdfPages)
                val chapters = parsed.chapters
                dbQuery {
                    Books.update({ Books.id eq bookId }) {
                        it[totalChapterNum] = chapters.size
                        it[latestChapterTitle] = chapters.lastOrNull()?.title?.trim()
                        it[lastCheckTime] = System.currentTimeMillis()
                        parsed.tocUrl?.let { u -> it[tocUrl] = u }
                        parsed.wordCount?.let { w -> it[wordCount] = w.take(64) }
                    }
                    saveChapters(bookId, chapters)
                }
                return getBook(user, bookId)
            }
            val stored = sourceService.findByUrl(user, book.origin)
                ?: throw NotFoundException("书源「${book.originName}」不存在，请换源")
            requireSafeScripts(user, row, stored, book.bookUrl, book.tocUrl)
            val own = stored.readableBy(user)
            val oldTotal = book.totalChapterNum
            val chapters = runEngine(user.id, 180_000) {
                if (refreshInfo || book.tocUrl.isBlank()) {
                    WebBook.getBookInfoAwait(stored.source, book, canReName = false)
                }
                WebBook.getChapterListAwait(stored.source, book, runPerJs = true).getOrThrow()
            }
            if (book.totalChapterNum > oldTotal && oldTotal > 0) {
                book.lastCheckCount = book.totalChapterNum - oldTotal
            }
            dbQuery {
                if (book.totalChapterNum == oldTotal && row[Books.lastCheckCount] == 0) {
                    val old = Chapters.select(Chapters.url)
                        .where { (Chapters.bookId eq bookId) and (Chapters.isVolume eq false) }.map { it[Chapters.url] }
                    book.lastCheckCount = replacedChapters(old, chapters)
                }
                Books.update({ Books.id eq bookId }) {
                    writeBook(it, book, progress = false)
                    it[fromOwnSource] = own
                    // 封面可能还是自己的书源写入的
                    if (!own && row[fromOwnSource] && ScriptUrls.hasScript(row[customCoverUrl])) it[customCoverUrl] = null
                }
                // 改由公共书源提供：之前自己的书源写入的正文不再使用
                if (!own && row[Books.fromOwnSource]) ChapterContents.deleteWhere { ChapterContents.bookId eq bookId }
                saveChapters(bookId, chapters)
            }
        }
        return getBook(user, bookId)
    }

    suspend fun chapters(user: UserPrincipal, bookId: Long): List<ChapterDto> {
        bookRow(user, bookId)
        // 还没有目录（例如从 App 备份导入的书）：先从书源获取
        val hasChapters = dbQuery { Chapters.select(Chapters.index).where { Chapters.bookId eq bookId }.limit(1).any() }
        if (!hasChapters) ignoreErrors { refreshToc(user, bookId) }
        val chinese = ChineseConvert.of(user.id)
        return dbQuery {
            val cached = ChapterContents.select(ChapterContents.index)
                .where { ChapterContents.bookId eq bookId }
                .map { it[ChapterContents.index] }.toSet()
            Chapters.selectAll().where { Chapters.bookId eq bookId }
                .orderBy(Chapters.index, SortOrder.ASC)
                .map {
                    ChapterDto(
                        index = it[Chapters.index],
                        title = chinese.convert(it[Chapters.title]),
                        isVolume = it[Chapters.isVolume],
                        isVip = it[Chapters.isVip],
                        isPay = it[Chapters.isPay],
                        tag = it[Chapters.tag],
                        cached = it[Chapters.index] in cached,
                    )
                }
        }
    }

    /**
     * 获取章节正文（优先缓存）
     */
    suspend fun content(user: UserPrincipal, bookId: Long, index: Int, refresh: Boolean): ContentDto =
        loadContent(user, bookId, index, refresh)

    /**
     * 记下书源返回的正文里带脚本的图片地址。只能用替换规则处理之前的正文：
     * 替换规则是用户写的，能往正文里加任意图片
     */
    private suspend fun rememberImages(user: UserPrincipal, bookId: Long, raw: String) {
        if (!raw.contains("<img", true)) return
        ScriptUrls.rememberContentImages(user.id, raw, bookRow(user, bookId)[Books.fromOwnSource])
    }

    /**
     * 书的网址是用户自己的书源写入的、现在却由别人的公共书源处理时（自己的书源删掉了），不执行其中的脚本，
     * 否则脚本能读到公共书源的内容
     */
    private fun requireSafeScripts(user: UserPrincipal, row: ResultRow, stored: StoredSource, vararg urls: String?) {
        if (!row[Books.fromOwnSource] || stored.readableBy(user)) return
        if (urls.any { ScriptUrls.hasScript(it) }) throw ForbiddenException("这本书的网址含有您自己的书源写入的脚本，不能用公共书源打开，请换源")
    }

    private suspend fun loadContent(user: UserPrincipal, bookId: Long, index: Int, refresh: Boolean): ContentDto {
        val row = bookRow(user, bookId)
        val book = row.toEngineBook()
        val chapterRow = dbQuery {
            Chapters.selectAll().where { (Chapters.bookId eq bookId) and (Chapters.index eq index) }.firstOrNull()
        } ?: throw NotFoundException("章节不存在")
        val chapter = chapterRow.toChapter(book.bookUrl)
        val chinese = ChineseConvert.of(user.id)
        val title = chinese.convert(chapter.getDisplayTitle())
        if (LocalBookService.isLocal(book.origin)) {
            val urls = if (LocalBookService.needsAllUrls(chapter.url)) dbQuery {
                Chapters.select(Chapters.url).where { Chapters.bookId eq bookId }.orderBy(Chapters.index, SortOrder.ASC).map { it[Chapters.url] }
            } else emptyList()
            val raw = localBooks.content(user.id, bookId, book.bookUrl, chapter.url, urls, index, chapter.title)
            return ContentDto(index, title, replaceService.apply(user.id, book, chapter.title, raw, chinese), chapter.isVolume, true)
        }
        if (!refresh) {
            val cached = dbQuery {
                ChapterContents.selectAll()
                    .where { (ChapterContents.bookId eq bookId) and (ChapterContents.index eq index) }
                    .firstOrNull()
            }
            if (cached != null && cached[ChapterContents.chapterUrl] == chapter.url) {
                val text = cached[ChapterContents.content]
                rememberImages(user, bookId, text)
                return ContentDto(
                    index, title,
                    replaceService.apply(user.id, book, chapter.title, text, chinese),
                    chapter.isVolume, true, markIfVideo(bookId, row[Books.type], text),
                    authorSay = cached[ChapterContents.authorSay]?.let { GSON.fromJsonObject<AuthorSay>(it).getOrNull() }.converted(chinese),
                )
            }
        }
        val (raw, authorSay) = fetchContent(user, bookId, book, chapter)
        rememberImages(user, bookId, raw)
        return ContentDto(
            index, title, replaceService.apply(user.id, book, chapter.title, raw, chinese),
            chapter.isVolume, false, markIfVideo(bookId, row[Books.type], raw),
            BookContent.isIncomplete(raw), authorSay.converted(chinese),
        )
    }

    private fun AuthorSay?.converted(chinese: ChineseConvert) = this?.copy(text = text?.let(chinese::convert))

    /** 正文是视频地址时把书标记为视频（之后从书架直接用视频播放页打开），返回是否为视频 */
    private suspend fun markIfVideo(bookId: Long, type: Int, content: String): Boolean {
        if (type and (BookType.audio or BookType.image) != 0) return false
        if (type and BookType.video != 0) return true
        if (detectVideoUrl(content) == null) return false
        dbQuery { Books.update({ Books.id eq bookId }) { it[Books.type] = type or BookType.video } }
        return true
    }

    /**
     * 章节的原始正文（不应用替换规则），音频书籍的正文就是音频地址。
     * [refresh] 为 true 时重新从书源获取（音频地址常带有效期，过期后需要刷新）。
     */
    /**
     * 书内全文搜索：本地书籍搜索全书，在线书籍只搜已缓存的章节（未缓存的章节需要向书源逐章请求，容易被限流，不在这里抓取）。
     * 搜索的是应用替换规则后的正文，与阅读时看到的一致；不区分大小写
     */
    suspend fun searchBook(user: UserPrincipal, bookId: Long, keyword: String, limit: Int = 300): BookSearchResult {
        val chinese = ChineseConvert.of(user.id)
        // 正文是转换后的：关键字也转换，用简体或繁体都能搜到
        val q = chinese.convert(keyword.trim())
        if (q.isEmpty()) throw BadRequestException("请输入要搜索的内容")
        if (q.length > 100) throw BadRequestException("搜索内容过长")
        val book = bookRow(user, bookId).toEngineBook()
        val chapters = dbQuery {
            Chapters.selectAll().where { Chapters.bookId eq bookId }.orderBy(Chapters.index, SortOrder.ASC)
                .map { it.toChapter(book.bookUrl) }
        }.filter { !it.isVolume }
        val local = LocalBookService.isLocal(book.origin)
        val urls = if (local && chapters.any { LocalBookService.needsAllUrls(it.url) }) dbQuery {
            Chapters.select(Chapters.url).where { Chapters.bookId eq bookId }.orderBy(Chapters.index, SortOrder.ASC).map { it[Chapters.url] }
        } else emptyList()
        // 在线书籍：已缓存的正文（章节地址变了的缓存已过时，不算）
        val cached: Map<Int, String> = if (local) emptyMap() else dbQuery {
            val urlOf = chapters.associate { it.index to it.url }
            ChapterContents.selectAll().where { ChapterContents.bookId eq bookId }
                .filter { urlOf[it[ChapterContents.index]] == it[ChapterContents.chapterUrl] }
                .associate { it[ChapterContents.index] to it[ChapterContents.content] }
        }
        val tag = Regex("<[^>]*>")
        val space = Regex("\\s+")
        val hits = mutableListOf<BookSearchHit>()
        var searched = 0
        var truncated = false
        outer@ for (ch in chapters) {
            val raw = if (local) {
                runCatching { localBooks.content(user.id, bookId, book.bookUrl, ch.url, urls, ch.index, ch.title) }.getOrNull()
            } else cached[ch.index]
            raw ?: continue
            searched++
            val text = replaceService.apply(user.id, book, ch.title, raw, chinese).replace(tag, "")
            var i = text.indexOf(q, ignoreCase = true)
            while (i >= 0) {
                if (hits.size >= limit) {
                    truncated = true
                    break@outer
                }
                val from = maxOf(0, i - SNIPPET)
                val before = text.substring(from, i).replace(space, " ")
                val after = text.substring(i + q.length, minOf(text.length, i + q.length + SNIPPET)).replace(space, " ")
                hits.add(
                    BookSearchHit(
                        chapterIndex = ch.index,
                        chapterTitle = chinese.convert(ch.getDisplayTitle()),
                        snippet = (if (from > 0) "…" else "") + before.trimStart() + text.substring(i, i + q.length) + after.trimEnd(),
                        matchStart = (if (from > 0) 1 else 0) + before.trimStart().length,
                        matchLength = q.length,
                        pos = (i.toLong() * 10000 / maxOf(1, text.length)).toInt(),
                    )
                )
                i = text.indexOf(q, i + q.length, ignoreCase = true)
            }
        }
        return BookSearchResult(total = chapters.size, searched = searched, hits = hits, truncated = truncated)
    }

    suspend fun rawContent(user: UserPrincipal, bookId: Long, index: Int, refresh: Boolean): String {
        val book = bookRow(user, bookId).toEngineBook()
        val chapter = dbQuery {
            Chapters.selectAll().where { (Chapters.bookId eq bookId) and (Chapters.index eq index) }.firstOrNull()
        }?.toChapter(book.bookUrl) ?: throw NotFoundException("章节不存在")
        if (!refresh) {
            val cached = dbQuery {
                ChapterContents.selectAll()
                    .where { (ChapterContents.bookId eq bookId) and (ChapterContents.index eq index) }
                    .firstOrNull()
            }
            if (cached != null && cached[ChapterContents.chapterUrl] == chapter.url) return cached[ChapterContents.content]
        }
        return fetchContent(user, bookId, book, chapter).content
    }

    /**
     * 正文图片点击（段评气泡、本章说卡片等）的执行上下文。
     * 只接受本章正文中确实存在的图片地址，点击脚本取自图片地址里的参数，不接受前端提交的任意脚本。
     */
    suspend fun imageClickContext(user: UserPrincipal, bookId: Long, index: Int, src: String): Triple<BookSource, Book, BookChapter> {
        if (src.isBlank()) throw BadRequestException("图片地址为空")
        val content = content(user, bookId, index, false)
        if (!content.content.contains(src)) throw BadRequestException("图片不在本章正文中，请刷新本章后重试")
        return chapterContext(user, bookId, index)
    }

    /** 第 [index] 章之前最近的 [count] 章的序号（不含分卷标题），从前到后 */
    suspend fun chaptersBefore(bookId: Long, index: Int, count: Int): List<Int> = dbQuery {
        Chapters.select(Chapters.index)
            .where { (Chapters.bookId eq bookId) and (Chapters.index less index) and (Chapters.isVolume eq false) }
            .orderBy(Chapters.index, SortOrder.DESC).limit(count).map { it[Chapters.index] }.reversed()
    }

    /** 书源、书籍、章节（在引擎中执行与章节相关的书源规则时使用，如段评） */
    suspend fun chapterContext(user: UserPrincipal, bookId: Long, index: Int): Triple<BookSource, Book, BookChapter> {
        val row = bookRow(user, bookId)
        val book = row.toEngineBook()
        val chapter = dbQuery {
            Chapters.selectAll().where { (Chapters.bookId eq bookId) and (Chapters.index eq index) }.firstOrNull()
        }?.toChapter(book.bookUrl) ?: throw NotFoundException("章节不存在")
        val stored = sourceService.findByUrl(user, book.origin)
            ?: throw NotFoundException("书源「${book.originName}」不存在")
        requireSafeScripts(user, row, stored, book.bookUrl, book.tocUrl, chapter.url)
        return Triple(stored.source, book, chapter)
    }

    /** 正在获取的正文（同一章同时只向书源请求一次） */
    private val contentCalls = SharedCalls<String, FetchedContent>()

    /**
     * 从书源获取正文。同一章节的并发请求合并为一次：音频 / 视频书源的正文请求常会触发书源后台的转码任务，
     * 重复请求会让后台同时跑多个任务（例如写同一个文件而失败）。
     */
    private suspend fun fetchContent(user: UserPrincipal, bookId: Long, book: Book, chapter: BookChapter): FetchedContent =
        contentCalls.run("$bookId:${chapter.index}:${chapter.url}") { fetchContentOnce(user, bookId, book, chapter) }

    private suspend fun fetchContentOnce(user: UserPrincipal, bookId: Long, book: Book, chapter: BookChapter): FetchedContent {
        val stored = sourceService.findByUrl(user, book.origin)
            ?: throw NotFoundException("书源「${book.originName}」不存在，请换源")
        requireSafeScripts(user, bookRow(user, bookId), stored, book.bookUrl, book.tocUrl, chapter.url)
        val own = stored.readableBy(user)
        val nextUrl = dbQuery {
            Chapters.select(Chapters.url)
                .where { (Chapters.bookId eq bookId) and (Chapters.index eq chapter.index + 1) }
                .firstOrNull()?.get(Chapters.url)
        }
        val oldTitle = chapter.title
        val oldBookVar = book.variable
        val content = runEngine(user.id, 120_000) {
            WebBook.getContentAwait(stored.source, book, chapter, nextUrl, needSave = false)
        }
        dbQuery {
            if (own) Books.update({ Books.id eq bookId }) { it[fromOwnSource] = true }
            // 不完整的正文不缓存，下次打开时重新获取
            if (content.isNotBlank() && !BookContent.isIncomplete(content)) {
                ChapterContents.upsert {
                    it[ChapterContents.bookId] = bookId
                    it[index] = chapter.index
                    it[chapterUrl] = chapter.url
                    it[ChapterContents.content] = content
                    it[authorSay] = chapter.authorSay?.let { say -> GSON.toJson(say) }
                    it[updatedAt] = System.currentTimeMillis()
                }
            }
            if (chapter.title != oldTitle || chapter.variable != null) {
                Chapters.update({ (Chapters.bookId eq bookId) and (Chapters.index eq chapter.index) }) {
                    it[title] = chapter.title
                    it[variable] = chapter.variable
                }
            }
            if (book.variable != oldBookVar) {
                Books.update({ Books.id eq bookId }) { it[variable] = book.variable }
            }
        }
        return FetchedContent(content, chapter.authorSay)
    }

    /**
     * 预下载后续章节
     */
    suspend fun cacheChapters(user: UserPrincipal, bookId: Long, start: Int, count: Int): Int {
        val row = bookRow(user, bookId)
        val book = row.toEngineBook()
        if (LocalBookService.isLocal(book.origin)) return 0
        val cached = dbQuery {
            ChapterContents.select(ChapterContents.index).where { ChapterContents.bookId eq bookId }
                .map { it[ChapterContents.index] }.toSet()
        }
        val targets = dbQuery {
            Chapters.selectAll().where { Chapters.bookId eq bookId }
                .orderBy(Chapters.index, SortOrder.ASC)
                .filter { it[Chapters.index] >= start && it[Chapters.index] !in cached && !it[Chapters.isVolume] }
                .take(count.coerceIn(1, 200))
                .map { it.toChapter(book.bookUrl) }
        }
        var ok = 0
        for (c in targets) {
            runCatching { fetchContent(user, bookId, book, c) }.onSuccess { ok++ }
        }
        return ok
    }

    suspend fun clearCache(user: UserPrincipal, bookId: Long) {
        bookRow(user, bookId)
        dbQuery {
            ChapterContents.deleteWhere { ChapterContents.bookId eq bookId }
            SourceContents.deleteWhere { SourceContents.bookId eq bookId }
        }
    }

    /**
     * 保存阅读进度。
     * time 为客户端记录进度的时间（离线阅读同步时传入）：比服务器上已有的进度旧则忽略，返回 false。
     */
    /** client：发出这次进度的客户端，多端同步时不推送回它自己（见 [ProgressEvents]） */
    suspend fun saveProgress(user: UserPrincipal, bookId: Long, index: Int, pos: Int, title: String?, time: Long? = null, client: String? = null): Boolean {
        bookRow(user, bookId)
        val now = System.currentTimeMillis()
        // 不带时间：刚刚读到的位置，按服务器时间记录并直接保存（各端在线时都这样存，不受本机时钟快慢影响）。
        // 带时间：之前没能存上、后来补传的进度，比服务器上已有的旧就忽略。哪怕只是几分钟前的也要比较：
        // 例如手机上读完关掉浏览器（进度没来得及存上），接着在其他端读，几分钟后再打开手机时补传的是旧进度，
        // 不能覆盖其他端刚存的。客户端时间不能晚于服务器当前时间（避免手机时间不准导致以后的进度都被忽略）
        val live = time == null
        val t = if (live) now else time.coerceAtMost(now)
        val n = dbQuery {
            Books.update({
                (Books.id eq bookId) and (Books.userId eq user.id) and
                    (if (!live) Books.durChapterTime lessEq t else Op.TRUE)
            }) {
                it[durChapterIndex] = index
                it[durChapterPos] = pos
                it[durChapterTitle] = title
                it[durChapterTime] = t
                it[lastCheckCount] = 0
            }
        }
        if (n > 0) ProgressEvents.publish(user.id, ProgressEvent(bookId, index, pos, title, t, client))
        return n > 0
    }

    data class BookUpdate(
        val name: String? = null,
        val author: String? = null,
        val groupId: Long? = null,
        val inShelf: Boolean? = null,
        val customCoverUrl: String? = null,
        val customIntro: String? = null,
        val canUpdate: Boolean? = null,
        val order: Int? = null,
        val reSegment: Boolean? = null,
        val removeSameTitle: Boolean? = null,
        val useReplaceRule: Boolean? = null,
    )

    suspend fun update(user: UserPrincipal, bookId: Long, u: BookUpdate): BookDto {
        val row = bookRow(user, bookId)
        // 自定义封面只能在这里清空（或原样提交当前值）；设置新封面走 [setCustomCover]，由服务器从书源取网址
        if (!u.customCoverUrl.isNullOrBlank() && u.customCoverUrl != row[Books.customCoverUrl]) {
            throw BadRequestException("请通过换封面从书源选择封面")
        }
        // 正文处理开关写进 readConfig（按 JSON 合并，保留 App 备份里其他的字段）
        val readConfig = if (u.reSegment == null && u.removeSameTitle == null && u.useReplaceRule == null) null else {
            val obj = row[Books.readConfig]?.let { runCatching { com.google.gson.JsonParser.parseString(it).asJsonObject }.getOrNull() }
                ?: com.google.gson.JsonObject()
            u.reSegment?.let { obj.addProperty("reSegment", it) }
            u.removeSameTitle?.let { obj.addProperty("removeSameTitle", it) }
            u.useReplaceRule?.let { obj.addProperty("useReplaceRule", it) }
            obj.toString()
        }
        dbQuery {
            Books.update({ Books.id eq bookId }) {
                u.name?.takeIf { n -> n.isNotBlank() }?.let { v -> it[name] = v.take(255) }
                u.author?.let { v -> it[author] = v.take(255) }
                u.groupId?.let { v -> it[groupId] = v }
                u.inShelf?.let { v ->
                    it[inShelf] = v
                    if (!v) it[removedAt] = System.currentTimeMillis()
                }
                u.customCoverUrl?.let { v -> it[customCoverUrl] = v.ifBlank { null } }
                u.customIntro?.let { v -> it[customIntro] = v.ifBlank { null } }
                u.canUpdate?.let { v -> it[canUpdate] = v }
                u.order?.let { v -> it[order] = v }
                readConfig?.let { v -> it[Books.readConfig] = v }
            }
        }
        return getBook(user, bookId)
    }

    /** 书名（换封面时用来在书源里重新搜索） */
    suspend fun bookName(user: UserPrincipal, bookId: Long): String = bookRow(user, bookId)[Books.name]

    /** 设置自定义封面。[coverUrl] 必须是服务器从书源取到的网址（见 SearchService.sourceCover），不能来自前端 */
    suspend fun setCustomCover(user: UserPrincipal, bookId: Long, coverUrl: String, sourceId: Long): BookDto {
        bookRow(user, bookId)
        val own = ScriptUrls.hasScript(coverUrl) && sourceService.get(user, sourceId).readableBy(user)
        dbQuery {
            Books.update({ (Books.id eq bookId) and (Books.userId eq user.id) }) {
                it[customCoverUrl] = coverUrl
                if (own) it[fromOwnSource] = true
            }
        }
        return getBook(user, bookId)
    }

    /** 书架手动排序：按 [ids] 的顺序写入 order（只修改自己的书） */
    suspend fun saveOrder(user: UserPrincipal, ids: List<Long>) {
        dbQuery {
            ids.forEachIndexed { i, id ->
                Books.update({ (Books.id eq id) and (Books.userId eq user.id) }) { it[order] = i }
            }
        }
    }

    suspend fun delete(user: UserPrincipal, bookId: Long) {
        val row = bookRow(user, bookId)
        if (LocalBookService.isLocal(row[Books.origin])) localBooks.deleteFile(user.id, row[Books.bookUrl])
        dbQuery { deleteRows(listOf(bookId)) }
    }

    /** 删除书籍和它的目录、正文、书签、标注、AI 梗概（在事务中调用；本地书的文件另外删除） */
    private fun deleteRows(ids: List<Long>) {
        Books.deleteWhere { Books.id inList ids }
        Chapters.deleteWhere { Chapters.bookId inList ids }
        ChapterContents.deleteWhere { ChapterContents.bookId inList ids }
        SourceContents.deleteWhere { SourceContents.bookId inList ids }
        Bookmarks.deleteWhere { Bookmarks.bookId inList ids }
        AiSummaries.deleteWhere { AiSummaries.bookId inList ids }
        io.legado.web.db.BookHighlights.deleteWhere { io.legado.web.db.BookHighlights.bookId inList ids }
    }

    /**
     * 换源：用新书源的书替换当前书籍，保留阅读进度。以前在新书源里缓存过的正文继续使用
     */
    suspend fun changeSource(user: UserPrincipal, bookId: Long, req: OpenBookRequest): BookDto =
        // 与更新目录互斥：否则更新目录可能在换源之后把旧书源的目录写回来
        lock(bookId).withLock { changeSourceLocked(user, bookId, req) }

    private suspend fun changeSourceLocked(user: UserPrincipal, bookId: Long, req: OpenBookRequest): BookDto {
        val row = bookRow(user, bookId)
        val old = row.toEngineBook()
        if (LocalBookService.isLocal(old.origin)) throw BadRequestException("本地书籍不能换源")
        val stored = (req.sourceId?.let { runCatching { sourceService.get(user, it) }.getOrNull() }
            ?: sourceService.findByUrl(user, req.origin))
            ?: throw NotFoundException("书源不存在")
        sourceService.requireTrustedUrls(user, stored, req.bookUrl, req.tocUrl, req.coverUrl)
        val newBook = Book(
            bookUrl = req.bookUrl,
            origin = stored.source.bookSourceUrl,
            originName = stored.source.bookSourceName,
            name = req.name.ifBlank { old.name },
            author = req.author.ifBlank { old.author },
            coverUrl = req.coverUrl,
            intro = req.intro,
            kind = req.kind,
            tocUrl = req.tocUrl ?: "",
            variable = req.variable,
        )
        val chapters = runEngine(user.id, 180_000) {
            WebBook.getBookInfoAwait(stored.source, newBook, canReName = false)
            WebBook.getChapterListAwait(stored.source, newBook).getOrThrow()
        }
        val savedTitle = dbQuery {
            Chapters.select(Chapters.title).where { (Chapters.bookId eq bookId) and (Chapters.index eq old.durChapterIndex) }
                .firstOrNull()?.get(Chapters.title)
        }
        val durIndex = io.legado.app.help.book.BookHelp.getDurChapter(
            old.durChapterIndex, ChineseConvert.originalTitle(old.durChapterTitle, savedTitle), chapters, old.totalChapterNum
        )
        newBook.durChapterIndex = durIndex
        newBook.durChapterTitle = chapters.getOrNull(durIndex)?.title
        dbQuery {
            val others = Books.selectAll().where {
                (Books.userId eq user.id) and (Books.bookUrl eq newBook.bookUrl) and (Books.id neq bookId)
            }.toList()
            // 书架上已经有新来源的这本书：不能换成同一本，否则书架上会出现两本
            if (others.any { it[Books.inShelf] }) throw BadRequestException("书架上已经有这个来源的这本书")
            // 同一用户可能已有这个 bookUrl 的临时记录（打开过但没加入书架），先删除；不能删到正在换源的这本
            val tempIds = others.map { it[Books.id].value }
            if (tempIds.isNotEmpty()) {
                deleteRows(tempIds)
            }
            Books.update({ Books.id eq bookId }) {
                writeBook(it, newBook)
                it[fromOwnSource] = stored.readableBy(user) || (row[fromOwnSource] && ScriptUrls.hasScript(row[customCoverUrl]))
                it[durChapterIndex] = durIndex
                it[durChapterTitle] = newBook.durChapterTitle
                it[durChapterPos] = 0
            }
            SourceContentCache.save(bookId, row[Books.bookUrl], row[Books.fromOwnSource])
            ChapterContents.deleteWhere { ChapterContents.bookId eq bookId }
            AiSummaries.deleteWhere { AiSummaries.bookId eq bookId }
            saveChapters(bookId, chapters)
            SourceContentCache.restore(bookId, newBook.bookUrl, stored.readableBy(user))
        }
        return getBook(user, bookId)
    }

    /** 清理不在书架上的书（临时打开的、移出书架的）：最近 [days] 天内没有读过，也不是这期间打开或移出的 */
    suspend fun cleanupTemporary(days: Int = 7) {
        val before = System.currentTimeMillis() - days * 86400_000L
        val removed = dbQuery {
            val rows = Books.select(Books.id, Books.userId, Books.origin, Books.bookUrl)
                .where {
                    (Books.inShelf eq false) and (Books.durChapterTime less before) and
                        (Books.removedAt less before) and (Books.createdAt less before)
                }.toList()
            rows.map { it[Books.id].value }.chunked(500).forEach { deleteRows(it) }
            rows
        }
        removed.filter { LocalBookService.isLocal(it[Books.origin]) }
            .forEach { localBooks.deleteFile(it[Books.userId], it[Books.bookUrl]) }
    }

    /** 获取书籍对应的引擎对象和书源（图片代理解密用） */
    suspend fun engineBook(user: UserPrincipal, bookId: Long): Book = bookRow(user, bookId).toEngineBook()

    // ---------------- 分组 ----------------

    suspend fun groups(user: UserPrincipal): List<GroupDto> = dbQuery {
        BookGroups.selectAll().where { BookGroups.userId eq user.id }
            .orderBy(BookGroups.order to SortOrder.ASC, BookGroups.id to SortOrder.ASC)
            .map { GroupDto(it[BookGroups.id].value, it[BookGroups.name], it[BookGroups.order]) }
    }

    suspend fun saveGroup(user: UserPrincipal, id: Long?, name: String, order: Int): GroupDto {
        if (name.isBlank()) throw BadRequestException("分组名不能为空")
        val gid = dbQuery {
            if (id == null) {
                BookGroups.insertAndGetId {
                    it[userId] = user.id
                    it[BookGroups.name] = name.take(64)
                    it[BookGroups.order] = order
                }.value
            } else {
                val n = BookGroups.update({ (BookGroups.id eq id) and (BookGroups.userId eq user.id) }) {
                    it[BookGroups.name] = name.take(64)
                    it[BookGroups.order] = order
                }
                if (n == 0) throw NotFoundException()
                id
            }
        }
        return GroupDto(gid, name, order)
    }

    suspend fun deleteGroup(user: UserPrincipal, id: Long) {
        dbQuery {
            BookGroups.deleteWhere { (BookGroups.id eq id) and (BookGroups.userId eq user.id) }
            Books.update({ (Books.userId eq user.id) and (Books.groupId eq id) }) { it[groupId] = 0 }
        }
    }
}
