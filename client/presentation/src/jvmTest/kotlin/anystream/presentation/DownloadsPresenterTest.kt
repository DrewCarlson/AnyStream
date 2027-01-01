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
package anystream.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.downloads.DownloadFiles
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadKey
import anystream.client.downloads.DownloadRecord
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadStatus.Failed
import anystream.client.downloads.DownloadStatus.Waiting
import anystream.client.downloads.DownloadTitle
import anystream.client.downloads.DownloadTransfers
import anystream.client.downloads.Downloads
import anystream.client.downloads.StoredExtras
import anystream.client.downloads.TransferState
import anystream.client.downloads.toAudioDownload
import anystream.client.downloads.toDownloadTitle
import anystream.client.json
import anystream.models.ClientCapabilities
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.UserId
import anystream.models.api.DOWNLOAD_QUALITIES
import anystream.models.api.DownloadInfo
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicTrack
import anystream.models.api.NextDownloads
import anystream.models.api.NumberStyle
import anystream.models.api.TvShowResponse
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiProps
import anystream.presentation.downloads.SAVE_LABEL
import anystream.presentation.downloads.SavedScreenModel
import anystream.presentation.downloads.SavedScreenPresenter
import anystream.presentation.downloads.SavedScreenProps
import anystream.presentation.downloads.canPlay
import anystream.presentation.downloads.canRetry
import anystream.presentation.downloads.detail
import anystream.presentation.downloads.formatBytes
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.downloads.shareOf
import anystream.presentation.downloads.signOutText
import anystream.presentation.downloads.statusText
import anystream.presentation.downloads.toMediaItem
import anystream.presentation.downloads.toSavedItem
import anystream.presentation.downloads.usedSpace
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeScreenPresenter
import anystream.presentation.home.HomeScreenProps
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.media.MediaScreenPresenter
import anystream.presentation.media.MediaScreenProps
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.AlbumScreenPresenter
import anystream.presentation.music.MusicDetailsProps
import anystream.presentation.player.AdjacentEpisodes
import anystream.presentation.player.PlayNext
import anystream.presentation.player.findAdjacentEpisodes
import anystream.presentation.settings.AllSettingsPresenter
import anystream.presentation.settings.AllSettingsProps
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.pages.SettingsPresenter
import anystream.routing.DeepLinks
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val episode = episode(1, 2)
private val file = link(episode).id
private val info = DownloadInfo("1", 1_500_000_000, 40.minutes, PlaybackSource("/file", "video/mp4", PlaybackMethod.DIRECT))

private class MemoryFiles : DownloadFiles {
    val content = ConcurrentHashMap<String, String>()

    /** Not everything is text. */
    private val binary = ConcurrentHashMap<String, ByteArray>()

    override fun list(directory: String) =
        content.keys
            .filter { it.startsWith("$directory/") }
            .map { it.removePrefix("$directory/").substringBefore('/') }
            .distinct()

    override fun read(path: String) = content[path]

    override fun readBytes(path: String) = binary[path] ?: content[path]?.encodeToByteArray()

    override fun write(
        path: String,
        bytes: ByteArray,
    ) {
        binary[path] = bytes
        content[path] = bytes.decodeToString()
    }

    override fun urlOf(path: String) = "file:///$path"

    override fun delete(path: String) {
        listOf(content, binary).forEach { files -> files.keys.removeAll { it == path || it.startsWith("$path/") } }
    }
}

private class FakeTransfers : DownloadTransfers {
    override val capabilities: suspend () -> ClientCapabilities = { ClientCapabilities() }
    override val states = MutableStateFlow<Map<DownloadKey, TransferState>?>(emptyMap())
    override val allowsMobileData = MutableStateFlow(false)

    override fun setAllowsMobileData(isAllowed: Boolean) {
        allowsMobileData.value = isAllowed
    }

    override fun start(key: DownloadKey) = states.update { it.orEmpty() + (key to TransferState(DownloadStatus.Running, .345f)) }

    fun progress(progress: Float) = states.update { states -> states?.mapValues { TransferState(DownloadStatus.Running, progress) } }

    fun complete() = states.update { states -> states?.mapValues { TransferState(DownloadStatus.Complete, 1f) } }

    override fun remove(key: DownloadKey) = states.update { it.orEmpty() - key }

    override fun freeSpace() = 5_000_000_000

    override fun setCurrentUser(userId: UserId?) = Unit

    override fun requestSync() = Unit

    override fun urlOf(key: DownloadKey) = "local:$key"
}

private fun item(
    number: Int,
    season: Int = 1,
    last: Int = number,
    status: DownloadStatus = DownloadStatus.Complete,
    isOutdated: Boolean = false,
): DownloadItem {
    val title = DownloadTitle(
        mediaId = MetadataId("s${season}e$number"),
        name = "Show",
        episode = DownloadTitle.Episode(MetadataId("show"), season, number, last, "Episode"),
    )
    val record = DownloadRecord(MediaLinkId("$season-$number"), title, info, Instant.fromEpochSeconds(0), isOutdated = isOutdated)
    return DownloadItem(record, status, progress = .345f, position = null)
}

private suspend fun StateFlow<Any>.awaitRow(isExpected: (SettingRow) -> Boolean): SettingRow {
    fun SettingsModel.rows() =
        sections
            .flatMap { it.pages }
            .flatMap { it.groups }
            .flatMap { (it.content as? SettingGroupContent.Rows)?.rows.orEmpty() }
    return awaitModel<SettingsModel> { it.rows().any(isExpected) }.rows().first(isExpected)
}

class DownloadsPresenterTest :
    FunSpec({
        class Fixture {
            val server = FakeServer().apply {
                bodies["/api/media/id"] = {
                    json.encodeToString<MediaLookupResponse>(EpisodeResponse(episode, show("show"), listOf(link(episode))))
                }
                bodies["/api/downloads/${file.value}"] = { json.encodeToString(info) }
            }
            val client = server.client()
            val files = MemoryFiles()
            val transfers = FakeTransfers()
            val downloads = Downloads(client, files, transfers, background = Dispatchers.Unconfined)

            suspend fun download() {
                val title = EpisodeResponse(episode, show("show")).toDownloadTitle().shouldNotBeNull()
                downloads.start(file, title)
                transfers.complete()
                withTimeout(5.seconds) { downloads.items.first { it?.singleOrNull()?.status == DownloadStatus.Complete } }
            }

            suspend fun play(position: Duration) {
                val handle = downloads.playbackSession(CoroutineScope(Dispatchers.Unconfined), file, null).shouldNotBeNull()
                handle.initialPlaybackState.await()
                handle.updatePosition(position)
                handle.close()
                withTimeout(5.seconds) { downloads.items.first { it?.single()?.position == position } }
            }

            suspend fun awaitSignedOut() = withTimeout(1.minutes) { while (client.user.isAuthenticated()) delay(5.milliseconds) }

            /** What the settings of the device change. */
            fun settings(block: suspend (StateFlow<Any>) -> Unit) {
                val presenter = AllSettingsPresenter(client, SettingsPresenter(client), emptyMap(), downloads)
                present({ presenter.model(AllSettingsProps(NumberStyle.English)) }, block)
            }

            fun title(downloads: Downloads? = this.downloads): MediaScreenPresenter = MediaScreenPresenter(client, downloads)
        }

        test("the button of a title starts the download and then leads to it") {
            val fixture = Fixture()
            val presenter = fixture.title()
            var isOpened = false
            val props = MediaScreenProps(MetadataId("id"), fixture.server.changes(), onDownloadsClicked = { isOpened = true })
            present({ presenter.model(props) }) { models ->
                fixture.server.statuses["/api/downloads/${file.value}"] = HttpStatusCode.UnprocessableEntity
                models
                    .awaitModel<MediaScreenModel.Loaded> { it.download?.label == SAVE_LABEL }
                    .download!!
                    .onClick()
                val refused = models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null && it.download?.label == SAVE_LABEL }
                refused.feedback?.detail shouldBe
                    "This device can't play the file, and the server can't transcode it for you."

                fixture.server.statuses.clear()
                refused.download!!.onClick()
                val running = models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Saving 34%" }
                isOpened shouldBe false
                running.download!!.onClick()
                isOpened shouldBe true
                fixture.transfers.complete()
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Saved" }.download!!.isComplete shouldBe true
            }
        }

        test("progress that can't be seen doesn't change the page") {
            val fixture = Fixture()
            val presenter = fixture.title()
            val props = MediaScreenProps(MetadataId("id"), fixture.server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == SAVE_LABEL }.download!!.onClick()
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Saving 34%" }
                delay(1.seconds)
                val shown = models.value
                fixture.transfers.progress(.348f)
                delay(1.seconds)
                (models.value === shown) shouldBe true
                fixture.transfers.progress(.355f)
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Saving 35%" }
            }
        }

        test("the episodes of a season tell which ones are on the device") {
            val fixture = Fixture()
            fixture.server.bodies["/api/media/s1"] = { json.encodeToString<MediaLookupResponse>(seasonResponse(1)) }
            fixture.download()
            val presenter = fixture.title()
            present({ presenter.model(MediaScreenProps(MetadataId("s1"), fixture.server.changes())) }) { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded> { model -> model.episodes.any { it.download != null } }
                loaded.episodes.map { it.download?.label } shouldBe listOf(null, "Saved", null)
            }
        }

        test("nothing offers downloads where the platform has none") {
            val fixture = Fixture()
            val title = fixture.title(downloads = null)
            present({ title.model(MediaScreenProps(MetadataId("id"), fixture.server.changes())) }) { models ->
                models.awaitModel<MediaScreenModel.Loaded> { it.play != null }.download.shouldBeNull()
            }
        }

        test("without the server home leads to the downloads if there are any") {
            val fixture = Fixture()
            val presenter = HomeScreenPresenter(fixture.client, fixture.downloads)
            present({ presenter.model(HomeScreenProps(fixture.server.changes())) }) { models ->
                models.awaitModel<HomeScreenModel.LoadingFailed>().onDownloadsClicked.shouldBeNull()
                fixture.download()
                models.awaitModel<HomeScreenModel.LoadingFailed> { it.onDownloadsClicked != null }
            }
        }

        test("what couldn't be saved is tried again or removed") {
            val fixture = Fixture()
            fixture.download()
            fixture.transfers.states.update { states -> states?.mapValues { TransferState(Failed(Failed.Reason.OTHER), 0f) } }
            val presenter = SavedScreenPresenter(fixture.downloads)
            present({ presenter.model(SavedScreenProps({})) }) { models ->
                val stopped = models.awaitModel<SavedScreenModel> { it.saving?.singleOrNull()?.hasFailed == true }
                fixture.server.statuses["/api/downloads/${file.value}"] = HttpStatusCode.NotFound
                stopped.saving!!.single().onRetry!!()
                val failed = models.awaitModel<SavedScreenModel> { it.message != null }
                failed.message shouldBe "This file isn't on the server anymore."
                failed.onMessageShown()
                models.awaitModel<SavedScreenModel> { it.message == null }
                stopped.saving.single().onRemove()
                models.awaitModel<SavedScreenModel> { it.isEmpty }
            }
        }

        test("what is saved is a list of titles, apart from what is still on its way") {
            val fixture = Fixture()
            val saved = EpisodeResponse(episode, show("show")).toDownloadTitle().shouldNotBeNull()
            val others = listOf("second", "third").map(::MediaLinkId)
            others.forEach { fixture.server.bodies["/api/downloads/$it"] = { json.encodeToString(info) } }
            var opened: MediaLinkId? = null
            var isInSettings = false
            val presenter = SavedScreenPresenter(fixture.downloads)
            val props = SavedScreenProps(onPlay = { opened = it }, onSettingsClicked = { isInSettings = true })
            present({ presenter.model(props) }) { models ->
                models.awaitModel<SavedScreenModel> { it.isEmpty }.onSettingsClicked()
                isInSettings shouldBe true
                fixture.downloads.start(file, saved)
                val saving = models.awaitModel<SavedScreenModel> { it.saving?.size == 1 && it.freeSpace > 0 }
                saving.titles shouldBe emptyList()
                saving.saving!!.single().run { listOf(name, status, onPlay) } shouldBe listOf("show", "0.5 of 1.5 GB", null)
                saving.spaceText shouldBe "517 MB used, 5.0 GB free"

                fixture.downloads.start(others[0], saved.copy(mediaId = MetadataId("e2")))
                fixture.transfers.complete()
                val shown = models.awaitModel<SavedScreenModel> {
                    it.titles
                        ?.singleOrNull()
                        ?.items
                        ?.size == 2
                }
                shown.saving shouldBe emptyList()
                val title = shown.titles!!.single()
                title.run { listOf(detail, isKept) } shouldBe listOf("2 episodes · 3.0 GB", false)
                shown.spaceText shouldBe "3.0 GB used, 5.0 GB free"
                title.items.first { it.id == file.value }.onPlay!!()
                opened shouldBe file

                fixture.downloads.start(others[1], DownloadTitle(MetadataId("m"), "Movie"))
                models.awaitModel<SavedScreenModel> { it.saving?.size == 1 }
                title.onRemove()
                val rest = models.awaitModel<SavedScreenModel> { it.titles?.isEmpty() == true }
                rest.saving!!.single().onRemove()
                models.awaitModel<SavedScreenModel> { it.isEmpty }
            }
        }

        test("a show that is removed isn't kept on the device any longer") {
            val fixture = Fixture()
            val tvShow = show("show")
            fixture.server.bodies["/api/downloads/shows/${tvShow.id.value}"] = {
                json.encodeToString(NextDownloads(tvShow, listOf(NextDownloads.File(file, listOf(episode)))))
            }
            fixture.downloads.keepEpisodes(tvShow.id, tvShow.name, 3)
            withTimeout(5.seconds) { fixture.transfers.states.first { !it.isNullOrEmpty() } }
            fixture.transfers.complete()
            val presenter = SavedScreenPresenter(fixture.downloads)
            present({ presenter.model(SavedScreenProps({})) }) { models ->
                models
                    .awaitModel<SavedScreenModel> { it.titles?.singleOrNull()?.isKept == true }
                    .titles!!
                    .single()
                    .onRemove()
                models.awaitModel<SavedScreenModel> { it.isEmpty }
            }
            fixture.downloads.keptShows.first() shouldBe emptyList()
        }

        test("signing out tells what is removed, and sizes have one unit") {
            listOf(0, 1, 4).map(::signOutText) shouldBe
                listOf(null, "The title saved on this device is removed.", "The 4 titles saved on this device are removed.")
            shareOf(.64f, 1_400_000_000) shouldBe "0.9 of 1.4 GB"
            shareOf(.5f, 300_000_000) shouldBe "150 of 300 MB"
        }

        test("a smaller quality is remembered on the device and asked for") {
            val fixture = Fixture()
            fixture.run {
                settings { models ->
                    val row = models.awaitRow { it.id == "device.saved-quality" }
                    row.text shouldBe "Original"
                    val smallest = (row.control as SettingControl.Choice).options.last()
                    row.onSave(SettingInput.Values(smallest.value))
                    models.awaitRow { it.id == "device.saved-quality" && it.text == smallest.title }
                }
                downloads.quality.first() shouldBe DOWNLOAD_QUALITIES.last()
            }
        }

        test("a show keeps its next episodes on the device") {
            val fixture = Fixture()
            val tvShow = show("show")
            fixture.server.bodies["/api/media/show"] = {
                json.encodeToString<MediaLookupResponse>(TvShowResponse(tvShow, seasons = emptyList()))
            }
            fixture.server.bodies["/api/downloads/shows/${tvShow.id.value}"] = {
                json.encodeToString(NextDownloads(tvShow, listOf(NextDownloads.File(file, listOf(episode)))))
            }
            val presenter = fixture.title()
            present({ presenter.model(MediaScreenProps(MetadataId("show"), fixture.server.changes())) }) { models ->
                models.awaitModel<MediaScreenModel.Loaded> { it.keepEpisodes?.count == 0 }.keepEpisodes!!.onSelect(3)
                models.awaitModel<MediaScreenModel.Loaded> { it.keepEpisodes?.count == 3 }.download.shouldBeNull()
            }
            withTimeout(5.seconds) { fixture.downloads.items.first { it?.singleOrNull()?.mediaLinkId == file } }

            fixture.settings { models ->
                val row = models.awaitRow { it.id == "device.keep-episodes.show" }
                row.run { listOf(title, text) } shouldBe listOf(tvShow.name, "Next 3 episodes")
                row.onSave(SettingInput.Values("0"))
                withTimeout(5.seconds) { fixture.downloads.keptShows.first { it.isEmpty() } }
            }
            fixture.downloads.items.value
                ?.size shouldBe 1
            keepEpisodesOptions(4).map { it.first } shouldBe listOf(0, 1, 3, 4, 5, 10)
        }

        test("signing out deletes the files") {
            val fixture = Fixture()
            fixture.download()
            val presenter = appUiPresenter(fixture.server, fixture.client, downloads = fixture.downloads)
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                val menu = models.awaitModel<AppUiModel> { it.menu.signOut.warning != null }.menu
                menu.signOut.warning shouldBe signOutText(1)
                menu.signOut.onSignOut()
                fixture.awaitSignedOut()
            }
            fixture.files.content.keys
                .filter { "record" in it } shouldBe emptyList()
            fixture.transfers.states.value shouldBe emptyMap()
        }

        test("signing out finishes when the user has left the screen meanwhile") {
            val fixture = Fixture()
            fixture.download()
            fixture.play(20.minutes)
            val answer = CompletableDeferred<String>()
            fixture.server.bodies["/api/stream/progress"] = { answer.await() }
            val presenter = appUiPresenter(fixture.server, fixture.client, downloads = fixture.downloads)
            var isOpen by mutableStateOf(true)
            present({ if (isOpen) presenter.model(AppUiProps(authState = authed)) else Unit }) { models ->
                models
                    .awaitModel<AppUiModel> { it.menu.signOut.warning != null }
                    .menu.signOut
                    .onSignOut()
                models.awaitModel<AppUiModel> { it.menu.signOut.isRunning }
                isOpen = false
                models.awaitModel<Unit>()
                fixture.client.user.isAuthenticated() shouldBe true
                answer.complete("")
                fixture.awaitSignedOut()
            }
            fixture.transfers.states.value shouldBe emptyMap()
        }

        test("signing out for the server of a link deletes the files as well") {
            val fixture = Fixture()
            fixture.download()
            val links = DeepLinks()
            links.open("anystream://open/media/id?server=https://other.example")
            val presenter = appUiPresenter(fixture.server, fixture.client, links, fixture.downloads)
            present({ presenter.model(AppUiProps(authState = authed, serverUrl = "https://test.local")) }) { models ->
                val prompt = models.awaitModel<AppUiModel> { it.linkPrompt?.downloadCount == 1 }.linkPrompt
                prompt.shouldNotBeNull().onSwitchServer()
                fixture.awaitSignedOut()
            }
            fixture.files.content.keys shouldBe emptySet()
            fixture.transfers.states.value shouldBe emptyMap()
        }

        test("what is on the screen is loaded again after the player has told its last position") {
            val fixture = Fixture()
            fixture.download()
            fixture.server.bodies["/api/downloads/check"] = { "[]" }
            val presenter = appUiPresenter(fixture.server, fixture.client, downloads = fixture.downloads)

            fun requests() = fixture.server.requests.count { it.url.encodedPath == "/api/home" }
            present({ presenter.model(AppUiProps(authState = authed)) }) { models ->
                models.awaitModel<AppUiModel> { it.screen is HomeScreenModel.LoadingFailed }
                val before = requests()
                fixture.server.bodies["/api/stream/progress"] = { "" }
                fixture.play(20.minutes)
                withTimeout(5.minutes) { while (requests() == before) delay(5.milliseconds) }
            }
        }

        test("an album is downloaded from its page and listed") {
            val fixture = Fixture()
            val track = MusicTrack(MetadataId("t"), "Track", "Artist", MetadataId("al"), "Album", mediaLinkId = MediaLinkId("a"))
            val album = MusicAlbumResponse(MusicAlbum(MetadataId("al"), "Album", MetadataId("ar"), "Artist"), listOf(track))
            fixture.server.bodies["/api/music/albums/al"] = { json.encodeToString(album) }
            fixture.server.bodies["/api/downloads/a"] = { json.encodeToString(info) }
            val presenter = AlbumScreenPresenter(fixture.client, fixture.downloads)
            var isOpened = false
            val props = MusicDetailsProps(MetadataId("al"), onDownloadsClicked = { isOpened = true })
            present({ presenter.model(props) }) { models ->
                fixture.server.statuses["/api/downloads/a"] = HttpStatusCode.NotFound
                models
                    .awaitModel<AlbumScreenModel> { it.download?.action?.label == SAVE_LABEL }
                    .download!!
                    .action
                    .onClick()
                val failed = models.awaitModel<AlbumScreenModel> {
                    it.download?.message != null && it.download.action.label == "Couldn't save"
                }
                failed.download?.message shouldBe "This file isn't on the server anymore."
                fixture.server.statuses.clear()
                fixture.downloads.retryAudio(album.toAudioDownload().key)
                models
                    .awaitModel<AlbumScreenModel> { it.download?.action?.label == "Saving 34%" }
                    .download!!
                    .action
                    .onClick()
                isOpened shouldBe true
            }
            val list = SavedScreenPresenter(fixture.downloads)
            present({ list.model(SavedScreenProps({})) }) { models ->
                val loading = models.awaitModel<SavedScreenModel> { it.saving?.size == 1 }.saving!!.single()
                loading.run { listOf(detail, status, audio?.canPlay) } shouldBe listOf("Artist", "0 of 1 files", false)
                fixture.transfers.complete()
                val title = models.awaitModel<SavedScreenModel> { it.titles?.size == 1 }.titles!!.single()
                title.items.single().run { listOf(status, onRetry, progress) } shouldBe listOf("1.5 GB", null, null)
                title.onRemove()
                models.awaitModel<SavedScreenModel> { it.isEmpty }
            }
            withTimeout(5.seconds) { fixture.transfers.states.first { it.isNullOrEmpty() } }
        }

        test("every state is explained") {
            fun textOf(
                status: DownloadStatus,
                isOutdated: Boolean = false,
            ) = item(1, status = status, isOutdated = isOutdated).run { statusText to canRetry }
            textOf(DownloadStatus.Complete) shouldBe ("1.5 GB" to false)
            textOf(DownloadStatus.Complete, isOutdated = true) shouldBe ("1.5 GB · Newer version available" to true)
            textOf(DownloadStatus.Running) shouldBe ("0.5 of 1.5 GB" to false)
            textOf(Waiting(Waiting.Reason.WIFI)) shouldBe ("Waiting for Wi-Fi" to false)
            textOf(DownloadStatus.Preparing(isRunning = true)) shouldBe ("Transcoding on the server · 34%" to false)
            textOf(DownloadStatus.Preparing(isRunning = false)) shouldBe ("Waiting for the server to transcode it" to false)
            textOf(Failed(Failed.Reason.CONVERSION)) shouldBe ("The server couldn't transcode it: Unknown error" to true)
            textOf(Failed(Failed.Reason.OTHER)) shouldBe ("Saving stopped at 34%." to true)
            listOf(999_499_999L, 999_999_999L, 2_960_000_000L).map(::formatBytes) shouldBe listOf("999 MB", "1.0 GB", "3.0 GB")
            listOf(0L, 12L, 45_600L, 999_400L, 1_200_000L).map(::formatBytes) shouldBe listOf("0 KB", "1 KB", "46 KB", "999 KB", "1 MB")
            listOf(1_000_000_000_000L, 3_000_000_000L, 40_000_000L).map { shareOf(0.5f, it) } shouldBe
                listOf("0.5 of 1.0 TB", "1.5 of 3.0 GB", "20 of 40 MB")
        }

        test("the next season follows without the server, which knew that nothing is missing in between") {
            val last = item(5).run { copy(record = record.copy(extras = StoredExtras(nextEpisode = MediaLinkId("2-1")))) }
            val first = item(1, season = 2).run { copy(record = record.copy(extras = StoredExtras(previousEpisode = MediaLinkId("1-5")))) }
            listOf(last, first).findAdjacentEpisodes(last.mediaLinkId).next?.mediaLinkId shouldBe first.mediaLinkId
            listOf(last, first).findAdjacentEpisodes(first.mediaLinkId).previous?.mediaLinkId shouldBe last.mediaLinkId
            listOf(last).findAdjacentEpisodes(last.mediaLinkId) shouldBe AdjacentEpisodes()
        }

        test("what was added to the server after a download is found too") {
            fun known(
                item: DownloadItem,
                previous: String? = null,
                next: String? = null,
            ): DownloadItem {
                val extras = StoredExtras(previousEpisode = previous?.let(::MediaLinkId), nextEpisode = next?.let(::MediaLinkId))
                return item.copy(record = item.record.copy(extras = extras))
            }
            val added = listOf(
                known(item(9), next = "1-11"),
                known(item(10), previous = "1-9", next = "1-11"),
                known(item(11), previous = "1-9"),
            )
            added.findAdjacentEpisodes(MediaLinkId("1-9")).next?.mediaLinkId shouldBe MediaLinkId("1-10")
            added.findAdjacentEpisodes(MediaLinkId("1-11")).previous?.mediaLinkId shouldBe MediaLinkId("1-10")
            // Without it the server still knew that nothing was missing.
            (added - added[1]).findAdjacentEpisodes(MediaLinkId("1-9")).next?.mediaLinkId shouldBe MediaLinkId("1-11")

            val finale = item(5)
            val premiere = known(item(1, season = 2), previous = "1-5")
            listOf(finale, premiere).findAdjacentEpisodes(finale.mediaLinkId).next?.mediaLinkId shouldBe premiere.mediaLinkId
            val special = known(item(1, season = 0), next = "1-5")
            listOf(finale, special).findAdjacentEpisodes(finale.mediaLinkId).previous?.mediaLinkId shouldBe special.mediaLinkId
        }

        test("a title is played while a newer version of it is saved") {
            val saving = item(3, status = DownloadStatus.Running)
            saving.toSavedItem(onPlay = {}, onRetry = {}, onRemove = {}).onPlay.shouldBeNull()
            val replacing = saving.copy(record = saving.record.copy(previous = item(3).record))
            val saved = replacing.toSavedItem(onPlay = {}, onRetry = {}, onRemove = {})
            saved.onPlay.shouldNotBeNull()
            saved.run { listOf(status, onRetry) } shouldBe listOf("0.5 of 1.5 GB", null)
            listOf(item(2), replacing).findAdjacentEpisodes(MediaLinkId("1-2")).next?.mediaLinkId shouldBe replacing.mediaLinkId
            formatBytes(usedSpace(listOf(replacing), emptyList())) shouldBe "2.0 GB"
        }

        test("what the server still transcodes takes no space on the device") {
            val running = item(1, status = DownloadStatus.Running).copy(progress = 0.5f)
            usedSpace(listOf(running), emptyList()) shouldBe info.size / 2
            val preparing = running.copy(status = DownloadStatus.Preparing(isRunning = true))
            usedSpace(listOf(preparing), emptyList()) shouldBe 0L
            usedSpace(listOf(preparing, item(2)), emptyList()) shouldBe info.size
        }

        test("the player knows the title and only the episodes that follow without a gap") {
            val items = listOf(item(1, last = 2), item(3), item(5), item(1, season = 2), item(4, status = DownloadStatus.Running))
            items.findAdjacentEpisodes(MediaLinkId("1-3")) shouldBe
                AdjacentEpisodes(previous = PlayNext(MediaLinkId("1-1"), "S1 E1-2 · Episode"))
            val next = items.findAdjacentEpisodes(MediaLinkId("1-1")).next
            next?.copy(card = null) shouldBe PlayNext(MediaLinkId("1-3"), "S1 E3 · Episode")
            next?.card?.run { listOf(title, subtitle, showId, metadataId) } shouldBe
                listOf("Show", "S1 E3 · Episode", MetadataId("show"), MetadataId("s1e3"))
            items.findAdjacentEpisodes(MediaLinkId("other")) shouldBe AdjacentEpisodes()
            items[1]
                .record.title
                .toMediaItem()
                .run { listOf(contentTitle, subtitle1, mediaType) } shouldBe
                listOf("Show", "S1 E3 · Episode", MediaType.TV_EPISODE)
        }
    })
