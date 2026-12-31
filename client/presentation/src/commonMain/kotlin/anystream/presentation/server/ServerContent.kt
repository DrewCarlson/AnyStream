/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.api.Notification
import anystream.presentation.core.LastLoaded
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

private val UPDATE_INTERVAL = 3.seconds

/** What a page shows. The former [value] stays while it is loaded again. */
@Stable
internal class ServerContent<T : Any>(
    private val fetch: suspend () -> T,
) {
    private val mutex = Mutex()
    var value: T? by mutableStateOf(null)
        private set
    var hasFailed by mutableStateOf(false)
        private set

    /** Whether the server refuses it to this user, which also [hasFailed]. */
    var isForbidden by mutableStateOf(false)
        private set

    /** For the first time. */
    val isLoading: Boolean get() = value == null && !hasFailed

    suspend fun load() =
        mutex.withLock {
            try {
                replace(fetch())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                hasFailed = true
                isForbidden = e.isForbidden
            }
        }

    fun replace(newValue: T) {
        value = newValue
        hasFailed = false
        isForbidden = false
    }
}

internal val Throwable.isForbidden: Boolean
    get() = (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.Forbidden

/** For a part of a page, which isn't there without its permission. Loads it once, and what was loaded before stays meanwhile. */
@Composable
internal fun <T : Any> LastLoaded.rememberPart(
    name: String,
    fetch: suspend () -> T,
): ServerContent<T>? {
    val content = at(name).rememberServerContent(fetch)
    LaunchedEffect(content) { content.load() }
    return content.takeUnless { it.isForbidden }
}

@Composable
internal fun <T : Any> LastLoaded.rememberServerContent(fetch: suspend () -> T): ServerContent<T> =
    remember(this) {
        @Suppress("UNCHECKED_CAST")
        (content as? ServerContent<T>) ?: ServerContent(fetch).also { content = it }
    }

/** Loads [content], and again after the notifications that are [about] it and after a lost connection. */
@Composable
internal fun KeepUpToDate(
    client: AnyStreamClient,
    content: ServerContent<*>,
    about: (Notification) -> Boolean,
) {
    val isAbout by rememberUpdatedState(about)
    LaunchedEffect(content) {
        client.notifications.notifications
            .onSubscription { emit(Notification.ResyncRequired) }
            .filter { it is Notification.SessionReady || it == Notification.ResyncRequired || isAbout(it) }
            .conflate()
            .collect {
                content.load()
                delay(UPDATE_INTERVAL)
            }
    }
}

/** One change at a time, which is finished even when the user leaves the page. */
@Stable
internal class ServerActions(
    private val scope: CoroutineScope,
) {
    var isRunning by mutableStateOf(false)
        private set
    private var message: String? by mutableStateOf(null)
    private var hasFailed by mutableStateOf(false)

    val feedback: ServerFeedback
        get() = ServerFeedback(message, onShown = { message = null }, isError = hasFailed)

    fun tell(text: String) {
        hasFailed = false
        message = text
    }

    fun tellProblem(text: String) {
        hasFailed = true
        message = text
    }

    /** @param action what to tell afterwards, or null when the page already shows it. */
    fun run(
        failure: String,
        action: suspend () -> String?,
    ) = run({ failure }, action)

    /** @param explain what to tell when it fails. */
    fun run(
        explain: (Throwable) -> String,
        action: suspend () -> String?,
    ) {
        if (isRunning) return
        isRunning = true
        scope.launch {
            try {
                val result = withContext(NonCancellable) { action() }
                hasFailed = false
                message = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                hasFailed = true
                message = explain(e)
            } finally {
                isRunning = false
            }
        }
    }
}
