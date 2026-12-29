/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.db

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jooq.Configuration
import org.jooq.DSLContext
import org.jooq.ExecutorProvider
import java.util.concurrent.Executor
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal const val WRITE_QUEUE = "anystream.write-queue"
private const val IS_TRANSACTION = "anystream.is-transaction"

/**
 * Runs [block] in a transaction, or in a part of the current one that can fail by itself. It has to use the
 * configuration that it gets for everything, other queries can't see its changes.
 *
 * SQLite only lets one write at a time. The others suspend until it's their turn, and the transaction stays on a thread
 * that nothing else uses, so that it can always go on. Once started it ends, also when the caller is canceled.
 */
suspend fun <T> DSLContext.transactionCoroutine(block: suspend (Configuration) -> T): T {
    val configuration = configuration()
    val queue = configuration.writeQueue
    if (configuration.isTransaction) return runTransaction(queue, block)
    return queue.withTurn { runTransaction(queue, block) }
}

private fun <T> DSLContext.runTransaction(
    queue: WriteQueue,
    block: suspend (Configuration) -> T,
): T =
    configuration().derive(ExecutorProvider { Executor(Runnable::run) }).dsl().transactionResult { transaction ->
        transaction.data(IS_TRANSACTION, true)
        runBlocking(WriteTurn(queue)) { block(transaction) }
    }

internal val Configuration.isTransaction: Boolean get() = data(IS_TRANSACTION) == true

internal val Configuration.writeQueue: WriteQueue get() = data().computeIfAbsent(WRITE_QUEUE) { WriteQueue(Dispatchers.IO) } as WriteQueue

/** Those who want to write wait here, where they need neither a thread nor a connection. */
internal class WriteQueue(
    private val dispatcher: CoroutineDispatcher,
) {
    private val mutex = Mutex()

    /** Runs [block] to its end on the thread for writes, which is free by then. */
    suspend fun <T> withTurn(block: suspend () -> T): T {
        check(currentCoroutineContext()[WriteTurn]?.queue !== this) {
            "This would wait for its own transaction, whose configuration has to be used instead"
        }
        return mutex.withLock {
            // The caller always learns the result: only a change of the thread checks whether it was canceled.
            withContext(NonCancellable) {
                withContext(dispatcher) { block() }
            }
        }
    }
}

private class WriteTurn(
    val queue: WriteQueue,
) : AbstractCoroutineContextElement(WriteTurn) {
    companion object : CoroutineContext.Key<WriteTurn>
}
