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
package anystream.ui.video

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import anystream.ui.downloads.AppGraphOwner
import com.google.common.util.concurrent.ListenableFuture

/**
 * Lets a player continue while the app isn't visible, with a notification to control it.
 * The player belongs to the screen, and ends with it.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    override fun onCreate() {
        super.onCreate()
        service = this
        setListener(
            object : Listener {
                // The system could end the app at any time, so the user continues here later.
                override fun onForegroundServiceStartNotAllowedException() {
                    session?.player?.pause()
                }
            },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Only what is heard goes on, also while it is loading. The activity can have ended long before. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val music = (application as AppGraphOwner).appGraph.musicPlayer
        val app = ProcessLifecycleOwner.get().lifecycle
        // An activity that is still there tells it by itself, or it isn't the one that was closed.
        if (!app.currentState.isAtLeast(Lifecycle.State.STARTED)) music.onAppClosed()
        if (music.state.value?.isPlaying != true) super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        service = null
        clearListener()
        super.onDestroy()
    }

    /** All functions have to be called on the main thread. */
    companion object {
        private var service: PlaybackService? = null

        /** Of the newest player, two can exist for a moment. */
        private var session: MediaSession? = null

        /**
         * Has to be called while the app is visible, later the system doesn't allow it.
         * The service moves to the foreground by itself when [newSession] plays.
         *
         * @return the connection that keeps the service, for [disconnect].
         */
        fun connect(
            context: Context,
            newSession: MediaSession,
        ): ListenableFuture<MediaController> {
            session = newSession
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            return MediaController.Builder(context, token).buildAsync()
        }

        /** Has to be called before [oldSession] is released. */
        fun disconnect(
            oldSession: MediaSession,
            connection: ListenableFuture<MediaController>,
        ) {
            MediaController.releaseFuture(connection)
            service?.run { if (isSessionAdded(oldSession)) removeSession(oldSession) }
            if (session !== oldSession) return
            session = null
            service?.stopSelf()
        }
    }
}
