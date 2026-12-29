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
package anystream.android

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import anystream.presentation.auth.OidcLauncher
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.player.VideoPlayerModel
import anystream.presentation.requests.PlayWhenReadyModel
import anystream.routing.AppShortcut
import anystream.routing.isPairingCode
import anystream.ui.App
import anystream.ui.launcher.WatchNextPublisher
import anystream.ui.launcher.createResumeLink
import anystream.ui.splash.SplashScreen
import anystream.ui.util.isTelevision
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

private const val SCREENS_KEY = "screens"
private const val LAUNCH_SCREEN_FADE_MILLIS = 200L

/** Some systems never say that their launch screen is gone, or don't show one. */
private val LONGEST_LAUNCH_SCREEN = 1.seconds

/** Only when the app really starts, not each time it is opened again. */
private var hasPlayedSplash = false

class LeanbackActivity : MainActivity()

open class MainActivity : AppCompatActivity() {
    private val appGraph by lazy { (application as App).appGraph }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private var hasAskedForNotifications = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val app = application as anystream.android.App
        val launchScreen = installSplashScreen()
        enableEdgeToEdge(
            // The app is always dark, whatever the system uses.
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        app.openActivities++
        app.savedScreens = savedInstanceState?.getString(SCREENS_KEY)
        // Started again from the recent apps, the intent has been handled before.
        val isFromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !isFromHistory) openLink(intent)
        onBackPressedDispatcher.addCallback(this) {
            val appUiModel = app.appModels.value.appUiModel
            if (appUiModel.canGoBack) appUiModel.goBack() else finish()
        }
        // Somebody who opens a link or a video wants to see that.
        val playsSplash = !hasPlayedSplash && savedInstanceState == null && (isFromHistory || intent.isLauncher)
        hasPlayedSplash = true
        var isLaunchScreenGone by mutableStateOf(false)
        // Before Android 12, listening shows the launch screen again when only the language or the text size has changed.
        if (playsSplash || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            launchScreen.setOnExitAnimationListener { screen ->
                if (playsSplash) {
                    // The animation begins with the same picture.
                    screen.remove()
                } else {
                    screen.view
                        .animate()
                        .alpha(0f)
                        .setDuration(LAUNCH_SCREEN_FADE_MILLIS)
                        .withEndAction(screen::remove)
                }
                isLaunchScreenGone = true
            }
        }
        setContent {
            LaunchedEffect(Unit) {
                delay(LONGEST_LAUNCH_SCREEN)
                isLaunchScreenGone = true
            }
            val appModel by app.appModels.collectAsState()
            val screen = appModel.appUiModel.screen
            val isFollowing = screen is CalendarScreenModel || (screen as? MediaScreenModel.Loaded)?.follow?.isFollowing == true
            LaunchedEffect(isFollowing) { if (isFollowing) askForNotifications() }
            LaunchedEffect(Unit) { app.sentRequests.collect { askForNotifications() } }
            val ownRequests by appGraph.client.requests.own
                .collectAsState()
            LaunchedEffect(ownRequests) {
                if (ownRequests?.news?.isEmpty() == true) NewEpisodesWorker.cancelRequestNews(applicationContext)
            }
            val household by appGraph.client.household.requests
                .collectAsState()
            LaunchedEffect(household) {
                val requests = household?.response ?: return@LaunchedEffect
                if (requests.received.isEmpty()) NewEpisodesWorker.cancelHouseholdNews(applicationContext)
                if (requests.sent.isNotEmpty()) askForNotifications()
            }
            SplashScreen(isPlayed = playsSplash, isStarted = isLaunchScreenGone) {
                App(
                    appGraph = appGraph,
                    appModel = appModel,
                    onCloseApp = ::close,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as App).isVisible = true
        appGraph.activityProvider.set(this)
        appGraph.musicPlayer.onAppOpened()
        appGraph.watchNextPublisher.refresh()
        appGraph.mediaTransfers?.onAppVisible()
        appGraph.downloads?.syncLater()
    }

    /**
     * The system takes the flag of a view that keeps the screen on for one of the window then, and it would stay after
     * the view is gone. Views that still need it set it again.
     */
    override fun onPostResume() {
        super.onPostResume()
        window.decorView.post { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(
            SCREENS_KEY,
            (application as App)
                .appModels.value.appUiModel
                .saveScreens(),
        )
    }

    override fun onStop() {
        (application as App).isVisible = false
        appGraph.watchNextPublisher.refresh()
        ContinueWatchingWorker.refresh(this)
        super.onStop()
    }

    override fun onDestroy() {
        appGraph.activityProvider.clear(this)
        super.onDestroy()
        val app = application as App
        app.openActivities--
        // Also when it was removed from the recent apps.
        if (isFinishing && app.openActivities == 0) onClosed()
    }

    /** The app can go on without it because of the music or downloads. */
    private fun onClosed() {
        appGraph.musicPlayer.onAppClosed()
        // Otherwise a video would start again by itself once the app is opened.
        val appUiModel = (application as App).appModels.value.appUiModel
        when (val screen = appUiModel.screen) {
            is VideoPlayerModel -> screen.onClose()
            is PlayWhenReadyModel -> appUiModel.goBack()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openLink(intent)
    }

    /** Downloads and what is heard go on. */
    private fun close() {
        appGraph.musicPlayer.onAppClosed()
        finishAndRemoveTask()
    }

    /** Once the user sees what they are for. Android remembers a second no. */
    private fun askForNotifications() {
        if (hasAskedForNotifications || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || packageManager.isTelevision) return
        hasAskedForNotifications = true
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openLink(intent: Intent) {
        when (val action = intent.action) {
            ACTION_SEARCH, ACTION_DOWNLOADS, ACTION_CONTINUE -> return openShortcut(action)
            ACTION_REQUESTS -> return appGraph.deepLinks.open(AppShortcut.REQUESTS)
            ACTION_HOUSEHOLD -> return appGraph.deepLinks.open(AppShortcut.HOUSEHOLD)
        }
        val url = intent.dataString ?: return
        if (url.startsWith(OidcLauncher.MOBILE_CALLBACK_URI)) {
            appGraph.oidcLauncher.onAuthResult(url)
        } else if (packageManager.isTelevision && isPairingCode(url)) {
            // TVs only show codes, nobody scans one with them.
            return
        } else {
            appGraph.deepLinks.open(url, canPlay = intent.action == WatchNextPublisher.ACTION_RESUME)
        }
    }

    /** Launchers show those first that are used the most. */
    private fun openShortcut(action: String) {
        ShortcutManagerCompat.reportShortcutUsed(this, action)
        when (action) {
            ACTION_SEARCH -> appGraph.deepLinks.open(AppShortcut.SEARCH)
            ACTION_DOWNLOADS -> appGraph.deepLinks.open(AppShortcut.DOWNLOADS)
            ACTION_CONTINUE -> continueWatching()
        }
    }

    /** Only the server knows what was watched last, without it the home screen stays. */
    private fun continueWatching() {
        lifecycleScope.launch {
            // Somebody else may choose their profile first.
            appGraph.client.user.hasEntered
                .first { it }
            val newest = appGraph.client.findContinueWatching()?.firstOrNull() ?: return@launch
            appGraph.deepLinks.open(createResumeLink(newest.id, appGraph.client.core.serverUrl).toUrl(), canPlay = true)
        }
    }
}

private val Intent.isLauncher: Boolean
    get() = action == Intent.ACTION_MAIN && data == null
