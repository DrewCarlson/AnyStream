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
package anystream.jobs

import anystream.di.ServerScope
import anystream.library.workers.MetadataRefresher
import anystream.metadata.core.AnimeCasts
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Asks for the voice actors of anime one after the other, as a whole library can wait for them. */
@SingleIn(ServerScope::class)
class AnimeCastScheduler internal constructor(
    private val casts: AnimeCasts,
    private val refresher: MetadataRefresher,
    private val work: BackgroundWork,
    /** At most one request in this time. */
    private val betweenRequests: Duration,
    private val whileDone: Duration,
) {
    @Inject
    constructor(
        casts: AnimeCasts,
        refresher: MetadataRefresher,
        work: BackgroundWork,
    ) : this(casts, refresher, work, betweenRequests = 5.seconds, whileDone = 1.minutes)

    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun run() {
        while (true) {
            work.awaitResume()
            val hasAsked = try {
                val update = casts.updateNext()
                if (update?.isChanged == true) refresher.publishCast(update.metadataId)
                update != null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to look for voice actors, trying again later", e)
                false
            }
            delay(if (hasAsked) betweenRequests else whileDone)
        }
    }
}
