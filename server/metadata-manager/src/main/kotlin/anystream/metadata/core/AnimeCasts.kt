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

import anystream.commands.WorkerOutcome
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.db.TitleCastDao
import anystream.db.TitleSearchDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** After the last one the title waits for its next refresh. */
private val PAUSES = listOf(1.minutes, 15.minutes, 2.hours, 12.hours, 2.days)

/** @property isChanged whether the title has another cast now. */
class CastUpdate(
    val metadataId: MetadataId,
    val isChanged: Boolean,
)

/**
 * Gives anime the voice actors of the original and of the dub in the language of the server. [MetadataWriter] requests them
 * whenever it saves an anime, and nothing waits for them.
 */
@SingleIn(ServerScope::class)
@Inject
class AnimeCasts(
    private val requests: TitleCastDao,
    private val metadataDao: MetadataDao,
    private val searchDao: TitleSearchDao,
    private val settings: SettingsDao,
    private val chain: ProviderChain,
    private val writer: MetadataWriter,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Asks for the cast of the title that waits the longest. Null when there is none. */
    suspend fun updateNext(now: Instant = Clock.System.now()): CastUpdate? {
        val request = requests.findDue(now) ?: return null
        val answer = try {
            update(request.metadataId, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to update the cast of {}", request.metadataId, e)
            Answer(retryAt = now)
        }
        val pause = PAUSES.getOrNull(request.attempts)
        if (answer.retryAt == null || pause == null) {
            requests.finish(request)
        } else {
            requests.postpone(request, maxOf(answer.retryAt, now + pause))
        }
        return CastUpdate(request.metadataId, answer.isChanged)
    }

    private class Answer(
        /** The earliest time to ask again, null when there is nothing more to expect. */
        val retryAt: Instant? = null,
        val isChanged: Boolean = false,
    )

    private suspend fun update(
        id: MetadataId,
        now: Instant,
    ): Answer {
        // Somebody can have said since that it isn't anime.
        if (!searchDao.isAnime(id)) return Answer()
        val remoteId = metadataDao.find(id)?.remoteId?.let(RemoteId::parse) ?: return Answer()
        val provider = chain.resolve(remoteId) ?: return Answer()
        return when (val found = provider.findCast(remoteId, settings.get(ServerSettings.Language))) {
            is WorkerOutcome.Success -> {
                val cast = found.value ?: return Answer()
                Answer(retryAt = now.takeUnless { cast.isComplete }, isChanged = writer.writeCast(remoteId, id, cast))
            }

            is WorkerOutcome.Failure.NotReady -> {
                Answer(retryAt = Instant.fromEpochMilliseconds(found.retryAt))
            }

            is WorkerOutcome.Failure -> {
                logger.debug("No voice actors for {}: {}", id, found)
                Answer()
            }
        }
    }
}
