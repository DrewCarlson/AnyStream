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
package anystream.presentation.server

import anystream.client.api.AcquisitionsException
import anystream.models.AcquisitionEventKind
import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionKeptReason
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionStart
import anystream.models.AcquisitionState
import anystream.models.AcquisitionWaitingReason
import anystream.models.ChosenBy
import anystream.models.CopyStep
import anystream.models.DownloadProtocol
import anystream.models.ImportStep
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.api.AcquisitionAction
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionEvent
import anystream.models.api.AcquisitionFile
import anystream.models.api.AcquisitionInfo
import anystream.models.api.AcquisitionProblem
import anystream.models.api.ClientDownloadState
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.TitleAcquisition
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class AcquisitionTextTest :
    FunSpec({
        fun episode(
            season: Int,
            number: Int,
            title: String? = null,
            state: AcquisitionItemState? = AcquisitionItemState.WANTED,
        ) = AcquisitionEpisode(MetadataId("s${season}e$number"), season, number, title, state)

        fun acquisition(
            state: AcquisitionState?,
            clientState: ClientDownloadState? = null,
            title: String? = "Varnholm",
            episodes: List<AcquisitionEpisode> = emptyList(),
            reason: AcquisitionReason? = null,
            waiting: AcquisitionWaitingReason? = null,
            leftBytes: Long? = null,
            bytesPerSecond: Long = 0,
            ratio: Double? = null,
            ratioGoal: Double? = null,
            seededSeconds: Long? = null,
            seedMinutesGoal: Int? = null,
            isBorrowed: Boolean = false,
            canPause: Boolean = true,
            action: AcquisitionAction? = null,
            seeds: Boolean = true,
            keptReason: AcquisitionKeptReason? = null,
            isPrivate: Boolean? = null,
            copyStep: CopyStep? = null,
            copyProgress: Float? = null,
            otherRelease: OtherReleaseState? = null,
            isSuperseded: Boolean = false,
            completedAt: Instant? = null,
            chosenBy: ChosenBy? = null,
        ) = AcquisitionInfo(
            id = AcquisitionId("id"),
            protocol = DownloadProtocol.TORRENT,
            metadataId = title?.let { MetadataId("title") },
            title = title,
            episodes = episodes,
            libraryName = "Movies",
            state = state,
            clientState = clientState,
            reason = reason,
            waiting = waiting,
            releaseTitle = "Varnholm.2019.1080p.WEB-DL-GRP",
            quality = "1080p WEB-DL",
            clientName = "Home",
            sizeBytes = 1000,
            leftBytes = leftBytes,
            bytesPerSecond = bytesPerSecond,
            secondsLeft = 120,
            ratio = ratio,
            ratioGoal = ratioGoal,
            seededSeconds = seededSeconds,
            seedMinutesGoal = seedMinutesGoal,
            isBorrowed = isBorrowed,
            canPause = canPause,
            action = action,
            seeds = seeds,
            keptReason = keptReason,
            isPrivate = isPrivate,
            copyStep = copyStep,
            copyProgress = copyProgress,
            otherRelease = otherRelease,
            isSuperseded = isSuperseded,
            completedAt = completedAt,
            chosenBy = chosenBy,
            createdAt = Instant.fromEpochSeconds(0),
        )

        fun AcquisitionInfo.line() = details(clientName = null) { "$it B" }.joinToString(" · ")

        test("removing what the server chose itself changes what happens with the movie") {
            val running = acquisition(AcquisitionState.DOWNLOADING, chosenBy = ChosenBy.SERVER)
            running.removalText shouldBe "AnyStream will only suggest releases for this movie from now on."
            acquisition(AcquisitionState.DOWNLOADING, chosenBy = ChosenBy.PERSON).removalText.shouldBeNull()
            acquisition(
                AcquisitionState.DOWNLOADING,
                chosenBy = ChosenBy.SERVER,
                episodes = listOf(episode(1, 1)),
            ).removalText shouldBe "AnyStream will only suggest releases for this episode from now on."
            val pack = acquisition(
                AcquisitionState.DOWNLOADING,
                chosenBy = ChosenBy.SERVER,
                episodes = (1..8).map { episode(1, it) },
            )
            pack.removalText shouldBe "AnyStream will only suggest releases for these 8 episodes from now on."
            pack.stopMonitoringText shouldBe "AnyStream will no longer look for these 8 episodes."
        }

        test("the history tells how the server found a release") {
            fun event(start: AcquisitionStart?) =
                AcquisitionEvent(1, Instant.fromEpochSeconds(0), AcquisitionEventKind.STARTED, startedBy = start).details()
            event(AcquisitionStart.FEED) shouldBe listOf("Found among the newest releases")
            event(AcquisitionStart.PLANNED_SEARCH) shouldBe listOf("Found by a search")
            event(AcquisitionStart.REQUEST) shouldBe listOf("Requested")
        }

        test("a download tells its progress, speed and quality") {
            val info = acquisition(AcquisitionState.DOWNLOADING, ClientDownloadState.DOWNLOADING, leftBytes = 250, bytesPerSecond = 50)
            info.line() shouldBe "Downloading · 75% · 50 B/s · 2 min left · 1080p WEB-DL · 1000 B"
        }

        test("what it waits for takes the place of the state") {
            val info = acquisition(AcquisitionState.IMPORTING, waiting = AcquisitionWaitingReason.FILE_IN_USE)
            info.line() shouldBe "Waiting while the current file is being played · 1080p WEB-DL · 1000 B"
        }

        test("a finished download that the server hasn't noticed yet isn't called seeding") {
            acquisition(AcquisitionState.DOWNLOADING, ClientDownloadState.SEEDING).stateLabel shouldBe "Downloaded"
        }

        test("seeding tells how far the goal is") {
            acquisition(
                state = AcquisitionState.SEEDING,
                ratio = 0.456,
                ratioGoal = 1.0,
                seededSeconds = 2 * 86_400,
                seedMinutesGoal = 7 * 1440,
            ).seedingText shouldBe "Ratio 0.46 of 1 · 5 days left"
        }

        test("a torrent without a goal says that it stays, but not one that somebody else added") {
            acquisition(AcquisitionState.SEEDING, ratio = 2.0).seedingText shouldBe "Ratio 2 · Stays until you remove it"
            acquisition(AcquisitionState.SEEDING, ratio = 2.0, isBorrowed = true).seedingText shouldBe "Ratio 2"
        }

        test("a torrent that isn't seeded says why it's still there") {
            fun kept(reason: AcquisitionKeptReason?) =
                acquisition(AcquisitionState.SEEDING, ratio = 0.5, seeds = false, keptReason = reason)
            kept(null).run {
                group shouldBe AcquisitionGroup.NOT_SEEDING
                stateLabel shouldBe "Not seeding"
                line() shouldBe "Will be removed from Home · 1080p WEB-DL · 1000 B"
            }
            kept(AcquisitionKeptReason.PARTLY_IMPORTED).keptText shouldBe
                "Only a part of it is in your library, so it stays until you remove it"
            for (reason in AcquisitionKeptReason.entries) kept(reason).keptText.shouldNotBeNull()
        }

        test("a torrent of a private tracker says why it's seeded anyway") {
            val info = acquisition(
                state = AcquisitionState.SEEDING,
                ratio = 2.0,
                isPrivate = true,
                keptReason = AcquisitionKeptReason.PRIVATE_TRACKER,
            )
            info.group shouldBe AcquisitionGroup.SEEDING
            info.line() shouldBe
                "Ratio 2 · Stays until you remove it · Seeds because it's from a private tracker · 1080p WEB-DL · 1000 B"
        }

        test("a failed download says what comes next, and its reason after that") {
            fun failed(other: OtherReleaseState?) =
                acquisition(
                    state = AcquisitionState.FAILED,
                    clientState = ClientDownloadState.DOWNLOADING,
                    reason = AcquisitionReason.SAMPLE,
                    leftBytes = 250,
                    bytesPerSecond = 50,
                    otherRelease = other,
                )
            failed(OtherReleaseState.SEARCHING).run {
                group shouldBe AcquisitionGroup.FAILED
                outcomeText shouldBe "Looking for another release"
                line() shouldBe "The video is only a sample"
                percentDone.shouldBeNull()
                control.shouldBeNull()
                // They were deleted.
                keptFilesText { "$it B" }.shouldBeNull()
            }
            failed(OtherReleaseState.NOT_FOUND).outcomeText shouldBe "No other release found"
            failed(null).outcomeText shouldBe "The video is only a sample"
            failed(null).line() shouldBe ""
        }

        test("files of a failed download that stay say how large they are and why") {
            fun kept(
                reason: AcquisitionKeptReason,
                isPrivate: Boolean? = null,
                isComplete: Boolean = true,
                leftBytes: Long? = null,
            ) = acquisition(
                state = AcquisitionState.FAILED,
                reason = AcquisitionReason.SAMPLE,
                leftBytes = leftBytes,
                keptReason = reason,
                isPrivate = isPrivate,
                completedAt = Instant.fromEpochSeconds(1).takeIf { isComplete },
            ).keptFilesText { "$it B" }
            kept(AcquisitionKeptReason.PRIVATE_TRACKER, isPrivate = true) shouldBe
                "Its files (1000 B) stay in Home because it's from a private tracker"
            kept(AcquisitionKeptReason.PRIVATE_TRACKER) shouldBe
                "Its files (1000 B) stay in Home because its tracker may be private"
            // It was refused before everything was there.
            kept(AcquisitionKeptReason.PRIVATE_TRACKER, isPrivate = true, isComplete = false) shouldBe
                "Its files (up to 1000 B) stay in Home because it's from a private tracker"
            // The server stopped it then.
            kept(AcquisitionKeptReason.PRIVATE_TRACKER, isPrivate = true, isComplete = false, leftBytes = 820) shouldBe
                "Its files (180 B) stay in Home because it's from a private tracker"
            kept(AcquisitionKeptReason.USED_BY_LIBRARY) shouldBe "Its files (1000 B) stay in Home because your library may use them"
            kept(AcquisitionKeptReason.FILES_WERE_THERE) shouldBe "Its files (1000 B) stay in Home because some may have been there before"
            AcquisitionKeptReason.entries.forEach { kept(it).shouldNotBeNull() shouldContain "1000 B" }
        }

        test("a download without sources isn't shown as loading, but only until it has some again") {
            fun stalled(isSuperseded: Boolean) =
                acquisition(AcquisitionState.DOWNLOADING, ClientDownloadState.STALLED, leftBytes = 250, isSuperseded = isSuperseded)
            stalled(isSuperseded = true).run {
                group shouldBe AcquisitionGroup.FAILED
                percentDone.shouldBeNull()
                control.shouldBeNull()
                outcomeText shouldBe "No sources were found"
                // The rest was never loaded.
                keptSizeText { "$it B" } shouldBe "750 B"
            }
            stalled(isSuperseded = false).run {
                group shouldBe AcquisitionGroup.ACTIVE
                percentDone shouldBe 75.0
            }
        }

        test("a download from Usenet doesn't have sources") {
            AcquisitionReason.STALLED.text(protocol = DownloadProtocol.USENET) shouldBe "The download made no progress"
            AcquisitionReason.STALLED.text(protocol = DownloadProtocol.TORRENT) shouldBe "No sources were found"
        }

        test("copying and comparing are shown with their progress") {
            acquisition(AcquisitionState.IMPORTING, copyStep = CopyStep.COPYING, copyProgress = 0.21f).line() shouldBe
                "Copying to your library · 21% · 1080p WEB-DL · 1000 B"
            acquisition(AcquisitionState.IMPORTING, copyStep = CopyStep.COMPARING, copyProgress = 0.75f).line() shouldBe
                "Comparing the copy with the download · 75% · 1080p WEB-DL · 1000 B"
        }

        test("the client is named once while it's waited for") {
            val offline = acquisition(AcquisitionState.DOWNLOADING, waiting = AcquisitionWaitingReason.CLIENT_UNREACHABLE)
            offline.details("Home") { "$it B" }.joinToString(" · ") shouldBe
                "Waiting for Home · 1080p WEB-DL · 1000 B"
            val paused = acquisition(AcquisitionState.DOWNLOADING, waiting = AcquisitionWaitingReason.CLIENT_PAUSED)
            paused.waitingText shouldBe "All downloads are paused in Home"
        }

        test("which disk is full depends on what is waiting") {
            acquisition(AcquisitionState.DOWNLOADING, waiting = AcquisitionWaitingReason.NOT_ENOUGH_SPACE).waitingText shouldBe
                "Waiting for free space in the download folder"
            acquisition(AcquisitionState.IMPORTING, waiting = AcquisitionWaitingReason.NOT_ENOUGH_SPACE).waitingText shouldBe
                "Waiting for free disk space"
        }

        test("episodes that the download doesn't have aren't counted") {
            val episodes = (1..3).map { episode(1, it) }
            (episodes.take(2) + episode(1, 3, state = AcquisitionItemState.NOT_INCLUDED)).label() shouldBe "Season 1 · Episodes 1–2"
            // Then nothing else says what the download was for.
            (1..3).map { episode(1, it, state = AcquisitionItemState.NOT_INCLUDED) }.label() shouldBe "Season 1 · Episodes 1–3"
        }

        test("a replaced file is named instead of the release") {
            fun event(kind: AcquisitionEventKind) =
                AcquisitionEvent(
                    id = 1,
                    happenedAt = Instant.fromEpochSeconds(0),
                    kind = kind,
                    releaseTitle = "Release",
                    reasonDetail = "Folder/Old.mkv",
                )
            event(AcquisitionEventKind.REPLACED).fileOrRelease shouldBe "Folder/Old.mkv"
            event(AcquisitionEventKind.REPLACED).details().shouldBeEmpty()
            event(AcquisitionEventKind.KEPT).run {
                label shouldBe "Old file kept"
                fileOrRelease shouldBe "Folder/Old.mkv"
                details().shouldBeEmpty()
            }
            event(AcquisitionEventKind.FAILED).fileOrRelease shouldBe "Release"
            event(AcquisitionEventKind.FAILED).details() shouldContainExactly listOf("Old.mkv")
        }

        test("problems come first and say what is wrong instead of a state") {
            val info = acquisition(AcquisitionState.NEEDS_ATTENTION, reason = AcquisitionReason.IMPORT_NOT_SET_UP)
            info.group shouldBe AcquisitionGroup.PROBLEM
            info.problemText shouldBe "File names aren't set up for Movies yet"
            info.line() shouldBe "1080p WEB-DL · 1000 B"
            info.adviceFor(AdviceReader.USER).shouldNotBeNull() shouldContain "administrator"
            info.adviceFor(AdviceReader.ADMINISTRATOR).shouldBeNull()
        }

        test("unclear files are named after what the download is for") {
            val reason = AcquisitionReason.FILES_UNCLEAR
            acquisition(AcquisitionState.NEEDS_ATTENTION, reason = reason).problemText.shouldNotBeNull() shouldContain "movie"
            acquisition(AcquisitionState.NEEDS_ATTENTION, episodes = listOf(episode(1, 1)), reason = reason)
                .problemText
                .shouldNotBeNull() shouldContain "episodes"
        }

        test("states and reasons of newer servers have a text") {
            val unknown = acquisition(state = null)
            unknown.group shouldBe AcquisitionGroup.ACTIVE
            unknown.stateLabel shouldBe "Unknown status"
            acquisition(AcquisitionState.NEEDS_ATTENTION).problemText shouldBe "Something went wrong"
        }

        test("only what is loading can be paused, if the client is able to") {
            val downloading = ClientDownloadState.DOWNLOADING
            acquisition(AcquisitionState.DOWNLOADING, downloading).control shouldBe DownloadControl.PAUSE
            acquisition(AcquisitionState.DOWNLOADING, ClientDownloadState.PAUSED).control shouldBe DownloadControl.RESUME
            acquisition(AcquisitionState.DOWNLOADING, downloading, canPause = false).control.shouldBeNull()
            acquisition(AcquisitionState.IMPORTING, ClientDownloadState.PAUSED).control.shouldBeNull()
        }

        test("episodes are summed up") {
            emptyList<AcquisitionEpisode>().label().shouldBeNull()
            listOf(episode(1, 2, "Fog")).label() shouldBe "S1 E2 · Fog"
            (1..8).map { episode(1, it) }.label() shouldBe "Season 1 · Episodes 1–8"
            listOf(episode(1, 5), episode(1, 1), episode(1, 2)).label() shouldBe "Season 1 · Episodes 1–2, 5"
            listOf(1, 3, 5, 7).map { episode(2, it) }.label() shouldBe "Season 2 · 4 episodes"
            listOf(episode(1, 1), episode(2, 1), episode(3, 1)).label() shouldBe "Seasons 1–3 · 3 episodes"
            listOf(episode(0, 1), episode(0, 2)).label() shouldBe "Specials · Episodes 1–2"
        }

        test("the history says what happened to what") {
            AcquisitionEvent(
                id = 1,
                happenedAt = Instant.fromEpochSeconds(0),
                kind = AcquisitionEventKind.FAILED,
                season = 1,
                episode = 2,
                reason = AcquisitionReason.INCOMPLETE,
            ).details() shouldContainExactly listOf("S1 E2", "Parts of the download are missing")
            AcquisitionEvent(
                id = 2,
                happenedAt = Instant.fromEpochSeconds(0),
                kind = AcquisitionEventKind.REMOVED,
                itemCount = 8,
                reason = AcquisitionReason.BY_USER,
                userName = "Alex",
            ).details() shouldContainExactly listOf("8 episodes", "by Alex")
        }

        test("failures are only shown until the title is downloaded again, for a day") {
            val now = Instant.fromEpochSeconds(1_000_000)

            fun event(
                id: Int,
                kind: AcquisitionEventKind,
                title: String?,
                hoursAgo: Int,
            ) = AcquisitionEvent(id, now - hoursAgo.hours, kind, metadataId = title?.let(::MetadataId))
            listOf(
                event(6, AcquisitionEventKind.STARTED, "again", hoursAgo = 1),
                event(5, AcquisitionEventKind.FAILED, "again", hoursAgo = 2),
                event(4, AcquisitionEventKind.FAILED, "open", hoursAgo = 3),
                event(3, AcquisitionEventKind.STARTED, "open", hoursAgo = 4),
                event(2, AcquisitionEventKind.FAILED, null, hoursAgo = 5),
                event(1, AcquisitionEventKind.FAILED, "old", hoursAgo = 25),
            ).openFailures(now).map { it.id } shouldContainExactly listOf(4, 2)
        }

        test("a failed episode stays until it's downloaded again itself") {
            val now = Instant.fromEpochSeconds(1_000_000)

            fun event(
                id: Int,
                kind: AcquisitionEventKind,
                episode: Int?,
            ) = AcquisitionEvent(id, now, kind, metadataId = MetadataId("show"), season = episode?.let { 1 }, episode = episode)
            val failures = listOf(
                event(1, AcquisitionEventKind.FAILED, 1),
                event(2, AcquisitionEventKind.FAILED, 2),
                event(3, AcquisitionEventKind.FAILED, null),
            )

            fun openAfter(episode: Int?) =
                (listOf(event(4, AcquisitionEventKind.STARTED, episode)) + failures).openFailures(now).map { it.id }
            openAfter(2) shouldContainExactly listOf(1, 3)
            openAfter(null).shouldBeEmpty()
        }

        test("failures that the queue has or that somebody removed aren't open") {
            val now = Instant.fromEpochSeconds(1_000_000)

            fun event(
                id: Int,
                kind: AcquisitionEventKind,
                acquisition: String,
            ) = AcquisitionEvent(id, now, kind, acquisitionId = AcquisitionId(acquisition), metadataId = MetadataId("title-$acquisition"))
            listOf(
                event(4, AcquisitionEventKind.REMOVED, "removed"),
                event(3, AcquisitionEventKind.FAILED, "open"),
                event(2, AcquisitionEventKind.FAILED, "queued"),
                event(1, AcquisitionEventKind.FAILED, "removed"),
            ).openFailures(now, queued = setOf(AcquisitionId("queued"))).map { it.id } shouldContainExactly listOf(3)
        }

        test("trying again is named after what it does") {
            fun problem(reason: AcquisitionReason) =
                acquisition(AcquisitionState.NEEDS_ATTENTION, reason = reason, action = AcquisitionAction.TRY_AGAIN)
            problem(AcquisitionReason.CLIENT_ERROR).actionLabel shouldBe "Try again"
            listOf(AcquisitionReason.WRONG_QUALITY, AcquisitionReason.WRONG_LANGUAGE).forEach { reason ->
                problem(reason).actionLabel shouldBe "Import anyway"
                problem(reason).adviceFor(AdviceReader.USER).shouldNotBeNull() shouldContain "as it is"
            }
        }

        test("importing deleted episodes says how many can come back") {
            fun problem(vararg states: AcquisitionItemState?) =
                acquisition(
                    AcquisitionState.NEEDS_ATTENTION,
                    episodes = states.mapIndexed { index, state -> episode(1, index + 1, state = state) },
                    reason = AcquisitionReason.FILE_DELETED,
                    action = AcquisitionAction.TRY_AGAIN,
                )
            val several = problem(AcquisitionItemState.WANTED, AcquisitionItemState.WANTED, AcquisitionItemState.SKIPPED, null)
            several.actionLabel shouldBe "Import anyway"
            several.problemText shouldBe "Files in your library were deleted during the download"
            several.adviceFor(AdviceReader.USER) shouldBe
                "Importing it brings back up to 2 episodes. Remove the download if you don't want them."
            val single = problem(AcquisitionItemState.WANTED)
            single.problemText shouldBe "The file in your library was deleted during the download"
            single.adviceFor(AdviceReader.USER) shouldBe "Remove the download if you don't want the episode back."
            problem().adviceFor(AdviceReader.USER) shouldBe "Remove the download if you don't want the title back."
        }

        test("files say what they are and where they went") {
            fun file(
                ids: List<MetadataId>,
                step: ImportStep?,
                problem: AcquisitionReason? = null,
            ) = AcquisitionFile(
                index = 0,
                path = "a.mkv",
                sizeBytes = 5,
                kind = AcquisitionFileKind.VIDEO,
                metadataIds = ids,
                target = "Varnholm/Season 01/a.mkv",
                step = step,
                problem = problem,
                problemDetail = "3 min",
            )
            val episodes = listOf(episode(1, 1), episode(1, 2))
            file(listOf(MetadataId("s1e2")), ImportStep.DONE).details(episodes) { "$it B" } shouldContainExactly
                listOf("S1 E2", "5 B", "In your library as Varnholm/Season 01/a.mkv")
            file(emptyList(), step = null).details(episodes) { "$it B" } shouldContainExactly listOf("5 B", "Not assigned")
            val sample = file(emptyList(), ImportStep.SKIPPED, AcquisitionReason.SAMPLE)
            sample.details(episodes) { "$it B" } shouldContainExactly listOf("5 B")
            sample.problemText shouldBe "The video is only a sample · 3 min"
            // The whole download says that once.
            file(emptyList(), step = null, AcquisitionReason.FILES_UNCLEAR).problemText.shouldBeNull()
            file(emptyList(), step = null).details(episodes, isDecided = false) { "$it B" } shouldContainExactly listOf("5 B")
        }

        test("a title page only tells what somebody waits for") {
            TitleAcquisition(AcquisitionState.DOWNLOADING, progress = 0.45f, secondsLeft = 720).text() shouldBe
                "Downloading · 45% · 12 min left"
            TitleAcquisition(
                AcquisitionState.NEEDS_ATTENTION,
                acquisitionId = AcquisitionId("a"),
                reason = AcquisitionReason.CLIENT_DELETED,
            ).text() shouldBe "The download needs attention · The download client was deleted in the settings"
            TitleAcquisition(AcquisitionState.SEEDING).text().shouldBeNull()
            TitleAcquisition(AcquisitionState.FAILED).text().shouldBeNull()
        }

        test("a title page tells whether another release comes") {
            fun title(
                other: OtherReleaseState,
                state: AcquisitionState = AcquisitionState.FAILED,
                id: AcquisitionId? = null,
            ) = TitleAcquisition(state, progress = 0.4f, acquisitionId = id, otherRelease = other)
            listOf(AcquisitionState.FAILED, AcquisitionState.DOWNLOADING).forEach { state ->
                val searching = title(OtherReleaseState.SEARCHING, state)
                searching.text() shouldBe "Looking for another release"
                searching.goesOn shouldBe true
                searching.shownProgress.shouldBeNull()
            }
            // Others can't choose one.
            title(OtherReleaseState.NOT_FOUND).text().shouldBeNull()
            title(OtherReleaseState.NOT_FOUND, id = AcquisitionId("a")).run {
                text() shouldBe "No other release found"
                goesOn shouldBe false
            }
        }

        test("a title page doesn't show a torrent as loading that only stays for its site") {
            fun title(
                id: AcquisitionId? = AcquisitionId("a"),
                other: OtherReleaseState? = null,
            ) = TitleAcquisition(AcquisitionState.DOWNLOADING, 0.4f, acquisitionId = id, otherRelease = other, isSuperseded = true)
            title().run {
                text() shouldBe "No sources"
                goesOn shouldBe false
                shownProgress.shouldBeNull()
            }
            title(id = null).text().shouldBeNull()
            title(other = OtherReleaseState.SEARCHING).run {
                text() shouldBe "Looking for another release"
                goesOn shouldBe true
            }
        }

        test("viewers aren't told to do something about a problem") {
            val complete = TitleAcquisition(AcquisitionState.NEEDS_ATTENTION, isComplete = true)
            complete.text().shouldNotBeNull() shouldNotContain "attention"
            // Neither when nothing is downloaded, nor when only a better file is missing.
            complete.text(canPlay = true).shouldBeNull()
            TitleAcquisition(AcquisitionState.NEEDS_ATTENTION).text().shouldBeNull()
            TitleAcquisition(AcquisitionState.NEEDS_ATTENTION, acquisitionId = AcquisitionId("id")).text().shouldNotBeNull() shouldContain
                "attention"
        }

        test("errors of the client are told by its name, others by their own text") {
            AcquisitionsException(AcquisitionProblem.CLIENT, ClientDownloadsProblem.UNREACHABLE).acquisitionExplanation("Home") shouldBe
                "Couldn't connect to Home."
            AcquisitionsException(AcquisitionProblem.LIBRARY_REQUIRED, null).acquisitionExplanation() shouldBe "Choose a library."
            AcquisitionsException(AcquisitionProblem.NOT_WRITABLE, null).acquisitionExplanation() shouldContain "allowed to write"
            AcquisitionsException(AcquisitionProblem.IMPORT_RUNNING, null).acquisitionExplanation() shouldContain "being imported"
            AcquisitionsException(null, null).acquisitionExplanation() shouldBe "Something went wrong on the server."
            IllegalStateException("secret").acquisitionExplanation() shouldBe "Check your connection and try again."
        }

        test("all texts are complete and without a period, as they are part of a line") {
            AcquisitionReason.entries.forEach { reason ->
                reason.text().isNotBlank() shouldBe true
                reason.text().endsWith(".") shouldBe false
            }
            AcquisitionProblem.entries.forEach { it.text.endsWith(".") shouldBe true }
        }
    })
