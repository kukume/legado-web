package io.legado.web.service

import io.legado.web.config.DbSettings
import io.legado.web.db.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserDataServiceTest {

    private val dir = Files.createTempDirectory("userdata").toFile()

    private fun service() = UserDataService(dir, DbEngineStore(), ReplaceRuleService())

    @Test
    fun everyUserTableIsCovered() {
        val covered = service().userTables.map { it.first }.toSet()
        val missing = allTables.filter { t -> t !in covered && t.columns.any { it.name == "user_id" || it.name == "owner_id" } }
        // 邀请码的使用记录留给管理员看
        assertEquals(listOf(InviteUsages), missing)
    }

    @Test
    fun purgesOnlyDeletedUsers() = runBlocking {
        DatabaseFactory.init(DbSettings("sqlite", "jdbc:sqlite:" + File(dir, "t.db").path, "", "", 1))
        suspend fun addUser(n: String) = dbQuery { Users.insertAndGetId { it[username] = n; it[passwordHash] = "x"; it[createdAt] = 0 }.value }
        suspend fun addBook(uid: Long) = dbQuery {
            val id = Books.insertAndGetId { it[userId] = uid; it[bookUrl] = "u"; it[origin] = "o"; it[name] = "n"; it[createdAt] = 0 }.value
            Chapters.insert { it[bookId] = id; it[index] = 0; it[url] = "c"; it[title] = "t" }
            ChapterContents.insert { it[bookId] = id; it[index] = 0; it[chapterUrl] = "c"; it[content] = "x"; it[updatedAt] = 0 }
            Cookies.insert { it[userId] = uid; it[domain] = "d"; it[cookie] = "c" }
        }
        val keep = addUser("keep")
        val gone = 99L
        listOf(keep, gone, 0L).forEach { uid ->
            addBook(uid)
            File(dir, "local_books/$uid").mkdirs()
            File(dir, "local_books/$uid/a.txt").writeText("x")
        }
        val s = service()
        assertFailsWith<IllegalStateException> { s.purge(keep) }
        s.purgeDeleted()
        dbQuery {
            assertEquals(setOf(keep, 0L), Books.selectAll().map { it[Books.userId] }.toSet())
            assertEquals(2, Chapters.selectAll().count())
            assertEquals(2, ChapterContents.selectAll().count())
            assertEquals(setOf(keep, 0L), Cookies.selectAll().map { it[Cookies.userId] }.toSet())
        }
        assertFalse(File(dir, "local_books/$gone").exists())
        assertTrue(File(dir, "local_books/$keep/a.txt").exists())
        assertTrue(File(dir, "local_books/0/a.txt").exists())
    }
}
