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
package anystream.acquisition.tracking

import anystream.acquisition.SecretStore
import anystream.acquisition.download.findMagnetHashes
import anystream.acquisition.download.findTorrentFileHashes
import anystream.acquisition.download.findTorrentFileName
import anystream.acquisition.provider.DownloadSource
import anystream.json
import io.ktor.http.parseQueryString
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.io.encoding.Base64

private const val MAX_NAME_LENGTH = 200
private const val NZB_START_BYTES = 65_536
private val NZB_NAME = Regex("""<meta\s+type="(?:name|title)"\s*>([^<]+)</meta>""", RegexOption.IGNORE_CASE)

private val VIDEO_ENDING = Regex("""\.(mkv|mp4|m4v|avi|mov|wmv|ts|m2ts|webm|mpe?g)$""", RegexOption.IGNORE_CASE)

/** Usenet releases can have their password in the name, like `Movie{{password}}` or `Movie password=...`. */
val RELEASE_PASSWORD = Regex("""\{\{(.+?)\}\}|\s+password\s*=\s*(\S.*)$""", RegexOption.IGNORE_CASE)

/** What a client needs for a download, as it's stored until the client has it. */
@Serializable
internal class StoredSource(
    private val magnetLink: String? = null,
    private val torrentFile: String? = null,
    private val nzbFile: String? = null,
    private val nzbLink: String? = null,
    val password: String? = null,
) {
    /** Null when it has nothing, or is damaged. */
    fun toSource(): DownloadSource? =
        try {
            readSource()
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun readSource(): DownloadSource? =
        when {
            magnetLink != null -> DownloadSource.ofMagnetLink(magnetLink)
            torrentFile != null -> DownloadSource.ofTorrentFile(Base64.decode(torrentFile))
            nzbFile != null -> DownloadSource.ofNzbFile(Base64.decode(nzbFile))
            nzbLink != null -> DownloadSource.ofNzbLink(nzbLink)
            else -> null
        }

    override fun toString(): String = "StoredSource"
}

internal fun SecretStore.encryptSource(
    source: DownloadSource,
    password: String?,
): String {
    val stored = StoredSource(
        magnetLink = source.magnetLink,
        torrentFile = source.torrentFile?.let(Base64::encode),
        nzbFile = source.nzbFile?.let(Base64::encode),
        nzbLink = source.nzbLink,
        password = password,
    )
    return encrypt(json.encodeToString(StoredSource.serializer(), stored))
}

/** Null when it can't be read, like in a backup from another server. */
internal fun SecretStore.decryptSource(text: String): StoredSource? =
    try {
        decrypt(text)?.let { json.decodeFromString(StoredSource.serializer(), it) }
    } catch (_: SerializationException) {
        null
    }

/** Those that a client can know the torrent by. */
internal fun DownloadSource.findHashes(): Set<String> =
    magnetLink?.let(::findMagnetHashes) ?: torrentFile?.let(::findTorrentFileHashes) ?: emptySet()

/** The name that the source itself has for the release. */
internal fun DownloadSource.findName(): String? {
    val link = magnetLink
    val torrent = torrentFile
    val nzb = nzbFile
    return when {
        link != null -> {
            runCatching { parseQueryString(link.substringAfter('?', ""))["dn"] }.getOrNull()
        }

        torrent != null -> {
            findTorrentFileName(torrent)
        }

        nzb != null -> {
            val start = nzb.decodeToString(0, minOf(nzb.size, NZB_START_BYTES))
            NZB_NAME
                .find(start)
                ?.groupValues
                ?.get(1)
                ?.replace("&amp;", "&")
        }

        else -> {
            null
        }
    }
}

internal fun findPassword(name: String): String? =
    RELEASE_PASSWORD
        .find(name)
        ?.groupValues
        ?.drop(1)
        ?.firstOrNull { it.isNotEmpty() }
        ?.trim()

/** Without the password, as the name is shown, and without the ending of a single file. Null when nothing is left. */
internal fun cleanReleaseTitle(name: String): String? =
    name
        .replace(RELEASE_PASSWORD, "")
        .filterNot(Char::isISOControl)
        .trim()
        .replace(VIDEO_ENDING, "")
        .take(MAX_NAME_LENGTH)
        .ifEmpty { null }
