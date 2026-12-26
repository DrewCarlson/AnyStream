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

import anystream.db.findBookFields
import anystream.db.findMinimumAge
import anystream.db.findMusicFields
import anystream.db.fromStoredNames
import anystream.db.storeBookFields
import anystream.db.storeMusicFields
import anystream.db.tables.records.MetadataFieldSourceRecord
import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.toStoredNames
import anystream.di.ServerScope
import anystream.models.MediaKind
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.EditedField
import anystream.models.api.MediaEditResponse
import anystream.models.api.MediaField
import anystream.models.languageName
import anystream.models.normalizeLanguage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import org.jooq.DSLContext
import org.jooq.impl.DSL
import kotlin.time.Instant

private val WHITESPACE = Regex("\\s+")
private val SERIES_NUMBER = Regex("\\d{1,5}(?:\\.\\d{1,3})?")
private val YEARS = 1000..2100
private val LOOKED_UP_KINDS = setOf(MediaKind.BOOK, MediaKind.AUDIOBOOK, MediaKind.MUSIC)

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
        return writer.titleLocks.withLock(db.findLockId(title)) {
            withContext(Dispatchers.IO) {
                db.transactionResult { configuration ->
                    val tx = DSL.using(configuration)
                    val row = tx.fetchOne(METADATA, METADATA.ID.eq(title.id)) ?: return@transactionResult EditResult.NotFound
                    val locks = tx.findLocks(title.id)
                    val own = tx.findOwnFields(row)
                    val names = row.title to row.originalTitle
                    val changed = values.mapNotNull { (field, value) ->
                        tx.change(row, own, field, value, locks[field])?.let { field to it.value }
                    }
                    tx.storeBookFields(row, changed.toMap())
                    tx.storeMusicFields(row, changed.toMap())
                    // Books and music are looked up by these.
                    val isRenamed = MediaField.ISBN in values || names != row.title to row.originalTitle
                    if (row.mediaKind in LOOKED_UP_KINDS && isRenamed) row.nextRefreshAt = null
                    row.update()
                    EditResult.Changed
                }
            }
        }
    }
}

private fun DSLContext.findEdit(id: MetadataId): MediaEditResponse? {
    val title = fetchOne(METADATA, METADATA.ID.eq(id)) ?: return null
    val locks = findLocks(id)
    val own = findOwnFields(title)
    val fields = MediaField.of(title.mediaType).associateWith { field ->
        val lock = locks[field]
        EditedField(
            value = title.stored(field, own)?.let(field::toText)?.ifEmpty { null },
            isLocked = lock != null,
            original = lock?.providerValue?.let(field::toText)?.ifEmpty { null },
        )
    }
    return MediaEditResponse(fields)
}

/** What only books or music have. */
private fun DSLContext.findOwnFields(title: MetadataRecord): Map<MediaField, String?> = findBookFields(title) + findMusicFields(title)

private fun DSLContext.findLocks(id: MetadataId): Map<MediaField, MetadataFieldSourceRecord> {
    val rows = fetch(METADATA_FIELD_SOURCE, METADATA_FIELD_SOURCE.METADATA_ID.eq(id), METADATA_FIELD_SOURCE.LOCKED.isTrue)
        .associateBy { it.fieldName }
    return MediaField.entries.mapNotNull { field -> rows[field.key]?.let { field to it } }.toMap()
}

private class StoredValue(
    val value: String?,
)

/** Returns the new value, null when it stays as it is. */
private fun DSLContext.change(
    title: MetadataRecord,
    own: Map<MediaField, String?>,
    field: MediaField,
    text: String?,
    lock: MetadataFieldSourceRecord?,
): StoredValue? {
    if (text == null) {
        if (lock == null) return null
        title.store(field, lock.providerValue)
        update(METADATA_FIELD_SOURCE)
            .set(METADATA_FIELD_SOURCE.LOCKED, false)
            .setNull(METADATA_FIELD_SOURCE.PROVIDER_VALUE)
            .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(title.id), METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.key))
            .execute()
        return StoredValue(lock.providerValue)
    }
    val stored = title.stored(field, own)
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
    if (stored?.let(field::toText).orEmpty() == text) return null
    val value = field.toStored(text)
    title.store(field, value)
    return StoredValue(value)
}

/** The value of [field] the way `provider_value` has it. */
private fun MetadataRecord.stored(
    field: MediaField,
    own: Map<MediaField, String?>,
): String? =
    when (field) {
        MediaField.TITLE -> title
        MediaField.SORT_TITLE -> sortTitle
        MediaField.ORIGINAL_TITLE -> originalTitle
        MediaField.TAGLINE -> tagline
        MediaField.OVERVIEW -> overview
        MediaField.RELEASE_DATE -> firstAvailableAt?.toString()
        MediaField.CONTENT_RATING -> ContentRating(contentRating, contentRatingCountry).encode()
        else -> own[field]
    }

internal fun MetadataRecord.store(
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

        // The fields of books and music are stored together.
        else -> {}
    }
}

private fun MediaField.toText(stored: String): String =
    when (this) {
        MediaField.RELEASE_DATE -> Instant.parse(stored).toDateText()
        MediaField.CONTENT_RATING -> ContentRating.decode(stored).rating.orEmpty()
        MediaField.AUTHORS, MediaField.NARRATORS, MediaField.GENRES -> stored.fromStoredNames().toText()
        MediaField.LANGUAGE -> languageName(stored)
        else -> stored
    }

/** Null when [text] is empty. */
private fun MediaField.toStored(text: String): String? =
    when {
        text.isEmpty() -> null
        this == MediaField.RELEASE_DATE -> text.toDate().toString()
        this == MediaField.CONTENT_RATING -> ContentRating(text, country = null).encode()
        this == MediaField.AUTHORS || this == MediaField.NARRATORS || this == MediaField.GENRES -> text.toNames().toStoredNames()
        this == MediaField.LANGUAGE -> normalizeLanguage(text)
        else -> text
    }

private fun List<String>.toText(): String = joinToString(if (any { ',' in it }) "; " else ", ")

/** Commas belong to the names when there are semicolons between them. */
private fun String.toNames(): List<String> =
    split(if (';' in this) ';' else ',')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()

/** Null when [text] can't be the value of the field. */
private fun MediaField.clean(text: String): String? {
    val value = if (this == MediaField.OVERVIEW) text.trim() else text.trim().replace(WHITESPACE, " ")
    val isValid = when {
        value.length > maxLength -> false
        this == MediaField.TITLE || this == MediaField.ARTIST -> value.isNotEmpty()
        this == MediaField.RELEASE_DATE -> value.isEmpty() || runCatching { LocalDate.parse(value) }.isSuccess
        this == MediaField.YEAR -> value.isEmpty() || value.toIntOrNull() in YEARS
        this == MediaField.DISC_NUMBER || this == MediaField.TRACK_NUMBER -> value.isEmpty() || value.all(Char::isDigit)
        this == MediaField.SERIES_NUMBER -> value.isEmpty() || SERIES_NUMBER.matches(value)
        this == MediaField.LANGUAGE -> value.isEmpty() || normalizeLanguage(value) != null
        else -> true
    }
    return value.takeIf { isValid }
}
