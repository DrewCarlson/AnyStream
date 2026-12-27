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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AcquisitionsException
import anystream.models.ReleaseSearchId
import anystream.models.api.ReleaseSearchInfo
import anystream.models.api.SearchReleasesBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

private val POLL_INTERVAL = 1.seconds

/** Unanswered questions in a row, until the search counts as failed. */
private const val MAX_FAILED_POLLS = 5

/** A search and what came out of it. Can be kept while something else is shown. */
@Stable
class ReleaseSearch {
    internal class Request(
        val body: SearchReleasesBody,
    )

    internal var request by mutableStateOf<Request?>(null)
        private set
    internal var info by mutableStateOf<ReleaseSearchInfo?>(null)
    internal var failure by mutableStateOf<Throwable?>(null)
    internal val isSearching: Boolean get() = request != null && failure == null && info?.isRunning != false

    internal fun start(body: SearchReleasesBody) {
        info = null
        failure = null
        request = Request(body)
    }

    /** With what was asked before. */
    internal fun repeat() {
        request?.let { start(it.body) }
    }

    /** Runs the search as long as it's shown. One that has ended isn't repeated. */
    @Composable
    internal fun Run(client: AnyStreamClient) {
        val current = request
        LaunchedEffect(client, current) {
            if (current == null || !isSearching) return@LaunchedEffect
            var id: ReleaseSearchId? = null
            try {
                val started = client.acquisitions.startSearch(current.body)
                id = started.id
                info = started
                follow(client, started.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (request === current) failure = e
            } finally {
                val isUnfinished = info?.id == id && info?.isRunning == true
                if (request === current && isUnfinished && failure == null) info = null
                if (id != null && isUnfinished) withContext(NonCancellable) { client.cancel(id) }
            }
        }
    }

    private suspend fun follow(
        client: AnyStreamClient,
        id: ReleaseSearchId,
    ) {
        var failures = 0
        while (info?.isRunning == true) {
            delay(POLL_INTERVAL)
            try {
                info = client.acquisitions.getSearch(id)
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is AcquisitionsException || ++failures >= MAX_FAILED_POLLS) throw e
            }
        }
    }
}

/** The sites shouldn't be asked for something that nobody waits for. */
private suspend fun AnyStreamClient.cancel(id: ReleaseSearchId) {
    try {
        acquisitions.cancelSearch(id)
    } catch (_: Exception) {
        // It ends by itself.
    }
}
