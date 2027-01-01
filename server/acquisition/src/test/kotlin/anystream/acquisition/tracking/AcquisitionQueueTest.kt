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
package anystream.acquisition.tracking

import anystream.acquisition.AcquisitionException
import anystream.acquisition.decision.SeedingMinimum
import anystream.acquisition.decision.SeedingTarget
import anystream.acquisition.download.DownloadClientException
import anystream.acquisition.download.DownloadClientProblem
import anystream.acquisition.download.FakeTorrent
import anystream.acquisition.download.FakeTorrentFile
import anystream.acquisition.provider.DownloadSource
import anystream.db.BlockedReleaseDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.ReleaseBlocking
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AvailabilityBasis
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.ProviderProblem
import anystream.models.ReleaseOrigin
import anystream.models.ReleaseProviderId
import anystream.models.ReleaseSearchId
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionId
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AcquisitionTarget
import anystream.models.api.LoadingEpisodes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private val CLIENT = DownloadClientId("torrents")

private suspend fun problemOf(request: suspend () -> Unit): AcquisitionProblem = shouldThrow<AcquisitionException> { request() }.problem

private suspend fun clientProblemOf(request: suspend () -> Unit): DownloadClientProblem {
    val error = shouldThrow<DownloadClientException> { request() }
    error.stackTraceToString() shouldNotContain "hidden"
    return error.problem
}

class AcquisitionQueueTest :
    FunSpec({
        val db by bindTestDatabase()

        suspend fun setUp(): TrackerFixture = TrackerFixture(db).also { it.addClient(DownloadClientType.QBITTORRENT) }

        test("a title gets a version that isn't monitored") {
            setUp().run {
                addMovie()
                val info = queue.add(magnet(), null, targetOf("movie"), everybody)
                info.releaseTitle shouldBe MOVIE
                info.title shouldBe "movie"
                info.state shouldBe AcquisitionState.SENDING
                info.startedBy shouldBe AcquisitionStart.USER
                val wanted = WantedTitleDao(db).find(MetadataId("movie")).shouldNotBeNull()
                wanted.versions.single().isMonitored shouldBe false
                wanted.versions.single().id shouldBe row(info.id).versionId
                info.libraryId shouldBe library.libraryId(MediaKind.MOVIE)
            }
        }

        test("links aren't stored in plain text") {
            setUp().run {
                addMovie()
                val source = dao.findSource(add(targetOf("movie"))).shouldNotBeNull()
                source shouldNotContain "hidden"
                ReversedSecrets.decryptSource(source)?.toSource()?.magnetLink shouldBe magnet().magnetLink
            }
        }

        test("what can't be added") {
            TrackerFixture(db).run {
                addMovie()
                clientProblemOf { add(targetOf("movie")) } shouldBe DownloadClientProblem.NOT_CONFIGURED
                addClient(DownloadClientType.QBITTORRENT)
                val link = DownloadSource.ofMagnetLink("https://example.test/hidden")
                clientProblemOf { add(targetOf("movie"), link) } shouldBe DownloadClientProblem.INVALID_SOURCE
                clientProblemOf { add(targetOf("movie"), NZB) } shouldBe DownloadClientProblem.NOT_CONFIGURED
                add(targetOf("movie"))
                problemOf { add(targetOf("movie")) } shouldBe AcquisitionProblem.ALREADY_DOWNLOADING
                problemOf { add(target = null) } shouldBe AcquisitionProblem.ALREADY_DOWNLOADING
                queue.findAll(ContentAccess.All).acquisitions shouldHaveSize 1
            }
        }

        context("a result of a search") {
            fun release(
                infoHash: String? = HASH,
                searchId: ReleaseSearchId? = null,
                previousId: AcquisitionId? = null,
                ignoresBlocking: Boolean = false,
            ) = ChosenRelease(
                providerId = ReleaseProviderId("site"),
                providerName = "Site",
                key = "42",
                title = MOVIE,
                start = AcquisitionStart.SEARCH_RESULT,
                chosenBy = ChosenBy.PERSON,
                infoHash = infoHash,
                detailsUrl = "https://site.test/42",
                sizeBytes = 4_000,
                tier = 1,
                points = 5,
                seedingTarget = SeedingTarget(ratio = 2.0, time = 3.hours, needsBoth = true),
                seedingMinimum = SeedingMinimum(time = 1.hours),
                searchId = searchId,
                previousId = previousId,
                ignoresBlocking = ignoresBlocking,
            )

            test("keeps what is known about it") {
                setUp().run {
                    addMovie()
                    val info = queue.addRelease(magnet(), release(searchId = ReleaseSearchId("search")), targetOf("movie"), everybody)
                    info.providerName shouldBe "Site"
                    info.startedBy shouldBe AcquisitionStart.SEARCH_RESULT
                    row(info.id).run {
                        listOf(providerId?.value, releaseKey, searchId?.value) shouldBe listOf("site", "42", "search")
                        listOf(tier, points, seedMinutesGoal, minimumSeedMinutes) shouldBe listOf(1, 5, 180, 60)
                        ratioGoal shouldBe 2.0
                        needsBothGoals shouldBe true
                    }
                }
            }

            test("stays without a title when it has none") {
                setUp().run {
                    val info = queue.addRelease(magnet(), release(searchId = ReleaseSearchId("search")), target = null, everybody)
                    info.startedBy shouldBe AcquisitionStart.UNLINKED
                    info.metadataId.shouldBeNull()
                    row(info.id).searchId.shouldBeNull()
                }
            }

            test("isn't another torrent than the one that was chosen") {
                setUp().run {
                    addMovie()
                    val error = shouldThrow<AcquisitionException> {
                        queue.addRelease(magnet(), release(infoHash = OTHER_HASH), targetOf("movie"), everybody)
                    }
                    error.problem shouldBe AcquisitionProblem.RELEASE_NOT_LOADED
                    error.providerProblem shouldBe ProviderProblem.UNEXPECTED_ANSWER
                    queue.findAll(ContentAccess.All).acquisitions.shouldBeEmpty()
                }
            }

            test("is only downloaded when it's blocked if a person knows that, and never with a program in it") {
                setUp().run {
                    val movie = targetOf("movie")
                    val id = startMovie()
                    queue.remove(id, withFiles = true, isBlocked = true, everybody)
                    poll()
                    problemOf { queue.addRelease(magnet(), release(), movie, everybody) } shouldBe AcquisitionProblem.RELEASE_REFUSED
                    val second = queue.addRelease(magnet(), release(ignoresBlocking = true), movie, everybody)
                    second.blockedReason shouldBe AcquisitionReason.BY_USER

                    states.move(
                        second.id,
                        AcquisitionState.SENDING,
                        AcquisitionState.FAILED,
                        AcquisitionReason.DANGEROUS_FILE,
                        blocking = ReleaseBlocking(expiresAt = null, isForAllTitles = true),
                    )
                    val known = release(ignoresBlocking = true)
                    problemOf { queue.addRelease(magnet(), known, movie, everybody) } shouldBe AcquisitionProblem.RELEASE_REFUSED
                    problemOf { queue.addRelease(magnet(), known, null, everybody) } shouldBe AcquisitionProblem.RELEASE_REFUSED
                }
            }

            test("takes the place of a failed one only once") {
                setUp().run {
                    addMovie()
                    val movie = targetOf("movie")
                    val failed = add(movie, magnet("a".repeat(40)))
                    val search = addSearch(failed)
                    states.move(failed, AcquisitionState.SENDING, AcquisitionState.FAILED, AcquisitionReason.STALLED)
                    queue.addRelease(magnet(), release(searchId = search, previousId = failed), movie, everybody).previousId shouldBe failed
                    val other = release(infoHash = OTHER_HASH, searchId = search, previousId = failed)
                    problemOf { queue.addRelease(magnet(OTHER_HASH), other, movie, everybody) } shouldBe
                        AcquisitionProblem.ALREADY_DOWNLOADING
                }
            }
        }

        for (chosenBy in ChosenBy.entries) {
            test("cancelling a download by $chosenBy") {
                setUp().run {
                    val version = addWantedMovie()
                    val id = add(targetOf("movie"))
                    dao.update(id) { it.copy(chosenBy = chosenBy) }
                    queue.remove(id, withFiles = true, isBlocked = false, everybody)
                    // Otherwise the server would only start the next one.
                    itemDao.find(version.id, version.metadataId)?.suggestsBecause shouldBe SuggestReason.CANCELLED
                }
            }
        }

        test("cancelling a download while another one is loading doesn't change what the server does later") {
            setUp().run {
                val version = addWantedMovie()
                val id = add(targetOf("movie"))
                val other = createAcquisition("other", version.metadataId, version.libraryId, AcquisitionState.DOWNLOADING, OTHER_HASH)
                dao.insert(other.copy(versionId = version.id), listOf(version.metadataId)) shouldBe true
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                itemDao.find(version.id, version.metadataId)?.suggestsBecause.shouldBeNull()
            }
        }

        test("cancelling a season doesn't change what the server does for episodes that the download doesn't have") {
            setUp().run {
                val version = addWantedShow(episodes = 3)
                val id = add(targetOf("show-s1"))
                dao.setItemState(id, listOf(MetadataId("show-s1e3")), AcquisitionItemState.NOT_INCLUDED)
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                (1..3).map { itemDao.find(version.id, MetadataId("show-s1e$it")).shouldNotBeNull().suggestsBecause } shouldBe
                    listOf(SuggestReason.CANCELLED, SuggestReason.CANCELLED, null)
            }
        }

        test("titles that nothing can be downloaded for") {
            setUp().run {
                addShow()
                addShow("other")
                val album = library.addAlbum("album")
                problemOf { add(targetOf("missing")) } shouldBe AcquisitionProblem.TITLE_NOT_FOUND
                problemOf { add(AcquisitionTarget(album)) } shouldBe AcquisitionProblem.TITLE_NOT_SUPPORTED
                problemOf { add(targetOf("show", "other-s1e1")) } shouldBe AcquisitionProblem.EPISODES_NOT_FOUND
                problemOf { add(targetOf("show", "show-s1e1", "missing")) } shouldBe AcquisitionProblem.EPISODES_NOT_FOUND
                queue.findAll(ContentAccess.All).acquisitions.shouldBeEmpty()
            }
        }

        test("a season has all of its episodes") {
            setUp().run {
                addShow()
                val id = add(targetOf("show-s1"))
                row(id).metadataId shouldBe MetadataId("show")
                queue
                    .find(id, ContentAccess.All)
                    .shouldNotBeNull()
                    .episodes
                    .map { it.number to it.state } shouldContainExactly (1..3).map { it to AcquisitionItemState.WANTED }
            }
        }

        test("a release of one episode isn't for the whole show") {
            setUp().run {
                addShow()
                val names = listOf(
                    "Show.S01E02.1080p.WEB-DL.x264-GROUP" to listOf(2),
                    "Show.S01.1080p.WEB-DL.x264-GROUP" to listOf(1, 2, 3),
                    // Its files can still have them.
                    "Show.S07E01.1080p.WEB-DL.x264-GROUP" to listOf(1, 2, 3),
                    "Something" to listOf(1, 2, 3),
                )
                names.forEachIndexed { index, (name, numbers) ->
                    val source = magnet("$index".repeat(40), name)
                    queue.add(source, null, targetOf("show"), everybody).episodes.map { it.number } shouldContainExactly numbers
                }
                // What a person has chosen exactly counts.
                val exact = queue.add(magnet(name = "Show.S01E02.1080p-GROUP"), null, targetOf("show", "show-s1e1", "show-s1e3"), everybody)
                exact.episodes.map { it.number } shouldContainExactly listOf(1, 3)
            }
        }

        test("the name that says more about the release is used") {
            setUp().run {
                addMovie()
                val torrent = DownloadSource.ofTorrentFile("d4:infod4:name${MOVIE.length}:${MOVIE}6:pieces3:abcee".encodeToByteArray())
                queue.add(torrent, "48213", targetOf("movie"), everybody).run {
                    releaseTitle shouldBe MOVIE
                    quality shouldBe "1080p WEB-DL"
                }
                val other = "Quiet.River.2024.2160p.WEB-DL.x265-OTHER"
                queue.add(magnet(name = "movie"), "$other.mkv", targetOf("movie"), everybody).releaseTitle shouldBe other
                queue.add(magnet(OTHER_HASH, name = null), "Holiday", targetOf("movie"), everybody).releaseTitle shouldBe "Holiday"
            }
        }

        test("a person can add a blocked release, but is told") {
            setUp().run {
                val id = startMovie()
                queue.remove(id, withFiles = true, isBlocked = true, everybody)
                poll()
                queue.add(magnet(), null, targetOf("movie"), everybody).blockedReason shouldBe AcquisitionReason.BY_USER
                queue.add(magnet(OTHER_HASH, "Other.2024.1080p"), null, targetOf("movie"), everybody).blockedReason.shouldBeNull()
            }
        }

        test("a password can be given with an NZB") {
            setUp().run {
                addClient(DownloadClientType.SABNZBD)
                addMovie()
                add(targetOf("movie"), NZB, MOVIE)
                val id = queue.add(NZB, "Other.2024.1080p", targetOf("movie"), everybody, " typed ").id
                ReversedSecrets.decryptSource(dao.findSource(id).shouldNotBeNull())?.password shouldBe "typed"
            }
        }

        test("the library of a title") {
            setUp().run {
                addMovie()
                addMovie("present", hasFile = true)
                addShow()
                val first = library.libraryId(MediaKind.MOVIE)
                val second = library.addDirectory(MediaKind.MOVIE).libraryId.shouldNotBeNull()
                val movie = MetadataId("movie")
                problemOf { add(targetOf("movie")) } shouldBe AcquisitionProblem.LIBRARY_REQUIRED
                val shows = AcquisitionTarget(movie, libraryId = library.libraryId(MediaKind.TV))
                problemOf { add(shows) } shouldBe AcquisitionProblem.LIBRARY_NOT_ALLOWED
                // Where its file is.
                row(add(targetOf("present"))).libraryId shouldBe first
                row(add(AcquisitionTarget(movie, libraryId = second), magnet(OTHER_HASH))).libraryId shouldBe second
                // Where it's wanted since then.
                row(add(targetOf("movie"), magnet("a".repeat(40)))).libraryId shouldBe second
            }
        }

        test("others don't see it") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                val unlinked = add(target = null, source = magnet(OTHER_HASH))
                val other = library.addDirectory(MediaKind.MOVIE).libraryId.shouldNotBeNull()
                val limited = Requester(userId = null, access = ContentAccess(setOf(other)))
                queue.findAll(limited.access).acquisitions.shouldBeEmpty()
                queue.findLibraries(limited.access).map { it.id } shouldContainExactly listOf(other)
                listOf(id, unlinked).forEach {
                    queue.find(it, limited.access).shouldBeNull()
                    problemOf { queue.pause(it, limited.access) } shouldBe AcquisitionProblem.DOWNLOAD_NOT_FOUND
                    problemOf { queue.retry(it, limited) } shouldBe AcquisitionProblem.DOWNLOAD_NOT_FOUND
                    problemOf { queue.remove(it, withFiles = true, isBlocked = false, limited) } shouldBe
                        AcquisitionProblem.DOWNLOAD_NOT_FOUND
                }
                queue.findAll(ContentAccess.All).acquisitions shouldHaveSize 2
            }
        }

        test("the queue has the present speed and whether the client works") {
            setUp().run {
                val id = startMovie()
                torrent().load(0.5)
                clock.advance(1.minutes)
                val response = queue.findAll(ContentAccess.All)
                response.acquisitions.single().run {
                    this.id shouldBe id
                    progress shouldBe 0.5f
                    canPause shouldBe true
                    ratioGoal shouldBe 1.0
                }
                response.clients.single().isWorking shouldBe true
                torrents.isUnreachable = true
                clock.advance(1.minutes)
                queue
                    .findAll(ContentAccess.All)
                    .clients
                    .single()
                    .isWorking shouldBe false
            }
        }

        test("pausing and going on") {
            setUp().run {
                addMovie()
                val waiting = add(targetOf("movie"))
                problemOf { queue.pause(waiting, ContentAccess.All) } shouldBe AcquisitionProblem.NOT_POSSIBLE_NOW
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.mkv", 2_000 * MB))
                poll()
                torrent().load(0.5)
                queue.pause(waiting, ContentAccess.All)
                torrent().state shouldBe "stoppedDL"
                queue.resume(waiting, ContentAccess.All)
                torrent().state shouldBe "downloading"
            }
        }

        context("files that are in the library already") {
            suspend fun TrackerFixture.addFile(
                vararg ids: String,
                version: WantedVersionId? = null,
            ): MediaLinkId {
                val titles = ids.map(::MetadataId)
                val file = if (ids.first() == "movie") library.addFile(titles.first()) else library.addFile(titles, MetadataId("show"))
                db.execute("UPDATE media_link SET size_bytes = 1000, modified_at = 5000 WHERE id = ?", file.value)
                if (version != null) {
                    MediaLinkReleaseDao(db).save(MediaLinkReleaseRow(file, version, origin = ReleaseOrigin.IMPORTED))
                }
                return file
            }

            suspend fun TrackerFixture.agreed(id: AcquisitionId) =
                row(id)
                    .presentFiles
                    .shouldNotBeNull()
                    .filter { it.isAgreed }
                    .map { it.id }

            test("are named, and only those that the person was shown may be replaced") {
                setUp().run {
                    addMovie()
                    val file = addFile("movie")
                    val shown = queue.findPresentFiles(targetOf("movie"), null, ContentAccess.All)
                    shown.single().run {
                        id shouldBe file
                        isOwn shouldBe true
                        sizeBytes shouldBe 1_000
                    }
                    val silent = queue.add(magnet(), null, targetOf("movie"), everybody).id
                    agreed(silent).shouldBeEmpty()
                    row(silent)
                        .presentFiles
                        .shouldNotBeNull()
                        .single()
                        .id shouldBe file
                    val told = queue.add(magnet(OTHER_HASH), null, targetOf("movie"), everybody, replacedFiles = shown).id
                    agreed(told) shouldContainExactly listOf(file)
                }
            }

            test("have to be the same when the download is added") {
                setUp().run {
                    addMovie()
                    val file = addFile("movie")
                    val shown = queue.findPresentFiles(targetOf("movie"), null, ContentAccess.All)
                    db.execute("UPDATE media_link SET modified_at = 6000 WHERE id = ?", file.value)
                    problemOf { queue.add(magnet(), null, targetOf("movie"), everybody, replacedFiles = shown) } shouldBe
                        AcquisitionProblem.FILES_CHANGED
                    dao.findEntries(ContentAccess.All).shouldBeEmpty()
                }
            }

            test("are only those that have nothing else") {
                setUp().run {
                    addShow()
                    addFile("show-s1e1", "show-s1e2")
                    val single = addFile("show-s1e3")

                    suspend fun find(vararg episodes: String) =
                        queue.findPresentFiles(targetOf("show", *episodes), null, ContentAccess.All).map { it.id }
                    find("show-s1e1").shouldBeEmpty()
                    find("show-s1e3") shouldContainExactly listOf(single)
                    find("show-s1e1", "show-s1e2").size shouldBe 1
                }
            }

            test("stay when a download of the client is imported without a word about them") {
                setUp().run {
                    addMovie()
                    val file = addFile("movie")
                    torrents.torrents += FakeTorrent(HASH, category = "mine").apply {
                        name = MOVIE
                        files = listOf(FakeTorrentFile("movie.mkv", 2_000 * MB))
                        load(1.0)
                    }
                    val shown = queue.findPresentFiles(targetOf("movie"), MOVIE, ContentAccess.All)
                    val id = queue.assign(CLIENT, HASH, targetOf("movie"), everybody).id
                    row(id)
                        .presentFiles
                        .shouldNotBeNull()
                        .single()
                        .run { this.id to isAgreed } shouldBe (file to false)
                    shown.map { it.id } shouldContainExactly listOf(file)
                }
            }
        }

        test("a download of the server gets a title later, also when it's complete") {
            setUp().run {
                addMovie()
                val id = add(target = null)
                poll()
                torrent().findMetadata(MOVIE, FakeTorrentFile("movie.mkv", 2_000 * MB))
                torrent().load(1.0)
                repeat(2) { poll() }
                row(id).state shouldBe AcquisitionState.SEEDING

                val info = queue.assign(CLIENT, HASH, targetOf("movie"), everybody)
                info.id shouldBe id
                info.startedBy shouldBe AcquisitionStart.ASSIGNED
                info.isBorrowed shouldBe false
                problemOf { queue.assign(CLIENT, HASH, targetOf("movie"), everybody) } shouldBe AcquisitionProblem.ALREADY_DOWNLOADING
                repeat(2) { poll() }
                row(id).state shouldBe AcquisitionState.IMPORTING
                importer.requests shouldContainExactly listOf(id to false)
            }
        }

        test("a download that a person added to the client is borrowed") {
            setUp().run {
                addMovie()
                torrents.torrents += FakeTorrent(HASH, category = "mine").apply {
                    name = MOVIE
                    files = listOf(FakeTorrentFile("movie.mkv", 2_000 * MB))
                    load(1.0)
                }
                clientProblemOf { queue.assign(CLIENT, OTHER_HASH, targetOf("movie"), everybody) } shouldBe DownloadClientProblem.NOT_FOUND
                val info = queue.assign(CLIENT, HASH, targetOf("movie"), everybody)
                info.isBorrowed shouldBe true
                info.releaseTitle shouldBe MOVIE
                repeat(2) { poll() }
                row(info.id).state shouldBe AcquisitionState.IMPORTING
                torrents.changes.shouldBeEmpty()
            }
        }

        test("trying again does the last step") {
            setUp().run {
                val id = startMovie()
                problemOf { queue.retry(id, everybody) } shouldBe AcquisitionProblem.NOT_POSSIBLE_NOW
                torrent().load(1.0)
                poll()
                states.move(id, AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.FILE_EXISTS, "movie.mkv")
                queue.find(id, ContentAccess.All)?.action shouldBe AcquisitionAction.REPLACE_FILE
                queue.retry(id, everybody)
                row(id).state shouldBe AcquisitionState.IMPORTING
                importer.requests shouldContainExactly listOf(id to false, id to false)
            }
        }

        test("trying again gets a deleted movie back") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                poll()
                val item = WantedItemRow(
                    versionId = row(id).versionId.shouldNotBeNull(),
                    metadataId = row(id).metadataId.shouldNotBeNull(),
                    availabilityBasis = AvailabilityBasis.NO_DATE,
                    fileState = WantedFileState.GONE,
                    keepsFile = false,
                    isMonitored = true,
                )
                val items = WantedItemDao(db)
                items.save(listOf(item))
                states.move(id, AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.FILE_DELETED)
                queue.find(id, ContentAccess.All)?.action shouldBe AcquisitionAction.TRY_AGAIN
                queue.retry(id, everybody)
                items.find(item.versionId, item.metadataId)?.fileState shouldBe WantedFileState.NONE
            }
        }

        test("the action for each problem") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                poll()

                suspend fun actionFor(reason: AcquisitionReason): AcquisitionAction? {
                    states.move(id, row(id).state, AcquisitionState.NEEDS_ATTENTION, reason)
                    return queue.find(id, ContentAccess.All)?.action
                }
                actionFor(AcquisitionReason.FILES_UNCLEAR) shouldBe AcquisitionAction.ASSIGN_FILES
                actionFor(AcquisitionReason.WRONG_CONTENT) shouldBe AcquisitionAction.ASSIGN_FILES
                actionFor(AcquisitionReason.IMPORT_NOT_SET_UP) shouldBe AcquisitionAction.SET_UP_IMPORT
                actionFor(AcquisitionReason.REMOVED_IN_CLIENT) shouldBe AcquisitionAction.REMOVE
                actionFor(AcquisitionReason.NOT_WRITABLE) shouldBe AcquisitionAction.TRY_AGAIN
                actionFor(AcquisitionReason.WRONG_QUALITY) shouldBe AcquisitionAction.TRY_AGAIN
                // The same files would be refused again.
                dao.update(id) { it.copy(completedAt = null) }
                actionFor(AcquisitionReason.WRONG_QUALITY) shouldBe AcquisitionAction.REMOVE
            }
        }

        test("removing stops the import first") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                poll()
                queue.remove(id, withFiles = false, isBlocked = true, everybody)
                importer.cancelled shouldContainExactly listOf(id)
                row(id).run {
                    state shouldBe AcquisitionState.CANCELLED
                    reason shouldBe AcquisitionReason.BY_USER
                }
                findBlocked(id, "movie").shouldNotBeNull()
                poll()
                changes("delete").single()["deleteFiles"] shouldBe "false"
            }
        }

        test("removing something whose import was just finished") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                poll()
                importer.onCancel = { finishImport(it) }
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                // The library has it, so nothing was cancelled.
                row(id).state shouldBe AcquisitionState.FINISHED
                poll()
                torrents.torrents.shouldBeEmpty()
            }
        }

        test("a download that was never sent is just gone") {
            setUp().run {
                addMovie()
                val id: AcquisitionId = add(targetOf("movie"))
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                dao.findSource(id).shouldBeNull()
                poll()
                row(id).clientRemoval.shouldBeNull()
                torrents.changes.shouldBeEmpty()
                // The same can be added again.
                add(targetOf("movie"))
            }
        }

        test("what is shown with a title") {
            setUp().run {
                addShow()
                val id = add(targetOf("show", "show-s1e1", "show-s1e2"), magnet(name = "Show.S01.1080p.WEB-DL.x264-GROUP"))
                val ids = listOf("show", "show-s1e1", "show-s1e2", "show-s1e3").map(::MetadataId)
                val found = queue.findForTitles(ids, ContentAccess.All, canManage = false)
                found.keys shouldBe ids.take(3).toSet()
                found.values.forEach {
                    it.state shouldBe AcquisitionState.SENDING
                    it.acquisitionId.shouldBeNull()
                    it.isComplete shouldBe false
                }
                found.getValue(ids[0]).episodes shouldBe listOf(LoadingEpisodes(1, listOf(1, 2)))
                found.getValue(ids[1]).episodes.shouldBeEmpty()
                dao.update(id) { it.copy(completedAt = clock.now()) }
                queue.findForTitles(ids, ContentAccess.All, canManage = false).values.forEach { it.isComplete shouldBe true }
                // One that the library has already.
                dao.setItemState(id, listOf(MetadataId("show-s1e1")), AcquisitionItemState.IMPORTED)
                queue.findForTitles(ids, ContentAccess.All, canManage = true).run {
                    keys shouldBe setOf(ids[0], ids[2])
                    getValue(ids[0]).episodes shouldBe listOf(LoadingEpisodes(1, listOf(2)))
                }
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                queue.findForTitles(ids, ContentAccess.All, canManage = true).shouldBeEmpty()
            }
        }

        test("a title is told that a torrent only stays for its site") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                val movie = MetadataId("movie")

                suspend fun isSuperseded() = queue.findForTitles(listOf(movie), ContentAccess.All, canManage = true)[movie]?.isSuperseded
                isSuperseded() shouldBe false
                states.move(id, AcquisitionState.SENDING, AcquisitionState.DOWNLOADING) { it.copy(isSuperseded = true) }
                isSuperseded() shouldBe true
                // The mark stays, but a problem is more important, and so is that its files are checked again.
                for (state in listOf(AcquisitionState.NEEDS_ATTENTION, AcquisitionState.CHECKING)) {
                    states.move(id, row(id).state, state)
                    row(id).isSuperseded shouldBe true
                    isSuperseded() shouldBe false
                }
            }
        }

        test("the source is only kept until the client has it") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                poll()
                row(id).state shouldBe AcquisitionState.CHECKING
                dao.findSource(id).shouldBeNull()
            }
        }

        test("an import that needs a person is stopped as well before it's removed") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                poll()
                states.move(id, AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.NOT_WRITABLE)
                queue.remove(id, withFiles = false, isBlocked = false, everybody)
                importer.cancelled shouldContainExactly listOf(id)
            }
        }

        test("a download that is still being removed can't get another title") {
            setUp().run {
                val id = startMovie()
                torrent().load(1.0)
                poll()
                torrents.ignoredDeletes = 1
                queue.remove(id, withFiles = true, isBlocked = false, everybody)
                poll()
                row(id).clientRemoval.shouldNotBeNull()
                problemOf { queue.assign(CLIENT, HASH, targetOf("movie"), everybody) } shouldBe AcquisitionProblem.NOT_POSSIBLE_NOW
            }
        }

        test("a download without a title isn't blocked for all of them") {
            setUp().run {
                addMovie()
                val id = add(target = null)
                poll()
                queue.remove(id, withFiles = true, isBlocked = true, everybody)
                findBlocked(id, "movie").shouldBeNull()
            }
        }

        test("a new title replaces what the download was for") {
            setUp().run {
                addMovie()
                val id = add(target = null)
                poll()
                // Left over from an attempt that didn't change the state.
                dao.addItems(id, listOf(MetadataId("left-over")))
                queue.assign(CLIENT, HASH, targetOf("movie"), everybody).id shouldBe id
                dao.findItems(id).map { it.metadataId } shouldContainExactly listOf(MetadataId("movie"))
            }
        }

        test("releases that were blocked in another library aren't shown") {
            setUp().run {
                addMovie()
                val id = add(targetOf("movie"))
                queue.remove(id, withFiles = true, isBlocked = true, everybody)
                val libraryId = library.libraryId(MediaKind.MOVIE)
                val blocked = BlockedReleaseDao(db)
                blocked.find(ContentAccess(setOf(libraryId)), 10, clock.now()).releases shouldHaveSize 1
                val other = ContentAccess(setOf(LibraryId("other")))
                val release = blocked
                    .find(ContentAccess.All, 10, clock.now())
                    .releases
                    .single()
                    .release
                blocked.find(other, 10, clock.now()).releases.shouldBeEmpty()
                blocked.delete(checkNotNull(release.id), other) shouldBe false
            }
        }
    })
