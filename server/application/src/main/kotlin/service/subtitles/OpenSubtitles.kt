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
package anystream.service.subtitles

import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.api.OnlineSubtitle
import anystream.models.languageTag
import anystream.models.normalizeLanguage
import anystream.settings.ServerSettings
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val API = "https://api.opensubtitles.com/api/v1"
private const val USER_AGENT = "AnyStream v1.0"
private const val MAX_SIZE = 5L * 1024 * 1024
private val TIMEOUT = 20.seconds

/** They are valid for a day. */
private val LOGIN_LIFETIME = 12.hours

private val LOGIN_FAILURES = setOf(HttpStatusCode.Unauthorized, HttpStatusCode.BadRequest)
private val KEY_FAILURES = setOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden)

/** What the provider distinguishes for one of our languages. */
private val VARIANTS = mapOf("por" to "pt-br,pt-pt", "zho" to "zh-ca,zh-cn,zh-tw", "nob" to "no", "nno" to "no")

/** Words that tell which version of a video something is. */
private val WORD_SEPARATOR = Regex("[^\\p{L}\\p{N}]+")

/** See https://opensubtitles.stoplight.io, which asks for sorted parameters in lower case. */
@SingleIn(ServerScope::class)
@ContributesBinding(scope = ServerScope::class, binding = binding<SubtitleProvider>())
@Inject
class OpenSubtitles(
    private val http: HttpClient,
    private val settings: SettingsDao,
) : SubtitleProvider {
    private class Login(
        val user: String,
        val password: String,
        val token: String,
        val time: TimeMark = TimeSource.Monotonic.markNow(),
    )

    override val id = "opensubtitles"

    private val loginLock = Mutex()
    private var login: Login? = null

    override suspend fun findProblem(): String? =
        "Finding subtitles needs an OpenSubtitles.com API key, which can be added in Settings > Metadata and subtitles.".takeIf {
            findKey().isEmpty()
        }

    private suspend fun findKey() = settings.get(ServerSettings.OpenSubtitlesKey)

    override suspend fun search(query: SubtitleQuery): List<OnlineSubtitle> {
        val isEpisode = query.season != null && query.episode != null
        val prefix = if (isEpisode) "parent_" else ""
        val imdbNumber = query.imdbId?.removePrefix("tt")?.toIntOrNull()
        val title = when {
            query.tmdbId != null -> mapOf("${prefix}tmdb_id" to query.tmdbId)
            imdbNumber != null -> mapOf("${prefix}imdb_id" to imdbNumber)
            else -> mapOf("query" to query.title.lowercase(), "year" to query.year.takeUnless { isEpisode })
        }
        val parameters = title + mapOf(
            "episode_number" to query.episode.takeIf { isEpisode },
            "languages" to (VARIANTS[query.language] ?: languageTag(query.language)),
            "moviehash" to query.hash,
            "order_by" to "download_count",
            "season_number" to query.season.takeIf { isEpisode },
        )
        val response = send("subtitles") {
            method = HttpMethod.Get
            parameters.toSortedMap().forEach { (name, value) -> if (value != null) parameter(name, value) }
        }
        return decode<SearchResult>(response)
            .data
            .mapNotNull { it.attributes.toSubtitle(query.language) }
            .distinctBy(OnlineSubtitle::fileId)
            .sortedWith(bestFirst(query.fileName))
    }

    override suspend fun download(fileId: String): ByteArray {
        val number = fileId.toLongOrNull() ?: throw SubtitleProviderException("These subtitles are no longer available.")

        suspend fun request(token: String?) =
            send("download", expects = setOf(HttpStatusCode.Unauthorized)) {
                method = HttpMethod.Post
                token?.let(::bearerAuth)
                contentType(ContentType.Application.Json)
                setBody(
                    buildJsonObject {
                        put("file_id", number)
                        put("sub_format", "srt")
                    }.toString(),
                )
            }
        val token = findToken(rejected = null)
        var response = request(token)
        if (token != null && response.status == HttpStatusCode.Unauthorized) response = request(findToken(rejected = token))
        if (!response.status.isSuccess()) throw response.toException()
        val link = decode<Download>(response).link ?: throw SubtitleProviderException("OpenSubtitles didn't send any subtitles.")
        return readFile(link)
    }

    /** From the storage of the provider, which must not get the key. */
    private suspend fun readFile(link: String): ByteArray =
        connect {
            http.prepareGet(link) { header(HttpHeaders.UserAgent, USER_AGENT) }.execute { response ->
                if (!response.status.isSuccess()) throw response.toException()
                val content = response.bodyAsChannel().readBuffer(MAX_SIZE + 1).readByteArray()
                if (content.size > MAX_SIZE) throw SubtitleProviderException("The file is too large to be a subtitle file.")
                content
            }
        }

    /** @param rejected must not be used again. Null without an account, which allows some downloads as well. */
    private suspend fun findToken(rejected: String?): String? {
        val user = settings.get(ServerSettings.OpenSubtitlesUser)
        val password = settings.get(ServerSettings.OpenSubtitlesPassword)
        if (user.isEmpty() || password.isEmpty()) return null
        return loginLock.withLock {
            val current = login?.takeIf {
                it.user == user && it.password == password && it.token != rejected && it.time.elapsedNow() < LOGIN_LIFETIME
            }
            if (current != null) return current.token
            val response = send("login", expects = LOGIN_FAILURES) { setLogin(user, password) }
            if (!response.status.isSuccess()) {
                throw SubtitleProviderException(
                    "OpenSubtitles rejected the username or password in Settings > Metadata and subtitles.",
                    isLimit = true,
                )
            }
            val token = decode<LoginResult>(response).token
                ?: throw SubtitleProviderException("Couldn't sign in to OpenSubtitles.", isLimit = true)
            login = Login(user, password, token)
            token
        }
    }

    private fun HttpRequestBuilder.setLogin(
        user: String,
        password: String,
    ) {
        method = HttpMethod.Post
        contentType(ContentType.Application.Json)
        setBody(
            buildJsonObject {
                put("username", user)
                put("password", password)
            }.toString(),
        )
    }

    /**
     * Why these can't be used, null when they can.
     *
     * @param user empty without an account, like [password].
     */
    suspend fun findProblem(
        key: String,
        user: String,
        password: String,
    ): String? =
        try {
            val hasAccount = user.isNotEmpty()
            val response = request(if (hasAccount) "login" else "infos/formats", key) { if (hasAccount) setLogin(user, password) }
            when {
                response.status.isSuccess() -> null
                hasAccount && response.status in LOGIN_FAILURES -> "OpenSubtitles rejected the username or password."
                response.status in KEY_FAILURES -> "OpenSubtitles rejected the API key."
                else -> response.toException().message
            }
        } catch (e: SubtitleProviderException) {
            e.message
        }

    /** @param expects failures that the caller handles. */
    private suspend fun send(
        path: String,
        expects: Set<HttpStatusCode> = emptySet(),
        configure: HttpRequestBuilder.() -> Unit,
    ): HttpResponse {
        findProblem()?.let { throw SubtitleProviderException(it, isLimit = true) }
        val response = request(path, findKey(), configure)
        if (!response.status.isSuccess() && response.status !in expects) throw response.toException()
        return response
    }

    private suspend fun request(
        path: String,
        key: String,
        configure: HttpRequestBuilder.() -> Unit,
    ): HttpResponse =
        connect {
            http.request {
                url("$API/$path")
                header("Api-Key", key)
                header(HttpHeaders.UserAgent, USER_AGENT)
                header(HttpHeaders.Accept, ContentType.Application.Json)
                configure()
            }
        }

    private suspend fun <T> connect(block: suspend () -> T): T =
        try {
            withTimeout(TIMEOUT) { block() }
        } catch (e: TimeoutCancellationException) {
            throw SubtitleProviderException("OpenSubtitles took too long to respond. Try again later.", isLimit = true, e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SubtitleProviderException) {
            throw e
        } catch (e: Exception) {
            throw SubtitleProviderException("Couldn't reach OpenSubtitles. Try again later.", isLimit = true, e)
        }

    private suspend fun HttpResponse.toException(): SubtitleProviderException {
        val failure = runCatching { json.decodeFromString<Failure>(bodyAsText()) }.getOrNull()
        return when (status.value) {
            401, 403 -> {
                SubtitleProviderException("OpenSubtitles rejected the API key in Settings > Metadata and subtitles.", isLimit = true)
            }

            406 -> {
                val reset = failure?.resetTime?.let { " Try again in $it." }.orEmpty()
                SubtitleProviderException(
                    "You've reached today's download limit on OpenSubtitles.$reset",
                    isLimit = true,
                )
            }

            429 -> {
                SubtitleProviderException("OpenSubtitles received too many requests. Try again in a minute.", isLimit = true)
            }

            404, 410 -> {
                SubtitleProviderException("These subtitles are no longer available.")
            }

            in 500..599 -> {
                SubtitleProviderException("OpenSubtitles is currently unavailable. Try again later.", isLimit = true)
            }

            else -> {
                SubtitleProviderException("OpenSubtitles returned an error (${status.value}).")
            }
        }
    }

    private suspend inline fun <reified T> decode(response: HttpResponse): T {
        val text = connect { response.bodyAsText() }
        return try {
            json.decodeFromString<T>(text)
        } catch (e: SerializationException) {
            throw SubtitleProviderException("OpenSubtitles sent an unexpected response. Try again later.", cause = e)
        } catch (e: IllegalArgumentException) {
            throw SubtitleProviderException("OpenSubtitles sent an unexpected response. Try again later.", cause = e)
        }
    }

    private fun Attributes.toSubtitle(wantedLanguage: String): OnlineSubtitle? {
        // Movies on several discs have a file for each, which don't fit to one video.
        val file = files.singleOrNull()?.fileId ?: return null
        return OnlineSubtitle(
            provider = id,
            fileId = file.toString(),
            language = normalizeLanguage(language) ?: wantedLanguage,
            release = release?.trim()?.ifEmpty { null } ?: files.single().fileName,
            isExactMatch = isHashMatch == true,
            isForced = isForeignPartsOnly == true,
            isHearingImpaired = isHearingImpaired == true,
            isMachineTranslated = isAiTranslated == true || isMachineTranslated == true,
            downloads = downloads ?: 0,
        )
    }
}

/** The timing only fits to one version of a video, whose name has the most words in common. */
private fun bestFirst(fileName: String): Comparator<OnlineSubtitle> {
    fun String.words() = lowercase().split(WORD_SEPARATOR).filter(String::isNotEmpty).toSet()
    val words = fileName.substringBeforeLast('.').words()
    return compareByDescending(OnlineSubtitle::isExactMatch)
        .thenBy(OnlineSubtitle::isMachineTranslated)
        .thenBy(OnlineSubtitle::isForced)
        .thenByDescending { subtitle ->
            subtitle.release
                .orEmpty()
                .words()
                .count(words::contains)
        }.thenByDescending(OnlineSubtitle::downloads)
}

@Serializable
private class SearchResult(
    val data: List<Entry> = emptyList(),
)

@Serializable
private class Entry(
    val attributes: Attributes,
)

@Serializable
private class Attributes(
    val language: String? = null,
    val release: String? = null,
    @SerialName("download_count")
    val downloads: Int? = null,
    @SerialName("moviehash_match")
    val isHashMatch: Boolean? = null,
    @SerialName("hearing_impaired")
    val isHearingImpaired: Boolean? = null,
    @SerialName("foreign_parts_only")
    val isForeignPartsOnly: Boolean? = null,
    @SerialName("ai_translated")
    val isAiTranslated: Boolean? = null,
    @SerialName("machine_translated")
    val isMachineTranslated: Boolean? = null,
    val files: List<SubtitleFile> = emptyList(),
)

@Serializable
private class SubtitleFile(
    @SerialName("file_id")
    val fileId: Long,
    @SerialName("file_name")
    val fileName: String? = null,
)

@Serializable
private class Download(
    val link: String? = null,
)

@Serializable
private class LoginResult(
    val token: String? = null,
)

@Serializable
private class Failure(
    @SerialName("reset_time")
    val resetTime: String? = null,
)
