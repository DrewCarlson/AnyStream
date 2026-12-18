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
package anystream.ui.music

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.theme.Space
import anystream.ui.util.isShortWindow

/**
 * The players for music and audiobooks. Nothing in them has to be kept when the window changes.
 *
 * @param isPictureAside where the height is not enough for both.
 */
@Suppress("ktlint:compose:content-slot-reused")
@Composable
internal fun PlayerLayout(
    isPictureAside: Boolean,
    picture: @Composable () -> Unit,
    controls: @Composable ColumnScope.() -> Unit,
) {
    val modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l)
    if (isPictureAside) {
        Row(modifier, Arrangement.spacedBy(Space.l), Alignment.CenterVertically) {
            picture()
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, content = controls)
        }
    } else {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            picture()
            controls()
        }
    }
}

@Composable
internal fun LargeCover(coverId: MetadataId?) =
    Cover(
        coverId = coverId,
        modifier = Modifier.widthIn(max = if (isShortWindow) 200.dp else 320.dp).fillMaxWidth().aspectRatio(1f),
        imageWidth = 600,
    )

/** @param link leads to the page of what is playing. */
@Composable
internal fun ColumnScope.PlayerTitle(
    title: String,
    link: String,
    errorMessage: String?,
    onLinkClick: () -> Unit,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(top = Space.m).semantics { heading() },
    )
    TextButton(onClick = onLinkClick, colors = ButtonDefaults.textButtonColors(contentColor = SecondaryLabelColor)) {
        Text(link, textAlign = TextAlign.Center)
    }
    if (errorMessage != null) {
        Text(
            text = errorMessage,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
internal fun PlayerButtons(content: @Composable RowScope.() -> Unit) =
    Row(
        modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
