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

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import anystream.presentation.auth.OidcLauncher
import anystream.ui.App
import anystream.ui.launcher.WatchNextPublisher

class LeanbackActivity : MainActivity()

open class MainActivity : AppCompatActivity() {
    private val appGraph by lazy { (application as App).appGraph }

    override fun onCreate(savedInstanceState: Bundle?) {
        val app = application as anystream.android.App
        installSplashScreen()
        enableEdgeToEdge(
            // The app is always dark, whatever the system uses.
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Started again from the recent apps, the intent has been handled before.
        val isFromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !isFromHistory) openLink(intent)
        onBackPressedDispatcher.addCallback(this) {
            if (!app.appModels.value.appUiModel
                    .goBack()
            ) {
                finish()
            }
        }
        setContent {
            val appModel by app.appModels.collectAsState()
            App(
                appGraph = appGraph,
                appModel = appModel,
            )
        }
    }

    override fun onStart() {
        super.onStart()
        appGraph.activityProvider.set(this)
        appGraph.watchNextPublisher.refresh()
        appGraph.mediaTransfers?.onAppVisible()
        appGraph.downloads?.syncLater()
    }

    override fun onStop() {
        appGraph.watchNextPublisher.refresh()
        super.onStop()
    }

    override fun onDestroy() {
        appGraph.activityProvider.clear(this)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openLink(intent)
    }

    private fun openLink(intent: Intent) {
        val url = intent.dataString ?: return
        if (url.startsWith(OidcLauncher.MOBILE_CALLBACK_URI)) {
            appGraph.oidcLauncher.onAuthResult(url)
        } else {
            appGraph.deepLinks.open(url, canPlay = intent.action == WatchNextPublisher.ACTION_RESUME)
        }
    }
}
