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

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import android.view.KeyEvent
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import anystream.ui.browse.AudioCovers
import anystream.ui.downloads.AppGraphOwner
import anystream.ui.music.MusicPlayer
import anystream.ui.util.isTelevision
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.media3.session.R as Media3

private const val TAG = "PlaybackService"
private const val ACTION_CONTINUE = "anystream.action.CONTINUE_AUDIO"
private val PLAY_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK)

private val Context.musicPlayer: MusicPlayer get() = (applicationContext as AppGraphOwner).appGraph.musicPlayer

/** The system sends it the play button of headphones and cars when no player is there any more. */
@OptIn(UnstableApi::class)
class PlaybackReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(
        context: Context,
        intent: Intent,
    ): Boolean = PlaybackService.canContinue(context)
}

/**
 * Lets a player continue while the app isn't visible, with a notification to control it.
 * The player belongs to the screen, and ends with it.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private val app: Lifecycle get() = ProcessLifecycleOwner.get().lifecycle

    override fun onCreate() {
        super.onCreate()
        service = this
        // The system shows it later, maybe without the server.
        musicPlayer.state
            .map { it?.queue?.current?.coverId }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { withContext(Dispatchers.IO) { AudioCovers.keep(this@PlaybackService, it) } }
            .launchIn(lifecycleScope)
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

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (session == null && intent?.asksToContinue() == true) {
            continueLast()
            // Media3 has nothing to do until there is a session.
            super.onStartCommand(null, flags, startId)
        } else {
            super.onStartCommand(intent, flags, startId)
        }
        // The system would start it again without the player after it has ended the app, with a notification that does nothing.
        return START_NOT_STICKY
    }

    private fun Intent.asksToContinue(): Boolean =
        when (action) {
            ACTION_CONTINUE -> true

            Intent.ACTION_MEDIA_BUTTON -> IntentCompat.getParcelableExtra(this, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)?.keyCode in
                PLAY_KEYS

            else -> false
        }

    private fun continueLast() {
        // Within a few seconds, whatever becomes of it. The notification of the player replaces this one.
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, createStartNotification(), type)
        lifecycleScope.launch {
            val music = musicPlayer
            if (music.continueLast { !app.currentState.isAtLeast(Lifecycle.State.STARTED) } || session != null) return@launch
            ServiceCompat.stopForeground(this@PlaybackService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun createStartNotification(): Notification {
        val channelId = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = getString(DefaultMediaNotificationProvider.DEFAULT_CHANNEL_NAME_RESOURCE_ID)
            val channel = NotificationChannel(channelId, name, NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val track = musicPlayer
            .findLast()
            ?.first
            ?.queue
            ?.current
        return NotificationCompat
            .Builder(this, channelId)
            .setSmallIcon(Media3.drawable.media3_notification_small_icon)
            .setContentTitle(track?.title)
            .setContentText(track?.artist)
            .setContentIntent(findAppIntent(this))
            .setSilent(true)
            .build()
    }

    /** Only what is heard goes on, also while it is loading. The activity can have ended long before. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val music = musicPlayer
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
         * Whether [continueLast] or the system can play what was heard last. Not while a video is open, and not on
         * televisions, where the play key of the remote would start it above other apps.
         */
        fun canContinue(context: Context): Boolean {
            if (context.packageManager.isTelevision) return false
            val music = context.musicPlayer
            return music.isOpen || (session == null && music.findLast() != null)
        }

        /** Plays it, also while the app isn't visible when the system has asked for it. */
        fun continueLast(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java).setAction(ACTION_CONTINUE))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Nothing can start in the background", e)
            }
        }

        /**
         * Has to be called while the app is visible or this service is in the foreground, later the system doesn't allow it.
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
