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
package anystream.acquisition.importing

import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.item
import anystream.acquisition.decision.withPolicy
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.toProfile
import anystream.acquisition.wanted.toRow
import anystream.db.MediaLinkVersion
import anystream.db.QualityProfileDao
import anystream.db.SeasonGroupDao
import anystream.db.TEST_PROFILE
import anystream.db.bindFileSystem
import anystream.db.bindTestDatabase
import anystream.db.createEpisodeItem
import anystream.db.createWantedItem
import anystream.db.replaceTitleSearch
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionRow
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.ChosenBy
import anystream.models.ContentAccess
import anystream.models.MediaLink
import anystream.models.MediaLinkReleaseRow
import anystream.models.MetadataId
import anystream.models.PresentFileVersion
import anystream.models.ReleaseOrigin
import anystream.models.SeasonGroupRow
import anystream.models.TitleSearchInfoRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Not where the server would put it. */
private const val OWN_PATH = "/movies/Quiet River (2024)/mine.mkv"

class PolicyImportTest :
    FunSpec({
        val db by bindTestDatabase()
        val fs by bindFileSystem()

        /** A movie in English whose version has these items. */
        suspend fun create(
            vararg items: PolicyItem,
            savedAt: Instant? = null,
        ): Pair<ImportFixture, WantedVersionRow> {
            val fixture = ImportFixture(db, fs).prepare()
            db.replaceTitleSearch(TitleSearchInfoRow(MetadataId("movie"), originalLanguage = "en"), emptyList())
            val profiles = QualityProfileDao(db)
            val profile = profiles.find(TEST_PROFILE).shouldNotBeNull().toProfile()
            profiles.save(profile.withPolicy(ReleasePolicy(items.toList()), savedAt).toRow())
            return fixture to fixture.addVersion("movie")
        }

        fun automatic(version: WantedVersionId) =
            { row: AcquisitionRow -> row.copy(startedBy = AcquisitionStart.PLANNED_SEARCH, versionId = version) }

        val picture = item(PolicyType.PICTURE, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER)

        context("a file without the language that has to be there isn't imported") {
            for (choice in listOf("original", "original+server", "server", "eng")) {
                test(choice) {
                    val (fixture, version) = create(picture, item(PolicyType.LANGUAGE, choice))
                    with(fixture) {
                        val id = addMovieDownload(createVideo(language = "ger"), change = automatic(version.id))
                        run(id) shouldBe ImportProgress.FINISHED
                        row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.WRONG_LANGUAGE)
                        filesIn("/movies").shouldBeEmpty()
                    }
                }
            }
        }

        test("a person who accepts a short file is still asked about its language") {
            val (fixture, version) = create(picture, item(PolicyType.LANGUAGE, "original"))
            with(fixture) {
                val id = addMovieDownload(createVideo(minutes = 0, language = "ger")) { it.copy(versionId = version.id) }
                for (reason in listOf(AcquisitionReason.SAMPLE, AcquisitionReason.WRONG_LANGUAGE)) {
                    run(id) shouldBe ImportProgress.FINISHED
                    row(id).run { state to this.reason } shouldBe (AcquisitionState.NEEDS_ATTENTION to reason)
                    filesIn("/movies").shouldBeEmpty()
                    states.move(id, AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING).shouldNotBeNull()
                }
                run(id) shouldBe ImportProgress.FINISHED
                row(id).state shouldBe AcquisitionState.SEEDING
            }
        }

        test("a file is imported when nobody knows its language, or when it's only the second choice") {
            val (fixture, version) = create(picture, item(PolicyType.LANGUAGE, "original", "deu"))
            with(fixture) {
                for ((index, language) in listOf("und", "ger").withIndex()) {
                    val video = createVideo(language = language, mark = language)
                    val id = addMovieDownload(video, "download$index") { it.copy(versionId = version.id) }
                    run(id, replacesFile = index > 0) shouldBe ImportProgress.FINISHED
                    row(id).state shouldBe AcquisitionState.SEEDING
                    markOf(MOVIE_PATH) shouldBe language
                }
            }
        }

        test("a file with a picture that is never taken isn't imported") {
            val (fixture, version) = create(item(PolicyType.PICTURE, "1080p", "!720p"))
            with(fixture) {
                val id = addMovieDownload(createVideo(height = 720), change = automatic(version.id))
                run(id) shouldBe ImportProgress.FINISHED
                row(id).run { state to reason } shouldBe (AcquisitionState.FAILED to AcquisitionReason.WRONG_QUALITY)
            }
        }

        test("a codec or sound that is only preferred doesn't stop an import") {
            val (fixture, version) = create(picture, item(PolicyType.CODEC, "hevc"), item(PolicyType.SPEAKERS, "7.1", "5.1"))
            with(fixture) {
                val id = addMovieDownload(change = automatic(version.id))
                run(id) shouldBe ImportProgress.FINISHED
                row(id).state shouldBe AcquisitionState.SEEDING
            }
        }

        context("a present file") {
            /** Whether an automatic download in 1080p takes its place. */
            suspend fun replaces(
                name: String,
                savedAt: Instant? = null,
                height: Int = 1080,
                pickedBy: ChosenBy? = null,
                startedBy: AcquisitionStart = AcquisitionStart.USER,
                newPickedBy: ChosenBy = ChosenBy.SERVER,
                change: (MediaLinkReleaseRow) -> MediaLinkReleaseRow = { it },
            ): Boolean {
                val (fixture, version) = create(picture, savedAt = savedAt)
                return with(fixture) {
                    val earlier = pickedBy?.let { person ->
                        addMovieDownload(
                            id = "earlier",
                        ) { it.copy(chosenBy = person, startedBy = startedBy, state = AcquisitionState.FINISHED) }
                    }
                    val release = releaseOf(version.id, name, tier = 1).copy(importedAt = clock.now(), acquisitionId = earlier)
                    addPresent(MOVIE_PATH, ids("movie"), release = change(release))
                    val id = addMovieDownload(createVideo(height = height, mark = "new")) {
                        val isNext = newPickedBy == ChosenBy.PERSON
                        automatic(version.id)(it).copy(
                            startedBy = if (isNext) AcquisitionStart.NEXT_RELEASE else AcquisitionStart.PLANNED_SEARCH,
                            chosenBy = newPickedBy,
                        )
                    }
                    run(id) shouldBe ImportProgress.FINISHED
                    val isReplaced = markOf(MOVIE_PATH) == "new"
                    dao.findItems(id).single().state shouldBe
                        if (isReplaced) AcquisitionItemState.IMPORTED else AcquisitionItemState.SKIPPED
                    recycledFiles().size shouldBe if (isReplaced) 1 else 0
                    isReplaced
                }
            }

            test("is replaced by a better one, and goes to the recycle bin") {
                replaces("Quiet.River.2024.720p.WEB-DL.x264-GROUP") shouldBe true
            }

            test("stays when a person has picked it") {
                val name = "Quiet.River.2024.720p.WEB-DL.x264-GROUP"
                replaces(name, pickedBy = ChosenBy.PERSON) shouldBe false
            }

            test("is replaced when the server has picked it") {
                replaces("Quiet.River.2024.720p.WEB-DL.x264-GROUP", pickedBy = ChosenBy.SERVER) shouldBe true
            }

            test("is replaced when the server has picked it after the one of a person has failed") {
                val name = "Quiet.River.2024.720p.WEB-DL.x264-GROUP"
                replaces(name, pickedBy = ChosenBy.PERSON, startedBy = AcquisitionStart.NEXT_RELEASE) shouldBe true
            }

            test("that a person has picked is replaced by the next one after what the person wanted instead") {
                val name = "Quiet.River.2024.720p.WEB-DL.x264-GROUP"
                replaces(name, pickedBy = ChosenBy.PERSON, newPickedBy = ChosenBy.PERSON) shouldBe true
            }

            test("stays when it's as good") {
                replaces("Quiet.River.2024.1080p.WEB-DL.x264-OTHER") shouldBe false
            }

            test("stays when the new one isn't what its name says") {
                replaces("Quiet.River.2024.720p.WEB-DL.x264-GROUP", height = 720) shouldBe false
            }

            test("stays when it's older than the policy") {
                val name = "Quiet.River.2024.720p.WEB-DL.x264-GROUP"
                replaces(name, savedAt = Instant.fromEpochSeconds(4_000_000_000)) shouldBe false
            }

            test("stays when it's there for longer than the policy looks for better ones") {
                val change = { row: MediaLinkReleaseRow -> row.copy(importedAt = row.importedAt?.minus(31.days)) }
                replaces("Quiet.River.2024.720p.WEB-DL.x264-GROUP", change = change) shouldBe false
            }
        }

        for (hasPolicy in listOf(true, false)) {
            test("a download that was started in time isn't lost because it took long, with a policy: $hasPolicy") {
                val (fixture, version) = create(picture)
                with(fixture) {
                    val profiles = QualityProfileDao(db)
                    if (!hasPolicy) profiles.save(profiles.find(TEST_PROFILE).shouldNotBeNull().copy(policy = null))
                    // Without a policy, only corrections have a time.
                    val old = if (hasPolicy) "Quiet.River.2024.720p.WEB-DL.x264-GROUP" else "Quiet.River.2024.1080p.WEB-DL.x264-GROUP"
                    val days = if (hasPolicy) 29.days else 13.days
                    val release = releaseOf(version.id, old, tier = 0).copy(importedAt = clock.now() - days)
                    addPresent(MOVIE_PATH, ids("movie"), release = release)
                    val new = if (hasPolicy) "1080p.WEB-DL.x264-NEW" else "REPACK.1080p.WEB-DL.x264-GROUP"
                    val name = "Quiet.River.2024.$new"
                    val files = mapOf("$name/$name.mkv" to createVideo(mark = "new"))
                    val id = addDownload(name, "movie", ids("movie"), files, change = automatic(version.id))
                    clock.advance(2.days)
                    run(id) shouldBe ImportProgress.FINISHED
                    markOf(MOVIE_PATH) shouldBe if (hasPolicy) "new" else "old"
                }
            }
        }

        test("a correction of the same group stays out when it turns out to have less") {
            val (fixture, version) = create(picture, item(PolicyType.SPEAKERS, "5.1", "stereo"))
            with(fixture) {
                val present = releaseOf(version.id, "Quiet.River.2024.1080p.WEB-DL.DDP5.1.x264-GROUP", tier = 1)
                addPresent(MOVIE_PATH, ids("movie"), createVideo(mark = "old"), present.copy(importedAt = clock.now()))
                val name = "Quiet.River.2024.REPACK.1080p.WEB-DL.x264-GROUP"
                val files = mapOf("$name/$name.mkv" to createVideo(mark = "new"))
                val id = addDownload(name, "movie", ids("movie"), files, change = automatic(version.id))
                library.channels = 2
                run(id) shouldBe ImportProgress.FINISHED
                markOf(MOVIE_PATH) shouldBe "old"
                recycledFiles().shouldBeEmpty()
            }
        }

        /** What a scan finds out about it. The usual length is a minute. */
        suspend fun ImportFixture.measure(
            link: MediaLink,
            duration: Duration = 1.minutes,
            height: Int = 720,
        ) = links.insertStreamDetails(listOf(createStream(link, height).copy(duration = duration)))

        for (path in listOf(MOVIE_PATH, OWN_PATH)) {
            context("a file that the server hasn't downloaded, at $path") {
                /** Whether an automatic download in 1080p takes its place. */
                suspend fun replaces(
                    isAllowed: Boolean = true,
                    origin: ReleaseOrigin = ReleaseOrigin.FILE_NAME,
                    name: String = "Quiet.River.2024.720p.WEB-DL.x264",
                    duration: Duration? = 1.minutes,
                    chosenBy: ChosenBy = ChosenBy.SERVER,
                    presentFiles: (MediaLink) -> List<PresentFileVersion>? = { listOf(it.asPresent(isAgreed = false)) },
                    changeFile: (MediaLinkReleaseRow) -> MediaLinkReleaseRow = { it },
                    beforeDownload: suspend ImportFixture.(WantedVersionRow) -> Unit = {},
                    beforeImport: suspend ImportFixture.(WantedVersionRow, MediaLink) -> Unit = { _, _ -> },
                ): Boolean {
                    val (fixture, version) = create(picture)
                    return with(fixture) {
                        wanted.setReplacesOwnFiles(version.metadataId, isAllowed, clock.now())
                        val release = releaseOf(version.id, name, tier = 1).copy(origin = origin, acquisitionId = null)
                        val old = addPresent(path, ids("movie"), createVideo(1.0, 720, mark = "old"), changeFile(release))
                        duration?.let { measure(old, it, height = if ("1080p" in name) 1080 else 720) }
                        beforeDownload(version)
                        val id = addMovieDownload {
                            automatic(version.id)(it).copy(chosenBy = chosenBy, presentFiles = presentFiles(old))
                        }
                        beforeImport(version, old)
                        run(id) shouldBe ImportProgress.FINISHED
                        val isReplaced = "old" !in filesIn("/movies").map { markOf(it) }
                        // Never anywhere else than in the recycle bin.
                        recycledFiles().map { markOf(it.path) } shouldBe if (isReplaced) listOf("old") else emptyList()
                        isReplaced
                    }
                }

                suspend fun ImportFixture.turnOff(version: WantedVersionRow) =
                    wanted.setReplacesOwnFiles(version.metadataId, false).shouldBeTrue()

                for (origin in listOf(ReleaseOrigin.FILE_NAME, ReleaseOrigin.RADARR, ReleaseOrigin.SONARR)) {
                    test("is only replaced when the title allows it: $origin") {
                        replaces(origin = origin) shouldBe true
                    }

                    test("stays otherwise: $origin") {
                        replaces(isAllowed = false, origin = origin) shouldBe false
                    }
                }

                test("is replaced when a person only searches again") {
                    replaces(chosenBy = ChosenBy.SEARCH_NOW) shouldBe true
                }

                test("stays when a person has picked the release and wasn't asked about the file") {
                    replaces(chosenBy = ChosenBy.PERSON) shouldBe false
                }

                test("stays when that was turned off while the new one was loading") {
                    replaces(beforeImport = { version, _ -> turnOff(version) }) shouldBe false
                }

                test("stays when that is turned off while the new one is copied") {
                    var isOff = false
                    replaces(
                        beforeImport = { version, _ ->
                            operations.canLink = false
                            operations.beforeCompare = {
                                if (!isOff) runBlocking { turnOff(version) }
                                isOff = true
                            }
                        },
                    ) shouldBe false
                    isOff shouldBe true
                }

                test("stays when its download can still be there") {
                    replaces(origin = ReleaseOrigin.PRESENT) shouldBe false
                }

                test("stays when nobody knows its version") {
                    replaces(changeFile = { it.copy(versionId = null) }) shouldBe false
                }

                test("stays when its name says too little") {
                    replaces(name = "Quiet.River.2024.x264") shouldBe false
                }

                test("stays when it's as good") {
                    replaces(name = "Quiet.River.2024.1080p.WEB-DL.x264") shouldBe false
                }

                test("stays when it's another edition") {
                    replaces(name = "Quiet.River.2024.Directors.Cut.720p.WEB-DL.x264") shouldBe false
                }

                test("stays when it's the one of another version") {
                    var other: WantedVersionRow? = null
                    replaces(
                        beforeDownload = { other = addVersion("movie", index = 2) },
                        beforeImport = { _, old ->
                            val stored = releases.find(old.id).shouldNotBeNull()
                            releases.save(stored.copy(versionId = other.shouldNotBeNull().id))
                        },
                    ) shouldBe false
                }

                test("stays when a person has chosen it") {
                    replaces(
                        beforeImport = { version, _ ->
                            wantedItems.update(version.id, version.metadataId) { it.copy(keepsFile = true) }
                                ?: wantedItems.save(listOf(createWantedItem(version).copy(keepsFile = true)))
                        },
                    ) shouldBe false
                }

                for (isScanned in listOf(true, false)) {
                    test("stays when somebody has exchanged it, scanned: $isScanned") {
                        val (fixture, version) = create(picture)
                        with(fixture) {
                            wanted.setReplacesOwnFiles(version.metadataId, true, clock.now())
                            val release = releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264", tier = 1)
                                .copy(origin = ReleaseOrigin.FILE_NAME)
                            val old = addPresent(path, ids("movie"), release = release)
                            measure(old)
                            val id = addMovieDownload {
                                automatic(version.id)(it).copy(
                                    chosenBy = ChosenBy.SERVER,
                                    presentFiles = listOf(old.asPresent(isAgreed = false)),
                                )
                            }
                            val file = at(path)
                            file.writeBytes(createVideo(megabytes = 2.0, height = 720, mark = "mine"))
                            if (isScanned) {
                                links.replaceFile(MediaLinkVersion(old.id, file.fileSize(), file.getLastModifiedTime().toMillis()))
                                measure(old)
                                // It belongs to the version again, like after a refresh.
                                releases.save(release.copy(mediaLinkId = old.id))
                            }
                            run(id) shouldBe ImportProgress.FINISHED
                            filesIn("/movies").map { markOf(it) } shouldContain "mine"
                            recycledFiles().shouldBeEmpty()
                        }
                    }
                }

                test("stays when it has come since the release was chosen") {
                    replaces(presentFiles = { emptyList() }) shouldBe false
                }

                test("stays when nobody has looked which files were there") {
                    replaces(presentFiles = { null }) shouldBe false
                }

                test("stays when it's so much longer that it has to be another edition") {
                    replaces(duration = 80.seconds) shouldBe false
                }

                test("stays when nobody knows how long it is") {
                    replaces(duration = null) shouldBe false
                }

                test("stays when it's in 3D") {
                    replaces(name = "Quiet.River.2024.3D.720p.BluRay.x264") shouldBe false
                }

                for (origin in listOf(ReleaseOrigin.IMPORTED, ReleaseOrigin.FILE_NAME)) {
                    val isOfServer = origin == ReleaseOrigin.IMPORTED
                    test("stays when somebody has put it in the place of one from the server before: $isOfServer") {
                        val (fixture, version) = create(picture)
                        with(fixture) {
                            wanted.setReplacesOwnFiles(version.metadataId, true, clock.now())
                            val release = releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264", tier = 1)
                            val old = addPresent(path, ids("movie"), release = release.copy(origin = origin))
                            val file = at(path)
                            file.writeBytes(createVideo(megabytes = 2.0, height = 720, mark = "mine"))
                            links.replaceFile(MediaLinkVersion(old.id, file.fileSize(), file.getLastModifiedTime().toMillis()))
                            // Like after a refresh, which only knows its name.
                            releases.save(release.copy(mediaLinkId = old.id, origin = ReleaseOrigin.FILE_NAME))
                            measure(old)
                            val present = links.findById(old.id).shouldNotBeNull()
                            val id = addMovieDownload {
                                automatic(version.id)(it).copy(
                                    chosenBy = ChosenBy.SERVER,
                                    presentFiles = listOf(present.asPresent(isAgreed = false)),
                                )
                            }
                            run(id) shouldBe ImportProgress.FINISHED
                            ("mine" in filesIn("/movies").map { markOf(it) }) shouldBe isOfServer
                            recycledFiles().size shouldBe if (isOfServer) 0 else 1
                        }
                    }
                }

                test("stays when it was restored after it had been replaced") {
                    val (fixture, version) = create(picture)
                    with(fixture) {
                        wanted.setReplacesOwnFiles(version.metadataId, true, clock.now())
                        wantedItems.save(listOf(createWantedItem(version)))
                        val release = releaseOf(version.id, "Quiet.River.2024.720p.WEB-DL.x264", tier = 1)
                            .copy(origin = ReleaseOrigin.FILE_NAME)
                        val old = addPresent(path, ids("movie"), release = release)
                        measure(old)

                        suspend fun download(
                            id: String,
                            present: MediaLink,
                        ) = run(
                            addMovieDownload(createVideo(mark = id), id) {
                                automatic(version.id)(it).copy(
                                    chosenBy = ChosenBy.SERVER,
                                    presentFiles = listOf(present.asPresent(isAgreed = false)),
                                )
                            },
                        ) shouldBe ImportProgress.FINISHED
                        download("first", old)
                        filesIn("/movies").map { markOf(it) } shouldBe listOf("first")

                        history.restore(recycledFiles().single().id, Requester(userId = null, access = ContentAccess.All))
                        markOf(path) shouldBe "old"
                        val restored = links.findByFilePath(at(path).toString()).shouldNotBeNull()
                        if (links.countStreamDetails(restored.id) == 0) measure(restored)
                        download("second", restored)
                        markOf(path) shouldBe "old"
                        recycledFiles().map { markOf(it.path) } shouldBe listOf("first")
                    }
                }
            }
        }

        for (isWhole in listOf(false, true)) {
            test("a file with several episodes that the server hasn't downloaded only goes when all of them come: $isWhole") {
                val fixture = create(picture).first
                with(fixture) {
                    db.replaceTitleSearch(TitleSearchInfoRow(MetadataId("show"), originalLanguage = "en"), emptyList())
                    val version = addVersion("show")
                    wanted.setReplacesOwnFiles(version.metadataId, true, clock.now())
                    val path = "/tv/Dark Harbor/Season 01/both.mkv"
                    val release = releaseOf(version.id, "Dark.Harbor.S01E01E02.720p.WEB-DL.x264", tier = 1)
                        .copy(origin = ReleaseOrigin.FILE_NAME)
                    val old = addPresent(path, ids("e1", "e2"), release = release)
                    // Twice as long as each of the new ones.
                    measure(old, 2.minutes)
                    val numbers = if (isWhole) arrayOf("S01E01", "S01E02") else arrayOf("S01E01")
                    val items = if (isWhole) ids("e1", "e2") else ids("e1")
                    val id = addEpisodeDownload(*numbers, items = items) {
                        automatic(version.id)(it).copy(
                            chosenBy = ChosenBy.SERVER,
                            presentFiles = listOf(old.asPresent(isAgreed = false)),
                        )
                    }
                    run(id) shouldBe ImportProgress.FINISHED
                    at(path).exists() shouldBe !isWhole
                    recycledFiles().size shouldBe if (isWhole) 1 else 0
                }
            }
        }

        test("own files of single episodes are replaced by a longer one that has all of them") {
            val fixture = create(picture).first
            with(fixture) {
                db.replaceTitleSearch(TitleSearchInfoRow(MetadataId("show"), originalLanguage = "en"), emptyList())
                val version = addVersion("show")
                wanted.setReplacesOwnFiles(version.metadataId, true, clock.now())
                val old = (1..2).map { number ->
                    val release = releaseOf(version.id, "Dark.Harbor.S01E0$number.720p.WEB-DL.x264", tier = 1)
                        .copy(origin = ReleaseOrigin.FILE_NAME)
                    addPresent("/tv/Dark Harbor/Season 01/mine $number.mkv", ids("e$number"), release = release).also { measure(it) }
                }
                val name = "Dark.Harbor.S01E01E02.1080p.WEB-DL.x264-GROUP"
                val video = createVideo(megabytes = 3.5, minutes = 2, mark = "new")
                val id = addDownload(name, "show", ids("e1", "e2"), mapOf("$name/$name.mkv" to video)) {
                    automatic(version.id)(it).copy(
                        chosenBy = ChosenBy.SERVER,
                        presentFiles = old.map { link -> link.asPresent(isAgreed = false) },
                    )
                }
                run(id) shouldBe ImportProgress.FINISHED
                filesIn("/tv").map { markOf(it) } shouldBe listOf("new")
                recycledFiles().size shouldBe 2
            }
        }

        test("a file stays when the new one has less than its name says") {
            val codec = item(PolicyType.CODEC, "hevc", "h264", missing = PolicyMissing.REPLACE_LATER)
            val (fixture, version) = create(picture, codec)
            with(fixture) {
                val present = releaseOf(version.id, "Quiet.River.2024.1080p.WEB-DL.x264-GROUP", tier = 1).copy(importedAt = clock.now())
                addPresent(MOVIE_PATH, ids("movie"), createVideo(mark = "old"), present)
                val name = "Quiet.River.2024.1080p.WEB-DL.x265-NEW"
                val files = mapOf("$name/$name.mkv" to createVideo(mark = "new"))
                val id = addDownload(name, "movie", ids("movie"), files, change = automatic(version.id))
                run(id) shouldBe ImportProgress.FINISHED
                markOf(MOVIE_PATH) shouldBe "old"
                dao.findItems(id).single().state shouldBe AcquisitionItemState.SKIPPED
                recycledFiles().shouldBeEmpty()
            }
        }

        context("an episode of a season whose group is followed") {
            val path = "/tv/Dark Harbor/Season 01/Dark Harbor - S01E02 - Title 2.mkv"

            /** Whether a release of GROUP replaces an equal one of another group. */
            suspend fun replaces(
                present: String,
                followed: String,
                isOlder: Boolean = false,
                isRequested: Boolean = false,
            ): Boolean {
                val group = item(PolicyType.GROUP_BEFORE, "same", "other", points = 5, missing = PolicyMissing.WAIT)
                val fixture = create(picture, group).first
                return with(fixture) {
                    db.replaceTitleSearch(TitleSearchInfoRow(MetadataId("show"), originalLanguage = "en"), emptyList())
                    val version = addVersion("show")
                    val now = clock.now()
                    val since = if (isOlder) now + 1.days else now - 1.days
                    SeasonGroupDao(db).choose(SeasonGroupRow(version.id, 1, "", followed, isChosen = false, null, since))
                    if (isRequested) {
                        wantedItems.save(listOf(createEpisodeItem(version, ids("e2").single()).copy(replaceRequestedAt = now + 2.days)))
                    }
                    val release = releaseOf(version.id, "Dark.Harbor.S01E02.1080p.WEB-DL.x264-$present", tier = 1).copy(importedAt = now)
                    addPresent(path, ids("e2"), createVideo(megabytes = 3.5, mark = "old"), release)
                    val id = addEpisodeDownload("S01E02", items = ids("e2"), change = automatic(version.id))
                    run(id) shouldBe ImportProgress.FINISHED
                    val isReplaced = markOf(path) != "old"
                    recycledFiles().size shouldBe if (isReplaced) 1 else 0
                    isReplaced
                }
            }

            test("replaces a stand-in that is as good") { replaces("OWL", followed = "group") shouldBe true }

            test("doesn't replace anything when it's of another group") { replaces("OWL", followed = "OWL") shouldBe false }

            test("doesn't replace what is from before") { replaces("OWL", followed = "GROUP", isOlder = true) shouldBe false }

            test("replaces what is from before when a person wants that") {
                replaces("OWL", followed = "GROUP", isOlder = true, isRequested = true) shouldBe true
            }
        }
    })
