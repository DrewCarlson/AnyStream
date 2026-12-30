/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import anystream.client.util.ProblemFix
import anystream.client.util.detail
import anystream.client.util.filesLabel
import anystream.client.util.isBackgroundKind
import anystream.client.util.text
import anystream.client.util.title
import anystream.models.MediaKind
import anystream.models.ProblemCode
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ProblemGroupView
import anystream.presentation.history.toDayLabel
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private const val MORNING = 8

/** How long background work is paused. */
enum class PauseLength(
    val label: String,
) {
    HOUR("For 1 hour"),
    TOMORROW("Until tomorrow"),
    UNLIMITED("Until I resume it"),
}

/** Null until somebody resumes it. */
internal fun PauseLength.until(
    now: Instant,
    zone: TimeZone,
): Instant? =
    when (this) {
        PauseLength.HOUR -> {
            now + 1.hours
        }

        PauseLength.TOMORROW -> {
            (now.toLocalDateTime(zone).date + DatePeriod(days = 1))
                .atTime(MORNING, 0)
                .toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
        }

        PauseLength.UNLIMITED -> {
            null
        }
    }

/** Like "15:20" or "tomorrow, 08:00". [formatTime] shows the time of day. */
fun pauseEndText(
    end: Instant,
    now: Instant,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
    formatTime: (Instant) -> String,
): String =
    when (val day = end.toDayLabel(now, zone)) {
        "Today" -> formatTime(end)
        "Tomorrow" -> "tomorrow, ${formatTime(end)}"
        else -> "$day, ${formatTime(end)}"
    }

/** Whether it waits while background work is paused. */
val ActivityKind?.canBePaused: Boolean
    get() = this == ActivityKind.OPTIMIZE || isBackgroundKind(this)

/** Files without a folder are a group of their own. */
internal val ProblemGroupView.id: String?
    get() = directoryId?.value ?: mediaLinkId?.value

internal val ProblemGroupView.titleKind: String
    get() = if (mediaKind == MediaKind.TV) "show" else "movie"

/** Without what the user can do. */
internal fun ProblemGroupView.toAttentionGroup(id: String): AttentionGroup {
    val problem = problems.maxByOrNull { it.value }?.key?.text()
    val hasTitles = mediaKind == MediaKind.TV || mediaKind == MediaKind.MOVIE
    val canChooseEpisodes = mediaKind == MediaKind.TV && ProblemCode.NEEDS_EPISODE in problems
    val isProcessing = processing > 0 && processing >= files
    val action = when {
        isProcessing || problem?.fix == ProblemFix.None -> null

        problem?.fix == ProblemFix.Confirm -> AttentionAction.REVIEW_MATCH

        // Another show is only one of the ways to solve it.
        problem?.fix == ProblemFix.Match && canChooseEpisodes -> AttentionAction.REVIEW_MATCH

        problem?.fix == ProblemFix.Match && hasTitles -> AttentionAction.CHOOSE_TITLE

        else -> AttentionAction.TRY_AGAIN
    }
    val counts = problems.entries.sortedByDescending { it.value }.map { (code, count) -> code.filesLabel(count) }
    val hint = when {
        isProcessing -> "Processing…"
        action == AttentionAction.TRY_AGAIN && problem?.fix == ProblemFix.Retry -> problem.explanation
        else -> null
    }
    return AttentionGroup(
        id = id,
        name = name,
        details = listOfNotNull((counts + libraryName).joinToString(" · "), hint),
        action = action,
        actionLabel = when (action) {
            AttentionAction.CHOOSE_TITLE -> "Choose $titleKind"
            AttentionAction.REVIEW_MATCH -> "Review match"
            AttentionAction.TRY_AGAIN -> "Try again"
            null -> ""
        },
        matchedTitle = title?.run { title + year?.let { " ($it)" }.orEmpty() },
        chooseOtherLabel = if (hasTitles) "Choose another $titleKind" else null,
        chooseEpisodesLabel = if (mediaKind != MediaKind.TV) {
            null
        } else if (files == 1) {
            "Choose episode"
        } else {
            "Choose episodes"
        },
        canKeepMatch = ProblemCode.UNCERTAIN_MATCH in problems,
    )
}

/** Without a way to show its files. */
internal fun ActivityHistoryEntry.toRecentActivity(now: Instant) =
    RecentActivity(
        id = id,
        title = title,
        details = listOfNotNull(detail(), finishedAt.toTimeAgo(now).replaceFirstChar(Char::uppercase)).joinToString(" · "),
        hasProblem = result == ActivityResult.FAILED || (failed > 0 && done == 0),
    )
