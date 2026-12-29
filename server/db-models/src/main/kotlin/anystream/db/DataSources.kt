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

import anystream.db.converter.JooqConverterProvider
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.asExecutor
import org.jooq.DSLContext
import org.jooq.ExecuteListener
import org.jooq.ExecutorProvider
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.impl.DefaultConfiguration
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

/**
 * Pooled SQLite connections, each configured the same way. Keeping a connection
 * open avoids reopening the file per transaction and the WAL checkpoint SQLite
 * runs whenever its last connection closes.
 */
fun createDataSource(databaseUrl: String): DataSource {
    val sqlite = SQLiteDataSource(
        SQLiteConfig().apply {
            enforceForeignKeys(true)
            setJournalMode(SQLiteConfig.JournalMode.WAL)
            setSynchronous(SQLiteConfig.SynchronousMode.NORMAL)
            setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE)
            setBusyTimeout(BUSY_TIMEOUT_MS)
        },
    ).apply { url = databaseUrl }
    return HikariDataSource(
        HikariConfig().apply {
            dataSource = sqlite
            poolName = "anystream-db"
            maximumPoolSize = MAX_CONNECTIONS
            minimumIdle = 1
        },
    )
}

/**
 * Queries and transactions have threads of their own, so that they go on whatever else the server does.
 *
 * @param queries leaves a connection for the current transaction.
 */
fun createDatabase(
    dataSource: DataSource,
    vararg listeners: ExecuteListener,
    queries: CoroutineDispatcher = databaseThreads("database-query", MAX_CONNECTIONS - 1),
    transactions: CoroutineDispatcher = databaseThreads("database-transaction", 1),
): DSLContext {
    val executor = queries.asExecutor()
    val configuration = DefaultConfiguration().apply {
        setDataSource(dataSource)
        setSQLDialect(SQLDialect.SQLITE)
        set(JooqConverterProvider())
        set(ExecutorProvider { executor })
        setExecuteListener(*listeners)
        data(WRITE_QUEUE, WriteQueue(transactions))
    }
    return DSL.using(configuration)
}

/** They end after a while without work. */
private fun databaseThreads(
    name: String,
    count: Int,
): CoroutineDispatcher {
    val number = AtomicInteger()
    return ThreadPoolExecutor(count, count, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { work ->
        Thread(work, "$name-${number.incrementAndGet()}").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()
}

private const val BUSY_TIMEOUT_MS = 30_000
private const val MAX_CONNECTIONS = 16
