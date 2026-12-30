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
package anystream.presentation.prepared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.PreparedVersionsResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.label
import anystream.presentation.media.inViewingOrder
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 3.seconds
private const val MAX_VERSIONS = 50

/** Loads the versions of the chosen target again and again while it is open, to show the progress. */
@Composable
internal fun producePreparedVersions(
    client: AnyStreamClient,
    targets: List<PreparedTarget>,
    isOpen: Boolean,
    onDismiss: () -> Unit,
): PreparedVersionsModel? {
    val scope = rememberCoroutineScope()
    if (!isOpen) return null

    var target by remember { mutableStateOf(targets.first()) }
    var response by remember(target) { mutableStateOf<PreparedVersionsResponse?>(null) }
    var failure by remember(target) { mutableStateOf<String?>(null) }
    var message by remember(target) { mutableStateOf<String?>(null) }
    var changes by remember { mutableIntStateOf(0) }
    LaunchedEffect(target, changes) {
        while (true) {
            try {
                response = client.preparedVersions.list(target.id, limit = MAX_VERSIONS)
                failure = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // What is shown stays.
                if (response == null) failure = e.toFailure()
            }
            delay(REFRESH_INTERVAL)
        }
    }

    fun change(
        failedMessage: String,
        request: suspend () -> String?,
    ) {
        message = null
        // Closing it doesn't take it back.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                message = try {
                    request()
                } catch (_: Throwable) {
                    failedMessage
                }
                changes++
            }
        }
    }

    val loaded = response
    val versions = remember(loaded) { loaded?.toModels() }
    return PreparedVersionsModel(
        targets = targets,
        target = target,
        versions = versions,
        moreCount = if (loaded != null) loaded.total - loaded.versions.size else 0,
        qualities = loaded?.qualities.orEmpty(),
        waitingFor = loaded?.waitingFor,
        failure = failure,
        message = message,
        onSelectTarget = { target = it },
        onOrder = { quality ->
            change("Couldn't add the version.") { orderedMessage(client.preparedVersions.order(quality, target.id)) }
        },
        onRetry = { version ->
            change("Couldn't retry the version.") {
                client.preparedVersions.retry(version.id)
                null
            }
        },
        onDelete = { version ->
            change("Couldn't delete the version.") {
                client.preparedVersions.delete(version.id)
                null
            }
        },
        onDismiss = onDismiss,
    )
}

/** On a page of a show its seasons can be chosen, too. */
internal fun MediaLookupResponse.preparedTargets(): List<PreparedTarget> =
    when (this) {
        is MovieResponse -> listOf(PreparedTarget(movie.id, movie.title))

        is EpisodeResponse -> listOf(PreparedTarget(episode.id, episode.name))

        is SeasonResponse -> listOf(PreparedTarget(season.id, season.label))

        is TvShowResponse -> listOf(PreparedTarget(tvShow.id, "All seasons")) +
            seasons.inViewingOrder().map { PreparedTarget(it.id, it.label) }
    }

fun orderedMessage(added: Int): String =
    when (added) {
        0 -> "Nothing to add. These versions already exist or there's no video."
        1 -> "Added a version to the queue."
        else -> "Added $added versions to the queue."
    }

/** Older servers answer unknown paths with the web client. */
private fun Throwable.toFailure(): String =
    when (this) {
        is NoTransformationFoundException -> "Update your server to create optimized versions."
        else -> "Couldn't load the optimized versions."
    }
