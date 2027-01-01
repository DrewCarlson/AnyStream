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
package anystream.service.files

import anystream.db.MediaLinkDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.Permission
import anystream.models.SessionId
import anystream.util.SqlSessionStorage
import anystream.util.findAccess
import anystream.util.secureRandom
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** Long enough to continue the download of a large file. */
private val LINK_LIFETIME = 1.days

/** As long as the id of a session, so that logs never show it. */
private const val TOKEN_BYTES = 32

/**
 * Addresses for the downloads of a browser, which can't send a session with them. Each is for one file, and only works as long as
 * the session exists that asked for it and its user is an administrator.
 */
@SingleIn(ServerScope::class)
@Inject
class FileDownloadLinks(
    private val mediaLinkDao: MediaLinkDao,
    private val accessDao: UserAccessDao,
    private val sessionStorage: SqlSessionStorage,
    private val clock: Clock,
) {
    /** What a link leads to. */
    class FileDownload(
        val mediaLink: MediaLink,
        internal val sessionId: SessionId,
    )

    private class Link(
        val mediaLinkId: MediaLinkId,
        val sessionId: SessionId,
        val expiresAt: Instant,
    )

    private val links = ConcurrentHashMap<String, Link>()

    /** @return the token for [find]. */
    fun create(
        mediaLinkId: MediaLinkId,
        sessionId: SessionId,
    ): String {
        val now = clock.now()
        links.values.removeIf { it.expiresAt <= now }
        val token = secureRandom.nextBytes(TOKEN_BYTES).toHexString()
        links[token] = Link(mediaLinkId, sessionId, now + LINK_LIFETIME)
        return token
    }

    suspend fun find(token: String): FileDownload? {
        val link = links[token]?.takeIf { it.expiresAt > clock.now() } ?: return null
        return find(link.mediaLinkId, link.sessionId)?.let { FileDownload(it, link.sessionId) }
    }

    /** Also true for a download that takes longer than its link works. */
    suspend fun isAllowed(download: FileDownload): Boolean = find(download.mediaLink.id, download.sessionId) != null

    private suspend fun find(
        id: MediaLinkId,
        sessionId: SessionId,
    ): MediaLink? {
        val session = sessionStorage.find(sessionId) ?: return null
        if (!Permission.check(Permission.Global, session.permissions)) return null
        return mediaLinkDao.findById(id, accessDao.findAccess(session))
    }
}
