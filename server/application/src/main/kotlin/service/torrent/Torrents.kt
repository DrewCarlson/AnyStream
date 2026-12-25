/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.service.torrent

import anystream.di.ServerScope
import anystream.models.api.TorrentProblem
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.slf4j.LoggerFactory
import qbittorrent.QBittorrentClient
import qbittorrent.QBittorrentException
import qbittorrent.models.GlobalTransferInfo
import qbittorrent.models.Torrent
import qbittorrent.models.TorrentFile
import java.io.IOException

class TorrentException(
    val problem: TorrentProblem,
    cause: Throwable? = null,
) : Exception("qBittorrent: $problem", cause)

/** The torrents in qBittorrent. Everything throws a [TorrentException] when it doesn't work. */
@SingleIn(ServerScope::class)
@Inject
class Torrents(
    /** Null when it isn't configured. */
    private val client: QBittorrentClient?,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    suspend fun getAll(): List<Torrent> = ask { getTorrents() }

    suspend fun getTransferInfo(): GlobalTransferInfo = ask { getGlobalTransferInfo() }

    suspend fun getFiles(hash: String): List<TorrentFile> = askAbout(hash) { getTorrentFiles(it) }

    /** Downloads into the default folder of qBittorrent. */
    suspend fun add(magnetUrl: String) {
        val url = magnetUrl.trim()
        val hashes = findMagnetHashes(url).ifEmpty { throw TorrentException(TorrentProblem.INVALID_MAGNET_LINK) }
        ask {
            if (getTorrents(hashes = hashes).isNotEmpty()) throw TorrentException(TorrentProblem.ALREADY_ADDED)
            addTorrent { urls.add(url) }
        }
    }

    suspend fun pause(hash: String) = askAbout(hash) { pauseTorrents(listOf(it)) }

    suspend fun resume(hash: String) = askAbout(hash) { resumeTorrents(listOf(it)) }

    suspend fun delete(
        hash: String,
        deleteFiles: Boolean,
    ) = askAbout(hash) { deleteTorrents(listOf(it), deleteFiles = deleteFiles) }

    /** qBittorrent accepts changes of torrents that it doesn't have. */
    private suspend fun <T> askAbout(
        hash: String,
        request: suspend QBittorrentClient.(hash: String) -> T,
    ): T {
        val known = parseTorrentHash(hash) ?: throw TorrentException(TorrentProblem.NOT_FOUND)
        return ask {
            if (getTorrents(hashes = listOf(known)).isEmpty()) throw TorrentException(TorrentProblem.NOT_FOUND)
            request(known)
        }
    }

    private suspend fun <T> ask(request: suspend QBittorrentClient.() -> T): T {
        val client = client ?: throw TorrentException(TorrentProblem.NOT_CONFIGURED)
        return try {
            client.request()
        } catch (e: TorrentException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val problem = problemOf(e)
            log.debug("qBittorrent couldn't be asked: {}", problem, e)
            throw TorrentException(problem, e)
        }
    }

    private fun problemOf(error: Exception): TorrentProblem {
        val status = (error as? QBittorrentException)?.response?.status
        return when {
            status == HttpStatusCode.Forbidden || status == HttpStatusCode.Unauthorized -> TorrentProblem.LOGIN_REFUSED
            status == null && (error is QBittorrentException || error is IOException) -> TorrentProblem.UNREACHABLE
            else -> TorrentProblem.UNEXPECTED_ANSWER
        }
    }
}
