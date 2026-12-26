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
import anystream.client.SignOut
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
import anystream.models.api.TvShowResponse
import anystream.presentation.app.AppUiModel
import anystream.presentation.app.AppUiProps
import anystream.presentation.downloads.DownloadsScreenModel
import anystream.presentation.downloads.DownloadsScreenPresenter
import anystream.presentation.downloads.DownloadsScreenProps
import anystream.presentation.downloads.canPlay
import anystream.presentation.downloads.canRetry
import anystream.presentation.downloads.detail
import anystream.presentation.downloads.downloadQualityOptions
import anystream.presentation.downloads.formatBytes
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.downloads.shownProgress
import anystream.presentation.downloads.statusText
import anystream.presentation.downloads.toMediaItem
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
import anystream.presentation.profile.ProfileScreenModel
import anystream.presentation.profile.ProfileScreenPresenter
import anystream.presentation.profile.ProfileScreenProps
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
                    .awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Download" }
                    .download!!
                    .onClick()
                val refused = models.awaitModel<MediaScreenModel.Loaded> { it.feedback != null && it.download?.label == "Download" }
                refused.feedback?.detail shouldBe
                    "This device can't play the file, and the server can't transcode it for you."

                fixture.server.statuses.clear()
                refused.download!!.onClick()
                val running = models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Downloading 34%" }
                isOpened shouldBe false
                running.download!!.onClick()
                isOpened shouldBe true
                fixture.transfers.complete()
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Downloaded" }.download!!.isComplete shouldBe true
            }
        }

        test("progress that can't be seen doesn't change the page") {
            val fixture = Fixture()
            val presenter = fixture.title()
            val props = MediaScreenProps(MetadataId("id"), fixture.server.changes())
            present({ presenter.model(props) }) { models ->
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Download" }.download!!.onClick()
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Downloading 34%" }
                delay(1.seconds)
                val shown = models.value
                fixture.transfers.progress(.348f)
                delay(1.seconds)
                (models.value === shown) shouldBe true
                fixture.transfers.progress(.355f)
                models.awaitModel<MediaScreenModel.Loaded> { it.download?.label == "Downloading 35%" }
            }
        }

        test("the episodes of a season tell which ones are on the device") {
            val fixture = Fixture()
            fixture.server.bodies["/api/media/s1"] = { json.encodeToString<MediaLookupResponse>(seasonResponse(1)) }
            fixture.download()
            val presenter = fixture.title()
            present({ presenter.model(MediaScreenProps(MetadataId("s1"), fixture.server.changes())) }) { models ->
                val loaded = models.awaitModel<MediaScreenModel.Loaded> { model -> model.episodes.any { it.download != null } }
                loaded.episodes.map { it.download?.label } shouldBe listOf(null, "Downloaded", null)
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

        test("downloads are listed and removed") {
            val fixture = Fixture()
            fixture.download()
            val presenter = DownloadsScreenPresenter(fixture.downloads)
            present({ presenter.model(DownloadsScreenProps {}) }) { models ->
                val loaded = models.awaitModel<DownloadsScreenModel> { it.items?.size == 1 && it.freeSpace > 0 }
                loaded.allowsMobileData shouldBe false
                loaded.onSetAllowsMobileData(true)
                models.awaitModel<DownloadsScreenModel> { it.allowsMobileData }

                fixture.server.statuses["/api/downloads/${file.value}"] = HttpStatusCode.NotFound
                loaded.onRetry(loaded.items!!.single())
                val failed = models.awaitModel<DownloadsScreenModel> { it.message != null }
                failed.message shouldBe "This file isn't on the server anymore."
                failed.onMessageShown()
                models.awaitModel<DownloadsScreenModel> { it.message == null }
                loaded.onRemove(loaded.items.single())
                models.awaitModel<DownloadsScreenModel> { it.items?.isEmpty() == true }
            }
        }

        test("a smaller quality is remembered on the device and asked for") {
            val fixture = Fixture()
            val presenter = DownloadsScreenPresenter(fixture.downloads)
            present({ presenter.model(DownloadsScreenProps {}) }) { models ->
                val quality = DOWNLOAD_QUALITIES.last()
                models.awaitModel<DownloadsScreenModel> { it.items != null }.onSetQuality(quality)
                models.awaitModel<DownloadsScreenModel> { it.quality == quality }
            }
            downloadQualityOptions.map { it.second }.first() shouldBe "Original"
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

            val list = DownloadsScreenPresenter(fixture.downloads)
            present({ list.model(DownloadsScreenProps {}) }) { models ->
                val model = models.awaitModel<DownloadsScreenModel> { it.keptShows.size == 1 }
                model.onKeepEpisodes(model.keptShows.single(), 0)
                models.awaitModel<DownloadsScreenModel> { it.keptShows.isEmpty() }.items?.size shouldBe 1
            }
            keepEpisodesOptions(4).map { it.first } shouldBe listOf(0, 1, 3, 4, 5, 10)
        }

        test("signing out deletes the files") {
            val fixture = Fixture()
            fixture.download()
            val presenter = ProfileScreenPresenter(fixture.client, SignOut(fixture.client, fixture.downloads), fixture.downloads)
            present({ presenter.model(ProfileScreenProps({}, {}, {}, {}, {}, {}, {}, {})) }) { models ->
                models.awaitModel<ProfileScreenModel> { it.downloadCount == 1 }.onLogoutClicked()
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
            val presenter = ProfileScreenPresenter(fixture.client, SignOut(fixture.client, fixture.downloads), fixture.downloads)
            var isOpen by mutableStateOf(true)
            present({ if (isOpen) presenter.model(ProfileScreenProps({}, {}, {}, {}, {}, {}, {}, {})) else Unit }) { models ->
                models.awaitModel<ProfileScreenModel> { it.downloadCount == 1 }.onLogoutClicked()
                models.awaitModel<ProfileScreenModel> { it.isLoggingOut }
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
                    .awaitModel<AlbumScreenModel> { it.download?.action?.label == "Download" }
                    .download!!
                    .action
                    .onClick()
                val failed = models.awaitModel<AlbumScreenModel> {
                    it.download?.message != null && it.download.action.label == "Download failed"
                }
                failed.download?.message shouldBe "This file isn't on the server anymore."
                fixture.server.statuses.clear()
                fixture.downloads.retryAudio(album.toAudioDownload().key)
                models
                    .awaitModel<AlbumScreenModel> { it.download?.action?.label == "Downloading 34%" }
                    .download!!
                    .action
                    .onClick()
                isOpened shouldBe true
            }
            val list = DownloadsScreenPresenter(fixture.downloads)
            present({ list.model(DownloadsScreenProps {}) }) { models ->
                val loading = models.awaitModel<DownloadsScreenModel> { it.audio.size == 1 }.audio.single()
                loading.run { listOf(detail, statusText, canPlay) } shouldBe listOf("Artist", "Downloading · 0 of 1 files", false)
                fixture.transfers.complete()
                val model = models.awaitModel<DownloadsScreenModel> { it.audio.singleOrNull()?.canPlay == true }
                model.audio.single().run { listOf(statusText, canRetry, shownProgress) } shouldBe listOf("1.5 GB", false, null)
                model.onRemoveAudio(model.audio.single())
                models.awaitModel<DownloadsScreenModel> { it.audio.isEmpty() }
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
            textOf(DownloadStatus.Running) shouldBe ("Downloading · 34% of 1.5 GB" to false)
            textOf(Waiting(Waiting.Reason.WIFI)) shouldBe ("Waiting for Wi-Fi · 34% of 1.5 GB" to false)
            textOf(DownloadStatus.Preparing(isRunning = true)) shouldBe ("Transcoding on the server · 34%" to false)
            textOf(DownloadStatus.Preparing(isRunning = false)) shouldBe ("Waiting for the server to transcode it" to false)
            textOf(Failed(Failed.Reason.CONVERSION)) shouldBe ("The server couldn't transcode it: Unknown error" to true)
            textOf(Failed(Failed.Reason.OTHER)) shouldBe ("The download was interrupted at 34%." to true)
            listOf(999_499_999L, 999_999_999L, 2_960_000_000L).map(::formatBytes) shouldBe listOf("999 MB", "1.0 GB", "3.0 GB")
            listOf(0L, 12L, 45_600L, 999_400L, 1_200_000L).map(::formatBytes) shouldBe listOf("0 KB", "1 KB", "46 KB", "999 KB", "1 MB")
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
