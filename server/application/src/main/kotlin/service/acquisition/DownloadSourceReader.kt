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
package anystream.service.acquisition

import anystream.acquisition.download.findMagnetHashes
import anystream.acquisition.provider.DownloadSource
import anystream.acquisition.tracking.RELEASE_PASSWORD
import anystream.di.ServerScope
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.MAX_DOWNLOAD_FILE_BYTES
import anystream.service.podcast.readBytes
import anystream.util.MagnetRedirectException
import anystream.util.PublicHttp
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import io.ktor.http.parseQueryString
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import kotlin.io.encoding.Base64
import kotlin.time.Duration.Companion.seconds

private const val MAGNET = "magnet:"
private const val MAX_TORRENT_BYTES = 10 * 1024 * 1024

private const val MAX_NAME_LENGTH = 200
private const val NZB_START_BYTES = 4096
private val TIMEOUT = 30.seconds
private val FILE_ENDING = Regex("""\.(torrent|nzb)$""", RegexOption.IGNORE_CASE)

class AddedSource(
    val source: DownloadSource,
    /** Can end with a password, see [RELEASE_PASSWORD]. Null when only the source has one. */
    val name: String?,
)

/** Reads what a person wants to download. */
@SingleIn(ServerScope::class)
@Inject
class DownloadSourceReader(
    private val http: PublicHttp,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * Throws a [ClientDownloadsException] when it's neither a magnet link, nor a torrent or NZB file, or when the address of
     * one can't be loaded.
     */
    suspend fun read(
        link: String?,
        file: String?,
        fileName: String?,
    ): AddedSource {
        val address = link?.trim().orEmpty()
        val upload = file.orEmpty()
        val source = when {
            address.isEmpty() == upload.isEmpty() -> null
            upload.isNotEmpty() -> runCatching { Base64.Mime.decode(upload) }.getOrNull()?.let(::readUpload)
            else -> readMagnetLink(address) ?: load(address)
        } ?: throw ClientDownloadsException(ClientDownloadsProblem.INVALID_SOURCE)
        return AddedSource(source, cleanName(fileName) ?: cleanName(findMagnetName(address)))
    }

    private suspend fun load(address: String): DownloadSource? {
        if (!isWebAddress(address)) return null
        val content = try {
            get(address) { it.readBytes(MAX_DOWNLOAD_FILE_BYTES.toLong()) }
        } catch (e: MagnetRedirectException) {
            return readMagnetLink(e.link)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // The address, which can have a key of the user, is part of some messages.
            logger.info("Couldn't load a torrent or NZB file: {}", e::class.simpleName)
            throw ClientDownloadsException(ClientDownloadsProblem.NOT_LOADED)
        }
        return readFile(content)
    }

    /**
     * Only from public addresses. Throws a [MagnetRedirectException], or whatever else a connection can fail with.
     *
     * @param headers never leave the origin of the [address].
     */
    internal suspend fun <T : Any> get(
        address: String,
        method: HttpMethod = HttpMethod.Get,
        headers: Map<String, String> = emptyMap(),
        read: suspend (HttpResponse) -> T,
    ): T = withTimeout(TIMEOUT) { http.request(address, method, headers) { read(it) } }
}

internal fun isWebAddress(address: String): Boolean {
    if (address.any { it.isWhitespace() || it.isISOControl() }) return false
    return address.startsWith("http://", ignoreCase = true) || address.startsWith("https://", ignoreCase = true)
}

internal fun readUpload(content: ByteArray): DownloadSource? {
    if (content.size > MAX_DOWNLOAD_FILE_BYTES) throw ClientDownloadsException(ClientDownloadsProblem.FILE_TOO_LARGE)
    return readFile(content)
}

internal fun readMagnetLink(link: String): DownloadSource? =
    link.takeIf { findMagnetHashes(it).isNotEmpty() }?.let(DownloadSource::ofMagnetLink)

/** By the content, as the name and the type that websites send are often wrong. */
internal fun readFile(content: ByteArray): DownloadSource? =
    when {
        content.isTorrent() -> DownloadSource.ofTorrentFile(content).takeIf { content.size <= MAX_TORRENT_BYTES }
        content.isNzb() -> DownloadSource.ofNzbFile(content)
        else -> null
    }

/** A dictionary, whose first key starts with its length. */
private fun ByteArray.isTorrent(): Boolean =
    size > 2 && this[0] == 'd'.code.toByte() && this[1] in '0'.code..'9'.code && "4:info" in toString(Charsets.ISO_8859_1)

private fun ByteArray.isNzb(): Boolean {
    val start = copyOf(minOf(size, NZB_START_BYTES)).decodeToString().trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    return start.startsWith("<") && start.contains("<nzb", ignoreCase = true)
}

private fun findMagnetName(link: String): String? {
    if (!link.startsWith(MAGNET, ignoreCase = true)) return null
    return runCatching { parseQueryString(link.substringAfter('?', ""))["dn"] }.getOrNull()
}

/** The password can have slashes, and must not be cut or become a part of the name. */
private fun cleanName(name: String?): String? {
    val fullName = name?.trim()?.replace(FILE_ENDING, "") ?: return null
    val password = RELEASE_PASSWORD.find(fullName)?.value.orEmpty()
    val clean = fullName
        .replace(RELEASE_PASSWORD, "")
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .filterNot(Char::isISOControl)
        .trim()
        .replace(FILE_ENDING, "")
        .take(MAX_NAME_LENGTH)
    return (clean + password).ifBlank { null }
}
