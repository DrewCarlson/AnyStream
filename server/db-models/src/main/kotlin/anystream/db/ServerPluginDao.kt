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

import anystream.db.tables.records.ServerPluginRecord
import anystream.db.tables.references.SERVER_PLUGIN
import anystream.db.util.awaitFirstOrNullInto
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ServerPlugin
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.DSLContext

@SingleIn(ServerScope::class)
@Inject
class ServerPluginDao(
    private val db: DSLContext,
) {
    suspend fun findAll(): List<ServerPlugin> = db.selectFrom(SERVER_PLUGIN).orderBy(SERVER_PLUGIN.ID).awaitInto()

    suspend fun find(id: String): ServerPlugin? = db.selectFrom(SERVER_PLUGIN).where(SERVER_PLUGIN.ID.eq(id)).awaitFirstOrNullInto()

    /** Adds or replaces it. */
    suspend fun save(plugin: ServerPlugin) {
        db
            .insertInto(SERVER_PLUGIN)
            .set(ServerPluginRecord(plugin))
            .onConflict(SERVER_PLUGIN.ID)
            .doUpdate()
            .set(SERVER_PLUGIN.IS_ENABLED, plugin.isEnabled)
            .set(SERVER_PLUGIN.SETTINGS, plugin.settings)
            .awaitFirstOrNull()
    }

    suspend fun delete(id: String) {
        db.deleteFrom(SERVER_PLUGIN).where(SERVER_PLUGIN.ID.eq(id)).awaitFirstOrNull()
    }
}
