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
package anystream.ui.subtitles

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.api.details
import anystream.models.languageName
import anystream.presentation.subtitles.SubtitleFinderModel
import anystream.ui.components.BottomSheet
import anystream.ui.util.LocalKeyFocus
import anystream.ui.video.focusBorder

@Composable
internal fun SubtitleFinderSheet(
    model: SubtitleFinderModel,
    onDismiss: () -> Unit,
) {
    BottomSheet(onDismiss) {
        SubtitleFinder(model, takesFocus = LocalKeyFocus.current.isShown, closeLabel = "Close", onClose = onDismiss) {
            if (model.downloaded.isNotEmpty()) FinderTitle("Downloaded")
            model.downloaded.forEach { subtitle ->
                FinderRow(
                    label = subtitle.title ?: languageName(subtitle.language),
                    detail = languageName(subtitle.language),
                    icon = Icons.Default.Delete,
                    action = "Remove",
                    onClick = { model.onDelete(subtitle) },
                )
            }
        }
    }
}

/**
 * @param takesFocus for a keyboard or remote control, which continue here then.
 * @param footer is shown below what was found.
 */
@Composable
internal fun SubtitleFinder(
    model: SubtitleFinderModel,
    takesFocus: Boolean,
    closeLabel: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    footer: @Composable () -> Unit = {},
) {
    val firstFocus = remember { FocusRequester() }
    var isChoosingLanguage by remember { mutableStateOf(false) }
    LaunchedEffect(takesFocus, isChoosingLanguage, model.language == null) { if (takesFocus) firstFocus.requestFocus() }
    Column(modifier.fillMaxWidth()) {
        Text(
            text = "Find subtitles",
            color = Color.White,
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() },
        )
        if (isChoosingLanguage) {
            model.languages.forEach { (code, name) ->
                val isSelected = code == model.language
                FinderRow(
                    label = name,
                    icon = Icons.Default.Check.takeIf { isSelected },
                    modifier = if (isSelected) Modifier.focusRequester(firstFocus) else Modifier,
                    onClick = {
                        isChoosingLanguage = false
                        model.onSelectLanguage(code)
                    },
                )
            }
            return@Column
        }
        model.language?.let { language ->
            FinderRow(
                label = "Language",
                detail = languageName(language),
                icon = Icons.Default.ArrowDropDown,
                modifier = Modifier.focusRequester(firstFocus),
                onClick = { isChoosingLanguage = true },
            )
        }
        model.message?.let { message ->
            Text(
                text = message,
                color = Color.White,
                modifier = Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        model.onRetry?.let { FinderRow("Try again", it, icon = Icons.Default.Refresh) }
        if (model.isSearching) {
            CircularProgressIndicator(
                Modifier
                    .padding(16.dp)
                    .align(Alignment.CenterHorizontally)
                    .semantics { contentDescription = "Searching for subtitles" },
            )
        }
        model.results.orEmpty().forEach { subtitle ->
            val isDownloaded = model.isDownloaded(subtitle)
            FinderRow(
                label = subtitle.release ?: languageName(subtitle.language),
                detail = when {
                    subtitle == model.downloading -> "Downloading…"
                    isDownloaded -> "Downloaded · ${subtitle.details}"
                    else -> subtitle.details
                },
                icon = if (isDownloaded) Icons.Default.Check else Icons.Default.Download,
                action = "Download",
                onClick = { model.onDownload(subtitle) },
            )
        }
        footer()
        FinderRow(
            label = closeLabel,
            icon = Icons.Default.Close,
            modifier = if (model.language == null) Modifier.focusRequester(firstFocus) else Modifier,
            onClick = onClose,
        )
    }
}

@Composable
private fun FinderTitle(text: String) {
    Text(
        text = text,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() },
    )
}

/** @param action what a screen reader says that a click does. */
@Composable
private fun FinderRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    icon: ImageVector? = null,
    action: String? = null,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusBorder(shape)
            .clip(shape)
            .then(modifier)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp)) { if (icon != null) Icon(icon, contentDescription = null, tint = Color.White) }
        Column {
            Text(label, color = Color.White, style = MaterialTheme.typography.bodyLarge)
            detail?.let { Text(it, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall) }
        }
    }
}
