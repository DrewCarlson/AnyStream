/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.browse

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.service.media.MediaBrowserService.BrowserRoot
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import anystream.client.AnyStreamClient
import anystream.client.StartGate
import anystream.models.MetadataId
import anystream.presentation.music.AudioCatalog
import anystream.presentation.music.AudioCatalogItem
import anystream.presentation.music.AudioCatalogItem.Kind
import anystream.presentation.music.AudioSelection
import anystream.ui.downloads.AppGraphOwner
import anystream.ui.music.MusicPlayer
import anystream.ui.music.MusicPlayerState
import anystream.ui.music.MusicProgress
import anystream.ui.video.PlaybackService
import anystream.ui.video.bookButtons
import anystream.ui.video.findAppIntent
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val SERVER_TIMEOUT = 10.seconds

/** Apps that may see and play what the user has, besides those that the system trusts with every player. */
private val BROWSERS = setOf(
    // Android Auto, and its simulator for tests
    "com.google.android.projection.gearhead",
    "com.google.android.autosimulator",
    // The voice assistant, on phones and in cars
    "com.google.android.googlequicksearchbox",
    "com.google.android.carassistant",
)

private const val PIN_NEEDED = "Open AnyStream on your phone and enter your PIN"
private const val UNREACHABLE = "Couldn't reach your server"

/**
 * Lets cars and other media browsers choose from the music and audiobooks. The player of the app plays it, with the
 * notification of its own service.
 */
@OptIn(UnstableApi::class)
class AudioLibraryService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaLibrarySession

    override fun onCreate() {
        super.onCreate()
        val graph = (application as AppGraphOwner).appGraph
        val music = graph.musicPlayer
        val player = AudioSessionPlayer(music, scope, onContinue = { PlaybackService.continueLast(this) }) { AudioCovers.uriOf(this, it) }
        session = MediaLibrarySession
            .Builder(this, player, LibraryCallback(graph.client, music, player))
            // Every session of the app needs its own.
            .setId("library")
            .apply { findAppIntent(this@AudioLibraryService)?.let(::setSessionActivity) }
            .build()
        music.state
            .map { it?.book != null }
            .distinctUntilChanged()
            .onEach { isBook -> session.setMediaButtonPreferences(if (isBook) bookButtons else emptyList()) }
            .launchIn(scope)
        combine(graph.client.user.user, graph.client.user.startGate) { user, gate -> user?.id to gate.isLocked }
            .distinctUntilChanged()
            .drop(1)
            .onEach { session.notifyChildrenChanged(AudioCatalog.ROOT_ID, Int.MAX_VALUE, null) }
            .launchIn(scope)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

    /** The player has a notification already. */
    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) = Unit

    /** Otherwise it would pause the music, which goes on in the service of the player. */
    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        session.release()
        returnMediaButtons()
        super.onDestroy()
    }

    /**
     * The system gives the buttons of headphones to the last session, and to none of the app once that one ends. It also starts
     * this service for a moment whenever music starts. A new session lets it look again who plays. It can be the last one that
     * the system remembers, so it needs the receiver for later, which Media3 sets.
     */
    private fun returnMediaButtons() =
        MediaSession
            .Builder(this, session.player)
            .setId("buttons")
            .build()
            .release()

    private inner class LibraryCallback(
        private val client: AnyStreamClient,
        private val music: MusicPlayer,
        private val player: AudioSessionPlayer,
    ) : MediaLibrarySession.Callback {
        private val catalog = AudioCatalog(client)

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // The system offers what it was playing itself then, also a video.
            val isRecent = controller.connectionHints.getBoolean(BrowserRoot.EXTRA_RECENT)
            if (isRecent && !PlaybackService.canContinue(this@AudioLibraryService)) return MediaSession.ConnectionResult.reject()
            if (controller.packageName in BROWSERS) player.isBrowsed = true
            return if (canBrowse(controller.packageName, packageName, controller.isTrusted)) {
                MediaSession.ConnectionResult.accept(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS,
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
                )
            } else {
                MediaSession.ConnectionResult.reject()
            }
        }

        /** The player then continues by itself, see [AudioSessionPlayer]. After a restart the system only shows it. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            futureOf {
                client.household.findGate()
                val (last, progress) = music.findLast() ?: throw NoSuchElementException("Nothing was heard")
                val item = createLastItem(last, progress) { id ->
                    id
                        .takeIf { AudioCovers.findStored(this@AudioLibraryService, it) != null }
                        ?.let { AudioCovers.uriOf(this@AudioLibraryService, it) }
                }
                MediaSession.MediaItemsWithStartPosition(listOf(item), 0, C.TIME_UNSET)
            }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(
                if (params?.isRecent == true) {
                    // Media3 answers the system itself.
                    LibraryResult.ofError<MediaItem>(SessionError.ERROR_NOT_SUPPORTED)
                } else {
                    LibraryResult.ofItem(AudioCatalog.ROOT.toMediaItem(this@AudioLibraryService), params)
                },
            )

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            load {
                catalog
                    .getItem(mediaId)
                    ?.let { LibraryResult.ofItem(it.toMediaItem(this@AudioLibraryService), null) }
                    ?: LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE)
            }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = loadList(page, pageSize, params) { catalog.getChildren(parentId) }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> =
            load {
                session.notifySearchResultChanged(browser, query, catalog.search(query).size, params)
                LibraryResult.ofVoid()
            }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = loadList(page, pageSize, params) { catalog.search(query) }

        /** Opens the item. The session then asks the player for it, which has nothing left to do. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            futureOf {
                findLock()?.let {
                    mediaSession.sendError(it)
                    throw IllegalStateException(it.message)
                }
                val item = mediaItems.startItem(startIndex)
                try {
                    open(item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mediaSession.sendError(SessionError(SessionError.ERROR_IO, "Couldn't play this. Try again."))
                    throw e
                }
                MediaSession.MediaItemsWithStartPosition(listOf(item), 0, C.TIME_UNSET)
            }

        private suspend fun open(item: MediaItem) {
            awaitServer()
            val query = item.requestMetadata.searchQuery
            val current = music.state.value
            val continuesCurrent = if (query == null) {
                current?.book != null && current.book.book.id == AudioCatalog.bookIdOf(item.mediaId)
            } else {
                current != null && query.isBlank()
            }
            // The request to play that follows is enough.
            if (continuesCurrent) return
            when (val selection = if (query == null) catalog.select(item.mediaId) else catalog.selectBySearch(query)) {
                is AudioSelection.Tracks -> {
                    if (selection.isShuffled) music.shuffle(selection.tracks) else music.play(selection.tracks, selection.startIndex)
                }

                is AudioSelection.Book -> {
                    music.playBook(selection.book)
                }

                null -> {
                    throw NoSuchElementException("There's nothing to play")
                }
            }
            player.onOpened()
        }

        private fun loadList(
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
            getItems: suspend () -> List<AudioCatalogItem>,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            load {
                val items = getItems().page(page, pageSize).map { it.toMediaItem(this@AudioLibraryService) }
                LibraryResult.ofItemList(items, params)
            }

        private fun <T : Any> load(block: suspend () -> LibraryResult<T>): ListenableFuture<LibraryResult<T>> =
            futureOf {
                if (client.user.authedUser() == null) {
                    val error = SessionError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, "Sign in to AnyStream on your phone")
                    return@futureOf LibraryResult.ofError<T>(error)
                }
                findLock()?.let { return@futureOf LibraryResult.ofError<T>(it) }
                try {
                    awaitServer()
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    println("[browse] failed to load: $e")
                    LibraryResult.ofError<T>(SessionError(SessionError.ERROR_IO, UNREACHABLE))
                }
            }

        /** Why nothing may be shown or played yet, null when it may. */
        private suspend fun findLock(): SessionError? =
            when (client.household.findGate()) {
                StartGate.PIN -> SessionError(SessionError.ERROR_PERMISSION_DENIED, PIN_NEEDED)
                StartGate.UNKNOWN -> SessionError(SessionError.ERROR_IO, UNREACHABLE)
                else -> null
            }

        /** Its address is read in the background when the app starts, which a car can cause. */
        private suspend fun awaitServer() {
            withTimeoutOrNull(SERVER_TIMEOUT) {
                client.core.serverUrlFlow
                    .filterNotNull()
                    .first()
            } ?: error("No server is known")
        }
    }

    private fun <T : Any> futureOf(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        scope
            .launch {
                try {
                    future.set(block())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    future.setException(e)
                }
            }.invokeOnCompletion { if (it != null) future.cancel(false) }
        return future
    }
}

/** Whether an app gets the library of the user. Browsers can't use a name that isn't theirs. */
internal fun canBrowse(
    browser: String,
    ownPackage: String,
    isTrusted: Boolean,
): Boolean =
    isTrusted || browser == ownPackage || browser in BROWSERS ||
        // Before Android 9 the controls of a browser that was accepted have no name.
        browser == MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME

internal fun <T> List<T>.page(
    page: Int,
    pageSize: Int,
): List<T> {
    val start = page.toLong() * pageSize
    return if (start >= size) emptyList() else drop(start.toInt()).take(pageSize)
}

/** The one that an app wants to start with, the first one when it doesn't say. */
internal fun <T> List<T>.startItem(startIndex: Int): T = getOrNull(startIndex) ?: first()

/** What the system shows to continue. */
@OptIn(UnstableApi::class)
internal fun createLastItem(
    last: MusicPlayerState,
    progress: MusicProgress,
    findCover: (MetadataId) -> Uri?,
): MediaItem {
    val track = last.queue.current
    val completion = if (progress.duration > ZERO) (progress.position / progress.duration).coerceIn(0.0, 1.0) else 0.0
    val extras = Bundle()
    extras.putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED)
    extras.putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, completion)
    val metadata = MediaMetadata
        .Builder()
        .setTitle(track.title)
        .setSubtitle(track.artist)
        .setArtist(track.artist)
        .setArtworkUri(track.coverId?.let(findCover))
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setMediaType(if (last.book == null) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
        .setExtras(extras)
        .build()
    return MediaItem
        .Builder()
        .setMediaId("last")
        .setMediaMetadata(metadata)
        .build()
}

@OptIn(UnstableApi::class)
private fun AudioCatalogItem.toMediaItem(context: Context): MediaItem {
    val extras = Bundle()
    if (kind == Kind.FOLDER || kind == Kind.ALBUM_FOLDER || kind == Kind.PLAYLIST_FOLDER || kind == Kind.ARTIST) {
        val style = if (kind == Kind.FOLDER) {
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
        } else {
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
        }
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, style)
    }
    if (kind == Kind.BOOK_FOLDER) {
        extras.putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
    }
    completion?.let {
        val status = when (it) {
            0.0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
            1.0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
            else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
        }
        extras.putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, status)
        extras.putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, it)
    }
    val metadata = MediaMetadata
        .Builder()
        .setTitle(title)
        .setSubtitle(subtitle)
        .setArtist(subtitle)
        .setArtworkUri(coverId?.let { AudioCovers.uriOf(context, it) })
        .setIsBrowsable(!kind.isPlayable)
        .setIsPlayable(kind.isPlayable)
        .setMediaType(kind.mediaType)
        .setExtras(extras)
        .build()
    return MediaItem
        .Builder()
        .setMediaId(id)
        .setMediaMetadata(metadata)
        .build()
}

private val Kind.mediaType: Int
    get() = when (this) {
        Kind.FOLDER -> MediaMetadata.MEDIA_TYPE_FOLDER_MIXED
        Kind.ALBUM_FOLDER -> MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS
        Kind.ARTIST_FOLDER -> MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS
        Kind.PLAYLIST_FOLDER -> MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS
        Kind.BOOK_FOLDER -> MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS
        Kind.ALBUM -> MediaMetadata.MEDIA_TYPE_ALBUM
        Kind.ARTIST -> MediaMetadata.MEDIA_TYPE_ARTIST
        Kind.PLAYLIST -> MediaMetadata.MEDIA_TYPE_PLAYLIST
        Kind.TRACK -> MediaMetadata.MEDIA_TYPE_MUSIC
        Kind.BOOK -> MediaMetadata.MEDIA_TYPE_AUDIO_BOOK
    }
