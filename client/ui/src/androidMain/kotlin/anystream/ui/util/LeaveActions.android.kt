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

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import anystream.client.LeaveAction

@Composable
internal actual fun supportedLeaveActions(): List<LeaveAction> {
    val context = LocalContext.current
    return remember(context) { context.findSupportedLeaveActions() }
}

internal fun Context.findSupportedLeaveActions(): List<LeaveAction> {
    // The home button of a TV ends watching.
    if (packageManager.isTelevision) return emptyList()
    val hasPictureInPicture = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    return LeaveAction.entries.filter { it != LeaveAction.PICTURE_IN_PICTURE || hasPictureInPicture }
}
