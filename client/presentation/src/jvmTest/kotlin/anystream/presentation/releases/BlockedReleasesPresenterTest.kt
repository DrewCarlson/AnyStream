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

import anystream.models.AcquisitionReason
import anystream.models.DownloadProtocol
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.ReleaseProviderId
import anystream.models.api.BlockedRelease
import anystream.models.api.BlockedReleasesResponse
import anystream.models.api.DownloadClientsResponse
import anystream.models.api.DownloadLibrariesResponse
import anystream.models.api.DownloadLibrary
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.ReleaseProvidersResponse
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.things.answer
import anystream.presentation.settings.things.count
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import kotlin.time.Clock

private const val BLOCKED = "/api/blocked-releases"

class BlockedReleasesPresenterTest :
    FunSpec({
        fun blocked(
            id: Int,
            title: String?,
        ) = BlockedRelease(
            id = id,
            releaseTitle = "Release.$id",
            protocol = DownloadProtocol.TORRENT,
            metadataId = title?.let { MetadataId(it) },
            title = title,
            reason = AcquisitionReason.REMOVED_IN_CLIENT,
            blockedAt = Clock.System.now(),
        )

        test("a release is allowed again") {
            val server = FakeServer()
            server.answer(BLOCKED, BlockedReleasesResponse(listOf(blocked(1, "Varnholm"), blocked(2, null))))
            server.answer("$BLOCKED/1", "")
            val presenter = BlockedReleasesPresenter(server.client())
            present({ presenter.model(BlockedReleasesProps) }) { models ->
                val releases = models.awaitModel<BlockedReleasesModel> { it.releases != null }.releases.orEmpty()
                releases.map { it.details.first() } shouldContainExactly listOf("Varnholm", "For all titles")
                releases.first().onAllow()
                models.awaitModel<BlockedReleasesModel> { it.releases?.size == 1 }.error.shouldBeNull()
            }
            server.count(HttpMethod.Delete, "$BLOCKED/1") shouldBe 1
        }

        test("a release that couldn't be allowed stays in the list") {
            val server = FakeServer()
            server.answer(BLOCKED, BlockedReleasesResponse(listOf(blocked(1, "Varnholm"))))
            val presenter = BlockedReleasesPresenter(server.client())
            present({ presenter.model(BlockedReleasesProps) }) { models ->
                models
                    .awaitModel<BlockedReleasesModel> { it.releases != null }
                    .releases
                    ?.single()
                    ?.onAllow()
                models.awaitModel<BlockedReleasesModel> { it.error != null && it.releases?.size == 1 }
            }
        }

        test("the setup says what is missing, and nothing about what isn't known") {
            val server = FakeServer()
            server.answer("/api/download-clients", DownloadClientsResponse())
            val site = ReleaseProviderInfo(
                id = ReleaseProviderId("a"),
                name = "A",
                protocol = DownloadProtocol.TORRENT,
                settings = ReleaseProviderSettings(isEnabled = true),
            )
            server.answer("/api/release-providers", ReleaseProvidersResponse(listOf(site)))
            val presenter = DownloadSetupPresenter(server.client())
            present({ presenter.model(DownloadSetupProps(isEnabled = true)) }) { models ->
                val setup = models.awaitModel<DownloadSetupModel> { it.isIncomplete }
                setup shouldBe DownloadSetupModel(hasClient = false, hasSites = true, hasFileNames = null)
            }
        }

        test("file names are set up when any library has them") {
            val server = FakeServer()
            val libraries = listOf("a" to true, "b" to false).map { (id, isSetUp) ->
                DownloadLibrary(LibraryId(id), id, MediaKind.MOVIE, isSetUp)
            }
            server.answer("/api/acquisitions/libraries", DownloadLibrariesResponse(libraries))
            val presenter = DownloadSetupPresenter(server.client())
            present({ presenter.model(DownloadSetupProps(isEnabled = true)) }) { models ->
                models.awaitModel<DownloadSetupModel> { it.hasFileNames != null }.isIncomplete shouldBe false
            }
        }

        test("the setup isn't loaded for those who can't change it") {
            val server = FakeServer()
            val presenter = DownloadSetupPresenter(server.client())
            present({ presenter.model(DownloadSetupProps(isEnabled = false)) }) { models ->
                models.awaitModel<DownloadSetupModel>().isIncomplete shouldBe false
            }
            server.count(HttpMethod.Get, "/api/download-clients") shouldBe 0
        }
    })
