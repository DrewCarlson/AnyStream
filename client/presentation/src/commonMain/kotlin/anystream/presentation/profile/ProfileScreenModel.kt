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

import anystream.models.UserPublic
import anystream.presentation.core.ScreenModel

data class ProfileScreenModel(
    val user: UserPublic? = null,
    val serverUrl: String? = null,
    val onSwitchProfileClicked: () -> Unit = {},
    /** How many are deleted when the user signs out. */
    val downloadCount: Int = 0,
    val isLoggingOut: Boolean = false,
    val onAccountClicked: () -> Unit = {},
    /** How many the user hasn't seen, null when the server doesn't know new episodes. */
    val newEpisodesCount: Int? = null,
    val onNewEpisodesClicked: () -> Unit = {},
    /** Null for users who can't change anything there. */
    val onServerClicked: (() -> Unit)? = null,
    /** What users have reported and nobody answered, 0 for those who can't do that either. */
    val openProblemCount: Int = 0,
    val onProblemReportsClicked: () -> Unit = {},
    val onHomeSettingsClicked: () -> Unit = {},
    val onPlaybackSettingsClicked: () -> Unit = {},
    val onSubtitleSettingsClicked: () -> Unit = {},
    val onPairDeviceClicked: () -> Unit = {},
    val onLogoutClicked: () -> Unit = {},
) : ScreenModel
