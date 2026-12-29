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
package anystream.service.webhook

import anystream.acquisition.AcquisitionChange
import anystream.acquisition.AcquisitionStates
import anystream.commands.JobId
import anystream.db.ACQUISITION_TIME
import anystream.db.AcquisitionDao
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.NamedTitlesDao
import anystream.db.SessionsDao
import anystream.db.StoredReleaseDao
import anystream.db.TestLibrary
import anystream.db.UserDao
import anystream.db.WantedItemDao
import anystream.db.WantedTitleDao
import anystream.db.WebhookDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.createAcquisition
import anystream.db.createImportSource
import anystream.db.createMediaRequest
import anystream.db.createReleaseSearch
import anystream.db.createReleaseSearchResult
import anystream.db.createWantedItem
import anystream.db.createWantedTitle
import anystream.db.createWantedVersion
import anystream.db.key
import anystream.json
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanState
import anystream.library.jobs.SqliteJobDao
import anystream.library.observability.NotificationBus
import anystream.models.AcquisitionReason
import anystream.models.AcquisitionState
import anystream.models.DirectoryId
import anystream.models.ImportSourceId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.ReleaseSearchId
import anystream.models.StoredSearchPurpose
import anystream.models.api.ServerTask
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookEvent
import anystream.models.api.WebhookInfo
import anystream.service.plugins.Plugins
import anystream.service.requests.RequestNotifier
import anystream.service.stream.PlaybackActivity
import anystream.service.stream.PlaybackChange
import anystream.service.tasks.ServerTasks
import anystream.util.SqlSessionStorage
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val SECRET_URL = "http://home.test/hook?token=private"

private class Received(
    val url: String,
    val time: String?,
    val signature: String?,
    val body: ByteArray,
) {
    val message: JsonObject get() = json.parseToJsonElement(body.decodeToString()).jsonObject
}

private fun JsonObject.text(name: String): String? = get(name)?.jsonPrimitive?.content

class WebhooksTest :
    FunSpec({
        val db by bindTestDatabase()
        val library by bindForTest({ TestLibrary(db) })
        val dao by bindForTest({ WebhookDao(db) })
        val scope by bindForTest({ CoroutineScope(SupervisorJob() + Dispatchers.Default) }, { it.cancel() })
        val received = CopyOnWriteArrayList<Received>()
        var status = HttpStatusCode.NoContent
        var active = emptyList<OperationSummaryRow>()
        var failed = emptyList<OperationSummaryRow>()
        var tasks = emptyList<ServerTask>()
        var wantedByPlugins = emptySet<WebhookEvent>()
        val sentToPlugins = mutableListOf<WebhookMessage>()

        val webhooks by bindForTest({
            val engine = MockEngine { request ->
                received += Received(
                    url = "${request.url}",
                    time = request.headers[TIMESTAMP_HEADER],
                    signature = request.headers[SIGNATURE_HEADER],
                    body = request.body.toByteArray(),
                )
                respond("the answer", status, headersOf(HttpHeaders.Location, "http://elsewhere.test/"))
            }
            Webhooks(dao, HttpClient(engine), scope, waits = List(3) { Duration.ZERO })
        })

        beforeTest {
            received.clear()
            status = HttpStatusCode.NoContent
            active = emptyList()
            failed = emptyList()
            tasks = emptyList()
            wantedByPlugins = emptySet()
            sentToPlugins.clear()
        }

        suspend fun addWebhook(
            vararg events: WebhookEvent,
            url: String = SECRET_URL,
        ) = webhooks.create(WebhookBody("Home", url, events.toSet()))

        suspend fun find(id: String): WebhookInfo = webhooks.findAll().single { it.id == id }

        suspend fun send(
            event: WebhookEvent,
            id: String = "message",
        ) = webhooks.send(event) { WebhookMessage(event.id, id = id) }

        test("only those who want an event get it, signed with their secret") {
            val (secret, webhook) = addWebhook(WebhookEvent.TITLES_ADDED).let { it.secret to it.webhook }
            addWebhook(WebhookEvent.JOB_FAILED, url = "http://other.test/")

            send(WebhookEvent.TITLES_ADDED)

            eventually(5.seconds) { find(webhook.id).lastResult.shouldNotBeNull().event shouldBe WebhookEvent.TITLES_ADDED }
            find(webhook.id).lastResult?.problem.shouldBeNull()
            val request = received.single()
            request.url shouldBe SECRET_URL
            request.signature shouldBe "sha256=${sign(secret, request.time.shouldNotBeNull(), request.body)}"
            request.message.text("event") shouldBe "titles.added"
            request.message.text("version") shouldBe "1"
        }

        test("receivers can check the signature with any library") {
            sign("secret", "1767225600", "{}".encodeToByteArray()) shouldBe
                "fa7eaa06bf97d7815f3f456e97cde70c9e50cb005f01660c8d10b10c21964887"
        }

        test("nothing is created when nobody wants the event") {
            addWebhook(WebhookEvent.JOB_FAILED)
            var isCreated = false
            webhooks.send(WebhookEvent.TITLES_ADDED) {
                isCreated = true
                WebhookMessage(WebhookEvent.TITLES_ADDED.id)
            }
            isCreated.shouldBeFalse()
        }

        test("redirects are not followed, and an event is only tried a few times") {
            status = HttpStatusCode.Found
            val id = addWebhook(WebhookEvent.JOB_FAILED).webhook.id

            send(WebhookEvent.JOB_FAILED)

            eventually(5.seconds) { dao.find(id)?.failures shouldBe 1 }
            received.map { it.url } shouldBe List(3) { SECRET_URL }
            // The receiver can tell that it is the same one.
            received.map { it.message.text("id") }.distinct() shouldHaveSize 1
            val problem = find(id).lastResult?.problem.shouldNotBeNull()
            listOf("private", "the answer", "elsewhere").forEach { problem shouldNotContain it }
        }

        test("events arrive in their order") {
            addWebhook(WebhookEvent.PLAYBACK_PAUSED, WebhookEvent.PLAYBACK_RESUMED)
            val ids = List(20) { "$it" }
            ids.forEach { send(if (it.toInt() % 2 == 0) WebhookEvent.PLAYBACK_PAUSED else WebhookEvent.PLAYBACK_RESUMED, it) }
            eventually(10.seconds) { received shouldHaveSize ids.size }
            received.map { it.message.text("id") } shouldBe ids
        }

        test("a webhook is turned off after too many failures, until somebody turns it on") {
            val id = addWebhook(WebhookEvent.JOB_FAILED).webhook.id
            status = HttpStatusCode.InternalServerError
            repeat(WEBHOOK_FAILURE_LIMIT + 2) { send(WebhookEvent.JOB_FAILED) }

            eventually(10.seconds) { find(id).hasGivenUp.shouldBeTrue() }
            find(id).isEnabled.shouldBeFalse()
            webhooks.isWanted(WebhookEvent.JOB_FAILED).shouldBeFalse()

            // A test shows whether it works again, but doesn't change that.
            webhooks.test(id)?.problem shouldBe "The receiver returned an error (500)."
            status = HttpStatusCode.OK
            webhooks
                .test(id)
                .shouldNotBeNull()
                .problem
                .shouldBeNull()
            find(id).isEnabled.shouldBeFalse()
            find(id).lastResult?.event.shouldBeNull()

            webhooks.update(id, WebhookBody("Home", SECRET_URL, setOf(WebhookEvent.JOB_FAILED))).shouldBeTrue()
            find(id).hasGivenUp.shouldBeFalse()
            dao.find(id)?.failures shouldBe 0
        }

        test("a success forgets the failures before") {
            val id = addWebhook(WebhookEvent.JOB_FAILED).webhook.id
            status = HttpStatusCode.InternalServerError
            send(WebhookEvent.JOB_FAILED)
            eventually(5.seconds) { dao.find(id)?.failures shouldBe 1 }
            status = HttpStatusCode.OK
            send(WebhookEvent.JOB_FAILED)
            eventually(5.seconds) { dao.find(id)?.failures shouldBe 0 }
        }

        test("unknown webhooks are not changed or tested") {
            webhooks.test("unknown").shouldBeNull()
            webhooks.delete("unknown").shouldBeFalse()
            webhooks.update("unknown", WebhookBody("Home", SECRET_URL, setOf(WebhookEvent.JOB_FAILED))).shouldBeFalse()
        }

        fun createEvents(): WebhookEvents {
            val jobDao = object : JobDao by SqliteJobDao(db) {
                override suspend fun activeOperations() = active

                override suspend fun listOperations(
                    libraryId: LibraryId?,
                    directoryId: DirectoryId?,
                    kind: OperationKind?,
                    status: ScanState?,
                    limit: Int,
                    beforeJobId: JobId?,
                ) = failed
            }
            val plugins = mockk<Plugins> {
                every { wants(any()) } answers { firstArg<WebhookEvent>() in wantedByPlugins }
                every { this@mockk.send(any()) } answers { sentToPlugins += firstArg<WebhookMessage>() }
            }
            val serverTasks = mockk<ServerTasks>()
            coEvery { serverTasks.get() } answers { tasks }
            return WebhookEvents(
                webhooks = webhooks,
                plugins = plugins,
                streamService = mockk(),
                sessionStorage = SqlSessionStorage(SessionsDao(db), scope),
                userDao = UserDao(db),
                titlesDao = NamedTitlesDao(db),
                jobDao = jobDao,
                serverTasks = serverTasks,
                acquisitionStates = AcquisitionStates(AcquisitionDao(db), Clock.System),
                libraryDao = LibraryDao(db),
                storedReleaseDao = StoredReleaseDao(db),
                requests = RequestNotifier(NotificationBus(), scope),
            )
        }

        fun operation(
            id: Long,
            kind: OperationKind = OperationKind.SCAN,
        ) = OperationSummaryRow(
            rootJobId = JobId(id),
            kind = kind,
            trigger = JobTrigger.AUTO,
            libraryId = LibraryId("library"),
            libraryName = "Movies",
            directoryId = null,
            targetPath = "/movies/$id",
            state = ScanState.Failed,
            startedAt = 0,
            completedAt = 1,
            totalDescendants = 0,
            pendingCount = 0,
            runningCount = 0,
            doneCount = 0,
            failedCount = 1,
            cancelledCount = 0,
            perStageProgress = emptyMap(),
            dominantStage = null,
            itemsAdded = 0,
            itemsFailed = 0,
            itemsSkipped = 0,
            lastError = "Disk is gone",
        )

        suspend fun addReadyFile(addFile: suspend () -> MediaLinkId) =
            MediaLinkDao(db).setLifecycleState(addFile(), LifecycleState.READY).shouldBeTrue()

        test("playback names the user and the title") {
            addWebhook(WebhookEvent.PLAYBACK_STARTED)
            val user = library.addUser("viewer")
            library.addShow("show", mapOf(1 to 2))
            val now = Clock.System.now()
            val state = PlaybackState(
                id = PlaybackStateId("state"),
                mediaLinkId = MediaLinkId("file"),
                metadataId = MetadataId("show-s1e2"),
                userId = user,
                position = 90.seconds,
                runtime = 40.minutes,
                createdAt = now,
                updatedAt = now,
            )

            createEvents().sendPlayback(PlaybackActivity(PlaybackChange.STARTED, PlaybackSessionId("session"), state))
            createEvents().sendPlayback(PlaybackActivity(PlaybackChange.STOPPED, PlaybackSessionId("session"), state))

            eventually(5.seconds) { received shouldHaveSize 1 }
            val message = received.single().message
            message.text("event") shouldBe "playback.started"
            message["user"]?.jsonObject?.text("id") shouldBe "viewer"
            message["playback"]?.jsonObject?.text("positionSeconds") shouldBe "90"
            val title = message["title"]?.jsonObject.shouldNotBeNull()
            listOf("type", "name", "show", "season", "episode").map(title::text) shouldBe
                listOf("TV_EPISODE", "show-s1e2", "show", "1", "2")
        }

        test("downloads name their title and library, once for each step that matters") {
            wantedByPlugins = WebhookEvent.entries.toSet()
            val movie = library.addMovie("movie")
            val download = createAcquisition("download", movie, library.libraryId(MediaKind.MOVIE), infoHash = "secret-hash")
            val events = createEvents()

            suspend fun change(
                previous: AcquisitionState?,
                state: AcquisitionState,
                reason: AcquisitionReason? = null,
            ) = events.sendDownload(AcquisitionChange(download.copy(state = state, reason = reason), previous))
            change(null, AcquisitionState.SENDING)
            change(AcquisitionState.SENDING, AcquisitionState.CHECKING)
            change(AcquisitionState.CHECKING, AcquisitionState.DOWNLOADING)
            change(AcquisitionState.DOWNLOADING, AcquisitionState.DOWNLOADING)
            change(AcquisitionState.DOWNLOADING, AcquisitionState.IMPORTING)
            change(AcquisitionState.IMPORTING, AcquisitionState.NEEDS_ATTENTION, AcquisitionReason.FILES_UNCLEAR)
            change(AcquisitionState.NEEDS_ATTENTION, AcquisitionState.IMPORTING)
            change(AcquisitionState.IMPORTING, AcquisitionState.SEEDING)
            change(AcquisitionState.SEEDING, AcquisitionState.FINISHED)
            change(AcquisitionState.DOWNLOADING, AcquisitionState.FAILED, AcquisitionReason.STALLED)

            sentToPlugins.map { it.event to it.download?.reason } shouldBe listOf(
                "download.started" to null,
                "download.needs_attention" to "FILES_UNCLEAR",
                "download.imported" to null,
                "download.failed" to "STALLED",
            )
            val message = sentToPlugins.first()
            message.title?.id shouldBe "movie"
            message.download?.name shouldBe download.releaseTitle
            message.download?.library shouldBe LibraryDao(db).fetchLibrary(library.libraryId(MediaKind.MOVIE))?.name
            sentToPlugins.forEach { json.encodeToString(it) shouldNotContain "secret" }
        }

        test("a request names its title and user, also when the server doesn't have the title") {
            wantedByPlugins = setOf(WebhookEvent.REQUEST_CREATED)
            val user = library.addUser("lea")
            val movie = library.addMovie("movie")
            val events = createEvents()
            events.sendRequest(createMediaRequest(user, "tmdb:movie:7").copy(title = "Memento", posterUrl = "http://poster.test"))
            events.sendRequest(createMediaRequest(user).copy(metadataId = movie))
            events.sendRequest(createMediaRequest(user, "tmdb:tv:8").copy(mediaKind = MediaKind.TV, title = "Show", season = 2))

            sentToPlugins.map { it.event }.distinct() shouldBe listOf("request.created")
            sentToPlugins.map { it.user?.id }.distinct() shouldBe listOf("lea")
            sentToPlugins.map { it.title?.id } shouldBe listOf("tmdb:movie:7", "movie", "tmdb:tv:8")
            sentToPlugins.map { it.title?.type } shouldBe listOf("MOVIE", "MOVIE", "TV_SHOW")
            sentToPlugins.first().title?.name shouldBe "Memento"
            sentToPlugins.last().title?.run { season to episode } shouldBe (2 to null)
            sentToPlugins.forEach { json.encodeToString(it) shouldNotContain "poster" }
        }

        test("a download without a title is only sent with its name") {
            wantedByPlugins = setOf(WebhookEvent.DOWNLOAD_STARTED)
            createEvents().sendDownload(AcquisitionChange(createAcquisition("other"), previous = null))
            sentToPlugins.single().run {
                title.shouldBeNull()
                download?.library.shouldBeNull()
                download?.id shouldBe "other"
            }
        }

        test("titles of a scan are sent together when it has ended") {
            addWebhook(WebhookEvent.TITLES_ADDED)
            val events = createEvents()
            val start = Clock.System.now() - 1.minutes
            val now = Clock.System.now() + 30.seconds
            listOf("first", "second").forEach { id ->
                val movie = library.addMovie(id, hasFile = false)
                addReadyFile { library.addFile(movie) }
            }

            active = listOf(operation(1))
            events.sendAddedTitles(start, now) shouldBe start
            active = emptyList()
            val sentUntil = events.sendAddedTitles(start, now)
            sentUntil shouldBe now - 10.seconds

            eventually(5.seconds) { received shouldHaveSize 1 }
            val message = received.single().message
            message.text("count") shouldBe "2"
            message["titles"]?.jsonArray?.map { it.jsonObject.text("name") } shouldBe listOf("first", "second")

            events.sendAddedTitles(sentUntil, now + 1.minutes) shouldBe now + 50.seconds
            received shouldHaveSize 1
        }

        test("plugins get the same message as webhooks, also without any webhook") {
            wantedByPlugins = setOf(WebhookEvent.JOB_FAILED)
            val events = createEvents()
            events.sendFailedJobs()
            failed = listOf(operation(1))
            events.sendFailedJobs()
            sentToPlugins
                .single()
                .jobs
                ?.single()
                ?.problem shouldBe "Disk is gone"
            received shouldHaveSize 0

            addWebhook(WebhookEvent.JOB_FAILED)
            failed = listOf(operation(2), operation(1))
            events.sendFailedJobs()
            eventually(5.seconds) { received shouldHaveSize 1 }
            received.single().message.text("id") shouldBe sentToPlugins.last().id
        }

        test("a long scan doesn't hold titles back forever") {
            addWebhook(WebhookEvent.TITLES_ADDED)
            active = listOf(operation(1))
            val now = Clock.System.now()
            createEvents().sendAddedTitles(now - 20.minutes, now) shouldBe now - 10.seconds
        }

        test("titles are sent again after a clock that was ahead is corrected") {
            addWebhook(WebhookEvent.TITLES_ADDED)
            val events = createEvents()
            val now = Clock.System.now()
            // Within the time that a file needs to be stored.
            events.sendAddedTitles(now - 5.seconds, now) shouldBe now - 5.seconds
            events.sendAddedTitles(now + 30.days, now) shouldBe now
        }

        test("new suggestions are sent together, without those of other programs") {
            wantedByPlugins = setOf(WebhookEvent.RELEASES_SUGGESTED)
            val now = ACQUISITION_TIME
            val source = createImportSource()
            ImportSourceDao(db).save(source)

            suspend fun suggest(
                id: String,
                foundAt: Instant,
                purpose: StoredSearchPurpose = StoredSearchPurpose.SUGGESTED,
                managedBy: ImportSourceId? = null,
            ) {
                val movie = library.addMovie(id, hasFile = false)
                val version = createWantedVersion(movie, library.libraryId(MediaKind.MOVIE)).copy(managedBy = managedBy)
                WantedTitleDao(db).add(createWantedTitle(movie), version)
                val item = createWantedItem(version)
                WantedItemDao(db).save(listOf(item))
                val search = createReleaseSearch(ReleaseSearchId("search-$id"), version).copy(purpose = purpose, foundAt = foundAt)
                StoredReleaseDao(db).save(listOf(item.key), search, listOf(createReleaseSearchResult(search.id, 1)))
            }
            val events = createEvents()
            events.sendSuggestions(now - 1.days, now) shouldBe now - 1.days
            suggest("before", now - 2.days)
            suggest("first", now - 2.hours)
            suggest("second", now - 1.hours)
            suggest("waiting", now - 1.hours, StoredSearchPurpose.WAITING)
            suggest("managed", now - 1.hours, managedBy = source.id)

            events.sendSuggestions(now - 1.days, now) shouldBe now
            val message = sentToPlugins.single()
            message.event shouldBe "releases.suggested"
            message.count shouldBe 2
            message.titles?.map { it.id }?.toSet() shouldBe setOf("first", "second")
            events.sendSuggestions(now, now + 1.days) shouldBe now
            events.sendSuggestions(now + 700.days, now) shouldBe now
            sentToPlugins shouldHaveSize 1
        }

        test("failures from before and repeated ones are not sent") {
            addWebhook(WebhookEvent.JOB_FAILED)
            val events = createEvents()
            val task = ServerTask("backup", "Back up the database", "", isRunning = false, canStart = true, problem = "Disk is full")
            failed = listOf(operation(1))
            events.sendFailedJobs()
            events.sendFailedJobs()

            failed = listOf(operation(2), operation(1))
            tasks = listOf(task)
            events.sendFailedJobs()
            events.sendFailedJobs()

            eventually(5.seconds) { received shouldHaveSize 1 }
            val jobs = received
                .single()
                .message["jobs"]
                ?.jsonArray
                .shouldNotBeNull()
                .map { it.jsonObject }
            jobs.map { it.text("kind") } shouldContainExactly listOf("TASK", "SCAN")
            jobs.map { it.text("problem") } shouldContainExactly listOf("Disk is full", "Disk is gone")

            // It worked in between.
            tasks = emptyList()
            events.sendFailedJobs()
            tasks = listOf(task)
            events.sendFailedJobs()
            eventually(5.seconds) { received shouldHaveSize 2 }
        }
    })
