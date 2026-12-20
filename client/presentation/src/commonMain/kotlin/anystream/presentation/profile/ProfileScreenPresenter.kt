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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.client.SignOut
import anystream.client.downloads.Downloads
import anystream.presentation.core.Presenter
import anystream.routing.ServerPage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.flowOf

data class ProfileScreenProps(
    val onSwitchProfileClicked: () -> Unit,
    val onAccountClicked: () -> Unit,
    val onDownloadsClicked: () -> Unit,
    val onHistoryClicked: () -> Unit,
    val onNewEpisodesClicked: () -> Unit,
    val onProblemReportsClicked: () -> Unit,
    val onPlaylistsClicked: () -> Unit,
    val onHomeSettingsClicked: () -> Unit,
    val onPlaybackSettingsClicked: () -> Unit,
    val onSubtitleSettingsClicked: () -> Unit,
    val onPairDeviceClicked: () -> Unit,
    val onServerClicked: () -> Unit = {},
)

@SingleIn(AppScope::class)
@Inject
class ProfileScreenPresenter(
    private val client: AnyStreamClient,
    private val signOut: SignOut,
    private val downloads: Downloads? = null,
) : Presenter<ProfileScreenProps, ProfileScreenModel> {
    @Composable
    override fun model(props: ProfileScreenProps): ProfileScreenModel {
        val user by client.user.user.collectAsState(client.user.authedUser())
        val serverUrl by client.core.serverUrlFlow.collectAsState()
        val newEpisodesCount by client.newEpisodes.unseenCount.collectAsState()

        val downloadedItems by remember { downloads?.items ?: flowOf(null) }.collectAsState(null)
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val isLoggingOut by signOut.isRunning.collectAsState()

        return ProfileScreenModel(
            user = user,
            serverUrl = serverUrl,
            onSwitchProfileClicked = props.onSwitchProfileClicked,
            downloadCount = downloadedItems.orEmpty().size,
            isLoggingOut = isLoggingOut,
            onDownloadsClicked = if (downloads == null) null else props.onDownloadsClicked,
            onAccountClicked = props.onAccountClicked,
            onHistoryClicked = props.onHistoryClicked,
            newEpisodesCount = newEpisodesCount,
            onNewEpisodesClicked = props.onNewEpisodesClicked,
            onProblemReportsClicked = props.onProblemReportsClicked,
            onPlaylistsClicked = props.onPlaylistsClicked,
            onHomeSettingsClicked = props.onHomeSettingsClicked,
            onPlaybackSettingsClicked = props.onPlaybackSettingsClicked,
            onSubtitleSettingsClicked = props.onSubtitleSettingsClicked,
            onPairDeviceClicked = props.onPairDeviceClicked,
            onServerClicked = props.onServerClicked.takeIf { ServerPage.allowed(permissions.orEmpty()).isNotEmpty() },
            onLogoutClicked = signOut::start,
        )
    }
}
