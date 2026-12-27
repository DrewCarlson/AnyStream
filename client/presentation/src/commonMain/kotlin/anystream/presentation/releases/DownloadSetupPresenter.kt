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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException

data class DownloadSetupProps(
    /** Only who can change the settings can do something about it. */
    val isEnabled: Boolean,
)

/** What downloads need, null for what isn't known. */
data class DownloadSetupModel(
    val hasClient: Boolean?,
    val hasSites: Boolean?,
    val hasFileNames: Boolean?,
) {
    /** Whether something is known to be missing. */
    val isIncomplete: Boolean
        get() = hasClient == false || hasSites == false || hasFileNames == false
}

@SingleIn(AppScope::class)
@Inject
class DownloadSetupPresenter(
    private val client: AnyStreamClient,
) : Presenter<DownloadSetupProps, DownloadSetupModel> {
    @Composable
    override fun model(props: DownloadSetupProps): DownloadSetupModel {
        var model by remember { mutableStateOf(DownloadSetupModel(null, null, null)) }
        LaunchedEffect(props.isEnabled) {
            if (!props.isEnabled) return@LaunchedEffect
            val hasClient = known { client.serverDownloads.getClients().any { it.settings.isEnabled } }
            val hasSites = known { client.releaseProviders.getAll().any { it.settings.isEnabled } }
            val hasFileNames = known { client.acquisitions.getLibraries().run { isEmpty() || any { it.isSetUp } } }
            model = DownloadSetupModel(hasClient, hasSites, hasFileNames)
        }
        return model
    }

    private suspend fun known(load: suspend () -> Boolean): Boolean? =
        try {
            load()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
}
