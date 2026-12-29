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

import anystream.db.LOGO_PROGRESS_SETTING
import anystream.db.SettingsDao
import anystream.db.TitleLogoDao
import anystream.db.TitlePosition
import anystream.di.ServerScope
import anystream.library.observability.NotificationBus
import anystream.metadata.core.LogoResult
import anystream.metadata.core.TitleLogos
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val BATCH_SIZE = 50

/** So many titles in a row without an answer mean that the provider is away. */
private const val MAX_FAILURES = 3
private const val MAX_ROUNDS = 7
private val MAX_PROVIDER_DELAY = 6.hours

/** Tests can't wait this long. */
internal class LogoPace(
    val start: Duration = 1.minutes,
    /** At most one request in this time. */
    val request: Duration = 1.seconds,
    val whileBusy: Duration = 10.seconds,
    /** Titles that are just added are requested by themselves. */
    val untilOverlooked: Duration = 1.minutes,
    val whileDone: Duration = 10.minutes,
    val providerDelay: Duration = 5.minutes,
)

/**
 * Looks for the logos of titles, one after the other: first of those that were just loaded, then of new ones that were missed,
 * and last of everything that was there before, the newest first.
 */
@SingleIn(ServerScope::class)
class LogoScheduler internal constructor(
    private val logos: TitleLogos,
    private val dao: TitleLogoDao,
    private val settings: SettingsDao,
    private val work: BackgroundWork,
    private val notifications: NotificationBus,
    private val pace: LogoPace,
) {
    @Inject
    constructor(
        logos: TitleLogos,
        dao: TitleLogoDao,
        settings: SettingsDao,
        work: BackgroundWork,
        notifications: NotificationBus,
    ) : this(logos, dao, settings, work, notifications, LogoPace())

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Everything between them was asked for already, also before a restart. */
    private data class Progress(
        val newest: TitlePosition,
        val oldest: TitlePosition,
    )

    private var lastRequest: TimeMark? = null

    /** Since the start of the server, so that nothing is asked twice. */
    private val answered = mutableSetOf<MetadataId>()

    /** Titles in a row that the provider didn't answer for. */
    private val failed = mutableListOf<TitlePosition>()
    private var failedRounds = 0

    suspend fun run() {
        delay(pace.start)
        var nextFill = TimeSource.Monotonic.markNow()
        while (true) {
            try {
                runRequests()
                val wait = -nextFill.elapsedNow()
                if (wait.isPositive()) {
                    withTimeoutOrNull(wait) { logos.awaitRequest() }
                } else {
                    nextFill = TimeSource.Monotonic.markNow() + fill()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to look for logos, trying again later", e)
                delay(pace.whileBusy)
            }
        }
    }

    private suspend fun runRequests() {
        while (true) {
            val (id, replaces) = logos.nextRequest() ?: return
            update(id, replaces)
        }
    }

    /** Looks for the next ones, and returns how long to wait before those after them. Requests come first. */
    private suspend fun fill(): Duration {
        var progress = loadProgress()
        val added = progress?.let { dao.findAfter(it.newest, Clock.System.now() - pace.untilOverlooked, BATCH_SIZE) }.orEmpty()
        val titles = added + dao.findBefore(progress?.oldest, BATCH_SIZE)
        if (titles.isEmpty()) return pace.whileDone

        failed.clear()
        for (title in titles) {
            while (dao.isLibraryBusy(Clock.System.now())) {
                if (logos.hasRequest) return ZERO
                delay(pace.whileBusy)
            }
            if (logos.hasRequest) return ZERO
            if (title.id !in answered && update(title.id, replaces = false) == LogoResult.NO_ANSWER) {
                failed += title
                if (failed.size >= MAX_FAILURES shl failedRounds) break
                continue
            }
            // Something is wrong with those before it, but the provider isn't away.
            (failed + title).forEach { progress = progress.with(it, isAdded = it in added) }
            settings.saveLogoProgress(checkNotNull(progress).format())
            failed.forEach { logos.request(it.id) }
            failed.clear()
            failedRounds = 0
        }
        return if (failed.isEmpty()) ZERO else findProviderDelay()
    }

    private fun Progress?.with(
        title: TitlePosition,
        isAdded: Boolean,
    ): Progress =
        when {
            this == null -> Progress(title, title)
            isAdded -> copy(newest = title)
            else -> copy(oldest = title)
        }

    /** The next round starts with the same titles and tries more of them, in case the provider only has a problem with these. */
    private fun findProviderDelay(): Duration {
        val duration = minOf(pace.providerDelay * (1 shl failedRounds), MAX_PROVIDER_DELAY)
        failedRounds = minOf(failedRounds + 1, MAX_ROUNDS)
        logger.info("The metadata provider doesn't answer, looking for more logos in {}", duration)
        return duration
    }

    private suspend fun update(
        id: MetadataId,
        replaces: Boolean,
    ): LogoResult {
        val result = logos.update(id, replaces, ::awaitTurn)
        if (result != LogoResult.NO_ANSWER) answered += id
        if (result == LogoResult.SAVED) {
            notifications.emit(Notification.MediaImageChanged(id, ImageType.LOGO, System.currentTimeMillis()))
        }
        return result
    }

    private suspend fun awaitTurn() {
        work.awaitResume()
        work.awaitIdleProcessor()
        // Somebody can have paused it meanwhile.
        work.awaitResume()
        lastRequest?.let { delay(pace.request - it.elapsedNow()) }
        lastRequest = TimeSource.Monotonic.markNow()
    }

    private suspend fun loadProgress(): Progress? {
        val positions = settings
            .getText(LOGO_PROGRESS_SETTING)
            .split(' ')
            .chunked(2)
            .mapNotNull { parts -> Instant.parseOrNull(parts[0])?.let { TitlePosition(it, MetadataId(parts.getOrElse(1) { "" })) } }
        return if (positions.size == 2) Progress(positions[0], positions[1]) else null
    }

    private fun Progress.format(): String = "${newest.addedAt} ${newest.id} ${oldest.addedAt} ${oldest.id}"
}
