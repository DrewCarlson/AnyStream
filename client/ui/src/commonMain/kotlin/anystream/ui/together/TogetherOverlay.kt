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
package anystream.ui.together

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.client.together.TogetherClient
import anystream.client.together.waitingText
import anystream.ui.util.arrowKeys
import anystream.ui.util.takesFocus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val NOTICE_TIME = 4.seconds

/** Seeking takes a moment for everybody. */
private val WAITING_DELAY = 700.milliseconds

/** What others did and who everybody waits for, over all screens. */
@Composable
internal fun TogetherMessages(
    together: TogetherClient,
    modifier: Modifier = Modifier,
) {
    var notice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(together) {
        together.notices.collectLatest {
            notice = it
            delay(NOTICE_TIME)
            notice = null
        }
    }
    val group by together.group.collectAsState()
    val waitingText = group?.waitingText
    var shownWaitingText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(waitingText) {
        if (waitingText != null) delay(WAITING_DELAY)
        shownWaitingText = waitingText
    }
    Column(
        modifier = modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(top = 72.dp, start = 16.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOfNotNull(notice, shownWaitingText).forEach { text ->
            NoticeBubble(text)
        }
    }
}

/** Something over a picture that is read aloud, too. */
@Composable
internal fun NoticeBubble(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(modifier, color = Color.Black.copy(alpha = 0.75f), contentColor = Color.White, shape = RoundedCornerShape(20.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** Joining opens the player, so it is always up to the user. */
@Composable
internal fun InvitationDialog(together: TogetherClient) {
    val current by together.invitation.collectAsState()
    val isConnected by together.isConnected.collectAsState()
    val invitation = current?.takeIf { isConnected } ?: return
    AlertDialog(
        onDismissRequest = together::dismissInvitation,
        modifier = Modifier.arrowKeys(),
        title = { Text("Watch together?") },
        text = {
            val title = listOfNotNull(invitation.title, invitation.subtitle).joinToString(" · ")
            Text(invitation.from?.let { "$it invites you to watch $title." } ?: "The link invites you to a group that watches this title.")
        },
        confirmButton = {
            TextButton(onClick = { together.joinGroup(invitation.groupId) }, modifier = Modifier.takesFocus()) { Text("Join") }
        },
        dismissButton = { TextButton(onClick = together::dismissInvitation) { Text("Not now") } },
    )
}
