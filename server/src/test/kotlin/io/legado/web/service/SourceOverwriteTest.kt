package io.legado.web.service

import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.web.auth.ConflictException
import io.legado.web.auth.UserPrincipal
import io.legado.web.config.DbSettings
import io.legado.web.db.*
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SourceOverwriteTest {

    @Test
    fun sameAddressNeedsConfirmation() = runBlocking {
        val dir = Files.createTempDirectory("sources").toFile()
        DatabaseFactory.init(DbSettings("sqlite", "jdbc:sqlite:" + File(dir, "t.db").path, "", "", 1))
        val service = SettingService().let { SourceService(it, UserService(it)) }
        val user = UserPrincipal(1, "u", "admin")
        fun source(url: String, name: String) = BookSource(bookSourceUrl = url, bookSourceName = name)
        suspend fun names() = dbQuery { BookSources.selectAll().map { it[BookSources.name] }.sorted() }

        val a = service.save(user, null, source("https://a.test", "甲"), null)
        val b = service.save(user, null, source("https://b.test", "乙"), null)
        assertEquals("已有相同地址的书源「甲」", assertFailsWith<ConflictException> { service.save(user, null, source("https://a.test", "新"), null) }.message)
        assertFailsWith<ConflictException> { service.save(user, b, source("https://a.test", "乙改"), null) }
        assertEquals(listOf("乙", "甲"), names())
        // 地址没变的保存不受影响
        assertEquals(a, service.save(user, a, source("https://a.test", "甲改"), null))
        // 确认后由正在编辑的书源取代
        assertEquals(b, service.save(user, b, source("https://a.test", "乙改"), null, overwrite = true))
        assertEquals(listOf("乙改"), names())
        assertEquals(b, service.save(user, null, source("https://a.test", "新"), null, overwrite = true))
        assertEquals(listOf("新"), names())
    }

    @Test
    fun replacedChapterCount() {
        fun chapters(vararg urls: String) = urls.map { BookChapter(url = it, title = it) }
        assertEquals(1, replacedChapters(listOf("1", "2", "3"), chapters("1", "2", "3x")))
        assertEquals(0, replacedChapters(listOf("1", "2"), chapters("1", "2")))
        assertEquals(0, replacedChapters(listOf("1"), chapters("1", "2")))
        assertEquals(0, replacedChapters(listOf("1", "2"), chapters("1?t=2", "2?t=2")))
    }
}
