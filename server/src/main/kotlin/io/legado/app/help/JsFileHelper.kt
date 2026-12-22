package io.legado.app.help

import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.engine.Engine
import io.legado.app.help.engine.EngineContext
import io.legado.app.utils.MD5Utils
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * 书源 js 文件操作的服务端实现。
 * 每个用户有独立的沙箱目录，所有路径都是相对该目录的。
 */
object JsFileHelper {

    const val TEMP_FOLDER_NAME = "ArchiveTemp"

    /** 一次下载或解压最多写入的大小 */
    private const val MAX_WRITE_BYTES = 256L * 1024 * 1024

    /** 每个用户的缓存目录总大小，超过时删除最旧的文件 */
    private const val MAX_USER_BYTES = 1024L * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 10_000

    /** 刚写入的文件可能正在使用，清理时保留 */
    private const val KEEP_RECENT_MS = 10 * 60_000L

    /** 当前用户的 js 缓存根目录 */
    val cacheRoot: File
        get() = File(Engine.cacheDir, "js/${EngineContext.currentUserId}").apply { mkdirs() }

    fun resolve(path: String): File {
        val root = cacheRoot.canonicalFile
        val file = File(root, path.trimStart('/', '\\')).canonicalFile
        // 必须是 root 本身或 root 下的文件；用分隔符判断，避免 js/12 匹配到 js/123（跨用户目录）
        if (file.path != root.path && !file.path.startsWith(root.path + File.separator)) {
            throw SecurityException("非法路径")
        }
        return file
    }

    fun relative(file: File): String {
        return file.canonicalPath.substring(cacheRoot.canonicalPath.length)
            .replace('\\', '/')
    }

    private val suffixRegex = Regex("\\.([a-zA-Z0-9]{1,5})(?:[?#,].*)?$")

    fun getSuffix(url: String, default: String = "ext"): String {
        val path = url.substringBefore("?").substringBefore(",{")
        return suffixRegex.find(path.substringAfterLast('/'))?.groupValues?.get(1) ?: default
    }

    /** 返回这次可以写入的字节数；缓存目录快满时先删除最旧的文件 */
    internal fun makeRoom(maxWrite: Long = MAX_WRITE_BYTES, maxTotal: Long = MAX_USER_BYTES): Long {
        val root = cacheRoot
        fun sizeOf(f: File) = f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        var used = sizeOf(root)
        if (maxTotal - used < maxWrite) {
            val temp = File(root, TEMP_FOLDER_NAME)
            val before = System.currentTimeMillis() - KEEP_RECENT_MS
            (root.listFiles().orEmpty().filter { it != temp } + temp.listFiles().orEmpty())
                .map { f -> f to f.walkTopDown().maxOf { it.lastModified() } }
                .filter { it.second < before }
                .sortedBy { it.second }
                .forEach { (f, _) ->
                    if (maxTotal - used >= maxWrite) return@forEach
                    val size = sizeOf(f)
                    if (f.deleteRecursively()) used -= size
                }
        }
        val room = minOf(maxWrite, maxTotal - used)
        if (room <= 0) throw NoStackTraceException("书源缓存空间已满，请稍后再试")
        return room
    }

    /** 写入文件，超过 [limit] 时报错。返回写入的字节数 */
    private fun copy(input: InputStream, file: File, limit: Long): Long {
        var total = 0L
        file.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) throw NoStackTraceException("文件过大，书源缓存空间不足")
                out.write(buf, 0, n)
            }
        }
        return total
    }

    /** 保存下载的文件，失败时不留下半个文件 */
    fun save(input: InputStream, file: File, limit: Long = makeRoom()) {
        file.parentFile?.mkdirs()
        try {
            copy(input, file, limit)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    /**
     * 解压 zip 到临时目录，返回目录
     */
    fun unzip(zipFile: File, limit: Long? = null): File {
        // 标记为刚用过，避免腾空间时把它删掉
        zipFile.setLastModified(System.currentTimeMillis())
        val dest = resolve("$TEMP_FOLDER_NAME/${MD5Utils.md5Encode16(zipFile.name)}")
        dest.deleteRecursively()
        dest.mkdirs()
        val destPath = dest.canonicalPath
        var left = limit ?: makeRoom()
        var entries = 0
        try {
            ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (++entries > MAX_ZIP_ENTRIES) throw NoStackTraceException("压缩包里的文件过多（最多 $MAX_ZIP_ENTRIES 个）")
                    val out = File(dest, entry.name).canonicalFile
                    if (out.path != destPath && !out.path.startsWith(destPath + File.separator)) continue // zip slip
                    if (entry.isDirectory) {
                        out.mkdirs()
                    } else {
                        out.parentFile?.mkdirs()
                        left -= copy(zis, out, left)
                    }
                }
            }
        } catch (e: Throwable) {
            dest.deleteRecursively()
            throw e
        }
        return dest
    }
}
