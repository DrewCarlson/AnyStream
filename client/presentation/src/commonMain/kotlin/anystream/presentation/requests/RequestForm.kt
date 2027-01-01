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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.RequestScope
import anystream.models.api.MediaRequest
import anystream.models.api.RequestOptions
import anystream.models.api.SeasonOffer
import anystream.presentation.account.count

/**
 * What can be requested of a show, empty for movies.
 *
 * @param isEnded whether no new episodes will come.
 */
internal fun RequestOptions.toChoices(isEnded: Boolean = false): List<RequestChoice> =
    listOfNotNull(
        latestSeason?.let { season ->
            choice(RequestScope.LATEST_SEASON, "Latest season", season.text, season.request, season.isHere)
                .withNotes(season.upcomingText, deletedText(season.deletedCount))
        },
        allEpisodes?.let { all ->
            val counts = listOfNotNull(
                count(all.seasonCount.toLong(), "season"),
                all.episodeCount.takeIf { it > 0 }?.let(::episodes),
                "new ones too".takeUnless { isEnded },
            )
            choice(RequestScope.ALL_EPISODES, "All episodes", counts.joinToString(" · "), all.request, all.isHere)
                .withNotes(deletedText(all.deletedCount))
        },
    )

/** Those that can't be chosen say why instead. */
private fun RequestChoice.withNotes(vararg notes: String?): RequestChoice =
    if (isEnabled) copy(note = notes.filterNotNull().joinToString(" · ").ifEmpty { null }) else this

private fun choice(
    scope: RequestScope,
    label: String,
    text: String,
    request: MediaRequest?,
    isHere: Boolean,
): RequestChoice {
    val reason = when {
        isHere -> ALREADY_IN_LIBRARY
        request?.isActive == true -> request.shortStatus ?: "Requested"
        else -> null
    }
    return RequestChoice(scope, label, text, reason, isEnabled = reason == null)
}

private val SeasonOffer.hasStarted: Boolean get() = episodeCount > upcomingCount

private val SeasonOffer.text: String
    get() {
        val season = "Season $number"
        return if (hasStarted) "$season · ${episodes(episodeCount)}" else "$season · not aired yet"
    }

private val SeasonOffer.upcomingText: String?
    get() = if (hasStarted && upcomingCount > 0) notAired(upcomingCount) else null

/** What the user has chosen, as long as the form is open. */
@Stable
internal class RequestForm {
    var isOpen by mutableStateOf(false)
        private set
    var isSending by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    private var chosen by mutableStateOf<RequestScope?>(null)

    /** The first of the [choices] is selected at the start. When it can't be chosen anymore, the user decides on another one. */
    fun open(choices: List<RequestChoice>) {
        chosen = choices.firstOrNull { it.isEnabled }?.scope
        error = null
        isOpen = true
    }

    fun close() {
        isOpen = false
    }

    fun toModel(
        title: String,
        verb: String,
        choices: List<RequestChoice>,
        onSend: (RequestScope) -> Unit,
    ): RequestFormModel {
        val selected = choices.find { it.scope == chosen && it.isEnabled }
        return RequestFormModel(
            heading = "$verb $title",
            choices = choices.map { it.copy(isSelected = it.scope == selected?.scope) },
            confirmLabel = verb,
            canSend = selected != null && !isSending,
            isSending = isSending,
            error = error,
            onSelect = {
                chosen = it
                error = null
            },
            onSend = { if (selected != null && !isSending) onSend(selected.scope) },
            onClose = ::close,
        )
    }
}
