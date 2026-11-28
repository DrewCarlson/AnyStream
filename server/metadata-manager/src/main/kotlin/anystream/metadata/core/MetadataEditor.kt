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

import anystream.db.findMinimumAge
import anystream.db.tables.records.MetadataFieldSourceRecord
import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.di.ServerScope
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.EditedField
import anystream.models.api.MediaEditResponse
import anystream.models.api.MediaField
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import org.jooq.DSLContext
import org.jooq.impl.DSL
import kotlin.time.Instant

private val WHITESPACE = Regex("\\s+")

sealed interface EditResult {
    data object Changed : EditResult

    data object NotFound : EditResult

    /** Nothing was changed. */
    data class Invalid(
        val field: MediaField,
    ) : EditResult
}

/** Lets users correct what a provider says about a title. */
@SingleIn(ServerScope::class)
@Inject
class MetadataEditor(
    private val db: DSLContext,
    private val writer: MetadataWriter,
) {
    suspend fun find(id: MetadataId): MediaEditResponse? = withContext(Dispatchers.IO) { db.findEdit(id) }

    /** Enters the values of [changes], or gives a field back to the provider when it is null. */
    suspend fun edit(
        title: Metadata,
        changes: Map<MediaField, String?>,
    ): EditResult {
        val editable = MediaField.of(title.mediaType)
        val values = changes.mapValues { (field, text) ->
            if (field !in editable) return EditResult.Invalid(field)
            text?.let { field.clean(it) ?: return EditResult.Invalid(field) }
        }
        return writer.titleLocks.withLock(findLockId(title)) {
            withContext(Dispatchers.IO) {
                db.transactionResult { configuration ->
                    val tx = DSL.using(configuration)
                    val row = tx.fetchOne(METADATA, METADATA.ID.eq(title.id)) ?: return@transactionResult EditResult.NotFound
                    val locks = tx.findLocks(title.id)
                    values.forEach { (field, value) -> tx.change(row, field, value, locks[field]) }
                    row.update()
                    EditResult.Changed
                }
            }
        }
    }

    /** What an import of the title locks. */
    private suspend fun findLockId(title: Metadata): String {
        val rootId = title.rootId ?: return title.remoteId ?: title.id.value
        return db
            .select(METADATA.REMOTE_ID)
            .from(METADATA)
            .where(METADATA.ID.eq(rootId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1() ?: rootId.value
    }
}

private fun DSLContext.findEdit(id: MetadataId): MediaEditResponse? {
    val title = fetchOne(METADATA, METADATA.ID.eq(id)) ?: return null
    val locks = findLocks(id)
    val fields = MediaField.of(title.mediaType).associateWith { field ->
        val lock = locks[field]
        EditedField(
            value = title.stored(field)?.let(field::toText)?.ifEmpty { null },
            isLocked = lock != null,
            original = lock?.providerValue?.let(field::toText)?.ifEmpty { null },
        )
    }
    return MediaEditResponse(fields)
}

private fun DSLContext.findLocks(id: MetadataId): Map<MediaField, MetadataFieldSourceRecord> {
    val rows = fetch(METADATA_FIELD_SOURCE, METADATA_FIELD_SOURCE.METADATA_ID.eq(id), METADATA_FIELD_SOURCE.LOCKED.isTrue)
        .associateBy { it.fieldName }
    return MediaField.entries.mapNotNull { field -> rows[field.key]?.let { field to it } }.toMap()
}

private fun DSLContext.change(
    title: MetadataRecord,
    field: MediaField,
    text: String?,
    lock: MetadataFieldSourceRecord?,
) {
    if (text == null) {
        if (lock == null) return
        title.store(field, lock.providerValue)
        update(METADATA_FIELD_SOURCE)
            .set(METADATA_FIELD_SOURCE.LOCKED, false)
            .setNull(METADATA_FIELD_SOURCE.PROVIDER_VALUE)
            .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(title.id), METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.key))
            .execute()
        return
    }
    val stored = title.stored(field)
    if (lock == null) {
        insertInto(METADATA_FIELD_SOURCE)
            .set(METADATA_FIELD_SOURCE.METADATA_ID, title.id)
            .set(METADATA_FIELD_SOURCE.FIELD_NAME, field.key)
            .set(METADATA_FIELD_SOURCE.PROVIDER_ID, title.providerId ?: USER_IMAGE.value)
            .set(METADATA_FIELD_SOURCE.REVISION, title.metadataRevision)
            .set(METADATA_FIELD_SOURCE.UPDATED_AT, System.currentTimeMillis())
            .set(METADATA_FIELD_SOURCE.LOCKED, true)
            .set(METADATA_FIELD_SOURCE.PROVIDER_VALUE, stored)
            .onConflict(METADATA_FIELD_SOURCE.METADATA_ID, METADATA_FIELD_SOURCE.FIELD_NAME)
            .doUpdate()
            .set(METADATA_FIELD_SOURCE.LOCKED, true)
            .set(METADATA_FIELD_SOURCE.PROVIDER_VALUE, stored)
            .execute()
    }
    // The same rating keeps the country that gave it.
    if (stored?.let(field::toText).orEmpty() != text) title.store(field, field.toStored(text))
}

/** The value of [field] the way `provider_value` has it. */
private fun MetadataRecord.stored(field: MediaField): String? =
    when (field) {
        MediaField.TITLE -> title
        MediaField.SORT_TITLE -> sortTitle
        MediaField.ORIGINAL_TITLE -> originalTitle
        MediaField.TAGLINE -> tagline
        MediaField.OVERVIEW -> overview
        MediaField.RELEASE_DATE -> firstAvailableAt?.toString()
        MediaField.CONTENT_RATING -> ContentRating(contentRating, contentRatingCountry).encode()
    }

private fun MetadataRecord.store(
    field: MediaField,
    value: String?,
) {
    when (field) {
        MediaField.TITLE -> {
            title = value.orEmpty()
        }

        MediaField.SORT_TITLE -> {
            sortTitle = value
        }

        MediaField.ORIGINAL_TITLE -> {
            originalTitle = value
        }

        MediaField.TAGLINE -> {
            tagline = value
        }

        MediaField.OVERVIEW -> {
            overview = value.orEmpty()
        }

        MediaField.RELEASE_DATE -> {
            firstAvailableAt = value?.let(Instant::parse)
        }

        MediaField.CONTENT_RATING -> {
            val rating = ContentRating.decode(value)
            contentRating = rating.rating
            contentRatingCountry = rating.country
            minAge = findMinimumAge(rating.rating, rating.country)
        }
    }
}

private fun MediaField.toText(stored: String): String =
    when (this) {
        MediaField.RELEASE_DATE -> Instant.parse(stored).toDateText()
        MediaField.CONTENT_RATING -> ContentRating.decode(stored).rating.orEmpty()
        else -> stored
    }

/** Null when [text] is empty. */
private fun MediaField.toStored(text: String): String? =
    when {
        text.isEmpty() -> null
        this == MediaField.RELEASE_DATE -> text.toDate().toString()
        this == MediaField.CONTENT_RATING -> ContentRating(text, country = null).encode()
        else -> text
    }

/** Null when [text] can't be the value of the field. */
private fun MediaField.clean(text: String): String? {
    val value = if (this == MediaField.OVERVIEW) text.trim() else text.trim().replace(WHITESPACE, " ")
    val isValid = when {
        value.length > maxLength -> false
        this == MediaField.TITLE -> value.isNotEmpty()
        this == MediaField.RELEASE_DATE -> value.isEmpty() || runCatching { LocalDate.parse(value) }.isSuccess
        else -> true
    }
    return value.takeIf { isValid }
}
