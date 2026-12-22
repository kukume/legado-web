package io.legado.app

import io.legado.app.data.entities.BaseSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.JsExtensions
import io.legado.app.help.JsFileHelper
import io.legado.app.help.engine.Engine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 书源脚本下载、解压文件的大小限制 */
class JsFileLimitTest {

    private val oldDir = Engine.cacheDir
    private val dir = Files.createTempDirectory("jsfile").toFile().also { Engine.cacheDir = it }
    private val js = object : JsExtensions {
        override fun getSource(): BaseSource? = null
        override fun getTag(): String? = null
    }

    @AfterTest
    fun clean() {
        Engine.cacheDir = oldDir
        dir.deleteRecursively()
    }

    private fun zip(out: OutputStream, vararg files: Pair<String, Int>) = ZipOutputStream(out).use { z ->
        files.forEach { (name, size) -> z.putNextEntry(ZipEntry(name)); z.write(ByteArray(size) { 'a'.code.toByte() }); z.closeEntry() }
    }

    private fun zipFile(vararg files: Pair<String, Int>) =
        JsFileHelper.resolve("t.zip").also { zip(it.outputStream(), *files) }

    @Test
    fun unzipStopsAtTheLimitAcrossFiles() {
        val f = zipFile("a.txt" to 600, "b/c.txt" to 600)
        val ok = JsFileHelper.unzip(f, 1200)
        assertEquals(600, File(ok, "b/c.txt").length())
        assertFailsWith<NoStackTraceException> { JsFileHelper.unzip(f, 1199) }
        assertFalse(ok.exists(), "失败后不留下解压了一半的文件")
        assertTrue(f.exists())
    }

    @Test
    fun saveRemovesPartialFile() {
        val f = JsFileHelper.resolve("x.bin")
        assertFailsWith<NoStackTraceException> { JsFileHelper.save(ByteArray(11).inputStream(), f, 10) }
        assertFalse(f.exists())
        JsFileHelper.save(ByteArray(10).inputStream(), f, 10)
        assertEquals(10, f.length())
    }

    @Test
    fun oldestFilesMakeRoom() {
        val now = System.currentTimeMillis()
        fun file(name: String, ageHours: Int) = JsFileHelper.resolve(name).apply {
            parentFile.mkdirs(); writeBytes(ByteArray(100)); setLastModified(now - ageHours * 3_600_000L)
        }
        val oldest = file("oldest", 3)
        val older = file("older", 2)
        val recent = file("recent", 0)
        assertEquals(50, JsFileHelper.makeRoom(50, 350))
        assertTrue(oldest.exists(), "空间足够时不清理")
        assertEquals(100, JsFileHelper.makeRoom(100, 300))
        assertFalse(oldest.exists())
        assertTrue(older.exists())
        assertFailsWith<NoStackTraceException> { JsFileHelper.makeRoom(100, 100) }
        assertTrue(recent.exists(), "刚写入的文件不清理")
    }

    @Test
    fun zipContentReadsEveryEntryAndRejectsBombs() {
        fun hex(vararg files: Pair<String, Int>) =
            ByteArrayOutputStream().also { zip(it, *files) }.toByteArray().joinToString("") { "%02x".format(it) }
        val h = hex("1" to 1, "2" to 2, "3" to 3)
        listOf("1", "2", "3").forEach { assertEquals(it.toInt(), js.getZipByteArrayContent(h, it)?.size) }
        assertEquals(null, js.getZipByteArrayContent(h, "4"))
        assertFailsWith<NoStackTraceException> { js.getZipByteArrayContent(hex("big" to 33 * 1024 * 1024), "big") }
    }
}
