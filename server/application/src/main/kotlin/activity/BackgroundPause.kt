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
package anystream.activity

import anystream.db.PAUSED_UNTIL_SETTING
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.models.api.ActivityPauseRequest
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The saved value of a pause that only ends when somebody resumes the work. */
private const val UNTIL_RESUMED = "resumed"

/** The clock can be changed meanwhile. */
private val MAX_WAIT = 1.minutes

/** When the database couldn't be read. */
private val RETRY_INTERVAL = 10.seconds

data class PauseState(
    val isPaused: Boolean = false,
    /** Null until somebody resumes the work. */
    val until: Instant? = null,
)

/** Whether work in the background that isn't urgent has to wait. That is kept after a restart, and ends by itself. */
@SingleIn(ServerScope::class)
class BackgroundPause(
    private val settings: SettingsDao,
    scope: CoroutineScope,
    private val clock: Clock,
) {
    @Inject
    constructor(settings: SettingsDao, scope: CoroutineScope) : this(settings, scope, Clock.System)

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val current = MutableStateFlow(PauseState())
    private val lock = Mutex()

    val state: StateFlow<PauseState> = current.asStateFlow()

    private val loading = scope.launch { current.value = load() }

    init {
        scope.launch {
            loading.join()
            current.collectLatest { pause ->
                val until = pause.until ?: return@collectLatest
                while (true) {
                    val left = until - clock.now()
                    if (!left.isPositive()) break
                    delay(minOf(left, MAX_WAIT))
                }
                // A time in the past needs no change of the setting.
                current.compareAndSet(pause, PauseState())
            }
        }
    }

    /** Also right after the start of the server, when [state] isn't known yet. */
    suspend fun isPaused(): Boolean {
        loading.join()
        return current.value.isPaused
    }

    suspend fun set(request: ActivityPauseRequest) {
        loading.join()
        lock.withLock {
            val pause = createState(request.isPaused, request.until)
            settings.savePausedUntil(if (pause.isPaused) pause.until?.toString() ?: UNTIL_RESUMED else "")
            current.value = pause
        }
    }

    private suspend fun load(): PauseState =
        when (val saved = read()) {
            "" -> {
                PauseState()
            }

            UNTIL_RESUMED -> {
                createState(isPaused = true, until = null)
            }

            else -> {
                try {
                    createState(isPaused = true, until = Instant.parse(saved))
                } catch (e: IllegalArgumentException) {
                    logger.error("The saved pause of the work in the background can't be read", e)
                    PauseState()
                }
            }
        }

    /** Tries it until it works, as the work must not start while it may be paused. */
    private suspend fun read(): String {
        while (true) {
            try {
                return settings.getText(PAUSED_UNTIL_SETTING)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.error("Failed to find out whether work in the background is paused, trying again", e)
            }
            delay(RETRY_INTERVAL)
        }
    }

    private fun createState(
        isPaused: Boolean,
        until: Instant?,
    ): PauseState = if (isPaused && (until == null || until > clock.now())) PauseState(true, until) else PauseState()
}
