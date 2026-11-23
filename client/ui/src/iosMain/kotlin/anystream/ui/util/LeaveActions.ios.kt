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
package anystream.ui.util

import androidx.compose.runtime.Composable
import anystream.client.LeaveAction
import platform.AVKit.AVPictureInPictureController

@Composable
internal actual fun supportedLeaveActions(): List<LeaveAction> = findSupportedLeaveActions()

internal fun findSupportedLeaveActions(): List<LeaveAction> {
    val hasPictureInPicture = AVPictureInPictureController.isPictureInPictureSupported()
    return LeaveAction.entries.filter { it != LeaveAction.PICTURE_IN_PICTURE || hasPictureInPicture }
}
