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
package anystream.db

import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.ImportStep
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.PreparedVersionState
import anystream.models.RecycledFileId
import anystream.models.ReleaseOrigin
import anystream.models.VideoQuality
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class RegisterFileTest :
    FunSpec({
        val db by bindTestDatabase()

        val release = MediaLinkReleaseRow(MediaLinkId("unknown"), releaseTitle = "Release", origin = ReleaseOrigin.IMPORTED, tier = 0)

        suspend fun createLink(
            library: TestLibrary,
            path: String,
            metadataId: MetadataId,
            showId: MetadataId?,
        ) = MediaLink(
            id = MediaLinkId("new"),
            metadataId = metadataId,
            rootMetadataId = showId,
            directoryId = library.addDirectory(if (showId == null) MediaKind.MOVIE else MediaKind.TV).id,
            createdAt = ACQUISITION_TIME,
            updatedAt = ACQUISITION_TIME,
            mediaKind = if (showId == null) MediaKind.MOVIE else MediaKind.TV,
            type = MediaLinkType.LOCAL,
            filePath = path,
            descriptor = Descriptor.VIDEO,
            sizeBytes = 2_000,
            modifiedAt = 20,
        )

        test("a new file has its episodes, release and step at once") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val acquisitions = AcquisitionDao(db)
            val show = library.addShow("show", mapOf(1 to 2), hasFile = { _, _ -> false })
            val episodes = listOf(MetadataId("show-s1e1"), MetadataId("show-s1e2"))
            val id = AcquisitionId("a")
            acquisitions.insert(createAcquisition("a", show), episodes)
            acquisitions.saveFiles(id, listOf(createAcquisitionFile(id, 3, episodes, ImportStep.PLACED, "/tv/show.mkv")))

            val link = createLink(library, "/tv/show.mkv", episodes[0], show)
            val file = FileRegistration(link, episodes.drop(1), release, id, 3)
            val stored = links.registerFile(file)
            stored.id shouldBe MediaLinkId("new")
            stored.metadataId shouldBe episodes[0]
            stored.chosenAt.shouldBeNull()
            stored.lifecycleState shouldBe LifecycleState.MATCHED.name
            links.findAdditionalEpisodeIds(stored.id) shouldContainExactly episodes.drop(1)
            MediaLinkReleaseDao(db).find(stored.id) shouldBe release.copy(mediaLinkId = stored.id)
            acquisitions.findFiles(id).single().run { step to mediaLinkId } shouldBe (ImportStep.REGISTERED to stored.id)
            acquisitions.findItems(id).map { it.state }.toSet() shouldBe setOf(AcquisitionItemState.IMPORTED)

            links.registerFile(file).id shouldBe stored.id
            links.all() shouldHaveSize 1
            val videos = MediaLinkReleaseDao(db).findVideos(LibraryDao(db).fetchDirectory(link.directoryId)!!.libraryId, episodes.drop(1))
            videos.single().titleIds shouldBe episodes.toSet()
        }

        test("a file at the path of the old one keeps its id and position") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val user = library.addUser("user")
            val movie = library.addMovie("movie")
            library.addPosition(user, movie)
            val old = links.findByMetadataId(movie, ContentAccess.All).single()

            val stored = links.registerFile(
                FileRegistration(createLink(library, old.filePath!!, movie, null).copy(directoryId = old.directoryId), release = release),
            )
            stored.id shouldBe old.id
            stored.sizeBytes shouldBe 2_000
            PlaybackStatesDao(db).findByUserIdAndMetadataId(user, movie, ContentAccess.All)?.run { mediaLinkId to position } shouldBe
                (old.id to 50.minutes)

            // Somebody else has changed the file afterwards.
            stored.exchangedAt.shouldBeNull()
            links.replaceFile(MediaLinkVersion(old.id, 3_000, 30))
            MediaLinkReleaseDao(db).find(old.id).shouldBeNull()
            links.findById(old.id)?.exchangedAt.shouldNotBeNull()
            // It stays the choice of a person, until they let the server replace it.
            links.replaceFile(MediaLinkVersion(old.id, 4_000, 40))
            links.findById(old.id)?.exchangedAt.shouldNotBeNull()
            val again =
                FileRegistration(createLink(library, old.filePath!!, movie, null).copy(directoryId = old.directoryId), release = release)
            links.registerFile(again).run {
                id shouldBe old.id
                exchangedAt.shouldBeNull()
            }
        }

        test("everything made from the old content is forgotten, but its subtitles, positions and wanted qualities stay") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val versions = PreparedVersionDao(db)
            val movie = library.addMovie("movie")
            val other = library.addMovie("other")
            val (id, otherId) = listOf(movie, other).map { links.findByMetadataId(it, ContentAccess.All).single().id }
            links.updateVersions(listOf(id, otherId).map { MediaLinkVersion(it, 1_000, 10) })
            listOf(id, otherId).forEach {
                db.execute("INSERT INTO detected_marker (media_link_id, type, start_ms, end_ms) VALUES (?, 'CREDITS', 1, 2)", it.value)
                db.execute("INSERT INTO marker_scan (media_link_id, file_version, detector_version) VALUES (?, '1000-10', 1)", it.value)
            }
            versions.order(listOf(id), VideoQuality(1080, 8_000_000))
            versions.markReady(versions.findNext(0)!!.id, "1000-10", 500) shouldBe true

            suspend fun countMarkers(id: MediaLinkId) =
                listOf("detected_marker", "marker_scan").map {
                    db.fetchOne("SELECT count(*) FROM $it WHERE media_link_id = ?", id.value)!!.get(0, Int::class.java)
                }

            // A scan that only sees what is known already.
            links.replaceFile(MediaLinkVersion(id, 1_000, 10)) shouldBe false
            countMarkers(id) shouldBe listOf(1, 1)
            links.replaceFile(MediaLinkVersion(id, 2_000, 20)) shouldBe true
            countMarkers(id) shouldBe listOf(0, 0)
            countMarkers(otherId) shouldBe listOf(1, 1)
            versions.countByState() shouldBe mapOf(PreparedVersionState.QUEUED to 1)
            versions.fetchUsedBytes() shouldBe 0
            // It didn't come from the server.
            links.findById(id)?.exchangedAt.shouldBeNull()
        }

        test("a release stays with its file when a scan finds it somewhere else") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val releases = MediaLinkReleaseDao(db)
            val movie = library.addMovie("movie")
            val old = links.findByMetadataId(movie, ContentAccess.All).single()
            releases.save(release.copy(mediaLinkId = old.id))
            links.hasImportedTitle(old) shouldBe true
            links.moveFile(old, old.copy(filePath = "/media/moved", modifiedAt = 1), RenamedTitle.KEEP) shouldBe true
            releases.find(old.id)?.releaseTitle shouldBe "Release"

            val copy = library.addFile(movie)
            links.mergeInto(old.id, copy, RenamedTitle.KEEP) shouldBe true
            releases.find(copy) shouldBe release.copy(mediaLinkId = copy)

            val newer = library.addFile(movie)
            releases.save(release.copy(mediaLinkId = newer, releaseTitle = "Newer"))
            links.mergeInto(copy, newer, RenamedTitle.KEEP) shouldBe true
            releases.find(newer)?.releaseTitle shouldBe "Newer"
        }

        test("a file that somebody has exchanged is still known as that after it was moved to another disk") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val releases = MediaLinkReleaseDao(db)
            val movie = library.addMovie("movie")
            val old = links.findByMetadataId(movie, ContentAccess.All).single()
            releases.save(release.copy(mediaLinkId = old.id))
            links.replaceFile(MediaLinkVersion(old.id, 3_000, 30)) shouldBe true
            val exchangedAt = links.findById(old.id)?.exchangedAt.shouldNotBeNull()

            // The scan has seen the copy before it was complete.
            val copy = library.addFile(movie)
            links.mergeInto(old.id, copy, RenamedTitle.KEEP) shouldBe true
            links.findById(copy)?.exchangedAt shouldBe exchangedAt

            val other = library.addFile(movie)
            links.mergeInto(other, copy, RenamedTitle.KEEP) shouldBe true
            links.findById(copy)?.exchangedAt shouldBe exchangedAt
        }

        test("a copy with the same title still has the episode that a person chose") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val show = library.addShow("show", mapOf(1 to 1))
            val episode = MetadataId("show-s1e1")
            val old = links.findByMetadataId(episode, ContentAccess.All).single()
            links.updateMetadataIds(MediaLinkMetadataUpdate(old.id, episode, show, isChosen = true))
            val chosenAt = links.findById(old.id)?.chosenAt.shouldNotBeNull()

            suspend fun addCopy(number: Int): MediaLinkId {
                val id = MediaLinkId("copy$number")
                links.insertLink(old.copy(id = id, filePath = "/media/copy$number", createdAt = old.createdAt + number.days))
                return id
            }
            val copy = addCopy(1)
            links.findFilesToRenumber(show).map { it.id } shouldContainExactly listOf(copy)
            links.mergeInto(old.id, copy, RenamedTitle.KEEP) shouldBe true
            val merged = links.findById(copy).shouldNotBeNull()
            merged.chosenAt shouldBe chosenAt
            merged.isEpisodeChosen shouldBe true
            links.findFilesToRenumber(show).shouldBeEmpty()

            val chosen = addCopy(2)
            db.execute("UPDATE media_link SET chosen_at = 5 WHERE id = ?", chosen.value)
            links.mergeInto(copy, chosen, RenamedTitle.KEEP) shouldBe true
            links.findById(chosen)?.chosenAt shouldBe 5L
        }

        test("the titles and paths of imports are known at the right steps") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val acquisitions = AcquisitionDao(db)
            val movie = library.addMovie("movie", hasFile = false)
            val id = AcquisitionId("a")
            val path = "/movies/a.mkv"
            acquisitions.insert(createAcquisition("a", movie, state = AcquisitionState.IMPORTING), listOf(movie))
            acquisitions.saveFiles(id, listOf(createAcquisitionFile(id, 0, listOf(movie), ImportStep.PLANNED, path)))
            links.findImportedTitleIds(path).shouldBeEmpty()

            val replacing = setOf(ImportStep.PLACED_TEMPORARY, ImportStep.OLD_IN_BIN, ImportStep.RENAMED)
            var step = ImportStep.PLANNED
            for (next in ImportStep.entries.drop(1) - ImportStep.SKIPPED) {
                acquisitions.changeFile(id, 0, step) { it.copy(step = next) }
                step = next
                links.findImportedTitleIds(path) shouldContainExactly listOf(movie)
                links.findPathsBeingReplaced() shouldBe listOf(path).filter { step in replacing }
            }

            acquisitions.changeFile(id, 0, step) { it.copy(step = ImportStep.OLD_IN_BIN) }
            db.execute("UPDATE acquisition SET state = 'FAILED'")
            links.findPathsBeingReplaced().shouldBeEmpty()
            db.execute("DELETE FROM metadata WHERE id = 'movie'")
            links.findImportedTitleIds(path).shouldBeEmpty()
        }

        test("a file in the recycle bin whose place is still free is restored later") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val recycled = RecycledFileDao(db)
            val id = library.addFile(library.addMovie("movie", hasFile = false))
            db.execute("UPDATE media_link SET size_bytes = 5 WHERE id = '${id.value}'")
            val path = links.findById(id)?.filePath.shouldNotBeNull()
            links.findPathsToRestore().shouldBeEmpty()

            recycled.insert(
                createRecycledFile(
                    "bin",
                    library.libraryId(MediaKind.MOVIE),
                    MetadataId("movie"),
                ).copy(mediaLinkId = id, originalPath = path, sizeBytes = 5),
            )
            links.findPathsToRestore() shouldContainExactly listOf(path)

            // It describes the new file now.
            db.execute("UPDATE media_link SET size_bytes = 6 WHERE id = '${id.value}'")
            links.findPathsToRestore().shouldBeEmpty()
        }

        test("a file that a scan has matched with another title is corrected") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val wrong = library.addMovie("wrong")
            val right = library.addMovie("right", hasFile = false)
            val found = links.findByMetadataId(wrong, ContentAccess.All).single()
            val link = createLink(library, found.filePath!!, right, null).copy(directoryId = found.directoryId)
            links.registerFile(FileRegistration(link)).run { id to metadataId } shouldBe (found.id to right)
        }

        test("replaced files are found until they are restored or deleted") {
            val library = TestLibrary(db)
            val dao = RecycledFileDao(db)
            val movie = library.addMovie("movie")
            val movies = library.libraryId(MediaKind.MOVIE)
            val file = createRecycledFile("old", movies, movie)
            dao.insert(file)
            dao.insert(createRecycledFile("subtitle", movies, movie).copy(parentId = file.id))
            dao.findUnfinished() shouldHaveSize 2
            dao.findAll(ContentAccess.All).shouldBeEmpty()

            val moved = ACQUISITION_TIME + 1.minutes
            dao.finish(file.id, moved, moved + 7.days)
            dao.findAll(ContentAccess.All) shouldContainExactly listOf(file.copy(movedAt = moved, deleteAt = moved + 7.days))
            dao.findAll(ContentAccess(emptySet())).shouldBeEmpty()
            dao.findSubtitles(file.id).map { it.id } shouldContainExactly listOf(RecycledFileId("subtitle"))
            dao.findExpired(moved).shouldBeEmpty()
            dao.findExpired(moved + 7.days).map { it.id } shouldContainExactly listOf(file.id)
            dao.delete(file.id)
            dao.find(file.id).shouldBeNull()
        }

        test("a file with another title at the same path doesn't take what was watched") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val user = library.addUser("user")
            val old = library.addMovie("old")
            val new = library.addMovie("new", hasFile = false)
            library.addPosition(user, old)
            val file = links.findByMetadataId(old, ContentAccess.All).single()
            links.updateVersions(listOf(MediaLinkVersion(file.id, 1_000, 10)))
            val link = createLink(library, file.filePath!!, new, null).copy(directoryId = file.directoryId)

            links.registerFile(FileRegistration(link)).run { id to metadataId } shouldBe (link.id to new)
            links.findById(file.id).shouldBeNull()
            PlaybackStatesDao(db).findByUserIdAndMetadataId(user, new, ContentAccess.All).shouldBeNull()
        }

        test("positions of a replaced file go to another one with its title") {
            val library = TestLibrary(db)
            val links = MediaLinkDao(db)
            val user = library.addUser("user")
            val old = library.addMovie("old")
            val new = library.addMovie("new", hasFile = false)
            library.addPosition(user, old)
            val file = links.findByMetadataId(old, ContentAccess.All).single()
            links.updateVersions(listOf(MediaLinkVersion(file.id, 1_000, 10)))
            val other = library.addFile(old)
            val link = createLink(library, file.filePath!!, new, null).copy(directoryId = file.directoryId)

            links.registerFile(FileRegistration(link))
            PlaybackStatesDao(db).findByUserIdAndMetadataId(user, old, ContentAccess.All)?.mediaLinkId shouldBe other
        }
    })
