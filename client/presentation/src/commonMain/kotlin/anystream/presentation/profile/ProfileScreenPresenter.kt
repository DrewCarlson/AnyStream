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
import androidx.compose.runtime.LaunchedEffect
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
    val onNewEpisodesClicked: () -> Unit,
    val onProblemReportsClicked: () -> Unit,
    val onHomeSettingsClicked: () -> Unit,
    val onPlaybackSettingsClicked: () -> Unit,
    val onSubtitleSettingsClicked: () -> Unit,
    val onPairDeviceClicked: () -> Unit,
    /** Null for users who may not manage anything. */
    val onServerClicked: (() -> Unit)? = null,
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

        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val answersProblems = props.onServerClicked != null && ServerPage.PROBLEMS in ServerPage.allowed(permissions.orEmpty())
        val openProblemCount by client.problems.openCount.collectAsState()
        LaunchedEffect(answersProblems) { if (answersProblems) client.problems.keepOpenCount() }

        val downloadCount by remember { downloads?.count ?: flowOf(0) }.collectAsState(0)
        val isLoggingOut by signOut.isRunning.collectAsState()

        return ProfileScreenModel(
            user = user,
            serverUrl = serverUrl,
            onSwitchProfileClicked = props.onSwitchProfileClicked,
            downloadCount = downloadCount,
            isLoggingOut = isLoggingOut,
            onAccountClicked = props.onAccountClicked,
            newEpisodesCount = newEpisodesCount,
            onNewEpisodesClicked = props.onNewEpisodesClicked,
            onServerClicked = props.onServerClicked,
            openProblemCount = if (answersProblems) openProblemCount else 0,
            onProblemReportsClicked = props.onProblemReportsClicked,
            onHomeSettingsClicked = props.onHomeSettingsClicked,
            onPlaybackSettingsClicked = props.onPlaybackSettingsClicked,
            onSubtitleSettingsClicked = props.onSubtitleSettingsClicked,
            onPairDeviceClicked = props.onPairDeviceClicked,
            onLogoutClicked = signOut::start,
        )
    }
}
