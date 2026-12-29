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
package anystream.presentation.requests

import anystream.models.RequestScope
import anystream.models.api.MediaRequest
import anystream.models.api.TitleAcquisition
import anystream.presentation.server.ServerFeedback
import anystream.presentation.settings.things.ThingQuestion

/** How a movie or show gets here, and what the user can do for it. */
data class TitleStatusModel(
    /** Null when there is nothing to say. */
    val text: String? = null,
    /** Why the request was denied. */
    val detail: String? = null,
    /** The same as the [text] in parts, null when nothing is on its way. */
    val progress: TitleProgress? = null,
    /** Whether the user can wait for the title, which plays as soon as it's here. */
    val isPlayExpected: Boolean = false,
    /** The last one of the user for the title. */
    val request: MediaRequest? = null,
    /** What gets the title, null when it isn't possible or there is nothing to get. */
    val ask: AskModel? = null,
    /** Shown while the user chooses what to request of a show. */
    val form: RequestFormModel? = null,
    /** Asked before a movie is downloaded that somebody has deleted. */
    val question: ThingQuestion? = null,
    /** For the menu, null when it can't be taken back. Has to be confirmed with [MediaRequest.withdrawQuestion]. */
    val onWithdraw: (() -> Unit)? = null,
    /** Whether the user can choose a release for the [request]. */
    val canChooseRelease: Boolean = false,
    /** Who has asked for the title, only for those who manage downloads. */
    val requestedBy: String? = null,
    /** What is downloaded at the moment, when it isn't about the request of the user. */
    val acquisition: TitleAcquisition? = null,
    val feedback: ServerFeedback = ServerFeedback(),
)

/** A button or an entry of the menu that requests a title. */
data class AskModel(
    /** For the button, like "Request". */
    val label: String,
    /** For the menu, like "Request episodes". */
    val menuLabel: String,
    /** Whether it's the main button, else it's only in the menu. */
    val isMain: Boolean,
    val isSending: Boolean = false,
    val onClick: () -> Unit = {},
)

/** What to request of a show. */
data class RequestFormModel(
    /** Like "Request The Bear". */
    val heading: String,
    val choices: List<RequestChoice>,
    /** "Request", or "Download" for those who need no approval. */
    val confirmLabel: String,
    val canSend: Boolean = false,
    val isSending: Boolean = false,
    /** Why it couldn't be sent. */
    val error: String? = null,
    val onSelect: (RequestScope) -> Unit = {},
    val onSend: () -> Unit = {},
    val onClose: () -> Unit = {},
)

data class RequestChoice(
    val scope: RequestScope,
    /** Like "Latest season". */
    val label: String,
    /** Like "Season 5 · 10 episodes". */
    val text: String,
    /** Like "3 haven't aired yet", or why it can't be chosen. */
    val note: String? = null,
    val isSelected: Boolean = false,
    val isEnabled: Boolean = true,
)

/** What to ask before a request is taken back. */
val MediaRequest.withdrawQuestion: String get() = "Withdraw your request for \"$title\"?"
