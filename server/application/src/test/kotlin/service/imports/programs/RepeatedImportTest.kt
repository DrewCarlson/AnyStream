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

import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.tables.references.BLOCKED_RELEASE
import anystream.models.MediaLinkReleaseRow
import anystream.models.ReleaseOrigin
import anystream.models.TitleAvailability
import anystream.models.api.ImportProgramBody
import anystream.models.api.ProgramPreviewGroup
import anystream.models.api.ProgramSelection
import anystream.service.imports.ImportException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.hours

class RepeatedImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        suspend fun server(block: suspend ImportServer.() -> Unit) = ImportServer(db, fs).use { it.prepare().block() }

        /** Enough movies that one of them can be missing. */
        suspend fun ImportServer.importMovies() {
            repeat(12) { addMovie(it + 1) }
            addFile("/media/movies/Movie 1/a.mkv", addedMovie(1))
            radarr.profiles[2] = listOf(3)
            radarr.movies = (1..12).map { id ->
                FakeMovie(id, "Movie $id", file = if (id == 1) FakeFile(1, "/movies/Movie 1/a.mkv") else null)
            }
            importAll()
        }

        test("nothing is written when nothing has changed") {
            server {
                importMovies()
                radarr.blocked = listOf(1 to 1001)
                importAll()
                val before = db.dump()
                val importedAt = sources.findAll().single().importedAt
                clock.advance(1.hours)
                preview()
                previewItems().map { it.group }.toSet() shouldBe setOf(ProgramPreviewGroup.UNCHANGED)
                imports
                    .findPreview()
                    ?.others
                    .shouldNotBeNull()
                    .map { it.group }
                    .toSet() shouldBe setOf(ProgramPreviewGroup.UNCHANGED)
                // Not even when a person selects everything.
                store(ProgramSelection(groups = ProgramPreviewGroup.entries.associate { it.name to true })).run {
                    counts.shouldBeEmpty()
                    skippedCount shouldBe 0
                }
                db.dump() shouldBe before
                sources.findAll().single().importedAt shouldNotBe importedAt
            }
        }

        test("what only Radarr has changed is taken over") {
            server {
                importMovies()
                radarr.profiles[1] = listOf(3, 7)
                radarr.movies = radarr.movies.map { movie ->
                    if (movie.tmdbId !=
                        2
                    ) {
                        movie
                    } else {
                        movie.copy(isMonitored = false, availability = "announced", profileId = 2, path = "/movies/New")
                    }
                }
                preview()
                previewItem(2).run {
                    group shouldBe ProgramPreviewGroup.CHANGED
                    values.map { Triple(it.name, it.value, it.present) } shouldBe listOf(
                        Triple("Monitored", "No", "Yes"),
                        Triple("Quality profile", "Profile 2", "Profile 1"),
                        Triple("Search from", "Any time", "Digital or disc release"),
                        Triple("Folder", "New", "Movie 2"),
                    )
                }
                groupOf(3) shouldBe ProgramPreviewGroup.UNCHANGED
                store()
                versionOf(2).run {
                    isMonitored shouldBe false
                    folder shouldBe "New"
                    qualityProfileId shouldBe profiles.findAll().single { it.name == "Profile 2" }.id
                }
                wanted.find(addedMovie(2))?.title?.availability shouldBe TitleAvailability.ANY_TIME
                profiles
                    .find(versionOf(3).qualityProfileId)
                    ?.toProfile()
                    ?.tiers
                    .shouldNotBeNull() shouldHaveSize 2
            }
        }

        test("the files of all movies are checked again when their profile has changed") {
            server {
                importMovies()
                val other = addMovie(20)
                wanted.add(
                    createWantedTitle(other),
                    createWantedVersion(other, libraryId).copy(qualityProfileId = versionOf(2).qualityProfileId),
                )
                changes.refreshed.clear()
                importAll()
                changes.refreshed.shouldBeEmpty()
                radarr.profiles[1] = listOf(3, 7)
                importAll()
                changes.refreshed shouldContainExactlyInAnyOrder (1..12).map(::addedMovie) + other
            }
        }

        test("a new file isn't judged by its name before the import has stored what Radarr knows about it") {
            server {
                importMovies()
                val name = "Movie 2 [HDTV-1080p].mkv"
                val file = addFile("/media/movies/Movie 2/$name", addedMovie(2))
                radarr.profiles[1] = listOf(3, 7)
                radarr.movies = radarr.movies.map { movie ->
                    val new = FakeFile(2, "/movies/Movie 2/$name", quality = 9, originalFilePath = "Movie 2/Movie 2.mkv")
                    if (movie.tmdbId == 2) movie.copy(file = new) else movie
                }
                // Like the server does for files that nothing else is known about.
                changes.onRefresh = { ids ->
                    if (addedMovie(2) in ids && releases.find(file) == null) {
                        releases.save(MediaLinkReleaseRow(file, versionId = versionOf(2).id, origin = ReleaseOrigin.FILE_NAME))
                    }
                }
                importAll()
                releases.find(file)?.origin shouldBe ReleaseOrigin.RADARR
            }
        }

        test("what was changed on both sides stays, and is shown until somebody decides") {
            server {
                importMovies()
                val profile = profiles.find(versionOf(2).qualityProfileId).shouldNotBeNull()
                profiles.save(profile.toProfile().copy(waitMinutes = 5).toRow())
                radarr.profiles[1] = listOf(3, 7)
                wanted.saveVersions(addedMovie(2), listOf(versionOf(2).copy(folder = "Here")))
                radarr.movies = radarr.movies.map { if (it.tmdbId == 2) it.copy(path = "/movies/There") else it }
                repeat(2) {
                    preview().others.single { it.key == "profile:1" }.group shouldBe ProgramPreviewGroup.BOTH_CHANGED
                    groupOf(2) shouldBe ProgramPreviewGroup.BOTH_CHANGED
                    store(ProgramSelection(selected = setOf("movie:2", "profile:1")))
                    versionOf(2).folder shouldBe "Here"
                    profiles.find(profile.id)?.waitMinutes shouldBe 5
                }
                // Something else can still be taken over.
                radarr.movies = radarr.movies.map { if (it.tmdbId == 2) it.copy(isMonitored = false) else it }
                importAll()
                versionOf(2).run {
                    folder shouldBe "Here"
                    isMonitored shouldBe false
                }
                preview()
                groupOf(2) shouldBe ProgramPreviewGroup.BOTH_CHANGED
            }
        }

        test("a changed profile shows what is different, with both values") {
            server {
                importMovies()
                // Only the qualities that it accepts, which then also are another target.
                radarr.profiles[1] = listOf(3, 7)

                fun values() =
                    imports
                        .findPreview()
                        ?.others
                        .shouldNotBeNull()
                        .single { it.key == "profile:1" }
                        .values
                        .associate { it.name to (it.value to it.present) }
                preview()
                values().run {
                    keys shouldBe setOf("Qualities")
                    val (there, here) = getValue("Qualities")
                    here shouldBe "1080p Blu-ray, 1080p WEB-DL, 1080p TV"
                    there shouldBe "1080p Blu-ray, 1080p WEB-DL"
                }
                val profile = profiles.find(versionOf(2).qualityProfileId).shouldNotBeNull()
                profiles.save(profile.toProfile().copy(waitMinutes = 5, targetTier = null).toRow())
                preview()
                values().run {
                    keys shouldBe setOf("Qualities", "Upgrade until", "Waiting time")
                    getValue("Upgrade until") shouldBe ("1080p Blu-ray" to "Never")
                    getValue("Waiting time").second shouldBe "5 min"
                }
            }
        }

        test("what only a person here has changed is no news") {
            server {
                importMovies()
                wanted.setMonitored(listOf(versionOf(2).id), false, clock.now())
                preview()
                groupOf(2) shouldBe ProgramPreviewGroup.UNCHANGED
                store()
                versionOf(2).isMonitored shouldBe false
            }
        }

        test("monitoring only stops for a movie that Radarr doesn't have anymore when a person selects it") {
            server {
                importMovies()
                radarr.movies = radarr.movies.filter { it.tmdbId != 2 }
                importAll()
                versionOf(2).isMonitored shouldBe true
                preview()
                groupOf(2) shouldBe ProgramPreviewGroup.REMOVED_THERE
                store(ProgramSelection(groups = mapOf("REMOVED_THERE" to true)))
                versionOf(2).run {
                    isMonitored shouldBe false
                    managedBy.shouldBeNull()
                }
                preview()
                previewItems().none { it.key == "movie:2" } shouldBe true
            }
        }

        test("a movie that was removed here only comes back when a person selects it") {
            server {
                importMovies()
                wanted.delete(addedMovie(2))
                importAll()
                wanted.find(addedMovie(2)).shouldBeNull()
                preview()
                groupOf(2) shouldBe ProgramPreviewGroup.REMOVED_HERE
                store(ProgramSelection(selected = setOf("movie:2")))
                versionOf(2).isMonitored shouldBe true
            }
        }

        test("a new file replaces what was known of the old one") {
            server {
                importMovies()
                val first = releases.findVideos(libraryId, listOf(addedMovie(1))).single()
                first.release?.versionId shouldBe versionOf(1).id
                addFile("/media/movies/Movie 1/b.mkv", addedMovie(1), size = 2_000)
                radarr.movies = radarr.movies.map { movie ->
                    if (movie.tmdbId ==
                        1
                    ) {
                        movie.copy(file = FakeFile(2, "/movies/Movie 1/b.mkv", 2_000, sceneName = "Movie.1.2160p.WEB-DL"))
                    } else {
                        movie
                    }
                }
                preview()
                groupOf(1) shouldBe ProgramPreviewGroup.CHANGED
                store()
                val second = releases.findVideos(libraryId, listOf(addedMovie(1))).single { it.link.id != first.link.id }
                second.release?.releaseTitle shouldBe "Movie.1.2160p.WEB-DL"

                // And Radarr can lose it again.
                radarr.movies = radarr.movies.map { if (it.tmdbId == 1) it.copy(file = null) else it }
                importAll()
                sources.findRecords(sources.findAll().single().id).none { "${it.kind}" == "FILE" } shouldBe true
            }
        }

        test("a file that a person has chosen for another version stays there") {
            server {
                val alien = addMovie(1)
                val path = "/media/movies/Alien/a.mkv"
                radarr.movies = listOf(FakeMovie(1, "Alien", file = FakeFile(1, "/movies/Alien/a.mkv")))
                importAll()
                val first = versionOf(1)
                val second = createWantedVersion(alien, libraryId, index = 2)
                wanted.addVersion(wanted.find(alien).shouldNotBeNull().title, second)
                val chosen = MediaLinkReleaseRow(addFile(path, alien), second.id, origin = ReleaseOrigin.FILE_NAME)
                releases.save(chosen)
                preview()
                previewItem(1).problem shouldBe "Its file belongs to another version of the movie in AnyStream."
                store()
                releases.find(chosen.mediaLinkId) shouldBe chosen
                sources.findManaged(sources.findAll().single().id) shouldBe listOf(first)
                imports
                    .findProblems(sources.findAll().single().id)
                    ?.problems
                    .shouldNotBeNull() shouldHaveSize 1

                // Without that version, it's free again.
                wanted.saveVersions(alien, listOf(first))
                importAll()
                releases.find(chosen.mediaLinkId)?.versionId shouldBe first.id
            }
        }

        test("the file that a person has chosen isn't joined by the one of Radarr") {
            server {
                val alien = addMovie(1)
                radarr.movies = listOf(FakeMovie(1, "Alien"))
                importAll()
                val version = versionOf(1)
                val chosen = MediaLinkReleaseRow(addFile("/media/movies/Alien/a.mkv", alien), version.id, origin = ReleaseOrigin.FILE_NAME)
                releases.save(chosen)
                val other = addFile("/media/movies/Alien/b.mkv", alien)
                items.update(version.id, alien) { it.copy(keepsFile = true) }
                radarr.movies = listOf(FakeMovie(1, "Alien", file = FakeFile(1, "/movies/Alien/b.mkv")))
                preview()
                previewItem(1).problem shouldBe "Another file was chosen for the movie in AnyStream."
                store()
                releases.find(other).shouldBeNull()
                releases.find(chosen.mediaLinkId) shouldBe chosen

                // What is known about the chosen one can still be taken over.
                radarr.movies =
                    listOf(FakeMovie(1, "Alien", file = FakeFile(2, "/movies/Alien/a.mkv", sceneName = "Alien.1979.1080p.WEB-DL")))
                importAll()
                releases.find(chosen.mediaLinkId)?.run {
                    versionId shouldBe version.id
                    releaseTitle shouldBe "Alien.1979.1080p.WEB-DL"
                }
                items.find(version.id, alien)?.keepsFile shouldBe true
            }
        }

        test("nothing can be imported before it's clear that it is the same Radarr") {
            server {
                importMovies()
                val movies = radarr.movies
                val before = db.dump()
                for (changed in listOf(emptyList(), movies.drop(3), movies.map { it.copy(id = it.id + 5000) })) {
                    radarr.movies = changed
                    preview().run {
                        asksIfSame shouldBe true
                        warnings shouldBe listOf("Many movies are different from the last import.")
                    }
                    previewItems().shouldBeEmpty()
                    imports.startImport(ImportProgramBody(imports.findPreview()!!.id), userId) shouldBe false
                    preview(isSame = false).problem shouldBe ONLY_ONE_RADARR
                }
                db.dump() shouldBe before
                preview(isSame = true).run {
                    asksIfSame shouldBe false
                    warnings.shouldBeEmpty()
                }
                store()
                preview().asksIfSame shouldBe false

                // The same at another address is another one, unless it has moved there.
                val source = sources.findAll().single()
                sources.save(source.copy(address = "http://old.test"))
                connect().sourceId shouldBe source.id
                preview(isSame = false).problem shouldBe ONLY_ONE_RADARR
                preview().run {
                    asksIfSame shouldBe true
                    warnings.single() shouldBe "Radarr was at http://old.test until now. The new address is $RADARR."
                }
                previewItems().shouldBeEmpty()
                preview(isSame = true).asksIfSame shouldBe false
                store()
                sources.findAll().single().address shouldBe RADARR
                preview().asksIfSame shouldBe false
                sources.save(source.copy(address = "http://old.test"))
                radarr.movies = movies.map { it.copy(tmdbId = it.tmdbId + 500, id = it.id + 9000) }
                shouldThrow<ImportException> { connect() }.message shouldBe ONLY_ONE_RADARR
            }
        }

        test("a cancelled import can be started again") {
            server {
                repeat(250) { addMovie(it + 1) }
                radarr.movies = (1..250).map { FakeMovie(it, "Movie $it") }
                preview()
                changes.onRefresh = { imports.cancel() }
                store().run {
                    isCancelled shouldBe true
                    counts.single { "${it.kind}" == "MOVIE" }.count shouldBe STORED_AT_ONCE
                }
                val source = sources.findAll().single()
                source.importedAt.shouldBeNull()
                imports.findSources().sources.single().run {
                    wasInterrupted shouldBe true
                    managedCount shouldBe STORED_AT_ONCE
                }

                changes.onRefresh = {}
                restart()
                preview()
                previewItems().size shouldBe 100
                imports.findPreview()?.titleCounts?.associate { it.group to it.count } shouldBe
                    mapOf(ProgramPreviewGroup.NEW to 150, ProgramPreviewGroup.UNCHANGED to 100)
                store().isCancelled shouldBe false
                sources.findManaged(source.id) shouldHaveSize 250
                imports
                    .findSources()
                    .sources
                    .single()
                    .wasInterrupted shouldBe false
            }
        }

        test("a failure at any step leaves nothing half done") {
            server {
                val alien = addMovie(1)
                addFile("/media/movies/Alien/a.mkv", alien)
                radarr.movies = listOf(FakeMovie(1, "Alien", file = FakeFile(1, "/movies/Alien/a.mkv")))
                radarr.blocked = listOf(1 to 1001)
                for (table in listOf("import_record", "wanted_version", "media_link_release", "blocked_release")) {
                    db.execute("CREATE TRIGGER broken BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT, 'broken'); END")
                    preview()
                    store().problem.shouldNotBeNull()
                    db.execute("DROP TRIGGER broken")
                    if (table != "blocked_release") wanted.find(alien).shouldBeNull()
                }
                importAll()
                versionOf(1).managedBy shouldBe sources.findAll().single().id
                releases
                    .findVideos(libraryId, listOf(alien))
                    .single()
                    .release
                    .shouldNotBeNull()
                db.fetchCount(BLOCKED_RELEASE) shouldBe 1
                profiles.findAll().count { it.name.startsWith("Profile 1") } shouldBe 1
            }
        }
    })
