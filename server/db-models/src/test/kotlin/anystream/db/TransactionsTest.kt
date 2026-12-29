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

import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitInto
import com.zaxxer.hikari.HikariDataSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.future.await
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.table
import org.jooq.impl.DataSourceConnectionProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

/** More than the server has threads for coroutines, also when all of them only do blocking work. */
private const val MANY = 100

private suspend fun DSLContext.add(amount: Int = 1) = query("UPDATE counter SET value = value + $amount").awaitFirstOrNull()

private val VALUE = field("value", Int::class.java)

private fun DSLContext.addAndReturn() = update(table("counter")).set(VALUE, VALUE.plus(1)).returningResult(VALUE)

private suspend fun DSLContext.count(): Int = resultQuery("SELECT value FROM counter").awaitFirstOrNull()!!.get(0, Int::class.java)

private val DSLContext.usedConnections: Int
    get() {
        val connections = configuration().connectionProvider() as DataSourceConnectionProvider
        return (connections.dataSource() as HikariDataSource).hikariPoolMXBean.activeConnections
    }

class TransactionsTest :
    FunSpec({
        val db by bindPooledTestDatabase()

        beforeTest {
            db.execute("CREATE TABLE counter (value INTEGER NOT NULL)")
            db.execute("INSERT INTO counter VALUES (0)")
        }

        test("many transactions at once don't take the threads of each other") {
            val count = 4 * Runtime.getRuntime().availableProcessors()
            withTimeout(20.seconds) {
                withContext(Dispatchers.Default) {
                    List(count) {
                        async {
                            db.transactionCoroutine { configuration ->
                                val tx = configuration.dsl()
                                tx.add()
                                tx.count()
                            }
                        }
                    }.awaitAll().sorted() shouldBe (1..count).toList()
                }
            }
        }

        test("a transaction goes on while everything else waits") {
            val hasStarted = CompletableDeferred<Unit>()
            val canGoOn = CompletableDeferred<Unit>()
            val hasEnded = CountDownLatch(1)
            val transaction = async(Dispatchers.Default) {
                db.transactionCoroutine { configuration ->
                    val tx = configuration.dsl()
                    tx.add()
                    hasStarted.complete(Unit)
                    canGoOn.await()
                    tx.query("UPDATE counter SET value = value + 1").executeAsync().await()
                    tx.count().also { hasEnded.countDown() }
                }
            }
            hasStarted.await()
            val writes = List(MANY) { db.query("UPDATE counter SET value = value + 1").executeAsync() }
            val others = listOf(Dispatchers.Default, Dispatchers.IO).flatMap { dispatcher ->
                List(MANY) { launch(dispatcher) { hasEnded.await() } }
            }
            canGoOn.complete(Unit)
            // This has one of the threads that the transaction must not need.
            hasEnded.await(20, TimeUnit.SECONDS).also { hasEnded.countDown() } shouldBe true
            transaction.await() shouldBe 2
            writes.forEach { it.await() }
            others.joinAll()
            db.count() shouldBe MANY + 2
        }

        test("who waits to write needs no connection and others can read") {
            withTimeout(20.seconds) {
                withContext(Dispatchers.Default) {
                    val hasStarted = CompletableDeferred<Unit>()
                    val canEnd = CompletableDeferred<Unit>()
                    val transaction = launch {
                        db.transactionCoroutine { configuration ->
                            configuration.dsl().add()
                            hasStarted.complete(Unit)
                            canEnd.await()
                        }
                    }
                    hasStarted.await()
                    val writes = listOf(
                        async(start = CoroutineStart.UNDISPATCHED) { db.add() },
                        async(start = CoroutineStart.UNDISPATCHED) { db.transactionCoroutine { it.dsl().add() } },
                        async(start = CoroutineStart.UNDISPATCHED) { db.addAndReturn().awaitFirstOrNull() },
                        async(start = CoroutineStart.UNDISPATCHED) { db.addAndReturn().awaitInto<Int>() },
                    )
                    db.usedConnections shouldBe 1
                    List(MANY) { async { db.count() } }.awaitAll().distinct() shouldBe listOf(0)
                    withClue("the writes still wait") { db.usedConnections shouldBe 1 }
                    canEnd.complete(Unit)
                    transaction.join()
                    writes.awaitAll()
                    db.count() shouldBe 5
                }
            }
        }

        test("a transaction that has started ends when its caller is canceled, others don't start") {
            val hasStarted = CompletableDeferred<Unit>()
            val canEnd = CompletableDeferred<Unit>()
            var result: Int? = null
            coroutineScope {
                val running = launch(Dispatchers.Default) {
                    result = db.transactionCoroutine { configuration ->
                        val tx = configuration.dsl()
                        tx.add()
                        hasStarted.complete(Unit)
                        canEnd.await()
                        tx.add()
                        tx.count()
                    }
                }
                hasStarted.await()
                val waiting = List(2) {
                    launch(start = CoroutineStart.UNDISPATCHED) { db.transactionCoroutine { it.dsl().add(amount = 10) } }
                }
                withTimeout(5.seconds) { waiting.forEach { it.cancelAndJoin() } }
                running.cancel()
                canEnd.complete(Unit)
                running.join()
            }
            result shouldBe 2
            db.count() shouldBe 2
            db.usedConnections shouldBe 0
            db.transactionCoroutine { it.dsl().add() }
            db.count() shouldBe 3
        }

        test("a failed transaction changes nothing, and a failed part of one only undoes itself") {
            shouldThrow<IllegalArgumentException> {
                db.transactionCoroutine { configuration ->
                    configuration.dsl().add()
                    throw IllegalArgumentException()
                }
            }
            db.count() shouldBe 0
            db.usedConnections shouldBe 0
            db.transactionCoroutine { configuration ->
                val tx = configuration.dsl()
                tx.add()
                shouldThrow<IllegalArgumentException> {
                    tx.transactionCoroutine { part ->
                        part.dsl().add(amount = 10)
                        throw IllegalArgumentException()
                    }
                }
                tx.transactionCoroutine { it.dsl().add(amount = 100) }
            }
            db.count() shouldBe 101
        }

        test("writes don't wait for slow reads") {
            val canEnd = CountDownLatch(1)
            val reads = db.configuration().executorProvider().provide()
            repeat(MANY) { reads.execute { canEnd.await() } }
            try {
                withTimeout(20.seconds) {
                    db.add()
                    db.addAndReturn().awaitFirstOrNull()
                    db.addAndReturn().awaitInto<Int>() shouldBe listOf(3)
                    db.transactionCoroutine { it.dsl().add() }
                }
            } finally {
                canEnd.countDown()
            }
            db.count() shouldBe 4
        }

        test("a transaction can't wait for itself") {
            db.transactionCoroutine { configuration ->
                configuration.dsl().add()
                shouldThrow<IllegalStateException> { db.add() }
                shouldThrow<IllegalStateException> { db.transactionCoroutine { it.dsl().add() } }
            }
            db.count() shouldBe 1
        }
    })
