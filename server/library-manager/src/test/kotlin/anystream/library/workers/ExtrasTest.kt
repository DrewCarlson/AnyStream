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
package anystream.library.workers

import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.MetadataDao
import anystream.db.PlaybackStatesDao
import anystream.db.ShowOrderDao
import anystream.db.TestLibrary
import anystream.db.bindFileSystem
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.library.CommandCoordinator
import anystream.library.ShowMatcher
import anystream.library.jobs.JobPayload
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.jobs.encode
import anystream.library.jobs.stubJobScopeResolver
import anystream.library.jobs.testNewJobRow
import anystream.library.observability.testMediaChangeNotifier
import anystream.library.policy.PolicyResolver
import anystream.library.policy.SqliteCommandPolicyDao
import anystream.library.watcher.FileSystemWatcher
import anystream.media.scanner.MediaFileScanner
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.DatabaseSettingsLookup
import anystream.metadata.core.MetadataWriter
import anystream.metadata.core.ProviderChain
import anystream.metadata.core.RefreshCadence
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.models.ContentAccess
import anystream.models.Directory
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.Stage
import anystream.models.api.ProblemGroupResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.nio.file.attribute.FileTime
import kotlin.io.path.createDirectories
import kotlin.io.path.moveTo
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText

/** Scans folders with extras and processes what was found. */
class ExtrasTest :
    FunSpec({
        val db by bindTestDatabase()
        val libraryDao by bindForTest({ LibraryDao(db) })
        val mediaLinkDao by bindForTest({ MediaLinkDao(db) })
        val metadataDao by bindForTest({ MetadataDao(db) })
        val titles by bindForTest({ TestLibrary(db) })
        val fs by bindFileSystem()
        val matches by bindForTest({ mutableMapOf<String, ProviderMatch>() })
        val jobs by bindForTest({ mutableListOf<Stage>() })
        val searches by bindForTest({ mutableListOf<String?>() })
        val scanner by bindForTest({ MediaFileScanner(mediaLinkDao, libraryDao, metadataDao, fs, testMediaChangeNotifier()) })
        val jobDao by bindForTest({ SqliteJobDao(db) })
        val queue by bindForTest({ SqliteJobQueue(jobDao) })
        val identifier by bindForTest({
            val provider = mockk<MetadataProvider>(relaxed = true)
            every { provider.id } returns ProviderId("wire")
            every { provider.mediaKinds } returns setOf(MediaKind.MOVIE, MediaKind.TV)
            coEvery { provider.search(any()) } answers {
                val text = firstArg<ProviderQuery>().text
                searches += text
                WorkerOutcome.Success(listOfNotNull(matches[text]))
            }
            Identifier(
                mediaLinkDao = mediaLinkDao,
                libraryDao = libraryDao,
                metadataDao = metadataDao,
                showOrderDao = ShowOrderDao(db),
                queue = queue,
                coordinator = CommandCoordinator(jobDao, PolicyResolver(jobDao, SqliteCommandPolicyDao(db)), stubJobScopeResolver()),
                core = CoreMetadataService(
                    ProviderChain(setOf(provider)),
                    MetadataWriter(db, RefreshCadence(DatabaseSettingsLookup(db))),
                ),
                fs = fs,
                lifecycle = LifecyclePublisher(),
                scanner = scanner,
                music = mockk(),
                audiobooks = mockk(),
                books = mockk(),
            )
        })
        val discoverer by bindForTest({
            Discoverer(
                scanner,
                libraryDao,
                mediaLinkDao,
                queue,
                LifecyclePublisher(),
                fs,
                mockk<FileSystemWatcher>(relaxed = true),
                testLocalArtwork(db, fs),
                mockk(),
                testNfoFiles(db, fs),
                mockk(),
            )
        })

        beforeTest { libraryDao.insertDefaultLibraries() }

        suspend fun addRoot(kind: MediaKind): Directory {
            val path = if (kind == MediaKind.MOVIE) "/movies" else "/tv"
            fs.getPath(path).createDirectories()
            return libraryDao.insertDirectory(null, libraryDao.fetchLibraries().first { it.mediaKind == kind }.id, path)
        }

        fun write(vararg paths: String) =
            paths.forEach { path ->
                val file = fs.getPath(path)
                file.parent.createDirectories()
                file.writeText(path)
                file.setLastModifiedTime(FileTime.fromMillis(path.hashCode().toLong()))
            }

        /** Adds a title, which is found by a search for its name. */
        suspend fun addTitle(
            kind: MediaKind,
            title: String,
            seasons: Map<Int, Int> = mapOf(1 to 3),
        ): MetadataId {
            val id = if (kind == MediaKind.MOVIE) {
                titles.addMovie(title, hasFile = false)
            } else {
                titles.addShow(title, seasons, hasFile = { _, _ -> false })
            }
            val remoteId = RemoteId.parseOrThrow(
                "wire:${if (kind == MediaKind.MOVIE) "movie" else "tv"}:${title.hashCode() and Int.MAX_VALUE}",
            )
            db.execute("UPDATE metadata SET remote_id = ? WHERE id = ?", remoteId.canonical, id.value)
            matches[title] = ProviderMatch(ProviderId("wire"), remoteId, kind, title, null)
            return id
        }

        suspend fun find(path: String): MediaLink = mediaLinkDao.findByFilePath(path).shouldNotBeNull()

        /** Runs all jobs that are waiting, except for those that read the files. */
        suspend fun runJobs(isReversed: Boolean) {
            while (true) {
                val claimed = buildList { while (true) add(queue.claimNext(Stage.IDENTIFY, "test") ?: break) }
                if (claimed.isEmpty()) break
                (if (isReversed) claimed.reversed() else claimed).forEach { job ->
                    jobs += Stage.IDENTIFY
                    val outcome = identifier.run(job)
                    if (outcome is WorkerOutcome.Success) {
                        jobDao.complete(job.row.id, 1, outcome.value)
                    } else {
                        jobDao.fail(job.row.id, "failed", 1, terminal = true)
                    }
                }
            }
            while (true) {
                val job = queue.claimNext(Stage.ANALYZE, "test") ?: break
                jobs += Stage.ANALYZE
                mediaLinkDao.setLifecycleState(MediaLinkId(job.row.targetId), LifecycleState.READY)
                jobDao.complete(job.row.id, 1)
            }
        }

        suspend fun process(
            root: Directory,
            isReversed: Boolean = false,
        ) {
            queue.submit(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, root.id.value, "/x/${root.id.value}", nextAttemptAt = 0))
            val job = queue.claimNext(Stage.DISCOVER, "test").shouldNotBeNull()
            discoverer.run(job)
            jobDao.complete(job.row.id, 1)
            runJobs(isReversed)
        }

        suspend fun choose(
            path: String,
            remoteId: String,
        ) {
            queue.submit(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = find(path).id.value,
                    targetPath = "/x/$path",
                    payload = JobPayload.ManualMatch(RemoteId.parseOrThrow(remoteId)).encode(),
                    nextAttemptAt = 0,
                ),
            )
            runJobs(isReversed = false)
        }

        suspend fun remoteIdOf(id: MetadataId): String = metadataDao.find(id)?.remoteId.shouldNotBeNull()

        suspend fun shouldBeExtraOf(
            path: String,
            titleId: MetadataId?,
        ) = find(path).run {
            extraType.shouldNotBeNull()
            metadataId shouldBe null
            rootMetadataId shouldBe titleId
            if (titleId != null) lifecycleState shouldBe LifecycleState.READY.name
        }

        listOf(false, true).forEach { isReversed ->
            test("extras belong to the movie next to them, identified ${if (isReversed) "last" else "first"}") {
                val root = addRoot(MediaKind.MOVIE)
                val dune = addTitle(MediaKind.MOVIE, "Dune")
                val alien = addTitle(MediaKind.MOVIE, "Alien")
                val aliens = addTitle(MediaKind.MOVIE, "Aliens")
                addTitle(MediaKind.MOVIE, "Making of")
                val ofDune = listOf(
                    "/movies/Dune (2021)/Extras/Making of.mkv",
                    "/movies/Dune (2021)/Disc 2/Trailers/Main.mkv",
                    "/movies/Dune (2021)/Dune (2021)-trailer.mkv",
                    "/movies/Dune (2021)/trailer.mkv",
                )
                write("/movies/Dune (2021)/Dune (2021).mkv", "/movies/Alien.mkv", "/movies/Aliens.mkv")
                write("/movies/Alien-trailer.mkv", "/movies/Aliens-trailer.mkv", "/movies/Unknown-trailer.mkv")
                write(*ofDune.toTypedArray())
                process(root, isReversed)

                find("/movies/Dune (2021)/Dune (2021).mkv").metadataId shouldBe dune
                ofDune.forEach { shouldBeExtraOf(it, dune) }
                shouldBeExtraOf("/movies/Alien-trailer.mkv", alien)
                shouldBeExtraOf("/movies/Aliens-trailer.mkv", aliens)
                shouldBeExtraOf("/movies/Unknown-trailer.mkv", null)
                searches.toSet() shouldBe setOf("Dune", "Alien", "Aliens")
                mediaLinkDao.findByRootMetadataIds(listOf(dune), ContentAccess.All).size shouldBe 1
            }

            test("extras belong to the show around them, identified ${if (isReversed) "last" else "first"}") {
                val root = addRoot(MediaKind.TV)
                val dark = addTitle(MediaKind.TV, "Dark")
                addTitle(MediaKind.TV, "Extras")
                val extras = listOf(
                    "/tv/Dark/Extras/Making of.mkv",
                    "/tv/Dark/Season 1/Extras/Cast.mkv",
                    "/tv/Dark/Season 1/Dark S01E01-trailer.mkv",
                    "/tv/Dark/Season 2/Extras/Cast.mkv",
                )
                write("/tv/Dark/Season 1/Dark S01E01.mkv", "/tv/Dark/Season 1/Dark S01E02.mkv", *extras.toTypedArray())
                process(root, isReversed)

                extras.forEach { shouldBeExtraOf(it, dark) }
                mediaLinkDao.findByMetadataId(MetadataId("Dark-s1e1"), ContentAccess.All).size shouldBe 1
            }
        }

        test("extras are linked when their movie is added or matched later") {
            val root = addRoot(MediaKind.MOVIE)
            write("/movies/Dune (2021)/Extras/Making of.mkv")
            process(root)
            shouldBeExtraOf("/movies/Dune (2021)/Extras/Making of.mkv", null)

            write("/movies/Dune (2021)/Movie.mkv")
            process(root)
            shouldBeExtraOf("/movies/Dune (2021)/Extras/Making of.mkv", null)

            val dune = addTitle(MediaKind.MOVIE, "Dune")
            choose("/movies/Dune (2021)/Movie.mkv", remoteIdOf(dune))
            shouldBeExtraOf("/movies/Dune (2021)/Extras/Making of.mkv", dune)

            // The user corrects the match.
            val other = addTitle(MediaKind.MOVIE, "Dune 1984")
            choose("/movies/Dune (2021)/Movie.mkv", remoteIdOf(other))
            shouldBeExtraOf("/movies/Dune (2021)/Extras/Making of.mkv", other)
        }

        test("the movie of an extra can be chosen, and stays") {
            val root = addRoot(MediaKind.MOVIE)
            val dune = addTitle(MediaKind.MOVIE, "Dune")
            val alien = addTitle(MediaKind.MOVIE, "Alien")
            write("/movies/Dune.mkv", "/movies/Unknown-trailer.mkv")
            process(root)
            choose("/movies/Unknown-trailer.mkv", remoteIdOf(alien))
            shouldBeExtraOf("/movies/Unknown-trailer.mkv", alien)
            choose("/movies/Dune.mkv", remoteIdOf(dune))
            process(root)
            shouldBeExtraOf("/movies/Unknown-trailer.mkv", alien)
        }

        test("a file with extras can be matched with an episode by hand") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark")
            write("/tv/Dark/Season 1/Dark S01E01.mkv", "/tv/Dark/Extras/Lost.mkv", "/tv/Dark/Season 1/Dark S01E01-trailer.mkv")
            process(root)
            shouldBeExtraOf("/tv/Dark/Extras/Lost.mkv", dark)
            val episode = remoteIdOf(dark) + "-1-3"

            choose("/tv/Dark/Extras/Lost.mkv", episode)
            choose("/tv/Dark/Season 1/Dark S01E01-trailer.mkv", episode)
            process(root)
            find("/tv/Dark/Extras/Lost.mkv").run {
                extraType shouldBe null
                metadataId shouldBe MetadataId("Dark-s1e3")
            }
            shouldBeExtraOf("/tv/Dark/Season 1/Dark S01E01-trailer.mkv", dark)

            fs.getPath("/tv/Dark/Extras").moveTo(fs.getPath("/tv/Dark/Bonus"))
            process(root)
            find("/tv/Dark/Bonus/Lost.mkv").metadataId shouldBe MetadataId("Dark-s1e3")
        }

        listOf(2, 0).forEach { count ->
            test("extras follow the files of a show to another one that has $count of their episodes") {
                val root = addRoot(MediaKind.TV)
                val wrong = addTitle(MediaKind.TV, "Dark")
                val names = (1..3).map { "/tv/Dark/Season 1/Dark - S01E0$it.mkv" }
                val interview = "/tv/Dark/Extras/Interview.mkv"
                val chosen = "/tv/Dark/Extras/Dark S01E01 Making of.mkv"
                write(interview, chosen, *names.toTypedArray())
                process(root)
                choose(chosen, remoteIdOf(wrong))
                db.execute("UPDATE media_link SET metadata_id = NULL, extra_type = 'OTHER' WHERE file_path = ?", chosen)
                val right = addTitle(MediaKind.TV, "Other", if (count == 0) mapOf(2 to 1) else mapOf(1 to count))

                val matcher = ShowMatcher(mediaLinkDao, libraryDao, jobDao)
                val remoteId = RemoteId.parseOrThrow(remoteIdOf(right))
                matcher.match(metadataDao.find(wrong).shouldNotBeNull(), remoteId, userId = null) shouldBe ProblemGroupResult(4)
                while (true) {
                    runJobs(isReversed = false)
                    val refresh = queue.claimNext(Stage.REFRESH_METADATA, "test") ?: break
                    jobDao.complete(refresh.row.id, 1)
                }
                names.map { find(it).run { rootMetadataId to (metadataId != null) } } shouldBe
                    (1..3).map { right to (it <= count) }
                shouldBeExtraOf(interview, right)
                shouldBeExtraOf(chosen, right)
            }
        }

        test("a scan corrects bonus files that older versions took for movies") {
            val root = addRoot(MediaKind.MOVIE)
            val dune = addTitle(MediaKind.MOVIE, "Dune")
            val wrong = addTitle(MediaKind.MOVIE, "Making of")
            val path = "/movies/Dune/Extras/Making of.mkv"
            write("/movies/Dune/Dune.mkv", path, "/movies/Dune/Dune (2021) - Extended.mkv")
            process(root)
            val link = find(path)
            mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, wrong, wrong))
            db.execute("UPDATE media_link SET edition = NULL")
            val user = titles.addUser("user")
            titles.addPosition(user, wrong)

            process(root)
            shouldBeExtraOf(path, dune)
            find(path).id shouldBe link.id
            find("/movies/Dune/Dune (2021) - Extended.mkv").edition shouldBe "Extended Cut"
            PlaybackStatesDao(db).all().shouldBeEmpty()

            // Nothing is left to do.
            val updatedAt = find(path).updatedAt
            process(root)
            find(path).updatedAt shouldBe updatedAt
        }

        test("a movie that looks like an extra keeps its title and position") {
            val root = addRoot(MediaKind.MOVIE)
            val paths = mapOf(
                "/movies/Animation/Shorts/Bao.mkv" to "Bao",
                "/movies/Animation/Shorts/Piper.mkv" to "Piper",
                "/movies/The-Interview.mkv" to "The Interview",
                "/movies/Comedies/Half-Short.mkv" to "Half Short",
            )
            val ids = paths.mapValues { (_, title) -> addTitle(MediaKind.MOVIE, title) }
            listOf("Shrek", "The Matrix", "Airplane").forEach { addTitle(MediaKind.MOVIE, it) }
            write("/movies/Animation/Shrek.mkv", "/movies/The Matrix.mkv", "/movies/Comedies/Airplane.mkv")
            write(*paths.keys.toTypedArray())
            process(root)
            paths.keys.forEach {
                shouldBeExtraOf(
                    it,
                    if ("Shorts" in
                        it
                    ) {
                        find("/movies/Animation/Shrek.mkv").metadataId
                    } else {
                        find(it).rootMetadataId
                    },
                )
            }

            // An older version matched them.
            val user = titles.addUser("user")
            ids.forEach { (path, id) ->
                mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(find(path).id, id, id))
                db.execute(
                    "INSERT INTO playback_state (id, media_link_id, metadata_id, user_id, position, runtime, updated_at, created_at) " +
                        "VALUES (?, ?, ?, ?, 'PT30M', 'PT100M', '2026-01-01T00:00:00Z', '2026-01-01T00:00:00Z')",
                    path,
                    find(path).id.value,
                    id.value,
                    user.value,
                )
            }
            repeat(2) {
                process(root)
                ids.forEach { (path, id) ->
                    find(path).run { extraType to metadataId } shouldBe (null to id)
                }
            }
            PlaybackStatesDao(db).all().size shouldBe ids.size

            // It stays one in another folder.
            fs.getPath("/movies/Animation/Shorts").moveTo(fs.getPath("/movies/Animation/Other"))
            process(root)
            find("/movies/Animation/Other/Bao.mkv").metadataId shouldBe ids.values.first()
        }

        test("a movie that looks like an extra can be chosen, and stays") {
            val root = addRoot(MediaKind.MOVIE)
            val dune = addTitle(MediaKind.MOVIE, "Dune")
            val bao = addTitle(MediaKind.MOVIE, "Bao")
            val making = addTitle(MediaKind.MOVIE, "Making of")
            val other = "/movies/Animation/Shorts/Bao 4K.mkv"
            val inDune = "/movies/Dune (2021)/Extras/Documentary.mkv"
            write(
                "/movies/Animation/Shorts/Bao.mkv",
                other,
                "/movies/Dune (2021)/Dune.mkv",
                inDune,
                "/movies/Dune (2021)/Cast-interview.mkv",
            )
            process(root)
            shouldBeExtraOf("/movies/Animation/Shorts/Bao.mkv", null)
            shouldBeExtraOf(inDune, dune)

            choose("/movies/Animation/Shorts/Bao.mkv", remoteIdOf(bao))
            choose(other, remoteIdOf(bao))
            choose(inDune, remoteIdOf(making))
            // The movie itself is there, so this is about it.
            choose("/movies/Dune (2021)/Cast-interview.mkv", remoteIdOf(dune))
            repeat(2) {
                mediaLinkDao.findByMetadataId(bao, ContentAccess.All).size shouldBe 2
                mediaLinkDao.findByMetadataId(making, ContentAccess.All).single().filePath shouldBe inDune
                shouldBeExtraOf("/movies/Dune (2021)/Cast-interview.mkv", dune)
                process(root)
            }

            fs.getPath("/movies/Dune (2021)/Extras").moveTo(fs.getPath("/movies/Dune (2021)/Bonus"))
            process(root)
            find("/movies/Dune (2021)/Bonus/Documentary.mkv").metadataId shouldBe making
        }

        test("an episode whose title ends like an extra stays one") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark")
            val path = "/tv/Dark/Season 1/dark-s01e03-the-interview.mkv"
            write(path, "/tv/Dark/Season 1/Dark S01E02.mkv", "/tv/Dark/Season 1/Lost-interview.mkv")
            process(root)
            find(path).metadataId shouldBe MetadataId("Dark-s1e3")
            shouldBeExtraOf("/tv/Dark/Season 1/Lost-interview.mkv", dark)

            // The episode chosen by the user wins against the name.
            choose("/tv/Dark/Season 1/Lost-interview.mkv", remoteIdOf(dark) + "-1-1")
            process(root)
            find("/tv/Dark/Season 1/Lost-interview.mkv").metadataId shouldBe MetadataId("Dark-s1e1")
        }

        test("extras next to several movies wait for a choice, whichever is matched first") {
            val root = addRoot(MediaKind.MOVIE)
            val one = addTitle(MediaKind.MOVIE, "Kill Bill One")
            val extra = "/movies/Kill Bill/Extras/Making of.mkv"
            val chosen = "/movies/Kill Bill/Extras/Fights.mkv"
            write("/movies/Kill Bill/Kill Bill One.mkv", "/movies/Kill Bill/Kill Bill Two.mkv", extra, chosen)
            process(root)
            shouldBeExtraOf(extra, one)
            choose(chosen, remoteIdOf(one))

            val two = addTitle(MediaKind.MOVIE, "Kill Bill Two")
            choose("/movies/Kill Bill/Kill Bill Two.mkv", remoteIdOf(two))
            repeat(2) {
                shouldBeExtraOf(extra, null)
                find(extra).lifecycleState shouldBe LifecycleState.SCANNED.name
                shouldBeExtraOf(chosen, one)
                process(root)
            }
            choose(extra, remoteIdOf(two))
            process(root)
            shouldBeExtraOf(extra, two)
        }

        test("a trailer belongs to the movie with exactly its name") {
            val root = addRoot(MediaKind.MOVIE)
            val alien = addTitle(MediaKind.MOVIE, "Alien")
            addTitle(MediaKind.MOVIE, "Alien Resurrection")
            write("/movies/Alien-trailer.mkv", "/movies/Alien Resurrection.mkv")
            process(root)
            shouldBeExtraOf("/movies/Alien-trailer.mkv", null)
            write("/movies/Alien.mkv")
            process(root)
            shouldBeExtraOf("/movies/Alien-trailer.mkv", alien)
        }

        test("every file is looked up once") {
            val root = addRoot(MediaKind.TV)
            val dark = addTitle(MediaKind.TV, "Dark")
            val extras = List(5) { "/tv/Dark/Extras/Part $it of it.mkv" }
            write("/tv/Dark/Season 1/Dark S01E01.mkv", "/tv/Dark/Season 1/Dark S01E02.mkv", "/tv/Dark/Season 1/Dark S01E03.mkv")
            write(*extras.toTypedArray())
            process(root, isReversed = true)
            process(root)
            extras.forEach { shouldBeExtraOf(it, dark) }
            jobs.groupingBy { it }.eachCount() shouldBe mapOf(Stage.IDENTIFY to 8, Stage.ANALYZE to 8)
        }

        test("a file becomes an extra and a movie again when it is moved") {
            val root = addRoot(MediaKind.MOVIE)
            val dune = addTitle(MediaKind.MOVIE, "Dune")
            val alien = addTitle(MediaKind.MOVIE, "Alien")
            write("/movies/Dune (2021)/Dune.mkv", "/movies/Alien.mkv")
            process(root)
            titles.addPosition(titles.addUser("user"), alien)

            fs.getPath("/movies/Dune (2021)/Extras").createDirectories()
            fs.getPath("/movies/Alien.mkv").moveTo(fs.getPath("/movies/Dune (2021)/Extras/Alien.mkv"))
            process(root)
            shouldBeExtraOf("/movies/Dune (2021)/Extras/Alien.mkv", dune)
            PlaybackStatesDao(db).all().shouldBeEmpty()

            fs.getPath("/movies/Dune (2021)/Extras/Alien.mkv").moveTo(fs.getPath("/movies/Alien.mkv"))
            process(root)
            find("/movies/Alien.mkv").run {
                extraType shouldBe null
                metadataId shouldBe alien
            }
        }

        test("subtitles belong to the video they are named after") {
            val root = addRoot(MediaKind.MOVIE)
            val dune = addTitle(MediaKind.MOVIE, "Dune")
            write("/movies/Dune/Dune.mkv", "/movies/Dune/Dune-trailer.mkv", "/movies/Dune/Dune-trailer.en.srt", "/movies/Dune/English.srt")
            process(root)
            process(root)
            find("/movies/Dune/English.srt").metadataId shouldBe dune
            find("/movies/Dune/Dune-trailer.en.srt").run {
                metadataId shouldBe null
                rootMetadataId shouldBe dune
            }
        }
    })
