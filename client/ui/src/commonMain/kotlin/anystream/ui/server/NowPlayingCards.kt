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
package anystream.ui.server

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.presentation.server.PlayingDetail
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.ui.components.Avatar
import anystream.ui.components.MediaImage
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize
import coil3.compose.AsyncImage

private val IMAGE_WIDTH = 240.dp
private val COVER_SIZE = 96.dp
private val DETAIL_LABEL_WIDTH = 72.dp
private const val VIDEO_RATIO = 16f / 9f

/** What everyone plays right now, for administrators. */
@Composable
internal fun NowPlayingCards(
    model: PlayingModel,
    emptyMessage: String,
) {
    var stopped by remember { mutableStateOf<PlayingSession?>(null) }
    val sessions = model.sessions
    when {
        sessions == null && model.hasFailed -> RetryMessage("Couldn't load what's playing.", model.onRetry)
        sessions == null -> LoadingRows(count = 1)
        sessions.isEmpty() -> SettingsMessage(emptyMessage, Modifier.padding(vertical = Space.xs))
        else -> CardList(sessions, onStop = { stopped = it })
    }
    stopped?.let { session ->
        AlertDialog(
            onDismissRequest = { stopped = null },
            modifier = Modifier.arrowKeys(),
            title = { Text("Stop ${session.title}?") },
            text = { Text("Playback stops for ${session.userName}. They can start it again.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        stopped = null
                        model.onStop(session)
                    },
                ) { Text("Stop") }
            },
            dismissButton = { TextButton(onClick = { stopped = null }, modifier = Modifier.takesFocus()) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CardList(
    sessions: List<PlayingSession>,
    onStop: (PlayingSession) -> Unit,
) = sessions.forEachIndexed { index, session ->
    key(session.id.value) {
        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NowPlayingCard(session, onStop = { onStop(session) })
    }
}

private val PlayingSession.userName: String get() = user?.displayName ?: "this user"

@Composable
private fun NowPlayingCard(
    session: PlayingSession,
    onStop: () -> Unit,
) {
    val modifier = Modifier.fillMaxWidth().padding(Space.m)
    if (windowSize == WindowSize.COMPACT && !session.isCover) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.s)) {
            PlayingImage(session, Modifier.fillMaxWidth().aspectRatio(VIDEO_RATIO))
            PlayingText(session, onStop)
        }
    } else {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            val size = if (session.isCover) Modifier.size(COVER_SIZE) else Modifier.width(IMAGE_WIDTH).aspectRatio(VIDEO_RATIO)
            PlayingImage(session, size)
            PlayingText(session, onStop, Modifier.weight(1f))
        }
    }
}

@Composable
private fun PlayingText(
    session: PlayingSession,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        Column(
            modifier = Modifier.weight(1f).scrollsWithKeys().semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(session.title, style = MaterialTheme.typography.titleMedium)
                session.subtitle?.let { QuietText(it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                Avatar(session.user, size = 24.dp)
                Text(
                    text = listOfNotNull(session.user?.displayName ?: "Unknown user", session.device).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            PlayingProgress(session)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                session.method?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                session.reason?.let { QuietText(it) }
            }
            if (session.details.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { session.details.forEach { DetailRow(it) } }
            }
        }
        TextButton(
            onClick = onStop,
            modifier = Modifier.keepsFocus().semantics { contentDescription = "Stop ${session.title} for ${session.userName}" },
        ) { Text("Stop") }
    }
}

@Composable
private fun QuietText(
    text: String,
    modifier: Modifier = Modifier,
) = Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun DetailRow(detail: PlayingDetail) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
        QuietText(detail.label, Modifier.width(DETAIL_LABEL_WIDTH))
        Text(detail.text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PlayingProgress(session: PlayingSession) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        session.progress?.let { progress ->
            LinearProgressIndicator(
                progress = { progress },
                drawStopIndicator = {},
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            val time = listOfNotNull("Paused".takeIf { session.isPaused }, session.time).joinToString(" · ")
            QuietText(time, Modifier.weight(1f))
            session.timeLeft?.let { QuietText(it) }
        }
    }
}

/** Everything in it is also told by the text next to it. */
@Composable
private fun PlayingImage(
    session: PlayingSession,
    modifier: Modifier = Modifier,
) {
    Box(modifier.clip(Corners.small).clearAndSetSemantics {}) {
        MediaImage(session.artworkUrls, title = "", modifier = Modifier.fillMaxSize())
        session.frameUrl?.let { PlayingFrame(it) }
        if (session.isPaused) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(40.dp), tint = Color.White)
            }
        }
    }
}

/** The former frame stays until the one at [url] is loaded. */
@Composable
private fun PlayingFrame(url: String) {
    var shown by remember { mutableStateOf<String?>(null) }
    listOfNotNull(shown, url).distinct().forEach { frame ->
        key(frame) {
            AsyncImage(
                model = frame,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = { shown = frame },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
