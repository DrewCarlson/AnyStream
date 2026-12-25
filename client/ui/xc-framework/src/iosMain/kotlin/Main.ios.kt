/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.window.ComposeUIViewController
import anystream.di.IosAppGraph
import anystream.presentation.app.AppProps
import anystream.ui.App
import anystream.ui.splash.SplashScreen
import anystream.ui.util.LocalSystemBarController
import anystream.ui.util.SystemBarController
import anystream.ui.util.SystemBarControllerExport
import dev.zacsweers.metro.createGraphFactory
import kotlinx.coroutines.delay
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIViewController
import kotlin.time.Duration.Companion.milliseconds

private const val FRAMES_UNTIL_VISIBLE = 3

/** The system blends from its launch screen to the app. */
private val LAUNCH_SCREEN_FADE = 200.milliseconds

private val appGraph by lazy {
    createGraphFactory<IosAppGraph.Factory>().create().also { graph ->
        // Something can have changed on the server, or there is a connection again.
        NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIApplicationWillEnterForegroundNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { graph.downloads?.syncLater() }
    }
}

/** Whoever opens a link wants to see that and not the logo. */
private var isOpenedByLink by mutableStateOf(false)

/** Can be called before there is a view controller, when the link starts the app. */
@Suppress("Unused") // called from Swift
fun openLink(url: String) {
    isOpenedByLink = true
    appGraph.deepLinks.open(url)
}

/** The system starts the app when downloads have finished, and calls this before there is a view controller. */
@Suppress("Unused") // called from Swift
fun handleDownloadEvents(
    sessionId: String,
    onDone: () -> Unit,
) {
    // Also asks the server about the others, as there is some time for it.
    appGraph.downloads
    appGraph.transfers.onEvents(sessionId, onDone)
}

@Suppress("FunctionName", "Unused") // called from Swift
fun MainViewController(
    statusBarController: SystemBarControllerExport,
    onFirstFrame: () -> Unit,
): UIViewController {
    val actualSystemBarController = object : SystemBarController {
        override fun setSystemBars(hidden: Boolean) {
            statusBarController.setSystemBars(hidden)
        }
    }
    return ComposeUIViewController {
        var isStarted by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            // The first frame can be on its way to the screen while the next one is made.
            repeat(FRAMES_UNTIL_VISIBLE) { withFrameNanos {} }
            onFirstFrame()
            delay(LAUNCH_SCREEN_FADE)
            isStarted = true
        }
        val appModel = appGraph.appPresenter.model(AppProps())
        CompositionLocalProvider(
            LocalSystemBarController provides actualSystemBarController,
        ) {
            SplashScreen(isPlayed = !isOpenedByLink, isStarted = isStarted) {
                App(
                    appGraph = appGraph,
                    appModel = appModel,
                )
            }
        }
    }
}
