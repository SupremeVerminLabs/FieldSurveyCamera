package com.fieldsurvey.app.ui

/** Like runCatching, but never swallows coroutine cancellation (leaving a screen cancels its jobs; swallowing that lets them run on). */
inline fun <T> runCatchingCancellable(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: java.util.concurrent.CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
