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
package anystream.metadata.core

import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.util.awaitFirstOrNull
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.MediaField
import kotlinx.coroutines.future.await
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import org.jooq.DSLContext
import org.jooq.impl.DSL
import kotlin.time.Instant

/** The name of a field in `metadata_field_source`. */
internal val MediaField.key: String get() = name.lowercase()

/** What an import of the [title] locks. */
internal suspend fun DSLContext.findLockId(title: Metadata): String {
    val rootId = title.rootId ?: return title.remoteId ?: title.id.value
    return select(METADATA.REMOTE_ID)
        .from(METADATA)
        .where(METADATA.ID.eq(rootId))
        .fetchAsync()
        .await()
        .firstOrNull()
        ?.value1() ?: rootId.value
}

/** The fields of the title [id] and of its seasons or episodes that updates have to leave alone. */
internal suspend fun DSLContext.findLockedFields(id: MetadataId): Map<MetadataId, Set<MediaField>> =
    select(METADATA_FIELD_SOURCE.METADATA_ID, METADATA_FIELD_SOURCE.FIELD_NAME)
        .from(METADATA_FIELD_SOURCE)
        .where(
            METADATA_FIELD_SOURCE.LOCKED.isTrue,
            METADATA_FIELD_SOURCE.METADATA_ID.`in`(
                DSL.select(METADATA.ID).from(METADATA).where(METADATA.ID.eq(id).or(METADATA.PARENT_ID.eq(id))),
            ),
        ).fetchAsync()
        .await()
        .groupBy({ checkNotNull(it.value1()) }, { row -> MediaField.entries.firstOrNull { it.key == row.value2() } })
        .mapValues { (_, fields) -> fields.filterNotNull().toSet() }

/** Remembers what the provider says about [locked] fields, for when they are unlocked. */
internal suspend fun DSLContext.updateProviderValues(
    id: MetadataId,
    locked: Set<MediaField>,
    values: Map<MediaField, String?>,
) {
    for (field in locked) {
        if (field !in values) continue
        update(METADATA_FIELD_SOURCE)
            .set(METADATA_FIELD_SOURCE.PROVIDER_VALUE, values[field])
            .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(id), METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.key))
            .awaitFirstOrNull()
    }
}

internal fun Instant.toDateText(): String = toLocalDateTime(TimeZone.UTC).date.toString()

internal fun String.toDate(): Instant = LocalDate.parse(this).atStartOfDayIn(TimeZone.UTC)

/** The age of a rating depends on the country that gave it, which has to come back together with it. */
internal data class ContentRating(
    val rating: String?,
    val country: String?,
) {
    fun encode(): String? = rating?.let { "${country.orEmpty()}:$it" }

    companion object {
        fun decode(text: String?): ContentRating =
            ContentRating(rating = text?.substringAfter(':'), country = text?.substringBefore(':')?.ifEmpty { null })
    }
}
