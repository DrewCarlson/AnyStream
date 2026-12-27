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
package anystream.components.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.Toaster
import anystream.models.Permission
import anystream.models.api.ActivitySnapshot
import anystream.presentation.statistics.toClock
import anystream.routing.OverviewPage
import anystream.screens.settings.overviewAddress
import kotlinx.browser.localStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.js.Date
import kotlin.js.dateLocaleOptions
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal val ACTIVITY_PAGE = overviewAddress(OverviewPage.ACTIVITY)
internal const val SEEN_PROBLEMS_KEY = "activity_seen"

/** Those who see at least a part of the activity. */
internal val ACTIVITY_PERMISSIONS = setOf<Permission>(Permission.ConfigureSystem, Permission.ManageCollection)

/** Null when the server doesn't send it. A new connection starts without one, for which nothing should disappear. */
@Composable
internal fun rememberActivitySnapshot(): ActivitySnapshot? {
    val client = LocalAnyStreamClient.current
    val current by client.activityStatus.snapshot.collectAsState()
    var last by remember { mutableStateOf(current) }
    LaunchedEffect(current) {
        if (current == null) delay(2.seconds)
        last = current
    }
    return current ?: last
}

/** The menu only points out problems until the page with them was opened in this browser. */
internal object SeenProblems {
    private var newest by mutableStateOf(
        localStorage.getItem(SEEN_PROBLEMS_KEY)?.let { runCatching { Instant.parse(it) }.getOrNull() },
    )

    fun hasNew(snapshot: ActivitySnapshot): Boolean {
        val found = snapshot.attentionAt
        val seen = newest
        return snapshot.attentionCount > 0 && found != null && (seen == null || found > seen)
    }

    fun markSeen(snapshot: ActivitySnapshot) {
        if (!hasNew(snapshot)) return
        newest = snapshot.attentionAt
        localStorage.setItem(SEEN_PROBLEMS_KEY, snapshot.attentionAt.toString())
    }
}

/** One request at a time, and a message when it didn't work. */
internal class ActivityRequests(
    private val scope: CoroutineScope,
    private val toaster: Toaster,
) {
    var isBusy by mutableStateOf(false)
        private set

    fun run(
        failure: String,
        request: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                toaster.show(failure, ToastLevel.Error)
            } finally {
                isBusy = false
            }
        }
    }
}

@Composable
internal fun rememberActivityRequests(): ActivityRequests {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    return remember(toaster) { ActivityRequests(scope, toaster) }
}

/** When something is planned, like "14:32". The date is only needed when it takes more than a day. */
internal fun Instant.toPlannedTime(): String = toShortText(hasDate = this - Clock.System.now() >= 24.hours)

/** When something was done, like "14:02", or "Dec 24, 14:02" on another day. */
internal fun Instant.toFinishedTime(): String = toShortText(hasDate = Date(toEpochMilliseconds()).toDateString() != Date().toDateString())

private fun Instant.toShortText(hasDate: Boolean): String =
    if (hasDate) {
        val date = Date(toEpochMilliseconds()).toLocaleDateString(
            emptyArray<String>(),
            dateLocaleOptions {
                day = "numeric"
                month = "short"
            },
        )
        "$date, ${toClock()}"
    } else {
        toClock()
    }
