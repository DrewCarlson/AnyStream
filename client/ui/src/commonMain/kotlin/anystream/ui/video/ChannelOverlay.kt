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
package anystream.ui.video

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.presentation.livetv.networkLogo
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.rememberClockTime
import anystream.util.formatted
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val LOGO_ALPHA = 0.65f

internal fun ChannelNotice.label(formatTime: (Instant) -> String): String =
    when (this) {
        is ChannelNotice.Waiting -> {
            val time = startsAt?.let { formatTime(Instant.fromEpochMilliseconds(it)) }
            if (time == null) "Off air" else listOfNotNull("Next program at $time", next?.title).joinToString(" · ")
        }

        ChannelNotice.Reconnecting -> {
            WAITING_FOR_CONNECTION
        }

        is ChannelNotice.Switching -> {
            "CH ${if (steps > 0) "+" else "−"}${abs(steps)}"
        }

        is ChannelNotice.Message -> {
            text
        }
    }

/** The buttons of a channel while [areButtonsVisible], and what it is waiting for. */
@Composable
internal fun ChannelOverlay(
    channel: ChannelPlayer,
    playback: TvPlayback,
    areButtonsVisible: Boolean,
    onClose: () -> Unit,
    insets: WindowInsets,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.windowInsetsPadding(insets).padding(top = 68.dp, start = Space.m, end = Space.m),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        if (areButtonsVisible) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterHorizontally)) {
                ChannelButton("CH−", description = "Previous channel") { channel.switch(-1) }
                ChannelButton("CH+", description = "Next channel") { channel.switch(1) }
                if ("restart" in playback.airing.actions) ChannelButton("Start over", onClick = channel::startOver)
                if ("live" in playback.channel.actions) ChannelButton("Go live", onClick = channel::goLive)
                ChannelButton("Guide", onClick = onClose)
            }
        }
        channel.notice?.let { ChannelNoticeBubble(it, channel::now) }
    }
}

@Composable
private fun ChannelButton(
    label: String,
    description: String = label,
    onClick: () -> Unit,
) {
    Button(onClick, Modifier.focusBorder(ButtonDefaults.shape).semantics { contentDescription = description }) {
        Text(label, color = Color.White)
    }
}

@Composable
private fun ChannelNoticeBubble(
    notice: ChannelNotice,
    now: () -> Long,
) {
    Surface(Modifier.widthIn(max = 520.dp), color = Color.Black.copy(alpha = 0.75f), contentColor = Color.White, shape = Corners.large) {
        Column(Modifier.padding(horizontal = Space.m, vertical = Space.xs), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = notice.label(rememberClockTime()),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            (notice as? ChannelNotice.Waiting)?.startsAt?.let { Countdown(it, now) }
        }
    }
}

@Composable
private fun Countdown(
    startsAt: Long,
    now: () -> Long,
) {
    fun findTimeLeft() = (startsAt - now()).milliseconds
    var left by remember(startsAt) { mutableStateOf(findTimeLeft()) }
    LaunchedEffect(startsAt) {
        while (left.isPositive()) {
            delay(1.seconds)
            left = findTimeLeft()
        }
    }
    if (left < 1.seconds) return
    // Screen readers would read every second.
    Text("Starts in ${left.formatted()}", Modifier.clearAndSetSemantics {}, SECONDARY_TEXT, style = MaterialTheme.typography.bodySmall)
}

/** In the corner of the picture. */
@Composable
internal fun ChannelLogo(
    channel: TvChannel,
    modifier: Modifier = Modifier,
) {
    val url = networkLogo(channel.logoPath)
    var isMissing by remember(url) { mutableStateOf(false) }
    if (url == null || isMissing) {
        Text(channel.logo, modifier, Color.White.copy(alpha = LOGO_ALPHA))
    } else {
        AsyncImage(
            model = url,
            contentDescription = null,
            modifier = modifier.height(28.dp).widthIn(max = 110.dp),
            alpha = LOGO_ALPHA,
            onError = { isMissing = true },
        )
    }
}
