package io.legado.web.routes

import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.legado.app.help.engine.Engine
import io.legado.app.help.source.SourceVerificationHelp
import io.legado.web.db.Users
import io.legado.web.db.dbQuery
import io.legado.web.module
import io.legado.web.security.NetworkGuard
import io.legado.web.service.ProgressEvents
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import java.nio.file.Files

internal fun testOpenApi(block: suspend ApplicationTestBuilder.() -> Unit) {
    val dir = Files.createTempDirectory("legado-openapi").toFile()
    val store = Engine.store
    val cache = Engine.cacheDir
    val secret = Engine.secret
    val userAgent = Engine.userAgent
    val threadCount = Engine.threadCount
    val webView = Engine.webViewProvider
    val cookieSaver = Engine.webCookieSaver
    val verification = SourceVerificationHelp.handler
    val loadSync = ProgressEvents.loadUserEnabled
    try {
        testApplication {
            environment { config = MapApplicationConfig("legado.dataDir" to dir.path) }
            application { module() }
            startApplication()
            block()
        }
    } finally {
        // module() 安装的进程级处理器不能带入其他书源测试。
        NetworkGuard.resetForTests()
        Engine.store = store
        Engine.cacheDir = cache
        Engine.secret = secret
        Engine.userAgent = userAgent
        Engine.threadCount = threadCount
        Engine.webViewProvider = webView
        Engine.webCookieSaver = cookieSaver
        SourceVerificationHelp.handler = verification
        ProgressEvents.loadUserEnabled = loadSync
        dir.deleteRecursively()
    }
}

internal suspend fun addOpenApiUser(name: String) = dbQuery {
    Users.insertAndGetId { it[username] = name; it[passwordHash] = "unused"; it[createdAt] = 0 }.value
}
