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
package anystream.metadata.providers.wire

import anystream.commands.WorkerOutcome
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.testing.WireFixtures
import anystream.models.MediaKind
import anystream.models.RemoteId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException

/**
 * The DTO-only [WireMetadataProvider] does not write to the database and does
 * not download images. These tests assert it surfaces [ProviderRecord] DTOs,
 * routes errors through [WorkerOutcome.Failure], and never throws.
 */
class WireMetadataProviderTest :
    FunSpec({
        WireFixtures.verifyFixturesAvailable()

        val imageHttp = HttpClient(MockEngine { _ -> respond(byteArrayOf(), HttpStatusCode.OK, headersOf()) })
        val provider = WireMetadataProvider(WireFixtures.mockWireApi(), imageHttp)

        test("id and supported media kinds") {
            provider.id.value shouldBe "wire"
            provider.mediaKinds shouldBe setOf(MediaKind.MOVIE, MediaKind.TV)
        }

        test("search by remoteId returns single ProviderMatch with the wire RemoteId") {
            val result = provider
                .search(
                    ProviderQuery(
                        mediaKind = MediaKind.MOVIE,
                        remoteId = RemoteId.parseOrThrow("wire:movie:77"),
                    ),
                ).shouldBeInstanceOf<WorkerOutcome.Success<List<*>>>()
            result.value.shouldHaveSize(1)
        }

        test("fetch returns ProviderRecord.Movie with no DB side effects") {
            val outcome = provider.fetch(RemoteId.parseOrThrow("wire:movie:77"))
            val movie = outcome
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.Movie>()
            movie.title shouldBe "Memento"
            movie.tmdbId shouldBe 77
            movie.imdbId shouldBe "tt0209144"
        }

        test("fetch tv show returns full ProviderRecord.TvShow tree") {
            val outcome = provider.fetch(RemoteId.parseOrThrow("wire:tv:250307"))
            val show = outcome
                .shouldBeInstanceOf<WorkerOutcome.Success<ProviderRecord>>()
                .value
                .shouldBeInstanceOf<ProviderRecord.TvShow>()
            show.title shouldBe "The Pitt"
            show.seasons shouldHaveSize 3
            show.seasons.flatMap { it.episodes } shouldHaveSize 30
        }

        test("fetch returns ProviderFailure when wire client throws") {
            val throwing = WireMetadataProvider(WireFixtures.wireApiThrowing(IOException("boom")), imageHttp)
            throwing
                .fetch(RemoteId.parseOrThrow("wire:movie:77"))
                .shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
        }

        test("fetch rejects non-wire remoteIds with ProviderFailure") {
            provider
                .fetch(RemoteId.parseOrThrow("nfo:MOVIE:77"))
                .shouldBeInstanceOf<WorkerOutcome.Failure.ProviderFailure>()
        }
    })
