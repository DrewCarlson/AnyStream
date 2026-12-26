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
import anystream.models.AuthSource
import anystream.models.User
import anystream.models.UserId
import anystream.util.ObjectId
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.core.spec.Spec
import io.kotest.matchers.booleans.shouldBeTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import org.jooq.DSLContext
import org.jooq.ExecutorProvider
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.jooq.impl.DefaultConfiguration
import org.jooq.tools.jdbc.SingleConnectionDataSource
import org.sqlite.SQLiteConfig
import org.sqlite.javax.SQLiteConnectionPoolDataSource
import java.nio.file.FileSystem
import java.nio.file.Path
import java.sql.Connection
import javax.sql.DataSource
import kotlin.io.path.createTempDirectory
import kotlin.properties.ReadOnlyProperty
import kotlin.time.Clock

fun Spec.bindFileSystem() = bindForTest({ Jimfs.newFileSystem(Configuration.unix()) }, FileSystem::close)

/**
 * Bind the creation of a resource to the `beforeTest` and cleanup in `afterTest`.
 *
 * ```kotlin
 * class MyTest : FunSpec({
 *
 *   val myResource by bindForTest({ MyResource() }, { it.dispose() })
 *
 *   test("my test") {
 *      resource.doSomething()
 *   }
 * })
 * ```
 *
 * @param create The factory method to create the resource.
 * @param cleanup An optional cleanup method when discarding the resource.
 */
fun <T : Any> Spec.bindForTest(
    create: () -> T,
    cleanup: (T) -> Unit = {},
): ReadOnlyProperty<Nothing?, T> {
    var value: T? = null
    beforeTest { value = create() }
    afterTest {
        value?.run(cleanup)
        value = null
    }

    return ReadOnlyProperty { _, _ ->
        checkNotNull(value) { "Value used outside of test case" }
    }
}

fun Spec.bindTestDatabase(): ReadOnlyProperty<Nothing?, DSLContext> {
    lateinit var connection: Connection
    return bindForTest(
        create = {
            val (con, db) = createTestDatabase()
            connection = con
            db
        },
        cleanup = { connection.close() },
    )
}

/** With several connections like the real one, for code that saves something at the same time. */
fun Spec.bindPooledTestDatabase(): ReadOnlyProperty<Nothing?, DSLContext> {
    lateinit var directory: Path
    lateinit var dataSource: DataSource
    return bindForTest(
        create = {
            directory = createTempDirectory("anystream-db")
            dataSource = createDataSource("jdbc:sqlite:${directory.resolve("test.db")}")
            runMigrations(dataSource).shouldBeTrue()
            createTestContext(dataSource)
        },
        cleanup = {
            (dataSource as AutoCloseable).close()
            directory.toFile().deleteRecursively()
        },
    )
}

/**
 * Create an in-memory database and run app migrations.
 */
fun createTestDatabase(): Pair<Connection, DSLContext> {
    val connection = SQLiteConnectionPoolDataSource()
        .apply {
            url = "jdbc:sqlite::memory:"
            config = SQLiteConfig().apply {
                enforceForeignKeys(true)
            }
        }.connection
    val dataSource = SingleConnectionDataSource(connection)
    runMigrations(dataSource).shouldBeTrue()
    return connection to createTestContext(dataSource)
}

private fun createTestContext(dataSource: DataSource): DSLContext =
    DSL.using(
        DefaultConfiguration().apply {
            setDataSource(dataSource)
            setSQLDialect(SQLDialect.SQLITE)
            set(JooqConverterProvider())
            set(ExecutorProvider { Dispatchers.IO.asExecutor() })
        },
    )

fun createUserObject(index: Int = 0): User {
    return User(
        id = UserId(ObjectId.get().toString()),
        username = "test$index",
        displayName = "Test$index",
        passwordHash = "test-pw-hash",
        createdAt = Clock.System.now(),
        updatedAt = Clock.System.now(),
        authSource = AuthSource.INTERNAL,
        disabled = false,
        permissionsManaged = false,
        loginVersion = 0,
    )
}
