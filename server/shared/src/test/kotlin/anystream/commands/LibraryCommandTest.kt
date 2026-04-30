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
package anystream.commands

import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LibraryTarget
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.RefreshDepth
import anystream.models.RemoteId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json

class LibraryCommandTest :
    FunSpec({

        val json = Json { encodeDefaults = true }

        fun roundTrip(original: LibraryCommand) {
            val text = json.encodeToString(LibraryCommand.serializer(), original)
            json.decodeFromString(LibraryCommand.serializer(), text) shouldBe original
        }

        test("AddLibraryRoot round-trips") {
            roundTrip(LibraryCommand.AddLibraryRoot(LibraryId("lib_movies"), "/data/movies"))
        }

        test("RemoveLibraryRoot round-trips") {
            roundTrip(LibraryCommand.RemoveLibraryRoot(DirectoryId("dir_root")))
        }

        test("RescanDirectory round-trips") {
            roundTrip(LibraryCommand.RescanDirectory(DirectoryId("dir_a")))
        }

        test("CancelDirectory round-trips") {
            roundTrip(LibraryCommand.CancelDirectory(DirectoryId("dir_a")))
        }

        test("IdentifyTarget on Library round-trips") {
            roundTrip(LibraryCommand.IdentifyTarget(LibraryTarget.Library(LibraryId("lib_tv"), null)))
        }

        test("IdentifyTarget on Directory round-trips") {
            roundTrip(LibraryCommand.IdentifyTarget(LibraryTarget.Directory(DirectoryId("dir_x"))))
        }

        test("IdentifyTarget on MediaLink round-trips") {
            roundTrip(LibraryCommand.IdentifyTarget(LibraryTarget.MediaLink(MediaLinkId("ml_y"))))
        }

        test("RematchMediaLink round-trips") {
            roundTrip(
                LibraryCommand.RematchMediaLink(
                    mediaLinkId = MediaLinkId("ml_z"),
                    remoteId = RemoteId.parseOrThrow("wire:movie:1234"),
                ),
            )
        }

        test("RematchMediaLink with TV extras round-trips") {
            roundTrip(
                LibraryCommand.RematchMediaLink(
                    mediaLinkId = MediaLinkId("ml_z"),
                    remoteId = RemoteId.parseOrThrow("wire:tv:1234-2-5"),
                ),
            )
        }

        test("RemoveMediaLink round-trips") {
            roundTrip(LibraryCommand.RemoveMediaLink(MediaLinkId("ml_q")))
        }

        test("RefreshMetadata for Show with descendants round-trips") {
            roundTrip(
                LibraryCommand.RefreshMetadata(
                    target = MetadataTarget.Show(MetadataId("md_show")),
                    depth = RefreshDepth.SELF_AND_DESCENDANTS,
                ),
            )
        }

        test("RefreshMetadata for Episode SELF_ONLY round-trips") {
            roundTrip(
                LibraryCommand.RefreshMetadata(
                    target = MetadataTarget.Episode(MetadataId("md_ep")),
                    depth = RefreshDepth.SELF_ONLY,
                ),
            )
        }

        test("RefetchImages round-trips") {
            roundTrip(LibraryCommand.RefetchImages(MetadataTarget.Movie(MetadataId("md_movie"))))
        }

        test("MediaKind values are stable for identification routing") {
            // sanity guard: enum names are part of the wire surface
            MediaKind.MOVIE.name shouldBe "MOVIE"
            MediaKind.TV.name shouldBe "TV"
        }
    })
