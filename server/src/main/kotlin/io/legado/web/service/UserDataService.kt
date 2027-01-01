package io.legado.web.service

import io.legado.web.db.AiSummaries
import io.legado.web.db.AiUsage
import io.legado.web.db.ApiKeys
import io.legado.web.db.BookGroups
import io.legado.web.db.BookHighlights
import io.legado.web.db.BookSources
import io.legado.web.db.Bookmarks
import io.legado.web.db.Books
import io.legado.web.db.ChapterContents
import io.legado.web.db.Chapters
import io.legado.web.db.Cookies
import io.legado.web.db.DbEngineStore
import io.legado.web.db.DictRules
import io.legado.web.db.EngineCaches
import io.legado.web.db.ReadingStats
import io.legado.web.db.ReplaceRules
import io.legado.web.db.SourceContents
import io.legado.web.db.SourceSubscriptions
import io.legado.web.db.TtsEngines
import io.legado.web.db.TxtTocRules
import io.legado.web.db.UserFonts
import io.legado.web.db.UserPrefs
import io.legado.web.db.UserSourcePrefs
import io.legado.web.db.Users
import io.legado.web.db.dbQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.slf4j.LoggerFactory
import java.io.File

/** 删除用户后清理其全部数据：书架、缓存的正文、书源、规则、Cookie、登录信息，以及上传的书籍、字体等文件 */
class UserDataService(
    private val dataDir: File,
    private val engineStore: DbEngineStore,
    private val replaceRules: ReplaceRuleService,
) {
    private val log = LoggerFactory.getLogger(UserDataService::class.java)

    /** 按用户保存数据的表和其中的用户 id 列。新增这类表时要加到这里（UserDataServiceTest 会检查） */
    internal val userTables: List<Pair<Table, Column<Long>>> = listOf(
        Books to Books.userId,
        BookGroups to BookGroups.userId,
        Bookmarks to Bookmarks.userId,
        BookHighlights to BookHighlights.userId,
        ReadingStats to ReadingStats.userId,
        BookSources to BookSources.ownerId,
        SourceSubscriptions to SourceSubscriptions.ownerId,
        UserSourcePrefs to UserSourcePrefs.userId,
        ReplaceRules to ReplaceRules.userId,
        DictRules to DictRules.userId,
        TxtTocRules to TxtTocRules.userId,
        TtsEngines to TtsEngines.userId,
        UserFonts to UserFonts.userId,
        UserPrefs to UserPrefs.userId,
        ApiKeys to ApiKeys.userId,
        AiUsage to AiUsage.userId,
        EngineCaches to EngineCaches.userId,
        Cookies to Cookies.userId,
    )

    /** 按用户 id 建子目录的目录 */
    private val userDirs = listOf("local_books", "fonts", "cache/js", "cache/acache").map { File(dataDir, it) }

    /** 清理一个用户的数据。只能在账号已经删除后调用 */
    suspend fun purge(userId: Long) {
        dbQuery {
            check(Users.select(Users.id).where { Users.id eq userId }.empty()) { "用户 $userId 还存在" }
            val books = Books.select(Books.id).where { Books.userId eq userId }.map { it[Books.id].value }
            books.chunked(500).forEach { ids ->
                Chapters.deleteWhere { Chapters.bookId inList ids }
                ChapterContents.deleteWhere { ChapterContents.bookId inList ids }
                SourceContents.deleteWhere { SourceContents.bookId inList ids }
                AiSummaries.deleteWhere { AiSummaries.bookId inList ids }
            }
            val sources = BookSources.select(BookSources.id).where { BookSources.ownerId eq userId }.map { it[BookSources.id].value }
            sources.chunked(500).forEach { ids -> UserSourcePrefs.deleteWhere { UserSourcePrefs.sourceId inList ids } }
            userTables.forEach { (table, column) -> table.deleteWhere { column eq userId } }
        }
        engineStore.evictUser(userId)
        replaceRules.evict(userId)
        withContext(Dispatchers.IO) {
            userDirs.map { File(it, userId.toString()) }.filter { it.exists() }.forEach {
                if (!it.deleteRecursively()) log.warn("没能删除 {}", it)
            }
        }
        log.info("已清理用户 {} 的数据", userId)
    }

    /** 清理账号已经不存在的用户留下的数据：以前删除用户时没有清理的，以及删除时还在运行的任务又写入的 */
    suspend fun purgeDeleted() {
        val users = dbQuery { Users.select(Users.id).map { it[Users.id].value }.toSet() }
        if (users.isEmpty()) return
        val owners = dbQuery { userTables.flatMap { (table, column) -> table.select(column).withDistinct().map { it[column] } } }
        val dirs = withContext(Dispatchers.IO) { userDirs.flatMap { it.list().orEmpty().toList() }.mapNotNull { it.toLongOrNull() } }
        // 0 是没有登录用户的公共数据
        (owners + dirs).toSet().filter { it > 0 && it !in users }.forEach { purge(it) }
    }
}
