/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.MigrationState
import org.slf4j.Logger
import javax.sql.DataSource

fun runMigrations(
    connectionString: String,
    logger: Logger? = null,
): Boolean = createFlyway(connectionString).tryMigrate(logger)

fun runMigrations(
    dataSource: DataSource,
    logger: Logger? = null,
): Boolean =
    Flyway
        .configure()
        .loggers("slf4j")
        .dataSource(dataSource)
        .callbacks(KeepFirstTitles)
        .load()
        .tryMigrate(logger)

/** Whether an older version of the server created the database, false when it is still empty. */
fun hasPendingMigrations(connectionString: String): Boolean =
    createFlyway(connectionString).info().run { current() != null && pending().isNotEmpty() }

/** Whether the database is empty or something else. */
internal fun isWithoutMigrations(connectionString: String): Boolean = createFlyway(connectionString).info().current() == null

/** Whether a newer version of the server changed the database, which this one can't undo. */
internal fun hasUnknownMigrations(connectionString: String): Boolean =
    createFlyway(connectionString).info().all().any { it.state in UNKNOWN_STATES }

private val UNKNOWN_STATES = setOf(MigrationState.FUTURE_SUCCESS, MigrationState.FUTURE_FAILED)

private fun createFlyway(connectionString: String): Flyway =
    Flyway
        .configure()
        .loggers("slf4j")
        .dataSource("$connectionString?foreign_keys=on;", null, null)
        .callbacks(KeepFirstTitles)
        .load()

private fun Flyway.tryMigrate(logger: Logger?): Boolean =
    try {
        migrate()
        true
    } catch (e: FlywayException) {
        logger?.error("Database migrations failed", e)
        false
    }
