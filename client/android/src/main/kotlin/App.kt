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

import android.app.Application
import anystream.di.AndroidAppGraph
import anystream.presentation.app.AppModel
import anystream.presentation.app.AppProps
import anystream.ui.downloads.AppGraphOwner
import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import dev.zacsweers.metro.createGraphFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

class App :
    Application(),
    AppGraphOwner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    override val appGraph by lazy {
        createGraphFactory<AndroidAppGraph.Factory>().create(this)
    }

    /** What the system kept when it ended the app. Has to be set before [appModels] is used. */
    var savedScreens: String? = null

    /** Whether the user sees the app, which tells everything new by itself then. */
    var isVisible = false

    /** On a television, links can open another one than the launcher. */
    var openActivities = 0

    private val _sentRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the user has requested a title. */
    val sentRequests: SharedFlow<Unit> = _sentRequests.asSharedFlow()

    val appModels: StateFlow<AppModel> by lazy {
        scope.launchMolecule(RecompositionMode.Immediate) {
            appGraph.appPresenter.model(AppProps(savedScreens = savedScreens, onRequestSent = { _sentRequests.tryEmit(Unit) }))
        }
    }

    override fun onCreate() {
        super.onCreate()
        InitVariantFeaturesImpl().init()
        NewEpisodesWorker.schedule(this)
        scope.launch(Dispatchers.Default) { publishShortcuts(this@App) }
    }
}
