package io.legado.app.help.engine

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * 执行书源脚本的线程。脚本里的网络请求会占着线程同步等待结果，
 * 所以不与 [Dispatchers.IO]（数据库等）和 [ScriptRequests] 共用线程：
 * 共用时大量脚本同时等待会占满线程，它们等待的操作反而没有线程可用，全部卡死
 */
val ScriptEngineDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(64, "script")

/** 脚本并发请求（ajaxAll 等）使用的线程 */
val ScriptRequests: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(64, "script-requests")
