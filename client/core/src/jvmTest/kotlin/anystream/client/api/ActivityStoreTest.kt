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
package anystream.client.api

import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.client.util.activeScan
import anystream.client.util.matches
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.FolderListView
import anystream.models.api.FolderView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.LibraryFoldersView
import anystream.models.api.Notification
import anystream.models.api.OperationKindView
import anystream.models.api.OperationStateView
import anystream.models.api.OperationSummaryView
import anystream.models.api.TriggerView
import anystream.models.api.fileName
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ActivityStoreTest :
    FunSpec({
        test("subscribers share a snapshot and only affected libraries refresh") {
            val (core, _) = fakeCore { respondJson("{}") }
            val store = ActivityStore(core, MutableSharedFlow())
            val aRequests = AtomicInteger()
            val bRequests = AtomicInteger()
            val ready = Channel<CursorPager<Int, Unit>>(Channel.UNLIMITED)
            val observers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val fetchA: suspend (Unit?) -> CursorPage<Int, Unit> = { CursorPage(listOf(aRequests.incrementAndGet()), null) }
                val first = observers.launch { store.observe(listOf("a"), LibraryId("a"), fetchA) { ready.trySend(it) } }
                val a = withTimeout(5_000) { ready.receive() }
                withTimeout(5_000) { a.state.first { it.items == listOf(1) } }
                val second = observers.launch { store.observe(listOf("a"), LibraryId("a"), fetchA) { ready.trySend(it) } }
                withTimeout(5_000) { ready.receive() } shouldBe a
                val other = observers.launch {
                    store.observe<Int, Unit>(
                        listOf("b"),
                        LibraryId("b"),
                        { CursorPage(listOf(bRequests.incrementAndGet()), null) },
                    ) { ready.trySend(it) }
                }
                val b = withTimeout(5_000) { ready.receive() }
                withTimeout(5_000) { b.state.first { it.items == listOf(1) } }
                store.invalidate(LibraryId("a"))
                aRequests.get() shouldBe 2
                bRequests.get() shouldBe 1
                first.cancelAndJoin()
                store.invalidate(LibraryId("a"))
                aRequests.get() shouldBe 3
                second.cancelAndJoin()
                other.cancelAndJoin()
                store.invalidate()
                aRequests.get() shouldBe 3
                bRequests.get() shouldBe 1
            } finally {
                observers.cancel()
                core.http.close()
                core.scope.cancel()
            }
        }

        test("only another session empties what was loaded") {
            val (core, _) = fakeCore { respondJson("{}") }
            val store = ActivityStore(core, MutableSharedFlow())
            val ready = CompletableDeferred<CursorPager<Int, Unit>>()
            try {
                core.scope.launch {
                    store.observe<Int, Unit>(listOf("a"), null, { CursorPage(listOf(1), null) }) { ready.complete(it) }
                }
                val pager = withTimeout(5_000) { ready.await() }
                withTimeout(5_000) { pager.state.first { it.items == listOf(1) } }
                // Like the session from the start when it arrives after the first page.
                core.sessionManager.writeToken("test-token")
                delay(200)
                pager.state.value.items shouldBe listOf(1)
                core.sessionManager.writeToken("other-token")
                withTimeout(5_000) { pager.state.first { it.items.isEmpty() } }
            } finally {
                core.http.close()
                core.scope.cancel()
            }
        }

        fun run(
            id: Long,
            pending: Int,
        ) = OperationSummaryView(
            rootJobId = id,
            kind = OperationKindView.SCAN,
            trigger = TriggerView.MANUAL,
            libraryId = LibraryId("lib"),
            libraryName = "Movies",
            directoryId = DirectoryId("folder"),
            targetPath = "/movies",
            state = if (pending > 0) OperationStateView.Running else OperationStateView.Completed,
            startedAt = id,
            completedAt = if (pending > 0) null else id + 1,
            totalDescendants = 1,
            pendingCount = pending,
            runningCount = 0,
            doneCount = 1 - pending,
            failedCount = 0,
            cancelledCount = 0,
            perStageProgress = emptyMap(),
            dominantStage = null,
            itemsAdded = 0,
            itemsFailed = 0,
            itemsSkipped = 0,
            lastError = null,
        )

        test("run changes update the folder status in place") {
            val folders = FolderListView(
                listOf(
                    LibraryFoldersView(
                        LibraryId("lib"),
                        "Movies",
                        MediaKind.MOVIE,
                        listOf(FolderView(DirectoryId("folder"), LibraryId("lib"), "/movies", 1, 0, 0, null)),
                    ),
                ),
            )
            val running = patchRun(folders, run(3, pending = 1)) as FolderListView
            running.libraries
                .single()
                .folders
                .single()
                .activeOperation
                ?.rootJobId shouldBe 3L
            val done = patchRun(running, run(3, pending = 0)) as FolderListView
            done.libraries.single().folders.single().let {
                it.activeOperation shouldBe null
                it.latestScan?.rootJobId shouldBe 3L
            }
        }

        test("refreshing metadata doesn't change the status of a folder") {
            val folder = FolderView(DirectoryId("folder"), LibraryId("lib"), "/movies", 1, 0, 0, null)
            val folders = FolderListView(listOf(LibraryFoldersView(LibraryId("lib"), "Movies", MediaKind.MOVIE, listOf(folder))))
            val refresh = run(4, pending = 1).copy(kind = OperationKindView.REFRESH_METADATA)

            fun FolderListView.only() = libraries.single().folders.single()
            (patchRun(folders, refresh) as FolderListView).only().activeScan shouldBe null
            val scanning = patchRun(folders, run(3, pending = 1)) as FolderListView
            (patchRun(scanning, refresh) as FolderListView).only().activeScan?.rootJobId shouldBe 3L
            // The server tells about whatever was started last.
            folder.copy(activeOperation = refresh).activeScan shouldBe null
            folder.copy(activeOperation = refresh, latestScan = run(3, pending = 1)).activeScan?.rootJobId shouldBe 3L
        }

        test("the overview of the folders is loaded when a scan starts and ends, not for each of its files") {
            val (core, _) = fakeCore { respondJson("{}") }
            val notifications = MutableSharedFlow<Notification>()
            val library = LibraryId("lib")
            val idle = ActivitySnapshot(revision = 1)
            val scan = ActivityTask(
                id = "scan:lib",
                kind = ActivityKind.SCAN,
                state = ActivityState.RUNNING,
                libraryId = library,
                startedAt = Instant.fromEpochMilliseconds(0),
            )
            val activity = MutableStateFlow<ActivitySnapshot?>(idle)
            val store = ActivityStore(core, notifications, activity)
            val requests = MutableStateFlow(0)
            val observers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                observers.launch {
                    store.observe<FolderListView, Unit>(
                        listOf("folders"),
                        null,
                        {
                            requests.value++
                            CursorPage(listOf(FolderListView(emptyList())), null)
                        },
                    ) {}
                }
                withTimeout(5_000) { requests.first { it == 1 } }
                withTimeout(5_000) { notifications.subscriptionCount.first { it > 0 } }
                activity.value = idle.copy(revision = 2, tasks = listOf(scan))
                withTimeout(5_000) { requests.first { it == 2 } }

                val file = ItemSummaryView(
                    MediaLinkId("a"),
                    library,
                    "Movies",
                    "/movies/a.mkv",
                    LifecycleState.READY,
                    0,
                    null,
                    null,
                    ItemVerbState.HEALTHY,
                )
                notifications.emit(Notification.ItemStatusChanged(file))
                activity.value = idle.copy(revision = 3, tasks = listOf(scan.copy(done = 1, total = 2)))
                delay(2_500)
                requests.value shouldBe 2

                activity.value = idle.copy(revision = 4, tasks = listOf(scan.copy(state = ActivityState.DONE)))
                withTimeout(5_000) { requests.first { it == 3 } }
            } finally {
                observers.cancel()
                core.http.close()
                core.scope.cancel()
            }
        }

        test("a single change during a long scan is loaded after a while, without another one") {
            val (core, _) = fakeCore { respondJson("{}") }
            val notifications = MutableSharedFlow<Notification>()
            val library = LibraryId("lib")
            val scan = ActivityTask(
                id = "scan:lib",
                kind = ActivityKind.SCAN,
                state = ActivityState.RUNNING,
                libraryId = library,
                startedAt = Instant.fromEpochMilliseconds(0),
            )
            val activity = MutableStateFlow<ActivitySnapshot?>(ActivitySnapshot(revision = 1))
            val store = ActivityStore(core, notifications, activity, overviewInterval = 4.seconds)
            val requests = MutableStateFlow(0)
            val observers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                observers.launch {
                    store.observe<FolderListView, Unit>(
                        listOf("folders"),
                        null,
                        {
                            requests.value++
                            CursorPage(listOf(FolderListView(emptyList())), null)
                        },
                    ) {}
                }
                withTimeout(5_000) { requests.first { it == 1 } }
                withTimeout(5_000) { notifications.subscriptionCount.first { it > 0 } }
                activity.value = ActivitySnapshot(revision = 2, tasks = listOf(scan))
                withTimeout(5_000) { requests.first { it == 2 } }

                val file = ItemSummaryView(
                    MediaLinkId("a"),
                    library,
                    "Movies",
                    "/movies/a.mkv",
                    LifecycleState.READY,
                    0,
                    null,
                    null,
                    ItemVerbState.HEALTHY,
                )
                notifications.emit(Notification.ItemStatusChanged(file))
                withTimeout(15_000) { requests.first { it == 3 } }
            } finally {
                observers.cancel()
                core.http.close()
                core.scope.cancel()
            }
        }

        test("file changes replace the matching row only") {
            fun item(
                id: String,
                state: LifecycleState,
            ) = ItemSummaryView(MediaLinkId(id), LibraryId("lib"), "Movies", "/movies/$id.mkv", state, 0, null, null, ItemVerbState.BROKEN)
            val changed = item("a", LifecycleState.READY)
            patchItem(item("a", LifecycleState.FAILED), changed) shouldBe changed
            patchItem(item("b", LifecycleState.FAILED), changed) shouldBe item("b", LifecycleState.FAILED)
        }

        test("file lists refresh only when a changed file enters them") {
            val (core, _) = fakeCore { respondJson("{}") }
            val notifications = MutableSharedFlow<Notification>()
            val store = ActivityStore(core, notifications)

            fun file(
                id: String,
                verb: ItemVerbState,
            ) = ItemSummaryView(MediaLinkId(id), LibraryId("lib"), "Movies", "/movies/$id.mkv", LifecycleState.FAILED, 0, null, null, verb)
            val requests = AtomicInteger()
            val ready = Channel<CursorPager<ItemSummaryView, Unit>>(Channel.UNLIMITED)
            val observers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                observers.launch {
                    store.observe<ItemSummaryView, Unit>(
                        listOf("items"),
                        null,
                        {
                            val n = requests.incrementAndGet()
                            CursorPage(
                                if (n ==
                                    1
                                ) {
                                    listOf(file("a", ItemVerbState.BROKEN))
                                } else {
                                    listOf(file("c", ItemVerbState.BROKEN))
                                },
                                null,
                            )
                        },
                        itemFilter = { it.matches(ItemVerbState.ATTENTION) },
                    ) { ready.trySend(it) }
                }
                val pager = withTimeout(5_000) { ready.receive() }
                withTimeout(5_000) { pager.state.first { it.items.size == 1 } }
                withTimeout(5_000) { notifications.subscriptionCount.first { it > 0 } }

                notifications.emit(Notification.ItemStatusChanged(file("b", ItemVerbState.HEALTHY)))
                notifications.emit(Notification.ItemStatusChanged(file("a", ItemVerbState.HEALTHY)))
                withTimeout(5_000) { pager.state.first { it.items.isEmpty() } }
                delay(2_500)
                requests.get() shouldBe 1

                notifications.emit(Notification.ItemStatusChanged(file("c", ItemVerbState.UNMATCHED)))
                withTimeout(5_000) { pager.state.first { it.items.map { item -> item.mediaLinkId } == listOf(MediaLinkId("c")) } }
                requests.get() shouldBe 2
            } finally {
                observers.cancel()
                core.http.close()
                core.scope.cancel()
            }
        }

        test("list filters mirror the server's item filters") {
            fun file(
                verb: ItemVerbState,
                path: String = "/movies/a.mkv",
            ) = ItemSummaryView(MediaLinkId("a"), LibraryId("lib"), "Movies", path, LifecycleState.FAILED, 0, null, null, verb)
            file(ItemVerbState.BROKEN).matches(ItemVerbState.ATTENTION) shouldBe true
            file(ItemVerbState.UNMATCHED).matches(ItemVerbState.ATTENTION) shouldBe true
            file(ItemVerbState.IN_FLIGHT).matches(ItemVerbState.ATTENTION) shouldBe false
            file(ItemVerbState.HEALTHY).matches(ItemVerbState.HEALTHY) shouldBe true
            file(ItemVerbState.HEALTHY).matches(null) shouldBe true
            file(ItemVerbState.BROKEN).matches(ItemVerbState.ATTENTION, anystream.models.ProblemCode.NO_MATCH) shouldBe false
            file(ItemVerbState.BROKEN, "/shows/a.mkv").matches(ItemVerbState.ATTENTION, folderPath = "/movies/") shouldBe false
            file(ItemVerbState.BROKEN, "/movies-old/a.mkv").matches(ItemVerbState.ATTENTION, folderPath = "/movies") shouldBe false
        }

        test("discs are named after the folder around them") {
            fun name(path: String) =
                ItemSummaryView(
                    MediaLinkId("a"),
                    LibraryId("lib"),
                    "Movies",
                    path,
                    LifecycleState.READY,
                    0,
                    null,
                    null,
                    ItemVerbState.HEALTHY,
                ).fileName
            name("/movies/Alien.mkv") shouldBe "Alien.mkv"
            name("/movies/Alien (1979)/BDMV") shouldBe "Alien (1979)"
            name("D:\\Movies\\Dune (2021)\\VIDEO_TS") shouldBe "Dune (2021)"
            name("/BDMV") shouldBe "BDMV"
        }
    })
