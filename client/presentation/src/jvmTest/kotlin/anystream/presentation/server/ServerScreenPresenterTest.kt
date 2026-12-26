/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import anystream.client.json
import anystream.commands.CommandAcceptance
import anystream.commands.JobId
import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.DirectoryId
import anystream.models.InviteCode
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSession
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import anystream.models.ProblemType
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CreateInviteBody
import anystream.models.api.EpisodeResponse
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.HardwareDeviceStatus
import anystream.models.api.HardwareStatus
import anystream.models.api.LibraryFoldersView
import anystream.models.api.ManagedUser
import anystream.models.api.MediaLookupResponse
import anystream.models.api.OperationKindView
import anystream.models.api.OperationListView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.PlaybackSessions
import anystream.models.api.ProblemAnswerBody
import anystream.models.api.ProblemReport
import anystream.models.api.ProblemReportsCount
import anystream.models.api.ProblemReportsResponse
import anystream.models.api.ServerTask
import anystream.models.api.TriggerView
import anystream.presentation.FakeServer
import anystream.presentation.awaitModel
import anystream.presentation.episode
import anystream.presentation.present
import anystream.presentation.show
import anystream.presentation.watched
import anystream.routing.ServerPage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val SESSIONS = "/api/admin/playback-sessions"
private const val HARDWARE = "/api/admin/hardware"
private const val TASKS = "/api/admin/tasks"
private const val FOLDERS = "/api/activity/folders"
private const val OPERATIONS = "/api/activity/operations"
private const val REPORTS = "/api/problems/all"

private fun present(
    presenter: ServerScreenPresenter,
    props: ServerScreenProps,
    block: suspend (StateFlow<Any>) -> Unit,
) = present({ presenter.model(props) }, block)

class ServerScreenPresenterTest :
    FunSpec({
        val lea = UserPublic(UserId("lea"), "lea-login", "Lea")
        val first = episode(1, 2)

        fun session(
            id: String,
            state: PlaybackState,
            method: PlaybackMethod?,
        ) = PlaybackSession(PlaybackSessionId(id), state.copy(userId = lea.id), method)

        val video = session("video", watched(first, 10.minutes), PlaybackMethod.HLS_FULL)
        val music = session("music", watched(episode(9, 9), 1.minutes), PlaybackMethod.DIRECT)

        fun sessions(vararg sessions: PlaybackSession) =
            json.encodeToString(
                PlaybackSessions(
                    sessions = sessions.toList(),
                    users = mapOf(lea.id to lea),
                    mediaLookups = mapOf<_, MediaLookupResponse>(first.id to EpisodeResponse(first, show("Show"))),
                ),
            )

        /** Signed in with [permissions]. */
        fun FakeServer.presenter(vararg permissions: Permission): ServerScreenPresenter {
            val client = client()
            session.writePermissions(permissions.toSet())
            return ServerScreenPresenter(client)
        }

        test("pages need the permission that the server asks for") {
            ServerPage.allowed(setOf(Permission.ViewCollection)).shouldBeEmpty()
            ServerPage.allowed(setOf(Permission.ManageCollection)) shouldContainExactly
                listOf(ServerPage.ACTIVITY, ServerPage.LIBRARIES, ServerPage.STORAGE, ServerPage.PROBLEMS)
            ServerPage.allowed(setOf(Permission.ConfigureSystem)) shouldContainExactly
                listOf(ServerPage.ACTIVITY, ServerPage.CONVERSION, ServerPage.TASKS, ServerPage.SETTINGS)
            ServerPage.allowed(setOf(Permission.Global)) shouldContainExactly ServerPage.entries
        }

        test("the overview shows what is played and stops it") {
            val server = FakeServer()
            val presenter = server.presenter(Permission.Global)
            server.bodies["/api/problems/count"] = { json.encodeToString(ProblemReportsCount(2)) }
            present(presenter, ServerScreenProps()) { models ->
                val failed = models.awaitModel<ServerScreenModel.Overview> { it.playing?.hasFailed == true && it.openProblemCount == 2 }
                server.bodies[SESSIONS] = { sessions(video, music) }
                failed.playing.shouldNotBeNull().onRetry()
                val loaded = models.awaitModel<ServerScreenModel.Overview> { it.playing?.sessions?.size == 2 }
                val (episode, track) = loaded.playing
                    .shouldNotBeNull()
                    .sessions
                    .shouldNotBeNull()
                episode.title shouldBe "Show"
                episode.subtitle shouldBe "S1 E2 · Episode 2"
                episode.user shouldBe lea
                episode.method shouldBe "Transcoding"
                track.title shouldBe "Music or audiobook"
                track.isConverted shouldBe false

                loaded.playing.onStop(episode)
                val refused = models.awaitModel<ServerScreenModel.Overview> { it.feedback.message != null }
                refused.feedback.message shouldBe "Couldn't stop playback. Try again."
                refused.feedback.onShown()
                server.bodies["/api/stream/stop/video"] = { "" }
                server.bodies[SESSIONS] = { sessions(music) }
                refused.playing.shouldNotBeNull().onStop(episode)
                models.awaitModel<ServerScreenModel.Overview> { it.playing?.sessions?.size == 1 }.feedback.message shouldBe null
            }
            server.requests.count { it.method == HttpMethod.Delete } shouldBe 2
        }

        test("who only manages the libraries doesn't ask for what is played or scanned, and sees them without a status") {
            val server = FakeServer()
            val presenter = server.presenter(Permission.ManageCollection)
            present(presenter, ServerScreenProps()) { models ->
                val model = models.awaitModel<ServerScreenModel.Overview> { it.pages.size == 4 }
                model.playing.shouldBeNull()
            }
            present(presenter, ServerScreenProps(ServerPage.LIBRARIES)) { models ->
                val model = models.awaitModel<ServerScreenModel.Libraries> { it.libraries != null }
                model.libraries
                    .shouldNotBeNull()
                    .single()
                    .run { name to status } shouldBe ("Movies" to null)
                model.scans.shouldBeNull()
            }
            val paths = server.requests.map { it.url.encodedPath }
            paths.filter { it.startsWith("/api/admin") || it == OPERATIONS }.shouldBeEmpty()
        }

        test("the conversions are apart from other players, next to the hardware") {
            val device = HardwareDeviceStatus(
                id = "gpu",
                name = "Graphics card",
                driver = null,
                isWorking = true,
                encoders = emptyList(),
                decoders = emptyList(),
                steps = emptySet(),
                problems = emptyMap(),
                running = 1,
                maxConversions = 3,
                load = .4f,
            )

            fun status(isDetecting: Boolean) =
                json.encodeToString(HardwareStatus(isEnabled = true, isDetecting, "8.0", listOf(device), failures = emptyList()))
            val server = FakeServer()
            server.bodies[SESSIONS] = { sessions(video, music) }
            server.bodies[HARDWARE] = { status(isDetecting = false) }
            server.bodies["$HARDWARE/detect"] = { status(isDetecting = true) }
            val presenter = server.presenter(Permission.ConfigureSystem)
            present(presenter, ServerScreenProps(ServerPage.CONVERSION)) { models ->
                val loaded = models.awaitModel<ServerScreenModel.Conversion> { it.hardware != null && it.playing.sessions != null }
                loaded.playing.sessions
                    .shouldNotBeNull()
                    .map { it.id.value } shouldBe listOf("video")
                loaded.hardware.shouldNotBeNull().run {
                    summary.shouldBeNull()
                    devices.single().summary shouldBe "Transcoding 1 video of 3 max · 40% busy"
                }
                loaded.onCheckAgain()
                models.awaitModel<ServerScreenModel.Conversion> { it.hardware?.isDetecting == true }
                // It asks until the server is done.
                models.awaitModel<ServerScreenModel.Conversion> { it.hardware?.isDetecting == false }
            }
        }

        test("a library is scanned and tells what was found") {
            val now = Clock.System.now()

            fun scan(
                id: Long,
                state: OperationStateView,
                added: Int = 0,
                failed: Int = 0,
                kind: OperationKindView = OperationKindView.SCAN,
            ) = OperationSummaryView(
                rootJobId = id,
                kind = kind,
                trigger = TriggerView.MANUAL,
                libraryId = LibraryId("movies"),
                libraryName = "Movies",
                directoryId = null,
                targetPath = "/movies",
                state = state,
                startedAt = (now - 2.hours).toEpochMilliseconds(),
                completedAt = null,
                totalDescendants = 0,
                pendingCount = 0,
                runningCount = 0,
                doneCount = 0,
                failedCount = 0,
                cancelledCount = 0,
                perStageProgress = emptyMap(),
                dominantStage = null,
                itemsAdded = added,
                itemsFailed = failed,
                itemsSkipped = 0,
                lastError = "The folder is missing",
                filesTotal = 20,
                filesProcessed = 5,
                discoveryComplete = true,
            )

            fun folders(active: OperationSummaryView?) =
                json.encodeToString(
                    FolderListView(
                        listOf(
                            LibraryFoldersView(
                                libraryId = LibraryId("movies"),
                                libraryName = "Movies",
                                mediaKind = MediaKind.MOVIE,
                                folders = listOf(
                                    FolderView(
                                        directoryId = DirectoryId("folder"),
                                        libraryId = LibraryId("movies"),
                                        path = "/movies",
                                        itemsCount = 10,
                                        unmatchedCount = 2,
                                        brokenCount = 1,
                                        lastScanCompletedAt = (now - 2.hours).toEpochMilliseconds(),
                                        activeOperation = active,
                                        skippedTypes = mapOf("zip" to 2),
                                    ),
                                ),
                            ),
                        ),
                    ),
                )
            val server = FakeServer()
            // Only a scan changes the status of a library.
            server.bodies[FOLDERS] = { folders(scan(4, OperationStateView.Running, kind = OperationKindView.REFRESH_METADATA)) }
            server.bodies[OPERATIONS] = {
                val scans = listOf(scan(2, OperationStateView.Partial, added = 3, failed = 1), scan(1, OperationStateView.Failed))
                json.encodeToString(OperationListView(scans))
            }
            val presenter = server.presenter(Permission.Global)
            present(presenter, ServerScreenProps(ServerPage.LIBRARIES)) { models ->
                val loaded = models.awaitModel<ServerScreenModel.Libraries> { it.libraries != null }
                val library = loaded.libraries.shouldNotBeNull().single()
                library shouldBe ServerLibrary(
                    id = LibraryId("movies"),
                    name = "Movies",
                    status = "Scanned 2 hours ago",
                    problemCount = 3,
                    skippedFiles = "2 files with unsupported types: zip",
                )
                loaded.scans shouldBe listOf(
                    RecentScan(2, "Movies", "3 added · 2 hours ago", "1 file failed"),
                    RecentScan(1, "Movies", "Failed · 2 hours ago", "The folder is missing"),
                )

                loaded.onScan(library.id)
                val refused = models.awaitModel<ServerScreenModel.Libraries> { it.feedback.message != null }
                refused.feedback.message shouldBe "Couldn't start the scan. Try again."
                refused.feedback.onShown()
                server.bodies["/api/library/movies/scan"] = {
                    json.encodeToString(listOf<CommandAcceptance>(CommandAcceptance.Accepted(JobId(3))))
                }
                server.bodies[FOLDERS] = { folders(scan(3, OperationStateView.Running)) }
                refused.onScan(library.id)
                val scanning = models.awaitModel<ServerScreenModel.Libraries> { it.feedback.message == "Scan queued" }
                scanning.libraries
                    .shouldNotBeNull()
                    .single()
                    .run { isScanning to status } shouldBe (true to "5 of 20 files")
            }
            server.requests
                .first { it.url.encodedPath == OPERATIONS }
                .url.parameters["kind"] shouldBe "SCAN"
        }

        test("a closed report leaves the open ones and an answer stays with it") {
            val reports = listOf(1, 2).map {
                ProblemReport(it, ProblemType.SOUND, title = "Movie $it", createdAt = Instant.fromEpochSeconds(0))
            }
            val server = FakeServer()
            server.bodies[REPORTS] = { json.encodeToString(ProblemReportsResponse(reports)) }
            server.bodies["/api/problems/1"] = { "" }
            val presenter = server.presenter(Permission.ManageCollection)
            present(presenter, ServerScreenProps(ServerPage.PROBLEMS)) { models ->
                val loaded = models.awaitModel<ServerScreenModel.Problems> { it.reports?.size == 2 && !it.isLoading }
                loaded.onAnswer(reports[1], "Later", false)
                val refused = models.awaitModel<ServerScreenModel.Problems> { it.feedback.message != null }
                refused.feedback.message.shouldNotBeNull() shouldContain "Couldn't change"
                refused.feedback.onShown()
                refused.onAnswer(reports[0], "Later", false)
                val answered = models.awaitModel<ServerScreenModel.Problems> { it.reports?.first()?.answer == "Later" }
                models.awaitModel<ServerScreenModel.Problems> { it.feedback.message == "Answer saved" }
                answered.onAnswer(reports[0], null, true)
                val closed = models.awaitModel<ServerScreenModel.Problems> { it.reports?.map(ProblemReport::id) == listOf(2) }
                server.bodies[REPORTS] = { json.encodeToString(ProblemReportsResponse(emptyList())) }
                closed.onShowsClosedChanged(true)
                models.awaitModel<ServerScreenModel.Problems> { it.showsClosed && it.reports?.isEmpty() == true }
            }
            val bodies = server.requests.filter { it.method == HttpMethod.Put }.map { (it.body as TextContent).text }
            json.decodeFromString<ProblemAnswerBody>(bodies.last()) shouldBe ProblemAnswerBody(answer = null, isClosed = true)
            server.requests
                .last { it.url.encodedPath == REPORTS }
                .url.parameters["closed"] shouldBe "true"
        }

        test("a task is started and watched until it is done") {
            fun tasks(isRunning: Boolean) =
                json.encodeToString(listOf(ServerTask("backup", "Backup", "Saves the database.", isRunning, canStart = true)))
            val server = FakeServer()
            server.bodies[TASKS] = { tasks(isRunning = false) }
            val presenter = server.presenter(Permission.ConfigureSystem)
            present(presenter, ServerScreenProps(ServerPage.TASKS)) { models ->
                val loaded = models.awaitModel<ServerScreenModel.Tasks> { it.tasks != null }
                val task = loaded.tasks.shouldNotBeNull().single()
                task.status(Clock.System.now()) shouldBe "Not run since the server started"
                loaded.onStart(task)
                models
                    .awaitModel<ServerScreenModel.Tasks> { it.feedback.message != null }
                    .feedback
                    .onShown()
                server.bodies["$TASKS/backup/start"] = { "" }
                server.statuses["$TASKS/backup/start"] = HttpStatusCode.Accepted
                server.bodies[TASKS] = { tasks(isRunning = true) }
                loaded.onStart(task)
                models.awaitModel<ServerScreenModel.Tasks> { it.tasks?.single()?.isRunning == true }
                server.bodies[TASKS] = { tasks(isRunning = false) }
                models.awaitModel<ServerScreenModel.Tasks> { it.tasks?.single()?.isRunning == false }
            }
        }

        test("somebody is invited to watch, and the invite is deleted again") {
            val now = Clock.System.now()
            val invite = InviteCode(
                secret = "code",
                permissions = setOf(Permission.ViewCollection),
                createdByUserId = lea.id,
                expiresAt = now + 50.hours,
                access = null,
            )
            val users = listOf(
                ManagedUser(lea, setOf(Permission.Global), AuthSource.INTERNAL, isDisabled = false, now, lastLoginAt = now - 3.hours),
                ManagedUser(
                    user = UserPublic(UserId("kid"), "kid", "Kid", isManaged = true),
                    permissions = setOf(Permission.ViewCollection),
                    authSource = AuthSource.INTERNAL,
                    isDisabled = true,
                    createdAt = now,
                    managedBy = lea.id,
                ),
            )
            val server = FakeServer()
            server.bodies["/api/users/admin"] = { json.encodeToString(users) }
            server.bodies["/api/users/invite"] = { "[]" }
            val presenter = server.presenter(Permission.Global)
            val access = ContentAccess(setOf(LibraryId("movies")), maxAge = 12)
            present(presenter, ServerScreenProps(ServerPage.USERS)) { models ->
                val loaded = models.awaitModel<ServerScreenModel.Users> { it.users != null }
                loaded.users.shouldNotBeNull().map { it.details } shouldBe
                    listOf("Administrator · Signed in 3 hours ago", "Disabled · Profile of Lea")
                loaded.libraries.single().name shouldBe "Movies"

                server.bodies["/api/users/invite"] = {
                    val isCreating = server.requests.last().method == HttpMethod.Post
                    if (isCreating) json.encodeToString(invite) else json.encodeToString(listOf(invite))
                }
                loaded.onCreateInvite(access)
                val created = models.awaitModel<ServerScreenModel.Users> { it.invites.isNotEmpty() }
                val shown = created.invites.single()
                shown shouldBe ServerInvite("code", "https://test.local/signup?inviteCode=code", "By Lea · Expires in 2 days")
                models.awaitModel<ServerScreenModel.Users> { it.feedback.message != null && !it.isBusy }

                server.bodies["/api/users/invite/code"] = { "" }
                server.bodies["/api/users/invite"] = { "[]" }
                created.onDeleteInvite(shown)
                models.awaitModel<ServerScreenModel.Users> { it.invites.isEmpty() }
            }
            val body = server.requests.single { it.method == HttpMethod.Post }.body as TextContent
            json.decodeFromString<CreateInviteBody>(body.text) shouldBe CreateInviteBody(setOf(Permission.ViewCollection), access)
        }
    })
