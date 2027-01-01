/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.presentation.podcast

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.MetadataId
import anystream.models.api.ImportPodcastsResponse
import anystream.models.api.Podcast
import anystream.models.api.PodcastEpisode
import anystream.models.api.PodcastProblem
import anystream.models.api.PodcastResponse
import anystream.models.api.PodcastsResponse
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.toDateString
import anystream.presentation.music.MusicState
import anystream.presentation.music.loadDetails
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

data class PodcastsScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    val onSubscribe: (podcastId: MetadataId) -> Unit = {},
)

data class PodcastsScreenModel(
    val state: MusicState<PodcastsResponse>,
    val subscribing: SubscribeModel = SubscribeModel(),
    /** Adds the podcasts of an OPML file. */
    val onImport: (opml: String) -> Unit = {},
    /** The player has changed the position of an episode. */
    val onPlayed: () -> Unit = {},
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

/** The dialog that asks for the address of a podcast. */
data class SubscribeModel(
    val isOpen: Boolean = false,
    val isWorking: Boolean = false,
    val problem: String? = null,
    val onOpen: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onSubmit: (url: String) -> Unit = {},
)

@SingleIn(AppScope::class)
@Inject
class PodcastsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<PodcastsScreenProps, PodcastsScreenModel> {
    @Composable
    override fun model(props: PodcastsScreenProps): PodcastsScreenModel {
        val scope = rememberCoroutineScope()
        var revision by remember { mutableIntStateOf(0) }
        var message by remember { mutableStateOf<String?>(null) }
        return PodcastsScreenModel(
            state = loadDetails(client, Unit, props.lastLoaded, { null }, revision) { client.podcasts.getAll() },
            subscribing = subscribeModel { id ->
                revision += 1
                props.onSubscribe(id)
            },
            onImport = { opml ->
                scope.launch {
                    message = try {
                        val result = client.podcasts.import(opml)
                        revision += 1
                        result.message
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        when ((e as? AnyStreamClientException)?.response?.status) {
                            HttpStatusCode.UnprocessableEntity -> "This file isn't a list of podcasts. Choose an OPML file."
                            HttpStatusCode.PayloadTooLarge -> "This file is too large."
                            else -> "Couldn't import the podcasts."
                        }
                    }
                }
            },
            onPlayed = { revision += 1 },
            message = message,
            onMessageShown = { message = null },
        )
    }

    @Composable
    private fun subscribeModel(onSubscribe: (MetadataId) -> Unit): SubscribeModel {
        val scope = rememberCoroutineScope()
        var isOpen by remember { mutableStateOf(false) }
        var isWorking by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf<String?>(null) }
        return SubscribeModel(
            isOpen = isOpen,
            isWorking = isWorking,
            problem = problem,
            onOpen = {
                problem = null
                isOpen = true
            },
            onClose = { isOpen = false },
            onSubmit = submit@{ url ->
                if (isWorking || url.isBlank()) return@submit
                isWorking = true
                problem = null
                scope.launch {
                    try {
                        val response = client.podcasts.subscribe(url)
                        val podcast = response.podcast
                        if (podcast == null) {
                            problem = (response.problem ?: PodcastProblem.UNREACHABLE).message
                        } else {
                            isOpen = false
                            onSubscribe(podcast.id)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        problem = "Couldn't add the podcast. Check your connection and try again."
                    } finally {
                        isWorking = false
                    }
                }
            },
        )
    }
}

data class PodcastScreenProps(
    val podcastId: MetadataId,
    val lastLoaded: LastLoaded = LastLoaded(),
    val onUnsubscribed: () -> Unit = {},
)

data class PodcastScreenModel(
    val state: MusicState<PodcastResponse>,
    val onUnsubscribe: () -> Unit = {},
    val onPlayedChange: (episodeId: MetadataId, isPlayed: Boolean) -> Unit = { _, _ -> },
    /** The player has changed the position of an episode. */
    val onPlayed: () -> Unit = {},
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

@SingleIn(AppScope::class)
@Inject
class PodcastScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<PodcastScreenProps, PodcastScreenModel> {
    @Composable
    override fun model(props: PodcastScreenProps): PodcastScreenModel {
        val scope = rememberCoroutineScope()
        var revision by remember { mutableIntStateOf(0) }
        var message by remember { mutableStateOf<String?>(null) }

        fun change(
            failure: String,
            work: suspend () -> Unit,
        ) {
            scope.launch {
                try {
                    work()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    message = failure
                }
            }
        }
        return PodcastScreenModel(
            state = loadDetails(client, props.podcastId, props.lastLoaded, { null }, revision) { client.podcasts.get(props.podcastId) },
            onUnsubscribe = {
                change("Couldn't unsubscribe.") {
                    client.podcasts.unsubscribe(props.podcastId)
                    props.onUnsubscribed()
                }
            },
            onPlayedChange = { episodeId, isPlayed ->
                change("Couldn't save your change. Try again.") {
                    client.audiobooks.setFinished(episodeId, isPlayed)
                    revision += 1
                }
            },
            onPlayed = { revision += 1 },
            message = message,
            onMessageShown = { message = null },
        )
    }
}

private val ImportPodcastsResponse.message: String
    get() {
        val addedText = if (added == 1) "Added 1 podcast." else "Added $added podcasts."
        return when {
            omitted > 0 && added == 0 -> PodcastProblem.TOO_MANY.message
            omitted == 1 -> "$addedText 1 more wasn't added, because you've reached the podcast limit."
            omitted > 1 -> "$addedText $omitted more weren't added, because you've reached the podcast limit."
            added == 0 -> "This file doesn't have any new podcasts."
            else -> "$addedText Episodes will appear soon."
        }
    }

private val PodcastProblem.message: String
    get() = when (this) {
        PodcastProblem.INVALID_ADDRESS -> "Enter the address of the podcast's RSS feed, like https://example.com/feed.xml."
        PodcastProblem.UNREACHABLE -> "The server couldn't load this address. Check it and try again."
        PodcastProblem.NO_PODCAST -> "There's no podcast at this address. Use the link to its RSS feed."
        PodcastProblem.NOT_ALLOWED -> "Your age limit doesn't allow this podcast."
        PodcastProblem.TOO_MANY -> "You've reached the podcast limit. Unsubscribe from one first."
    }

/** Like "3 new episodes", or who makes it. */
val Podcast.subtitle: String
    get() = when (newCount) {
        0 -> author.orEmpty()
        1 -> "1 new episode"
        else -> "$newCount new episodes"
    }

/** When it was published and how long it is, or how much is left. */
val PodcastEpisode.details: String
    get() {
        val progress = progress
        val isStarted = progress != null && !progress.isFinished
        val length = when {
            duration < 1.minutes -> null
            isStarted -> "${maxOf(duration - progress.position, 1.minutes).toSentence()} left"
            else -> duration.toSentence()
        }
        return listOfNotNull(publishedAt.toDateString(), length, "Played".takeIf { progress?.isFinished == true }).joinToString(" · ")
    }

/** Like "12 days, 4 hours" or "1 hour, 20 minutes". */
internal fun Duration.toSentence(): String =
    toComponents { days, hours, minutes, _, _ ->
        val parts = if (days > 0) {
            listOf(days to "day", hours.toLong() to "hour")
        } else {
            listOf(hours.toLong() to "hour", minutes.toLong() to "minute")
        }
        parts
            .filter { (count, _) -> count > 0 }
            .joinToString { (count, unit) -> if (count == 1L) "1 $unit" else "$count ${unit}s" }
            .ifEmpty { "Less than a minute" }
    }

/** How much of it was played, null when it isn't started, played or of unknown length. */
val PodcastEpisode.playedShare: Float?
    get() {
        val current = progress?.takeUnless { it.isFinished } ?: return null
        return if (duration.isPositive()) (current.position / duration).toFloat().coerceIn(0f, 1f) else null
    }
