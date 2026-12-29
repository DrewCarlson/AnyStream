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
package anystream.presentation.profile

import androidx.compose.runtime.Composable
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.SignOut
import anystream.client.api.SwitchProfileResult
import anystream.client.downloads.Downloads
import anystream.models.api.toServerAddress
import anystream.presentation.app.signOutModel
import anystream.presentation.core.Presenter
import anystream.routing.DeepLink
import anystream.routing.DeepLinks
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException

data class StartScreenProps(
    val onSwitched: () -> Unit = {},
)

/** What is shown while the [anystream.client.StartGate] is closed. It opens by itself once somebody has shown who they are. */
@SingleIn(AppScope::class)
@Inject
class StartScreenPresenter(
    private val client: AnyStreamClient,
    private val profilesScreenPresenter: ProfilesScreenPresenter,
    private val signOut: SignOut,
    private val deepLinks: DeepLinks,
    private val downloads: Downloads? = null,
) : Presenter<StartScreenProps, ProfilesScreenModel> {
    @Composable
    override fun model(props: StartScreenProps): ProfilesScreenModel =
        profilesScreenPresenter.model(
            ProfilesScreenProps(
                onSwitched = props.onSwitched,
                start = StartProps(signOutModel(signOut, downloads), ::switchWithLink),
            ),
        )

    private suspend fun switchWithLink(switch: suspend () -> SwitchProfileResult): SwitchProfileResult {
        lateinit var result: SwitchProfileResult
        deepLinks.handOver(::canOpen) {
            result = switch()
            result == SwitchProfileResult.Switched
        }
        return result
    }

    /** Profiles can't see everything. */
    private suspend fun canOpen(link: DeepLink): Boolean {
        val server = link.server
        if (server != null && server != client.core.serverUrl?.toServerAddress()) return true
        return try {
            client.library.lookupMedia(link.metadataId)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            (e as? AnyStreamClientException)?.response?.status != HttpStatusCode.NotFound
        }
    }
}
