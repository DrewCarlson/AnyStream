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
import androidx.compose.runtime.remember
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.popoverPresentationController

@Composable
internal actual fun rememberLinkSharing(): LinkSharing? =
    remember {
        LinkSharing("Share") { _, url ->
            val link = NSURL.URLWithString(url)
            var screen = UIApplication.sharedApplication.keyWindow?.rootViewController
            while (screen?.presentedViewController != null) screen = screen.presentedViewController
            if (link != null && screen != null) {
                val sheet = UIActivityViewController(listOf(link), null)
                // iPads show a popover, which can't be opened without a place.
                sheet.popoverPresentationController?.run {
                    sourceView = screen.view
                    sourceRect = screen.view.bounds.useContents { CGRectMake(size.width / 2, size.height / 2, 0.0, 0.0) }
                    permittedArrowDirections = 0u
                }
                screen.presentViewController(sheet, animated = true, completion = null)
            }
        }
    }
