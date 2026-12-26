/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.MediaEditApiClient
import anystream.models.MetadataId
import anystream.models.api.DEFAULT_EPISODE_ORDER
import anystream.models.api.EpisodeOrderOption
import anystream.models.api.EpisodeOrderSource
import anystream.models.api.EpisodeOrdersResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val REFRESH_INTERVAL = 2.seconds
private val MAX_UPDATE_TIME = 3.minutes

/** The ways to arrange the episodes of a show in seasons, to choose from. */
@Immutable
data class EpisodeOrdersModel(
    /** The first one leaves the choice to the server. */
    val choices: List<EpisodeOrderChoice>,
    /** Have to be shown with the [choices]. */
    val sources: List<EpisodeOrderSource> = emptyList(),
    /** While the episodes are moved. Nothing else can be chosen then. */
    val isUpdating: Boolean = false,
    /** What came of the last change. */
    val message: String? = null,
    val onChoose: (EpisodeOrderChoice) -> Unit = {},
    /** Matches the files by the numbers of the chosen order, null when they are already. */
    val onMatchFiles: (() -> Unit)? = null,
    val onDismiss: () -> Unit = {},
)

data class EpisodeOrderChoice(
    /** Null for the automatic one. */
    val option: EpisodeOrderOption?,
    val name: String,
    val detail: String,
    val isSelected: Boolean,
)

/** @property onOpen null when there is nothing to choose from. */
internal class EpisodeOrders(
    val model: EpisodeOrdersModel?,
    val onOpen: (() -> Unit)?,
)

/**
 * @param showId null for other titles, and for users who can't change them.
 * @param onMove when the episodes are in other seasons, also after it was closed.
 * @param onFail when it was closed before a change failed.
 */
@Composable
internal fun produceEpisodeOrders(
    client: AnyStreamClient,
    showId: MetadataId?,
    onMove: () -> Unit,
    onFail: (String) -> Unit,
): EpisodeOrders {
    val scope = rememberCoroutineScope()
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnFail by rememberUpdatedState(onFail)
    var orders by remember(showId) { mutableStateOf<EpisodeOrdersResponse?>(null) }
    var isOpen by remember(showId) { mutableStateOf(false) }
    var isUpdating by remember(showId) { mutableStateOf(false) }
    var message by remember(showId) { mutableStateOf<String?>(null) }
    LaunchedEffect(showId) { orders = showId?.let { client.mediaEdit.awaitEpisodeOrders(it) } }
    val loaded = orders
    if (showId == null || loaded == null) return EpisodeOrders(model = null, onOpen = null)

    /** False when it takes too long. */
    suspend fun awaitUpdate(): Boolean =
        withTimeoutOrNull(MAX_UPDATE_TIME) {
            while (true) {
                try {
                    val current = client.mediaEdit.findEpisodeOrders(showId)
                    orders = current
                    if (!current.isUpdating) break
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // The change was accepted, only its progress isn't known.
                }
                delay(REFRESH_INTERVAL)
            }
        } != null

    fun change(
        doneMessage: String? = null,
        request: suspend () -> Unit,
    ) {
        if (isUpdating) return
        isUpdating = true
        message = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val failure = try {
                // Closing it doesn't take it back.
                withContext(NonCancellable) { request() }
                val isDone = awaitUpdate()
                currentOnMove()
                message = if (isDone) doneMessage else "This is taking longer than usual. Reload the page later to see the new order."
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                "Couldn't change the episode order. Check your connection and try again."
            }
            if (failure != null) {
                if (isOpen) {
                    message = failure
                } else {
                    currentOnFail(failure)
                }
            }
            isUpdating = false
        }
    }

    // Somebody else can have changed it.
    LaunchedEffect(isOpen) { if (isOpen && loaded.isUpdating) change {} }
    val chosen = loaded.options.find { it.id == loaded.current }.takeIf { loaded.isChosen }
    val model = EpisodeOrdersModel(
        choices = remember(loaded) { loaded.toChoices() },
        sources = loaded.sources,
        isUpdating = isUpdating,
        message = message,
        onChoose = { choice ->
            if (!choice.isSelected) {
                change {
                    val option = choice.option
                    if (option == null) client.mediaEdit.resetEpisodeOrder(showId) else client.mediaEdit.chooseEpisodeOrder(showId, option)
                }
            }
        },
        onMatchFiles = chosen?.takeIf { it.id != loaded.fileOrder }?.let {
            { change("The files are being matched again.") { client.mediaEdit.chooseEpisodeOrder(showId, it, matchFiles = true) } }
        },
        onDismiss = { isOpen = false },
    )
    return EpisodeOrders(
        model = model.takeIf { isOpen },
        onOpen = {
            message = null
            isOpen = true
        }.takeIf { loaded.options.size > 1 || loaded.isChosen },
    )
}

/** Waits until the provider is ready. Null when the server can't tell the orders. */
private suspend fun MediaEditApiClient.awaitEpisodeOrders(showId: MetadataId): EpisodeOrdersResponse? {
    while (true) {
        val response = try {
            return findEpisodeOrders(showId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            (e as? AnyStreamClientException)?.response
        }
        if (response?.status != HttpStatusCode.ServiceUnavailable) return null
        delay((response.headers[HttpHeaders.RetryAfter]?.toLongOrNull() ?: 10).coerceIn(2, 60).seconds)
    }
}

private fun EpisodeOrdersResponse.toChoices(): List<EpisodeOrderChoice> {
    val currentName = options.find { it.id == current }?.name
    val automatic = EpisodeOrderChoice(
        option = null,
        name = "Automatic",
        detail = listOfNotNull("Based on your file names", currentName?.takeIf { !isChosen }).joinToString(": "),
        isSelected = !isChosen,
    )
    return listOf(automatic) + options.map { option ->
        EpisodeOrderChoice(
            option = option,
            name = option.name,
            detail = listOfNotNull(
                "${count(option.seasonCount, "season")}, ${count(option.episodeCount, "episode")}",
                // Several sources can have an order with the same name.
                nameOfSource(option.source).takeIf { option.id != DEFAULT_EPISODE_ORDER },
            ).joinToString(" · "),
            isSelected = isChosen && option.id == current,
        )
    }
}

private fun count(
    count: Int,
    noun: String,
): String = if (count == 1) "1 $noun" else "$count ${noun}s"

/** What the source asks for, or just its name. */
val EpisodeOrderSource.label: String get() = text ?: nameOfSource(source)

/** The [label] with the address of the source, for clients that can't open it from everywhere. */
val EpisodeOrderSource.credit: String get() = listOfNotNull(label, url?.substringAfter("://")).joinToString("\n")

private fun nameOfSource(source: String): String =
    when (source) {
        "tmdb" -> "TMDB"
        "tvdb" -> "TheTVDB"
        else -> source
    }
