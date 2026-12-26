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
package anystream.metadata.providers.openlibrary

import anystream.commands.WorkerOutcome
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.fetchImage
import anystream.models.ImageType
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val SITE = "https://openlibrary.org"
private const val COVERS = "https://covers.openlibrary.org"
private const val MAX_RESULTS = 20
private const val MAX_SHOWN_RESULTS = 10
private const val MAX_AUTHORS = 5
private const val MAX_EDITIONS = 200
private const val TIMEOUT_MILLIS = 30_000L
private val YEARS = 1000..2100
private val WORK_KEY = Regex("/works/(OL\\d+W)")
private val AUTHOR_KEY = Regex("/authors/(OL\\d+A)")

private val openLibraryJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

data class OpenLibraryBook(
    val workId: String,
    val description: String?,
    val genres: List<String>,
    val year: Int?,
    val coverId: Int?,
    val authorIds: List<String>,
)

/** A book that could be the one that somebody looks for. */
data class OpenLibraryMatch(
    val workId: String,
    val title: String,
    val authors: List<String>,
    val year: Int?,
    val coverId: Int?,
) {
    val coverUrl: String? get() = coverId?.let { "$COVERS/b/id/$it-M.jpg" }
}

data class OpenLibraryAuthor(
    val name: String,
    val biography: String?,
    val pictureId: Int?,
)

data class OpenLibraryCover(
    val id: Int,
    /** An ISO 639 code. */
    val language: String? = null,
)

fun coverUrl(
    id: Int,
    size: Char = 'L',
): String = "$COVERS/b/id/$id-$size.jpg"

/** Reads public data of Open Library, with at most one request in every [interval] as it asks for. */
@SingleIn(ServerScope::class)
@Inject
class OpenLibrary(
    httpClient: HttpClient,
    private val interval: Duration = 1.seconds,
) {
    private val http = httpClient.config {
        install(UserAgent) { agent = "AnyStream" }
        install(HttpTimeout) { requestTimeoutMillis = TIMEOUT_MILLIS }
    }
    private val turn = Mutex()
    private var lastRequest: TimeMark? = null

    /** Null when no book certainly is the same one. */
    suspend fun findBook(
        title: String,
        author: String,
        isbn: String?,
    ): OpenLibraryBook? = isbn?.let { findByIsbn(it) } ?: findByName(title, author)

    private suspend fun findByIsbn(isbn: String): OpenLibraryBook? {
        val edition = load<Edition>("/isbn/$isbn.json") ?: return null
        val workId = edition.works
            .firstNotNullOfOrNull { WORK_KEY.matchEntire(it.key) }
            ?.groupValues
            ?.get(1) ?: return null
        val book = getBook(workId) ?: return null
        return book.copy(
            year = book.year ?: edition.publishDate?.findYear(),
            coverId = edition.covers.firstPicture() ?: book.coverId,
        )
    }

    private suspend fun findByName(
        title: String,
        author: String,
    ): OpenLibraryBook? {
        if (title.isBlank() || author.isBlank()) return null
        val match = findWorks(title, author).findMatch(title, author) ?: return null
        val workId = WORK_KEY.matchEntire(match.key)?.groupValues?.get(1) ?: return null
        val book = getBook(workId) ?: return null
        return book.copy(year = match.year?.takeIf { it in YEARS } ?: book.year, coverId = match.coverId ?: book.coverId)
    }

    /** @param author can be empty. */
    suspend fun search(
        title: String,
        author: String,
    ): List<OpenLibraryMatch> =
        findWorks(title, author)
            .mapNotNull { work ->
                val workId = WORK_KEY.matchEntire(work.key)?.groupValues?.get(1) ?: return@mapNotNull null
                OpenLibraryMatch(workId, work.title, work.authors, work.year?.takeIf { it in YEARS }, work.coverId)
            }.take(MAX_SHOWN_RESULTS)

    private suspend fun findWorks(
        title: String,
        author: String,
    ): List<FoundWork> {
        val firstAuthor = author
            .substringBefore(", ")
            .takeIf { ' ' in it }
            .orEmpty()
            .ifEmpty { author }
        val names = listOf("title" to mainTitle(title), "author" to firstAuthor).filter { (_, name) -> name.isNotBlank() }
        val answer = load<SearchAnswer>(
            "/search.json",
            *names.toTypedArray(),
            "fields" to "key,title,author_name,first_publish_year,cover_i,edition_count",
            "limit" to "$MAX_RESULTS",
        )
        return answer?.docs.orEmpty()
    }

    /** Null when it doesn't exist anymore. */
    suspend fun getBook(workId: String): OpenLibraryBook? {
        val work = load<Work>("/works/$workId.json") ?: return null
        val currentId = work.location?.let { WORK_KEY.matchEntire(it)?.groupValues?.get(1) ?: return null } ?: workId
        val current = if (work.location == null) work else load<Work>("/works/$currentId.json") ?: return null
        return OpenLibraryBook(
            workId = currentId,
            description = current.description.toPlainText(),
            genres = current.subjects.toGenres(),
            year = current.firstPublishDate?.findYear(),
            coverId = current.covers.firstPicture(),
            authorIds = current.authors
                .mapNotNull { (author) -> author?.let { AUTHOR_KEY.matchEntire(it.key) }?.groupValues?.get(1) }
                .distinct()
                .take(MAX_AUTHORS),
        )
    }

    suspend fun getAuthor(authorId: String): OpenLibraryAuthor? {
        val author = load<Author>("/authors/$authorId.json") ?: return null
        val current = author.location?.let { load<Author>("$it.json".takeIf { _ -> AUTHOR_KEY.matches(it) } ?: return null) } ?: author
        if (current.name.isBlank()) return null
        return OpenLibraryAuthor(current.name, current.bio.toPlainText(), current.photos.firstPicture())
    }

    /** The covers of a work and of its editions. */
    suspend fun findCovers(workId: String): List<OpenLibraryCover> {
        val covers = load<Work>("/works/$workId.json")?.covers.orEmpty().map { OpenLibraryCover(it ?: 0) }
        val editions = load<EditionsAnswer>("/works/$workId/editions.json", "limit" to "$MAX_EDITIONS")?.entries.orEmpty()
        val ofEditions = editions.flatMap { edition -> edition.covers.map { OpenLibraryCover(it ?: 0, edition.findLanguage()) } }
        // Those of the work come first, the editions know their languages.
        val languages = ofEditions.filter { it.language != null }.associate { it.id to it.language }
        return (covers + ofEditions)
            .filter { it.id > 0 }
            .distinctBy(OpenLibraryCover::id)
            .map { it.copy(language = languages[it.id]) }
    }

    /** Null when it can't be loaded. */
    suspend fun loadCover(id: Int): ByteArray? = loadPicture(coverUrl(id), ImageType.POSTER)

    suspend fun loadAuthorPicture(id: Int): ByteArray? = loadPicture("$COVERS/a/id/$id-L.jpg", ImageType.PROFILE)

    private suspend fun loadPicture(
        url: String,
        type: ImageType,
    ): ByteArray? {
        waitForTurn()
        val image = http.fetchImage(ProviderImageSource("$url?default=false", type)) as? WorkerOutcome.Success
        return image?.value?.bytes?.takeIf(ByteArray::isNotEmpty)
    }

    /** Null when there is no such page. */
    private suspend inline fun <reified T> load(
        path: String,
        vararg parameters: Pair<String, String>,
    ): T? {
        waitForTurn()
        val response = http.get("$SITE$path") { parameters.forEach { (name, value) -> parameter(name, value) } }
        if (response.status == HttpStatusCode.NotFound) return null
        if (!response.status.isSuccess()) throw IOException("Open Library returned an error (${response.status.value})")
        return openLibraryJson.decodeFromString<T>(response.bodyAsText())
    }

    private suspend fun waitForTurn() =
        turn.withLock {
            lastRequest?.let { delay(interval - it.elapsedNow()) }
            lastRequest = TimeSource.Monotonic.markNow()
        }
}
