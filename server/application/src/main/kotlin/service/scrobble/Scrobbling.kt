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
package anystream.service.scrobble

import anystream.db.QueuedScrobble
import anystream.db.ScrobbleDao
import anystream.di.ServerScope
import anystream.models.ScrobbleAccount
import anystream.models.UserId
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleLogin
import anystream.models.api.ScrobbleLoginState
import anystream.models.api.ScrobbleService
import anystream.service.scrobble.ScrobbleException.Reason
import anystream.service.user.ExpiringMap
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val LOGIN_TIMEOUT = 15.minutes
private val INTERVAL = 30.seconds

/** Last.fm takes no more at once. */
internal const val BATCH_SIZE = 50

/** Trakt allows one change per second. */
private val PAUSE = 1.seconds

private val MIN_WAIT = 1.minutes
private val MAX_WAIT = 6.hours

/** Sends what users watch and listen to where they have connected an account. */
@SingleIn(ServerScope::class)
@Inject
class Scrobbling(
    private val dao: ScrobbleDao,
    private val vault: CredentialsVault,
    private val listenBrainz: ListenBrainz,
    private val lastFm: LastFm,
    private val trakt: Trakt,
) {
    private class PendingLogin(
        val userId: UserId,
        val service: ScrobbleService,
        val secret: String,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val logins = ExpiringMap<PendingLogin>(LOGIN_TIMEOUT, TimeSource.Monotonic)

    private fun clientOf(service: ScrobbleService): ScrobbleClient =
        when (service) {
            ScrobbleService.TRAKT -> trakt
            ScrobbleService.LASTFM -> lastFm
            ScrobbleService.LISTENBRAINZ -> listenBrainz
        }

    /** Services that can't be used at the moment are only there when the user has an account. */
    suspend fun findConnections(userId: UserId): List<ScrobbleConnection> {
        val accounts = dao.findAccounts(userId).associateBy(ScrobbleAccount::service)
        val waiting = dao.countWaiting(userId)
        return ScrobbleService.entries.mapNotNull { service ->
            val account = accounts[service]
            when {
                account != null -> {
                    ScrobbleConnection(service, account.name, waiting[service] ?: 0, account.problem, account.isRejected)
                }

                clientOf(service).isAvailable() -> {
                    ScrobbleConnection(service)
                }

                else -> {
                    null
                }
            }
        }
    }

    /** @return why it wasn't possible, null when it was. */
    suspend fun connect(
        userId: UserId,
        service: ScrobbleService,
        token: String,
    ): String? {
        if (service != ScrobbleService.LISTENBRAINZ) return "${service.label} doesn't use tokens."
        return try {
            val account = listenBrainz.connect(token) ?: return "${service.label} rejected this token. Check it and try again."
            dao.connect(userId, service, account.name, vault.encrypt(account.credentials))
            null
        } catch (e: ScrobbleException) {
            e.message
        }
    }

    /** @return null when users can't sign in there. */
    internal suspend fun startLogin(
        userId: UserId,
        service: ScrobbleService,
    ): ScrobbleLogin? {
        val client = clientOf(service) as? PageLoginClient ?: return null
        if (!client.isAvailable()) return null
        val page = client.startLogin()
        val id = ObjectId.next()
        logins.put(id, PendingLogin(userId, service, page.secret))
        return ScrobbleLogin(id, page.url, page.code, page.interval.inWholeSeconds.toInt())
    }

    internal suspend fun checkLogin(
        userId: UserId,
        id: String,
    ): ScrobbleLoginState {
        val login = logins[id]?.takeIf { it.userId == userId } ?: return ScrobbleLoginState.ENDED
        val client = clientOf(login.service) as PageLoginClient
        return try {
            val account = client.finishLogin(login.secret) ?: return ScrobbleLoginState.WAITING
            dao.connect(userId, login.service, account.name, vault.encrypt(account.credentials))
            logins.remove(id)
            ScrobbleLoginState.CONNECTED
        } catch (e: ScrobbleException) {
            if (e.reason != Reason.LOGIN) throw e
            logins.remove(id)
            ScrobbleLoginState.ENDED
        }
    }

    suspend fun disconnect(
        userId: UserId,
        service: ScrobbleService,
    ) = dao.disconnect(userId, service)

    suspend fun run() {
        while (true) {
            try {
                sendWaiting()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Failed to send what users have watched and listened to", e)
            }
            delay(INTERVAL)
        }
    }

    internal suspend fun sendWaiting() {
        // One that doesn't answer must not hold up the others.
        coroutineScope {
            dao.findDue(Clock.System.now()).groupBy(ScrobbleAccount::service).values.forEach { accounts ->
                launch { accounts.forEach { sendWaiting(it) } }
            }
        }
    }

    private suspend fun sendWaiting(stored: ScrobbleAccount) {
        val client = clientOf(stored.service)
        if (!client.isAvailable()) return
        var account = stored
        try {
            var credentials = vault.decrypt(account.credentials) ?: throw loginRejected(account.service)
            client.refresh(credentials)?.let { refreshed ->
                val encrypted = vault.encrypt(refreshed)
                if (!dao.updateCredentials(account, encrypted)) return
                account = account.copy(credentials = encrypted)
                credentials = refreshed
            }
            while (true) {
                val waiting = dao.findWaiting(account, BATCH_SIZE)
                if (waiting.isNotEmpty()) send(client, credentials, waiting)
                if (waiting.size < BATCH_SIZE) break
                delay(PAUSE)
            }
            dao.saveResult(account)
        } catch (e: ScrobbleException) {
            logger.info("What a user has played was not sent: {}", e.message)
            val wait = maxOf(e.retryAfter ?: Duration.ZERO, waitAfter(account.failures))
            dao.saveResult(account, e.message, isRejected = e.reason == Reason.LOGIN, retryAt = Clock.System.now() + wait)
        }
    }

    /** Leaves out titles that the [client] never accepts, so that they don't hold up the others. */
    private suspend fun send(
        client: ScrobbleClient,
        credentials: String,
        scrobbles: List<QueuedScrobble>,
    ) {
        try {
            client.send(credentials, scrobbles)
        } catch (e: ScrobbleException) {
            if (e.reason != Reason.TITLES) throw e
            if (scrobbles.size > 1) {
                scrobbles.forEach { scrobble ->
                    delay(PAUSE)
                    send(client, credentials, listOf(scrobble))
                }
                return
            }
            logger.warn("{} It is left out: {}", e.message, scrobbles.single().title)
        }
        dao.removeWaiting(scrobbles.map(QueuedScrobble::id))
    }
}

/** Longer after each of the [failures] in a row. */
internal fun waitAfter(failures: Int): Duration = minOf(MIN_WAIT * (1 shl failures.coerceIn(0, 10)), MAX_WAIT)
