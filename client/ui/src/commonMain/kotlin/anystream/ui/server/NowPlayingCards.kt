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
package anystream.ui.server

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.PlaybackSessionId
import anystream.presentation.server.PlayingModel
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.PlayingText
import anystream.presentation.server.methodLine
import anystream.presentation.server.people
import anystream.presentation.server.playingSummary
import anystream.presentation.server.progress
import anystream.presentation.server.rememberPosition
import anystream.presentation.server.spokenText
import anystream.presentation.server.stateLabel
import anystream.presentation.server.toCards
import anystream.ui.components.Avatar
import anystream.ui.components.MediaImage
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.windowSize
import kotlin.time.Duration

private val MIN_CARD_WIDTH = 270.dp
private val CARD_HEIGHT = 124.dp
private val POSTER_WIDTH = 67.dp
private val POSTER_HEIGHT = 100.dp
private val EMPTY_HEIGHT = 64.dp
private val AVATAR_SIZE = 20.dp
private val AVATAR_OVERLAP = 6.dp

/** Tablets have room for more of them. */
private const val SHOWN_CARDS = 6
private const val FEW_CARDS = 3
private const val TELEVISION_COLUMNS = 2

internal val TranscodingColor = Color(0xFF8B78EA)

/** What everyone plays right now, for administrators. Each card leads to everything about its stream. */
@Composable
internal fun NowPlayingCards(
    model: PlayingModel,
    title: String,
    emptyMessage: String,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    val sessions = model.sessions
    CardSection(title, sessions?.let(::playingSummary), modifier) {
        when {
            sessions != null -> PlayingCards(sessions, emptyMessage, model.onOpen, isFirst)
            model.hasFailed -> CardBox { RetryMessage(PlayingText.FAILED, model.onRetry) }
            else -> CardBox { LoadingRows(count = 2) }
        }
    }
}

/** A heading with a short [summary] next to it, and cards below. */
@Composable
internal fun CardSection(
    title: String,
    summary: String?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(top = Space.m).padding(horizontal = Space.m)) {
        Row(
            modifier = Modifier.padding(vertical = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            Text(title, Modifier.alignByBaseline().semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            if (summary != null) QuietText(summary, Modifier.alignByBaseline().weight(1f))
        }
        content()
    }
}

@Composable
internal fun CardBox(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = Column(modifier.fillMaxWidth().clip(Corners.medium).background(MaterialTheme.colorScheme.surfaceContainer)) { content() }

@Composable
private fun PlayingCards(
    sessions: List<PlayingSession>,
    emptyMessage: String,
    onOpen: (PlaybackSessionId) -> Unit,
    isFirst: Boolean,
) {
    val cards = remember(sessions) { sessions.toCards() }
    if (cards.isEmpty()) {
        NothingPlaying(emptyMessage)
        return
    }
    var showsAll by rememberSaveable { mutableStateOf(false) }
    val size = windowSize
    val limit = if (size == WindowSize.COMPACT || size == WindowSize.TELEVISION) FEW_CARDS else SHOWN_CARDS
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (size == WindowSize.TELEVISION) {
                TELEVISION_COLUMNS
            } else {
                ((maxWidth + Space.s) / (MIN_CARD_WIDTH + Space.s)).toInt().coerceAtLeast(1)
            }
            CardGrid(if (showsAll) cards else cards.take(limit), columns, onOpen, isFirst)
        }
        if (cards.size > limit) {
            TextButton(onClick = { showsAll = !showsAll }, modifier = Modifier.keepsFocus()) {
                Text(if (showsAll) PlayingText.SHOW_FEWER else PlayingText.showAll(cards.size))
            }
        }
    }
}

@Composable
private fun CardGrid(
    cards: List<PlayingSession>,
    columns: Int,
    onOpen: (PlaybackSessionId) -> Unit,
    isFirst: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        cards.chunked(columns).forEachIndexed { row, sessions ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                sessions.forEachIndexed { column, session ->
                    key(session.id.value) {
                        PlayingCard(
                            session = session,
                            onClick = { onOpen(session.id) },
                            isFirst = isFirst && row == 0 && column == 0,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                repeat(columns - sessions.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun NothingPlaying(message: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Corners.medium)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .heightIn(min = EMPTY_HEIGHT)
            .padding(horizontal = Space.m, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.PlayCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PlayingCard(
    session: PlayingSession,
    onClick: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    val position = rememberPosition(session)
    val spokenText = session.spokenText(position)
    Box(
        modifier
            .fadesIn()
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClickLabel = "Show details", role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = spokenText }
                .heightIn(min = CARD_HEIGHT)
                .padding(Space.s),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayingArtwork(session, Modifier.size(POSTER_WIDTH, if (session.isCover) POSTER_WIDTH else POSTER_HEIGHT))
            CardText(session, position, Modifier.weight(1f))
        }
    }
}

@Composable
private fun CardText(
    session: PlayingSession,
    position: Duration,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        LineText(session.title, style = MaterialTheme.typography.titleMedium)
        LineText(session.subtitle.orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            modifier = Modifier.padding(top = Space.xxs),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayingAvatars(session)
            LineText(listOfNotNull(session.people, session.device).joinToString(" · "), Modifier.weight(1f, fill = false))
            if (session.isRemote == true) SmallIcon(Icons.Rounded.Language)
        }
        // Beside the bar, the line below has room for the whole quality.
        Row(
            modifier = Modifier.padding(top = Space.xxs),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayingBar(session, position, Modifier.weight(1f))
            session.stateLabel(position)?.let { LineText(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Row(
            modifier = Modifier.padding(top = Space.xxs),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val method = session.methodLine
            if (method != null) SmallIcon(session.methodIcon, if (session.isConverted) TranscodingColor else null)
            LineText(method.orEmpty(), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal val PlayingSession.methodIcon: ImageVector get() = if (isConverted) Icons.Rounded.Memory else Icons.Rounded.PlayCircle

@Composable
private fun LineText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    color: Color = Color.Unspecified,
) = Text(text, modifier, color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun SmallIcon(
    icon: ImageVector,
    tint: Color? = null,
) = Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun QuietText(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) = Text(
    text = text,
    modifier = modifier,
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

@Composable
internal fun PlayingAvatars(session: PlayingSession) {
    Row(horizontalArrangement = Arrangement.spacedBy(-AVATAR_OVERLAP)) {
        if (session.group.size < 2) Avatar(session.user, size = AVATAR_SIZE) else session.group.forEach { Avatar(it, size = AVATAR_SIZE) }
    }
}

/** The text next to it tells the same. */
@Composable
internal fun PlayingBar(
    session: PlayingSession,
    position: Duration,
    modifier: Modifier = Modifier,
) {
    val progress = session.progress(position)
    LinearProgressIndicator(
        progress = { progress ?: 0f },
        modifier = modifier.fillMaxWidth().height(4.dp).clearAndSetSemantics {},
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        drawStopIndicator = {},
    )
}

/** Everything in it is also told by the text next to it. */
@Composable
internal fun PlayingArtwork(
    session: PlayingSession,
    modifier: Modifier = Modifier,
) {
    Box(modifier.clip(Corners.small).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (session.artworkUrls.isEmpty()) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (session.isCover) Icons.Rounded.MusicNote else Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            MediaImage(session.artworkUrls, title = "", modifier = Modifier.fillMaxSize())
        }
        if (session.isPaused || session.isBuffering) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)), contentAlignment = Alignment.Center) {
                if (session.isPaused) {
                    Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(32.dp), tint = Color.White)
                } else {
                    CircularProgressIndicator(Modifier.size(24.dp), color = Color.White, strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun Modifier.fadesIn(): Modifier {
    if (prefersReducedMotion()) return this
    val shown = remember { Animatable(0f) }
    LaunchedEffect(shown) { shown.animateTo(1f, tween(Motion.STANDARD)) }
    return graphicsLayer { alpha = shown.value }
}
