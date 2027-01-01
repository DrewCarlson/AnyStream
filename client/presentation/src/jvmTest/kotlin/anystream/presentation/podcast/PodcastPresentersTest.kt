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

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.api.AudiobookProgress
import anystream.models.api.Podcast
import anystream.models.api.PodcastEpisode
import anystream.models.api.PodcastProblem
import anystream.models.api.PodcastResponse
import anystream.models.api.PodcastsResponse
import anystream.models.api.SubscribeToPodcastResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.music.MusicState
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val PATH = "/api/podcasts"

private val podcast = Podcast(MetadataId("tea"), "Tea and Trains")
private val publishedAt = Instant.parse("2025-06-03T12:00:00Z")
private val episode = PodcastEpisode(MetadataId("first"), "First", podcast, publishedAt = publishedAt, duration = 90.minutes)

class PodcastPresentersTest :
    FunSpec({
        test("a podcast is added, and the dialog says what was wrong") {
            val server = FakeServer()
            var opened: MetadataId? = null
            var response = SubscribeToPodcastResponse(problem = PodcastProblem.NO_PODCAST)
            // Lists and subscribing have the same path.
            server.bodies[PATH] = {
                if (server.requests.last().method == HttpMethod.Post) {
                    json.encodeToString(response)
                } else {
                    json.encodeToString(PodcastsResponse(emptyList()))
                }
            }
            val presenter = PodcastsScreenPresenter(server.client())
            present({ presenter.model(PodcastsScreenProps(onSubscribe = { opened = it })) }) { models ->
                models.awaitModel<PodcastsScreenModel> { it.state is MusicState.Loaded }.subscribing.onOpen()
                models.awaitModel<PodcastsScreenModel> { it.subscribing.isOpen }.subscribing.onSubmit("example.com")
                val failed = models.awaitModel<PodcastsScreenModel> { it.subscribing.problem != null }
                failed.subscribing.isOpen shouldBe true

                response = SubscribeToPodcastResponse(podcast)
                failed.subscribing.onSubmit("example.com/feed")
                models.awaitModel<PodcastsScreenModel> { !it.subscribing.isOpen }
                opened shouldBe podcast.id
            }
        }

        test("a file with podcasts that can't be read gets a message") {
            val server = FakeServer()
            server.bodies[PATH] = { json.encodeToString(PodcastsResponse(listOf(podcast))) }
            server.bodies["$PATH/opml"] = { "" }
            server.statuses["$PATH/opml"] = HttpStatusCode.UnprocessableEntity
            val presenter = PodcastsScreenPresenter(server.client())
            present({ presenter.model(PodcastsScreenProps()) }) { models ->
                models.awaitModel<PodcastsScreenModel> { it.state is MusicState.Loaded }.onImport("nothing")
                models.awaitModel<PodcastsScreenModel> { it.message != null }.run {
                    message shouldBe "This file isn't a list of podcasts. Choose an OPML file."
                    onMessageShown()
                }
                models.awaitModel<PodcastsScreenModel> { it.message == null }
            }
        }

        test("an import tells how many podcasts were added and left out") {
            val server = FakeServer()
            server.bodies[PATH] = { json.encodeToString(PodcastsResponse(listOf(podcast))) }
            var answer = ""
            server.bodies["$PATH/opml"] = { answer }
            val presenter = PodcastsScreenPresenter(server.client())
            present({ presenter.model(PodcastsScreenProps()) }) { models ->
                models.awaitModel<PodcastsScreenModel> { it.state is MusicState.Loaded }
                mapOf(
                    """{"added":0}""" to "This file doesn't have any new podcasts.",
                    """{"added":2}""" to "Added 2 podcasts. Episodes will appear soon.",
                    """{"added":1,"omitted":1}""" to "Added 1 podcast. 1 more wasn't added, because you've reached the podcast limit.",
                    """{"added":0,"omitted":3}""" to "You've reached the podcast limit. Unsubscribe from one first.",
                ).forEach { (body, expected) ->
                    answer = body
                    models.awaitModel<PodcastsScreenModel> { it.message == null }.onImport("list")
                    val shown = models.awaitModel<PodcastsScreenModel> { it.message != null }
                    shown.message shouldBe expected
                    shown.onMessageShown()
                }
            }
        }

        test("the user leaves a podcast") {
            val server = FakeServer()
            server.bodies["$PATH/tea"] = { json.encodeToString(PodcastResponse(podcast, episodes = listOf(episode))) }
            val left = CompletableDeferred<Unit>()
            val presenter = PodcastScreenPresenter(server.client())
            present({ presenter.model(PodcastScreenProps(podcast.id, onUnsubscribed = { left.complete(Unit) })) }) { models ->
                models.awaitModel<PodcastScreenModel> { it.state is MusicState.Loaded }.onUnsubscribe()
                left.await()
            }
            server.requests
                .last()
                .method shouldBe HttpMethod.Delete
        }

        test("a podcast that is gone isn't found") {
            val server = FakeServer().apply { missing += "$PATH/tea" }
            val presenter = PodcastScreenPresenter(server.client())
            present({ presenter.model(PodcastScreenProps(podcast.id)) }) { models ->
                models.awaitModel<PodcastScreenModel> { it.state == MusicState.NotFound }
            }
        }

        test("episodes tell how much is left") {
            episode.details.substringAfter(" · ") shouldBe "1 hour, 30 minutes"
            episode.playedShare.shouldBeNull()
            val started = episode.copy(progress = AudiobookProgress(45.minutes, publishedAt, isFinished = false))
            started.details.substringAfter(" · ") shouldBe "45 minutes left"
            started.playedShare.shouldNotBeNull() shouldBe 0.5f
            val played = episode.copy(duration = ZERO, progress = AudiobookProgress(ZERO, publishedAt, isFinished = true))
            played.details.substringAfter(" · ") shouldBe "Played"
            podcast.copy(newCount = 2).subtitle shouldBe "2 new episodes"
        }

        test("durations are written out") {
            (12.days + 4.hours + 10.minutes).toSentence() shouldBe "12 days, 4 hours"
            1.days.toSentence() shouldBe "1 day"
            (1.hours + 20.minutes).toSentence() shouldBe "1 hour, 20 minutes"
            1.minutes.toSentence() shouldBe "1 minute"
            30.seconds.toSentence() shouldBe "Less than a minute"
        }
    })
