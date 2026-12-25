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

import org.flywaydb.core.api.callback.Callback
import org.flywaydb.core.api.callback.Context
import org.flywaydb.core.api.callback.Event
import java.sql.Connection

/**
 * Version 3 expects ids like `wire:movie:77` and replaces them. The first version had other ids, which posters and
 * playback positions use, so its titles keep them and get the id of the provider from their TMDB id.
 */
internal object KeepFirstTitles : Callback {
    private const val VERSION = "3"

    /** Columns with ids of titles that version 3 changes. Others still have the id from before. */
    private val changedColumns = listOf(
        "metadata" to "parent_id",
        "metadata" to "root_id",
        "media_link" to "metadata_id",
        "media_link" to "root_metadata_id",
        "metadata_field_source" to "metadata_id",
        "metadata_image" to "metadata_id",
    )

    private const val REMOTE_ID = """
        CASE title.media_type
            WHEN 'MOVIE' THEN 'wire:movie:' || title.tmdb_id
            WHEN 'TV_SHOW' THEN 'wire:tv:' || title.tmdb_id
            WHEN 'TV_SEASON' THEN 'wire:tv:' || show.tmdb_id || '-' || title."index"
            WHEN 'TV_EPISODE' THEN 'wire:tv:' || show.tmdb_id || '-' || title.parent_index || '-' || title."index"
        END"""

    override fun supports(
        event: Event,
        context: Context?,
    ): Boolean = event == Event.BEFORE_EACH_MIGRATE || event == Event.AFTER_EACH_MIGRATE

    override fun canHandleInTransaction(
        event: Event,
        context: Context?,
    ): Boolean = true

    override fun handle(
        event: Event,
        context: Context,
    ) {
        if (context.migrationInfo?.version?.version != VERSION) return
        if (event == Event.BEFORE_EACH_MIGRATE) prepare(context.connection) else keepIds(context.connection)
    }

    override fun getCallbackName(): String = "keep-first-titles"

    private fun prepare(connection: Connection) {
        connection.run(
            // Lasts until the end of the transaction.
            "PRAGMA defer_foreign_keys = ON",
            // Version 2 creates them empty, and changing a row that they don't have damages them.
            "INSERT INTO metadata_fts(metadata_fts) VALUES ('rebuild')",
            "INSERT INTO media_link_fts(media_link_fts) VALUES ('rebuild')",
        )
    }

    private fun keepIds(connection: Connection) {
        connection.run(
            "CREATE TEMP TABLE first_title AS SELECT id AS new_id, remote_id AS id FROM metadata WHERE remote_id NOT LIKE '%:%'",
            "CREATE UNIQUE INDEX temp.first_title_new_id ON first_title (new_id)",
        )
        changedColumns.forEach { (table, column) ->
            connection.run(
                """UPDATE $table SET $column = (SELECT id FROM first_title WHERE new_id = $table.$column)
                WHERE $column IN (SELECT new_id FROM first_title)""",
            )
        }
        connection.run(
            "UPDATE metadata SET id = remote_id, remote_id = NULL, provider_id = 'wire' WHERE id IN (SELECT new_id FROM first_title)",
            """UPDATE OR IGNORE metadata SET remote_id = (
                SELECT $REMOTE_ID FROM metadata title LEFT JOIN metadata show ON show.id = title.root_id
                WHERE title.id = metadata.id
            ) WHERE id IN (SELECT id FROM first_title)""",
            "DROP TABLE first_title",
        )
    }

    private fun Connection.run(vararg statements: String) = createStatement().use { statement -> statements.forEach(statement::execute) }
}
