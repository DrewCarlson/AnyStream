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
package anystream.ui.video

import android.content.Context
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.NotificationOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn

private const val TAG = "GoogleCast"

/** Named in the manifest. The notification controls the TV while the app isn't visible, and keeps the app alive. */
class GoogleCastOptions : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val activity = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.component
            ?.className
        val notification = NotificationOptions
            .Builder()
            .apply { activity?.let(::setTargetActivityClassName) }
            .build()
        return CastOptions
            .Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setCastMediaOptions(CastMediaOptions.Builder().setNotificationOptions(notification).build())
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** Finds nothing on devices without the services of Google. It has to be used on the main thread. */
class GoogleCastDevices(
    context: Context,
) : CastDevices {
    private val router = MediaRouter.getInstance(context)
    private val castContext = MutableStateFlow<CastContext?>(null)
    private val _status = MutableStateFlow(CastStatus())
    private val _session = MutableStateFlow<CastSession?>(null)

    override val status: StateFlow<CastStatus> = _status.asStateFlow()

    /** Null while the TV can't be reached, which can be only for a moment. */
    val session: StateFlow<CastSession?> = _session.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    override val targets: Flow<List<CastTarget>> =
        castContext
            .flatMapLatest { it?.mergedSelector?.let(::findTargets) ?: flowOf(emptyList()) }
            .flowOn(Dispatchers.Main.immediate)

    init {
        CastContext
            .getSharedInstance(context, Dispatchers.IO.asExecutor())
            .addOnSuccessListener { castContext ->
                val sessions = castContext.sessionManager
                sessions.addSessionManagerListener(SessionListener(), CastSession::class.java)
                sessions.currentCastSession?.takeIf { it.isConnected }?.let(::onConnected)
                this.castContext.value = castContext
            }.addOnFailureListener { Log.i(TAG, "Google Cast isn't available: ${it.message}") }
    }

    private fun findTargets(selector: MediaRouteSelector): Flow<List<CastTarget>> =
        callbackFlow {
            fun sendTargets() {
                trySend(
                    router.routes
                        .filter { it.isEnabled && !it.isDefault && it.matchesSelector(selector) }
                        .map { CastTarget(it.id, it.name) },
                )
            }

            val callback = object : MediaRouter.Callback() {
                override fun onRouteAdded(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = sendTargets()

                override fun onRouteRemoved(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = sendTargets()

                override fun onRouteChanged(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = sendTargets()
            }
            router.addCallback(selector, callback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
            sendTargets()
            awaitClose { router.removeCallback(callback) }
        }

    override fun connect(target: CastTarget) {
        val route = router.routes.find { it.id == target.id }
        _status.value = CastStatus(target.name.takeIf { route != null }, hasFailed = route == null)
        // The framework starts a session for it.
        route?.let(router::selectRoute)
    }

    override fun disconnect() {
        castContext.value?.sessionManager?.endCurrentSession(true)
    }

    private fun onConnected(session: CastSession) {
        _session.value = session
        _status.value = CastStatus(session.castDevice?.friendlyName, isConnected = true)
    }

    private fun onEnded(hasFailed: Boolean = false) {
        _session.value = null
        _status.value = CastStatus(hasFailed = hasFailed)
    }

    private inner class SessionListener : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) = Unit

        override fun onSessionStarted(
            session: CastSession,
            sessionId: String,
        ) = onConnected(session)

        override fun onSessionStartFailed(
            session: CastSession,
            error: Int,
        ) = onEnded(hasFailed = true)

        override fun onSessionEnding(session: CastSession) = onEnded()

        override fun onSessionEnded(
            session: CastSession,
            error: Int,
        ) = onEnded()

        override fun onSessionResuming(
            session: CastSession,
            sessionId: String,
        ) = Unit

        override fun onSessionResumed(
            session: CastSession,
            wasSuspended: Boolean,
        ) = onConnected(session)

        override fun onSessionResumeFailed(
            session: CastSession,
            error: Int,
        ) = onEnded()

        override fun onSessionSuspended(
            session: CastSession,
            reason: Int,
        ) {
            _session.value = null
        }
    }
}
