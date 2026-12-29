/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui.video

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import platform.AVKit.AVRoutePickerView
import platform.UIKit.UIColor

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun AirPlayButton(
    modifier: Modifier,
    isVideo: Boolean,
) {
    UIKitView(
        factory = {
            AVRoutePickerView().apply {
                prioritizesVideoDevices = isVideo
                tintColor = UIColor.whiteColor
                backgroundColor = UIColor.clearColor
            }
        },
        modifier = modifier.size(PLAYER_BUTTON_SIZE),
        properties = UIKitInteropProperties(
            // VoiceOver reads its own name and state.
            isNativeAccessibilityEnabled = true,
            // Keeps the background of the controls behind it.
            placedAsOverlay = true,
        ),
    )
}
