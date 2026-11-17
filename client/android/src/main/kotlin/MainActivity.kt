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
import anystream.ui.App

class LeanbackActivity : MainActivity()

open class MainActivity : AppCompatActivity() {
    private val appGraph by lazy { (application as App).appGraph }

    override fun onCreate(savedInstanceState: Bundle?) {
        val app = application as anystream.android.App
        appGraph.activityProvider.set(this)
        installSplashScreen()
        enableEdgeToEdge(
            // The app is always dark, whatever the system uses.
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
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

    override fun onDestroy() {
        appGraph.activityProvider.clear()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { uri ->
            if (uri.scheme == "anystream") {
                appGraph.oidcLauncher.onAuthResult(uri.toString())
            }
        }
    }
}
