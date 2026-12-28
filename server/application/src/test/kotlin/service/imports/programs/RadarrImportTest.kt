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
package anystream.service.imports.programs

import anystream.acquisition.release.Quality
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleaseSource
import anystream.acquisition.release.Resolution
import anystream.acquisition.wanted.toProfile
import anystream.db.TEST_PROFILE
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.tables.references.BLOCKED_RELEASE
import anystream.db.util.awaitInto
import anystream.json
import anystream.models.AcquisitionReason
import anystream.models.BlockedReleaseRow
import anystream.models.ColonStyle
import anystream.models.ImportFolder
import anystream.models.ImportRecordKind
import anystream.models.MediaKind
import anystream.models.MediaLinkReleaseRow
import anystream.models.ReleaseOrigin
import anystream.models.TitleAvailability
import anystream.models.api.HandOverBody
import anystream.models.api.ProgramImportRun
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramSelection
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

internal const val GRABBED = 1
internal const val IMPORTED = 3

private fun ProgramImportRun.count(kind: ImportRecordKind): Int = counts.find { it.kind == kind }?.count ?: 0

private fun MediaLinkReleaseRow.name(): ReleaseName = json.decodeFromString(release.shouldNotBeNull())

class RadarrImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun server(block: suspend ImportServer.() -> Unit) = ImportServer(db, fs).use { it.prepare().block() }

        test("a movie is taken over with its profile, folder and file") {
            server {
                val alien = addMovie(1, "Alien")
                val path = "/media/movies/Alien (1979)/Alien.mkv"
                val file = addFile(path, alien)
                radarr.movies = listOf(
                    FakeMovie(
                        1,
                        "Alien",
                        availability = "inCinemas",
                        path = "/movies/Alien (1979)",
                        file = FakeFile(5, "/movies/Alien (1979)/Alien.mkv"),
                    ),
                )
                radarr.events = listOf(
                    FakeEvent(IMPORTED, 1001, "Alien.1979", "hash", fileId = 5),
                    FakeEvent(GRABBED, 1001, "Alien.1979.1080p.WEB-DL.x264-GROUP", "hash"),
                    FakeEvent(GRABBED, 1001, "Alien.1979.720p.HDTV.x264-GROUP", "other"),
                )
                val run = importAll()
                run.count(ImportRecordKind.MOVIE) shouldBe 1
                run.count(ImportRecordKind.FILE) shouldBe 1
                run.count(ImportRecordKind.PROFILE) shouldBe 1

                val source = sources.findAll().single()
                source.address shouldBe RADARR
                source.name shouldBe "Movies"
                val version = versionOf(1)
                version.isMonitored shouldBe true
                version.managedBy shouldBe source.id
                version.libraryId shouldBe libraryId
                version.directoryId shouldBe movies.id
                version.folder shouldBe "Alien (1979)"
                wanted.find(alien)?.title?.run {
                    availability shouldBe TitleAvailability.CINEMA
                    addedBy shouldBe userId
                }

                val profile = profiles.find(version.qualityProfileId).shouldNotBeNull().toProfile()
                profile.name shouldBe "Profile 1"
                profile.waitMinutes shouldBe 60
                profile.targetTier shouldBe 0
                profile.tiers.map { it.qualities.single().source } shouldContainExactly
                    listOf(ReleaseSource.BLURAY, ReleaseSource.WEB_DL, ReleaseSource.TV)

                releases.find(file).shouldNotBeNull().run {
                    origin shouldBe ReleaseOrigin.RADARR
                    versionId shouldBe version.id
                    releaseTitle shouldBe "Alien.1979.1080p.WEB-DL.x264-GROUP"
                    name().quality shouldBe Quality(Resolution.P1080, ReleaseSource.WEB_DL)
                    tier shouldBe 1
                }
                names.find(libraryId).shouldNotBeNull().run {
                    titleFolderPattern shouldBe radarr.folderPattern
                    filePattern shouldBe radarr.filePattern
                    colonStyle shouldBe ColonStyle.DASH
                }
                changes.refreshed shouldContainExactly listOf(alien)
                imports.findSources().sources.single().run {
                    titleCount shouldBe 1
                    managedCount shouldBe 1
                    profileCount shouldBe 1
                    problemCount shouldBe 0
                    wasInterrupted shouldBe false
                }
            }
        }

        test("a source that no name states isn't known") {
            server {
                val file = addFile("/media/movies/Alien/Alien (1979).mkv", addMovie(1))
                val other = addFile("/media/movies/Heat/Heat (1995).mkv", addMovie(2))
                radarr.movies = listOf(
                    FakeMovie(1, "Alien", file = FakeFile(5, "/movies/Alien/Alien (1979).mkv")),
                    // Older versions don't send the file with the movie.
                    FakeMovie(2, "Heat", file = FakeFile(6, "/movies/Heat/Heat (1995).mkv", isEmbedded = false)),
                )
                radarr.events = listOf(FakeEvent(IMPORTED, 1001, "Alien 1979", fileId = 5))
                importAll()
                listOf(file, other).forEach { id ->
                    releases.find(id).shouldNotBeNull().run {
                        name().quality shouldBe Quality(Resolution.P1080)
                        tier.shouldBeNull()
                    }
                }
            }
        }

        test("a source that Radarr has guessed isn't known, also when a renamed file has it in its name") {
            server {
                val name = "Casper (1995) [HDTV-1080p][h264].mp4"
                val file = addFile("/media/movies/Casper (1995)/$name", addMovie(1))
                val path = "/movies/Casper (1995)"
                for (original in listOf("Casper (1995)/Casper (1995).mp4", """Casper (1995)\Casper (1995).mp4""")) {
                    val remote = FakeFile(5, "$path/$name", quality = 9, originalFilePath = original)
                    radarr.movies = listOf(FakeMovie(1, "Casper", path = path, file = remote))
                    importAll()
                    releases.find(file).shouldNotBeNull().run {
                        name().quality shouldBe Quality(Resolution.P1080)
                        tier.shouldBeNull()
                    }
                    sources.handOver(sources.findAll().single().id, clock.now(), emptyList())
                    imports.delete(sources.findAll().single().id) shouldBe true
                    db.execute("DELETE FROM media_link_release")
                }
            }
        }

        test("downloads that belong to no movie aren't running ones") {
            server {
                radarr.answers["queue/status"] = """{"totalCount":5,"count":1,"unknownCount":4}"""
                connect().runningDownloads shouldBe 1
                radarr.answers["queue/status"] = """{"totalCount":5}"""
                connect().runningDownloads shouldBe 5
            }
        }

        test("the preview says what isn't possible, and why") {
            server {
                val alien = addMovie(1)
                addFile("/media/movies/Movie 2/a.mkv", alien)
                addFile("/media/movies/Movie 3/a.mkv", addMovie(3), size = 5)
                addMovie(2)
                radarr.profiles[2] = listOf(0)
                radarr.movies = listOf(
                    FakeMovie(1, "Other folder", path = "/elsewhere/Movie 1"),
                    FakeMovie(2, "Other movie", file = FakeFile(1, "/movies/Movie 2/a.mkv")),
                    FakeMovie(3, "Other size", file = FakeFile(2, "/movies/Movie 3/a.mkv")),
                    FakeMovie(4, "No file here", file = FakeFile(3, "/movies/Movie 4/a.mkv")),
                    FakeMovie(5, "No quality", profileId = 2),
                    FakeMovie(6, "Not wanted", isMonitored = false),
                    FakeMovie(0, "No id"),
                )
                val preview = preview()
                preview.problem.shouldBeNull()
                preview.ignoredCount shouldBe 1
                val problems = previewItems().associate { it.title to it.problem.orEmpty() }
                problems.keys shouldContainExactlyInAnyOrder
                    listOf("Other folder", "Other movie", "Other size", "No file here", "No quality", "No id")
                problems.getValue("Other folder") shouldContain "isn't in a library: /elsewhere/Movie 1"
                problems.getValue("Other movie") shouldContain "belongs to another movie"
                problems.getValue("Other size") shouldContain "another size"
                problems.getValue("No file here") shouldContain "doesn't have its file"
                problems.getValue("No quality") shouldContain "None of the qualities"
                problems.getValue("No id") shouldContain "no TMDB id"
                previewItems().filter { it.group == ProgramPreviewGroup.NOT_POSSIBLE }.map { it.title } shouldContainExactlyInAnyOrder
                    listOf("Other folder", "No quality", "No id")

                changes.available += 4
                val run = store()
                run.count(ImportRecordKind.MOVIE) shouldBe 3
                run.count(ImportRecordKind.FILE) shouldBe 0
                val found = imports.findProblems(sources.findAll().single().id).shouldNotBeNull().problems
                found.filter { it.kind == ImportRecordKind.MOVIE }.map { it.title } shouldContainExactlyInAnyOrder
                    listOf("Other folder", "No quality", "No id")
                found.filter { it.kind == ImportRecordKind.FILE }.map { it.title } shouldContainExactlyInAnyOrder
                    listOf("Other movie", "Other size", "No file here")
                // Radarr had a file.
                wanted.find(alien).shouldBeNull()
            }
        }

        test("a folder without a choice isn't one of the server by accident") {
            server {
                addMovie(1)
                radarr.movies = listOf(FakeMovie(1, "Alien", path = "/media/movies/Alien"))
                preview(folders = listOf(ImportFolder("/media/movies", null)))
                groupOf(1) shouldBe ProgramPreviewGroup.NOT_POSSIBLE
            }
        }

        test("movies that the server doesn't have are added one by one") {
            server {
                changes.available += 1
                radarr.movies = listOf(FakeMovie(1, "Alien"), FakeMovie(2, "Unknown"))
                val run = importAll()
                run.count(ImportRecordKind.MOVIE) shouldBe 1
                run.skippedCount shouldBe 1
                versionOf(1).isMonitored shouldBe true
                val source = sources.findAll().single()
                imports.findProblems(source.id)?.problems?.map { it.title to it.problem } shouldBe
                    listOf("Unknown" to "Nothing was found for its TMDB id 2.")

                // It's offered again.
                changes.available += 2
                preview()
                groupOf(1) shouldBe ProgramPreviewGroup.UNCHANGED
                groupOf(2) shouldBe ProgramPreviewGroup.NEW
                store()
                versionOf(2).managedBy shouldBe source.id
                imports
                    .findProblems(source.id)
                    ?.problems
                    .shouldNotBeNull()
                    .shouldBeEmpty()
            }
        }

        test("what a person has set up for a movie stays") {
            server {
                val alien = addMovie(1)
                val own = createWantedVersion(alien, libraryId).copy(isMonitored = false, folder = "Mine")
                wanted.add(createWantedTitle(alien), own)
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                preview()
                val name = profiles.find(own.qualityProfileId).shouldNotBeNull().name
                previewItem(1).values.map { Triple(it.name, it.value, it.present) } shouldBe listOf(
                    Triple("Monitored", "No (stays, Yes in Radarr)", null),
                    Triple("Quality profile", "$name (stays, Profile 1 in Radarr)", null),
                    Triple("Search from", "Digital or disc release", "Digital or disc release"),
                    Triple("Folder", "Mine (stays, Alien in Radarr)", null),
                )
                store()
                val source = sources.findAll().single()
                versionOf(1) shouldBe own.copy(managedBy = source.id)

                // Also the next time.
                preview()
                groupOf(1) shouldBe ProgramPreviewGroup.UNCHANGED
                store()
                versionOf(1) shouldBe own.copy(managedBy = source.id)
            }
        }

        test("of several versions, the one in Radarr's folder is taken over") {
            server {
                val large = libraries.insertDirectory(null, libraryId, "/media/large")
                val folders = listOf(ImportFolder("/movies", "/media/movies"), ImportFolder("/large", "/media/large"))
                val alien = addMovie(1)
                val old = createWantedVersion(alien, libraryId)
                val new = createWantedVersion(alien, libraryId, index = 2).copy(directoryId = large.id)
                wanted.addVersion(createWantedTitle(alien), old)
                wanted.addVersion(createWantedTitle(alien), new)
                val file = addFile("/media/large/Alien/a.mkv", alien, directory = large)
                radarr.movies = listOf(FakeMovie(1, "Alien", path = "/large/Alien", file = FakeFile(1, "/large/Alien/a.mkv")))
                preview(folders = folders).problem.shouldBeNull()
                store()
                val source = sources.findAll().single()
                sources.findManaged(source.id) shouldBe listOf(new.copy(managedBy = source.id))
                releases.find(file)?.versionId shouldBe new.id

                // The other one is in the usual folder.
                sources.handOver(source.id, clock.now(), emptyList())
                imports.delete(source.id) shouldBe true
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                preview(folders = folders)
                store()
                sources.findManaged(sources.findAll().single().id).map { it.id } shouldBe listOf(old.id)
            }
        }

        test("nobody guesses which of several versions is meant") {
            server {
                val alien = addMovie(1)
                val versions = (1..2).map { createWantedVersion(alien, libraryId, it) }
                versions.forEach { wanted.addVersion(createWantedTitle(alien), it) }
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                preview()
                previewItem(1).run {
                    group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
                    problem.shouldNotBeNull() shouldContain "several versions"
                }
                store()
                wanted.find(alien)?.versions shouldBe versions
            }
        }

        test("an import of the server is never overwritten") {
            server {
                val alien = addMovie(1)
                val file = addFile("/media/movies/Alien/Alien.mkv", alien)
                val own = MediaLinkReleaseRow(file, releaseTitle = "Own", origin = ReleaseOrigin.IMPORTED, release = "{}")
                releases.save(own)
                radarr.movies =
                    listOf(FakeMovie(1, "Alien", file = FakeFile(5, "/movies/Alien/Alien.mkv", sceneName = "Alien.1979.1080p.WEB-DL")))
                importAll()
                releases.find(file) shouldBe own
            }
        }

        test("present profiles can be used and stay as they are") {
            server {
                addMovie(1)
                radarr.formats = listOf("HDR" to 100, "Unused" to 0)
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                val before = profiles.findAll()
                val info = connect()
                info.profiles.single().run {
                    name shouldBe "Profile 1"
                    titleCount shouldBe 1
                    notImported shouldBe listOf("HDR (+100)")
                    suggestedId.shouldBeNull()
                }
                preview(connectionId = info.connectionId).others.single { it.kind == ImportRecordKind.PROFILE }.problem shouldBe
                    "Prefers or avoids one format. It isn't imported."
                preview(connectionId = info.connectionId, profiles = mapOf(1 to TEST_PROFILE)).others.none {
                    it.kind == ImportRecordKind.PROFILE
                } shouldBe true
                store()
                profiles.findAll() shouldBe before
                versionOf(1).qualityProfileId shouldBe TEST_PROFILE

                // It's suggested from then on, and still nobody changes it.
                val again = connect()
                again.profiles.single().suggestedId shouldBe TEST_PROFILE
                radarr.profiles[1] = listOf(3)
                preview(connectionId = again.connectionId, profiles = mapOf(1 to TEST_PROFILE))
                store()
                profiles.findAll() shouldBe before
            }
        }

        test("the profiles of an earlier import are suggested after Radarr was removed") {
            server {
                addMovie(1)
                addMovie(2)
                radarr.profiles[2] = listOf(3)
                radarr.movies = listOf(FakeMovie(1, "Alien"), FakeMovie(2, "Heat", profileId = 2))
                importAll()
                val id = sources.findAll().single().id
                handover.handOver(id, HandOverBody(isTurnedOff = true))
                imports.delete(id)
                val before = profiles.findAll()
                val info = connect()
                val suggested = info.profiles.associate { it.id to it.suggestedId.shouldNotBeNull() }
                suggested.mapValues { (_, id) -> before.single { it.id == id }.name } shouldBe mapOf(1 to "Profile 1", 2 to "Profile 2")
                preview(connectionId = info.connectionId, profiles = suggested)
                store()
                profiles.findAll() shouldBe before
            }
        }

        test("a profile is created for selected movies, even when it isn't selected itself") {
            server {
                addMovie(1)
                addMovie(2)
                radarr.profiles[2] = listOf(3)
                radarr.movies = listOf(FakeMovie(1, "Alien"), FakeMovie(2, "Heat", profileId = 2))
                preview()
                store(ProgramSelection(deselected = setOf("profile:1", "profile:2", "movie:2")))
                profiles.findAll().map { it.name }.filter { it.startsWith("Profile") } shouldBe listOf("Profile 1")
                versionOf(1).qualityProfileId shouldBe profiles.findAll().single { it.name == "Profile 1" }.id
            }
        }

        test("blocked releases are only taken over for their movies, and once") {
            server {
                val alien = addMovie(1)
                radarr.movies = listOf(FakeMovie(1, "Alien"), FakeMovie(2, "Ignored", isMonitored = false))
                radarr.blocked = listOf(7 to 1001, 8 to 1002, 9 to 99)
                importAll().count(ImportRecordKind.BLOCKED_RELEASE) shouldBe 1

                suspend fun blocked() = db.selectFrom(BLOCKED_RELEASE).awaitInto<BlockedReleaseRow>()
                blocked().single().run {
                    metadataId shouldBe alien
                    libraryId shouldBe movies.libraryId
                    releaseTitle shouldBe "Blocked.7.1080p.WEB-DL.x264-GROUP"
                    reason shouldBe AcquisitionReason.BLOCKED_BEFORE
                    expiresAt.shouldBeNull()
                }

                // One that a person has unblocked doesn't come back.
                db.execute("DELETE FROM blocked_release")
                radarr.blocked += 10 to 1001
                importAll()
                blocked().map { it.releaseTitle } shouldBe listOf("Blocked.10.1080p.WEB-DL.x264-GROUP")
            }
        }

        test("blocked releases of a movie that can't be added aren't offered again and again") {
            server {
                addMovie(1)
                radarr.movies = listOf(FakeMovie(1, "Alien"), FakeMovie(2, "Unknown"))
                radarr.blocked = listOf(7 to 1001, 8 to 1002)
                importAll().count(ImportRecordKind.BLOCKED_RELEASE) shouldBe 1
                preview().others.single { it.kind == ImportRecordKind.BLOCKED_RELEASE }.group shouldBe ProgramPreviewGroup.UNCHANGED
                store().count(ImportRecordKind.BLOCKED_RELEASE) shouldBe 0

                // Once the movie is there, they follow.
                changes.available += 2
                importAll()
                importAll().count(ImportRecordKind.BLOCKED_RELEASE) shouldBe 1
                preview().others.single { it.kind == ImportRecordKind.BLOCKED_RELEASE }.group shouldBe ProgramPreviewGroup.UNCHANGED
            }
        }

        test("an answer that ends too early isn't the fault of the version") {
            server {
                addMovie(1)
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                val id = connect().connectionId
                for (cut in listOf("""[{"id": 1001, "title": "Ali""", """[{"id": 1001, "title": "Alien"},""")) {
                    radarr.answers["movie"] = cut
                    preview(connectionId = id).problem shouldBe "The answer of Radarr was incomplete. Try again."
                }
                radarr.answers["movie"] = """[{"id": {}}]"""
                preview(connectionId = id).problem shouldBe "This version of Radarr isn't supported yet."
            }
        }

        test("the names of a library are only replaced when a person selects it") {
            server {
                addMovie(1)
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                importAll()
                val before = names.find(libraryId)
                radarr.filePattern = "{Movie Title} ({Release Year})"
                val key = "names:$libraryId"
                preview().others.single { it.key == key }.group shouldBe ProgramPreviewGroup.BOTH_CHANGED
                store()
                names.find(libraryId) shouldBe before
                preview()
                store(ProgramSelection(selected = setOf(key)))
                names.find(libraryId)?.filePattern shouldBe radarr.filePattern

                radarr.filePattern = "{Something Unknown}"
                preview().others.single { it.key == key }.group shouldBe ProgramPreviewGroup.NOT_POSSIBLE
            }
        }

        test("what has changed since the preview is skipped and listed") {
            server {
                val alien = addMovie(1)
                addMovie(2)
                val file = addFile("/media/movies/Heat/Heat.mkv", addMovie(3))
                radarr.movies = listOf(
                    FakeMovie(1, "Alien"),
                    FakeMovie(2, "Gone"),
                    FakeMovie(3, "Heat", file = FakeFile(5, "/movies/Heat/Heat.mkv")),
                )
                preview()
                val own = createWantedVersion(alien, libraryId)
                wanted.add(createWantedTitle(alien), own)
                db.execute("UPDATE media_link SET size_bytes = 7 WHERE id = ?", file.value)
                val run = store()
                run.skippedCount shouldBe 2
                run.count(ImportRecordKind.MOVIE) shouldBe 2
                versionOf(1) shouldBe own
                releases.find(file).shouldBeNull()
                imports.findProblems(sources.findAll().single().id)?.problems?.map { it.title } shouldBe listOf("Alien", "Heat")
            }
        }

        test("the preview has pages and can be searched") {
            server {
                radarr.movies = (1..230).map { FakeMovie(it, "Movie %03d".format(it)) }
                preview()
                val first = imports.findPreviewTitles(ProgramPreviewGroup.NEW, null, null).shouldNotBeNull()
                first.items.size shouldBe 100
                val last = imports.findPreviewTitles(ProgramPreviewGroup.NEW, null, "200").shouldNotBeNull()
                last.items.map { it.title }.first() shouldBe "Movie 201"
                last.nextCursor.shouldBeNull()
                imports.findPreviewTitles(null, "movie 11", null)?.items?.size shouldBe 10
                imports
                    .findPreviewTitles(ProgramPreviewGroup.CHANGED, null, null)
                    ?.items
                    .shouldNotBeNull()
                    .shouldBeEmpty()
            }
        }

        test("folders are found by their files") {
            server {
                val other = libraries.insertDirectory(null, libraries.insertLibrary(MediaKind.MOVIE, "Old movies").id, "/media/old")
                val file = FakeFile(1, "/movies/Alien/Alien.mkv", size = 77)
                addFile("/media/old/films/Alien/Alien.mkv", addMovie(1), 77, other)
                addFile("/media/movies/Heat/Heat.mkv", addMovie(2), 77)
                radarr.movies = listOf(
                    FakeMovie(1, "Alien", file = file),
                    FakeMovie(3, "Elsewhere", path = """D:\Films\Elsewhere"""),
                )
                val folders = connect().folders
                folders.map { it.path to it.titleCount } shouldContainExactly listOf("/movies" to 1, """D:\Films""" to 1)
                folders.first().suggestions.first().run {
                    serverPath shouldBe "/media/old/films"
                    libraryName shouldBe "Old movies"
                    foundCount shouldBe 1
                    checkedCount shouldBe 1
                }
                folders.first().suggestions.map { it.serverPath } shouldContain "/media/movies"
            }
        }
    })
