/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.db.util

import anystream.db.isTransaction
import anystream.db.writeQueue
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import org.jooq.*
import org.jooq.impl.UpdatableRecordImpl
import org.reactivestreams.Publisher
import kotlinx.coroutines.reactive.awaitFirst as awaitFirstHere
import kotlinx.coroutines.reactive.awaitFirstOrNull as awaitFirstOrNullHere
import kotlinx.coroutines.reactive.awaitSingle as awaitSingleHere

/** A query blocks the thread that it runs on, so that isn't the one of the caller. */
private suspend fun <T> Publisher<*>.onDatabaseThread(block: suspend () -> T): T {
    val configuration = (this as? Query)?.configuration()
    // The transaction already has a thread.
    if (configuration == null || configuration.isTransaction) return block()
    if (isWrite) return configuration.writeQueue.withTurn(block)
    return withContext(configuration.executorProvider().provide().asCoroutineDispatcher()) { block() }
}

private val Publisher<*>.isWrite: Boolean
    get() = this is RowCountQuery || this is InsertResultStep<*> || this is UpdateResultStep<*> || this is DeleteResultStep<*>

/** All rows, turned into something else by [transform]. */
suspend fun <R : Record, T> ResultQuery<R>.awaitRows(transform: (Result<R>) -> T): T {
    val configuration = configuration()
    if (configuration == null || configuration.isTransaction || !isWrite) return fetchAsync().thenApplyAsync(transform).await()
    return transform(configuration.writeQueue.withTurn { fetch() })
}

suspend fun <T> Publisher<T>.awaitFirst(): T = onDatabaseThread { awaitFirstHere() }

suspend fun <T> Publisher<T>.awaitFirstOrNull(): T? = onDatabaseThread { awaitFirstOrNullHere() }

suspend fun <T> Publisher<T>.awaitSingle(): T = onDatabaseThread { awaitSingleHere() }

suspend inline fun <reified R : UpdatableRecordImpl<R>, reified T> DSLContext.newRecordAsync(
    table: Table<R>,
    source: R,
): T {
    insertInto(table)
        .set(source)
        .awaitFirst()
    return source.intoType()
}

suspend fun <R : Record> DSLContext.fetchCountAsync(
    table: Table<R>,
    vararg condition: Condition,
): Int {
    return selectCount()
        .from(table)
        .where(*condition)
        .awaitSingle()
        .value1()
}

suspend inline fun <reified K, reified V, R : Record> SelectWhereStep<R>.awaitIntoMap(): Map<K, V> {
    return awaitRows { it.intoMap(K::class.java, V::class.java) }
}

suspend inline fun <reified T> ResultQuery<out Record>.awaitInto(): List<T> {
    return awaitRows { it.into(T::class.java) }
}

suspend inline fun <reified T> Publisher<out Record>.awaitFirstOrNullInto(): T? {
    return awaitFirstOrNull()?.intoType()
}

inline fun <reified T> Record.intoType(): T {
    return into(T::class.java) as T
}
