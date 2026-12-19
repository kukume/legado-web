package io.legado.app.utils

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 执行并忽略任何异常，用于关闭资源、尽力而为的通知等不关心结果的操作。
 * 行为与不使用返回值的 runCatching 相同（包括协程的取消异常也会被忽略）。
 */
inline fun ignoreErrors(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
    }
}

/**
 * 协程中使用的 runCatching：当前协程被取消时照常抛出取消异常，不当作普通失败处理。
 * 只看当前协程是否已取消：[block] 里的 withTimeout 超时也是取消异常，但协程本身没有取消，仍作为失败返回。
 */
suspend inline fun <T> runCatchingCancellable(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: Throwable) {
        currentCoroutineContext().ensureActive()
        Result.failure(e)
    }
