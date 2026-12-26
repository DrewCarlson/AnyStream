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

import anystream.db.tables.records.MetadataGenreRecord
import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.AUDIOBOOK_TITLE
import anystream.db.tables.references.BOOK_TITLE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.tables.references.TAG
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.TagType
import anystream.models.api.MediaField
import anystream.util.ObjectId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.lower
import kotlin.time.Clock

/** The fields that [findBookFields] and [storeBookFields] know, the others are the ones that every title has. */
private val BOOK_FIELDS = setOf(
    MediaField.AUTHORS,
    MediaField.NARRATORS,
    MediaField.SERIES,
    MediaField.SERIES_NUMBER,
    MediaField.YEAR,
    MediaField.PUBLISHER,
    MediaField.LANGUAGE,
    MediaField.ISBN,
    MediaField.GENRES,
)

/** What the files of a book or audiobook tell about it. */
internal data class BookText(
    val title: String,
    val sortTitle: String? = null,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val series: String? = null,
    val number: String? = null,
    val description: String? = null,
    val year: Int? = null,
    val publisher: String? = null,
    val language: String? = null,
    val isbn: String? = null,
    val genres: List<String> = emptyList(),
) {
    /** With [details] in the gaps. Those that a user has chosen know the names better than the files. */
    fun toFields(details: BookDetails?): Map<MediaField, String?> {
        val chosen = details?.takeIf(BookDetails::isChosen)
        return mapOf(
            MediaField.TITLE to (chosen?.title ?: title),
            MediaField.SORT_TITLE to sortTitle.takeIf { chosen?.title == null },
            MediaField.AUTHORS to (chosen?.authors.orEmpty().ifEmpty { authors }).toStoredNames(),
            MediaField.NARRATORS to narrators.toStoredNames(),
            MediaField.SERIES to series,
            MediaField.SERIES_NUMBER to number,
            MediaField.OVERVIEW to (description?.ifEmpty { null } ?: details?.description),
            MediaField.YEAR to (year ?: details?.year)?.toString(),
            MediaField.PUBLISHER to publisher,
            MediaField.LANGUAGE to language,
            MediaField.ISBN to isbn,
            MediaField.GENRES to genres.ifEmpty { details?.genres.orEmpty() }.toStoredNames(),
        )
    }
}

/** Lists of names are stored as JSON, null when there are none. */
fun List<String>.toStoredNames(): String? = if (isEmpty()) null else Json.encodeToString(this)

fun String?.fromStoredNames(): List<String> = this?.let { Json.decodeFromString<List<String>>(it) }.orEmpty()

/** Describes a book again by its files. What a user has entered stays, but remembers what they say. */
internal suspend fun DSLContext.updateBook(
    bookId: MetadataId,
    text: BookText,
) {
    val fields = text.toFields(findBookDetails(bookId)?.takeIf { it.workId != null })
    withContext(Dispatchers.IO) {
        transaction { configuration -> DSL.using(configuration).updateBook(bookId, fields) }
    }
}

private fun DSLContext.updateBook(
    bookId: MetadataId,
    fields: Map<MediaField, String?>,
) {
    val book = fetchOne(METADATA, METADATA.ID.eq(bookId)) ?: return
    val before = book.intoMap()
    val names = book.title to book.originalTitle
    val locked = select(METADATA_FIELD_SOURCE.FIELD_NAME)
        .from(METADATA_FIELD_SOURCE)
        .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(bookId), METADATA_FIELD_SOURCE.LOCKED.isTrue)
        .fetch(METADATA_FIELD_SOURCE.FIELD_NAME)
        .toSet()
    val (kept, changed) = fields.entries.partition { (field) -> field.name.lowercase() in locked }
    kept.forEach { (field, value) ->
        update(METADATA_FIELD_SOURCE)
            .set(METADATA_FIELD_SOURCE.PROVIDER_VALUE, value)
            .where(METADATA_FIELD_SOURCE.METADATA_ID.eq(bookId), METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.name.lowercase()))
            .execute()
    }
    changed.forEach { (field, value) ->
        when (field) {
            MediaField.TITLE -> book.title = value.orEmpty()
            MediaField.SORT_TITLE -> book.sortTitle = value
            MediaField.OVERVIEW -> book.overview = value
            else -> Unit
        }
    }
    storeBookFields(book, changed.associate { it.key to it.value })
    // It has to be looked up again under another name.
    if (names != book.title to book.originalTitle) book.nextRefreshAt = null
    if (book.intoMap() != before) {
        book.updatedAt = Clock.System.now()
        book.update()
    }
}

/** What is stored of the fields that only books and audiobooks have, empty for other titles. */
fun DSLContext.findBookFields(title: MetadataRecord): Map<MediaField, String?> {
    val fields = when (title.mediaType) {
        MediaType.BOOK -> {
            val book = fetchOne(BOOK_TITLE, BOOK_TITLE.METADATA_ID.eq(title.id)) ?: return emptyMap()
            mapOf(
                MediaField.AUTHORS to listOfNotNull(title.originalTitle?.ifEmpty { null }).toStoredNames(),
                MediaField.SERIES to book.series,
                MediaField.SERIES_NUMBER to book.seriesNumber,
                MediaField.PUBLISHER to book.publisher,
                MediaField.LANGUAGE to book.language,
                MediaField.ISBN to book.isbn,
            )
        }

        MediaType.AUDIOBOOK -> {
            val book = fetchOne(AUDIOBOOK_TITLE, AUDIOBOOK_TITLE.METADATA_ID.eq(title.id)) ?: return emptyMap()
            mapOf(
                MediaField.AUTHORS to book.authors.fromStoredNames().toStoredNames(),
                MediaField.NARRATORS to book.narrators.fromStoredNames().toStoredNames(),
                MediaField.SERIES to book.series,
                MediaField.SERIES_NUMBER to book.seriesPart,
                MediaField.PUBLISHER to book.publisher,
                MediaField.LANGUAGE to book.language,
                MediaField.ISBN to book.isbn,
            )
        }

        else -> {
            return emptyMap()
        }
    }
    return fields + mapOf(
        MediaField.YEAR to title.firstAvailableAt?.run { toLocalDateTime(TimeZone.UTC).year.toString() },
        MediaField.GENRES to findGenreNames(title.id).toStoredNames(),
    )
}

/** Changes the [values] of a book the way [findBookFields] has them, the [title] itself still has to be updated. */
fun DSLContext.storeBookFields(
    title: MetadataRecord,
    values: Map<MediaField, String?>,
) {
    val fields = values.filterKeys(BOOK_FIELDS::contains).ifEmpty { return }
    val isAudio = title.mediaType == MediaType.AUDIOBOOK
    val row = fetchOne(BOOK_TITLE, BOOK_TITLE.METADATA_ID.eq(title.id)).takeUnless { isAudio }
    val audioRow = fetchOne(AUDIOBOOK_TITLE, AUDIOBOOK_TITLE.METADATA_ID.eq(title.id)).takeIf { isAudio }
    fields.forEach { (field, value) ->
        when (field) {
            MediaField.AUTHORS -> {
                val names = value.fromStoredNames()
                title.originalTitle = names.joinToString().ifEmpty { null }
                audioRow?.authors = Json.encodeToString(names)
            }

            MediaField.NARRATORS -> {
                audioRow?.narrators = Json.encodeToString(value.fromStoredNames())
            }

            MediaField.SERIES -> {
                row?.series = value
                audioRow?.series = value
            }

            MediaField.SERIES_NUMBER -> {
                row?.seriesNumber = value
                audioRow?.seriesPart = value
                if (row != null) title.index = value?.substringBefore('.')?.toIntOrNull()
            }

            MediaField.YEAR -> {
                title.firstAvailableAt = value?.let { LocalDate(it.toInt(), 1, 1).atStartOfDayIn(TimeZone.UTC) }
            }

            MediaField.PUBLISHER -> {
                row?.publisher = value
                audioRow?.publisher = value
            }

            MediaField.LANGUAGE -> {
                row?.language = value
                audioRow?.language = value
            }

            MediaField.ISBN -> {
                row?.isbn = value
                audioRow?.isbn = value
            }

            MediaField.GENRES -> {
                setGenres(title.id, value.fromStoredNames())
            }

            else -> {
                Unit
            }
        }
    }
    row?.update()
    audioRow?.update()
}

private fun DSLContext.findGenreNames(bookId: MetadataId): List<String> =
    select(TAG.NAME)
        .from(TAG)
        .join(METADATA_GENRE)
        .on(METADATA_GENRE.GENRE_ID.eq(TAG.ID))
        .where(METADATA_GENRE.METADATA_ID.eq(bookId))
        .fetch(TAG.NAME)
        .filterNotNull()
        .sortedBy(String::lowercase)

private fun DSLContext.setGenres(
    bookId: MetadataId,
    names: List<String>,
) {
    deleteFrom(METADATA_GENRE).where(METADATA_GENRE.METADATA_ID.eq(bookId)).execute()
    names.distinctBy(String::lowercase).forEach { name ->
        val known = select(TAG.ID)
            .from(TAG)
            .where(TAG.TYPE.eq(TagType.GENRE), lower(TAG.NAME).eq(lower(name)))
            .limit(1)
            .fetchOne(TAG.ID)
        val id = known ?: TagId(ObjectId.next()).also {
            insertInto(TAG)
                .set(TAG.ID, it)
                .set(TAG.NAME, name)
                .set(TAG.TYPE, TagType.GENRE)
                .execute()
        }
        insertInto(METADATA_GENRE).set(MetadataGenreRecord(bookId, id)).execute()
    }
}
