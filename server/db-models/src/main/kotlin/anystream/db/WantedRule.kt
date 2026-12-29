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

import anystream.db.tables.references.MEDIA_REQUEST
import anystream.db.tables.references.WANTED_ITEM
import anystream.db.tables.references.WANTED_VERSION
import org.jooq.Condition
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.selectOne

/**
 * Whether the server looks for a movie or episode by itself, because somebody monitors it, or because it was requested and has no file.
 * Everything that starts something has the same rule in `isWanted`.
 */
internal fun isWantedItem(): Condition =
    WANTED_ITEM.REQUEST_GRANTED_AT.isNotNull.or(WANTED_ITEM.IS_MONITORED.isTrue.and(hasVersion(WANTED_VERSION.IS_MONITORED.isTrue)))

/** The same without those that another program takes care of. */
internal fun isSearchedItem(): Condition = isWantedItem().and(hasVersion(WANTED_VERSION.MANAGED_BY.isNull))

private fun hasVersion(condition: Condition): Condition =
    exists(selectOne().from(WANTED_VERSION).where(WANTED_VERSION.ID.eq(WANTED_ITEM.VERSION_ID), condition))

/** Whether anything of the version can be searched. */
internal fun isSearchedVersion(): Condition =
    WANTED_VERSION.IS_MONITORED.isTrue
        .or(WANTED_VERSION.ID.`in`(requestedVersions()))
        .and(WANTED_VERSION.MANAGED_BY.isNull)

/** Those that a request lets the server download something for. Only few have requests, so their items are looked at. */
internal fun requestedVersions() =
    select(WANTED_ITEM.VERSION_ID).from(WANTED_ITEM).where(
        WANTED_ITEM.VERSION_ID.`in`(select(MEDIA_REQUEST.VERSION_ID).from(MEDIA_REQUEST).where(MEDIA_REQUEST.GRANTED_AT.isNotNull)),
        WANTED_ITEM.REQUEST_GRANTED_AT.isNotNull,
    )
