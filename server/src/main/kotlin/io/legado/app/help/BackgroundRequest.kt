package io.legado.app.help

import kotlin.coroutines.CoroutineContext

/**
 * 标记后台请求（预加载、离线缓存、更新书架等）：书源设置了并发率时，
 * 后台请求给读者正在等的请求（当前章节、段评等）让路，见 [ConcurrentRateLimiter]
 */
object BackgroundRequest : CoroutineContext.Element, CoroutineContext.Key<BackgroundRequest> {
    override val key: CoroutineContext.Key<*> get() = this
}
