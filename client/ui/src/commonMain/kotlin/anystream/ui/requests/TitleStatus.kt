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
package anystream.ui.requests

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.api.MediaRequest
import anystream.presentation.requests.AskModel
import anystream.presentation.requests.RequestReleasesModel
import anystream.presentation.requests.TitleStatusModel
import anystream.presentation.requests.withdrawQuestion
import anystream.ui.components.MenuAction
import anystream.ui.components.WatchedProgress
import anystream.ui.forms.QuestionDialog
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocus

/** How a title gets here. The progress and what somebody has answered are below the text. */
@Composable
internal fun TitleStatus(
    status: TitleStatusModel,
    onRequestsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = status.text
    if (text != null) StatusLines(text, status.detail, status.progress, modifier.widthIn(max = 480.dp).fillMaxWidth())
    status.requestedBy?.let { requestedBy ->
        // Its text starts below the one of the status.
        TextButton(
            onClick = onRequestsClick,
            modifier = Modifier.offset(x = -Space.s).keepsFocus().heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface),
        ) { Text(requestedBy) }
    }
}

/** The state of a request, also in lists. */
@Composable
internal fun StatusLines(
    text: String,
    detail: String?,
    progress: Float?,
    modifier: Modifier = Modifier,
    isLarge: Boolean = true,
) {
    val style = MaterialTheme.typography.run { if (isLarge) bodyLarge else bodyMedium }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(text, style = style)
        // The text tells it already.
        if (progress != null) WatchedProgress(progress, Modifier.clip(Corners.full).clearAndSetSemantics {})
        if (detail != null) Text(detail, style = style, color = colors.onSurfaceVariant)
    }
}

/** The main button of a title without anything to play, if there is one. */
@Composable
internal fun RequestButton(
    status: TitleStatusModel,
    modifier: Modifier = Modifier,
) {
    val ask = status.ask?.takeIf { it.isMain }
    if (status.isPlayExpected) {
        ExpectedPlayButton(modifier)
    } else if (ask != null) {
        AskButton(ask, modifier)
    }
}

/** Requests or downloads the title. It keeps the focus while it is sent. */
@Composable
private fun AskButton(
    ask: AskModel,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = { if (!ask.isSending) ask.onClick() },
        modifier = modifier
            .heightIn(min = 48.dp)
            .focusHighlight(isFirst = true)
            .semantics { if (ask.isSending) disabled() },
    ) {
        Icon(Icons.Rounded.CloudDownload, contentDescription = null)
        Text(if (ask.isSending) "Sending…" else ask.label, Modifier.padding(start = Space.xs))
    }
}

/** For a title that is on its way, so that nobody looks for the button. */
@Composable
private fun ExpectedPlayButton(modifier: Modifier = Modifier) {
    Button(onClick = {}, enabled = false, modifier = modifier.heightIn(min = 48.dp)) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
        Text("Play", Modifier.padding(start = Space.xs))
    }
}

/**
 * What the menu of a title has for its request.
 *
 * @param onWithdrawClick asks first, see [WithdrawQuestion].
 */
@Composable
internal fun TitleStatusModel.menuActions(
    onChooseRelease: (() -> Unit)?,
    onWithdrawClick: () -> Unit,
): List<MenuAction> =
    listOfNotNull(
        ask?.takeIf { !it.isMain }?.let { MenuAction(it.menuLabel, Icons.Rounded.CloudDownload, onClick = it.onClick) },
        // The names of releases are too long to choose one with a remote control.
        onChooseRelease
            ?.takeUnless { LocalKeyFocus.current.isTelevision }
            ?.let { MenuAction("Choose a release", Icons.Rounded.Search, onClick = it) },
        onWithdraw?.let { MenuAction("Withdraw request", Icons.Rounded.CloudOff, onClick = onWithdrawClick) },
    )

/** What is open for the request of a title, and what happened to it. */
@Composable
internal fun RequestDialogs(
    status: TitleStatusModel,
    releases: RequestReleasesModel?,
    messages: SnackbarHostState,
) {
    val feedback = status.feedback
    LaunchedEffect(feedback.message) {
        feedback.message?.let {
            messages.showSnackbar(it)
            feedback.onShown()
        }
    }
    status.form?.let { RequestForm(it) }
    status.question?.let { QuestionDialog(it) }
    releases?.let { ReleaseListScreen(it) }
}

@Composable
internal fun WithdrawQuestion(
    status: TitleStatusModel,
    onDismiss: () -> Unit,
) {
    val request = status.request
    val onWithdraw = status.onWithdraw
    if (request == null || onWithdraw == null) {
        // The download has started in the meantime. The question doesn't come back by itself.
        val currentOnDismiss by rememberUpdatedState(onDismiss)
        LaunchedEffect(Unit) { currentOnDismiss() }
    } else {
        WithdrawQuestion(request, onWithdraw, onDismiss)
    }
}

@Composable
internal fun WithdrawQuestion(
    request: MediaRequest,
    onWithdraw: () -> Unit,
    onDismiss: () -> Unit,
) = QuestionDialog(
    title = request.withdrawQuestion,
    text = null,
    confirm = "Withdraw",
    onDismiss = onDismiss,
    onConfirm = {
        onDismiss()
        onWithdraw()
    },
)
