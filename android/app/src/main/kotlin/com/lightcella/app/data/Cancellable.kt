package com.lightcella.app.data

import android.os.CancellationSignal
import android.os.OperationCanceledException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Runs [block], which blocks (a SQLite query), on [dispatcher], and cancels the [CancellationSignal] it is given as
 * soon as the caller is cancelled: while [block] is still running, not once it has returned, which is all a handler on
 * its own job could do.
 */
suspend fun <T> runCancellable(
    dispatcher: CoroutineDispatcher,
    block: (CancellationSignal) -> T,
): T =
    coroutineScope {
        val signal = CancellationSignal()
        val work =
            async(dispatcher) {
                try {
                    block(signal)
                } catch (e: OperationCanceledException) {
                    throw CancellationException("Cancelled by its caller", e)
                }
            }
        try {
            work.await()
        } catch (e: CancellationException) {
            signal.cancel()
            throw e
        }
    }
