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
package anystream.ui.settings.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.ui.components.QrCodeImage
import anystream.ui.forms.FormFrame
import anystream.ui.forms.detailColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.util.ignoreFailure

/** Opens a page in the browser. A TV has none, so it shows the address for the phone. */
@Composable
internal fun WebRow(
    title: String,
    address: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    isFirst: Boolean = false,
    isMarked: Boolean = false,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val uriHandler = LocalUriHandler.current
    var isShown by rememberSaveable { mutableStateOf(false) }
    val focus = rememberReturningFocus(isShown)
    OpenRow(
        title = title,
        onClick = { if (isTelevision) isShown = true else ignoreFailure { uriHandler.openUri(address) } },
        modifier = modifier.focusRequester(focus),
        detail = detail,
        isFirst = isFirst,
        isMarked = isMarked,
    ) {
        if (isTelevision) {
            Chevron()
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                contentDescription = "Opens in the browser",
                tint = detailColor,
                modifier = Modifier.size(20.dp),
            )
        }
    }
    if (!isShown) return
    val close = { isShown = false }
    FormFrame(title, mainText = "Done", onMain = close, onClose = close, hasChanges = false, isBusy = false) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            Text("Scan the code to open this page on your phone.", style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
            QrCodeImage(
                content = address,
                contentDescription = "QR code for $address",
                modifier = Modifier.size(200.dp).background(Color.White, Corners.large).padding(Space.s),
            )
            Text(address, style = MaterialTheme.typography.bodyMedium, color = detailColor, textAlign = TextAlign.Center)
        }
    }
}
