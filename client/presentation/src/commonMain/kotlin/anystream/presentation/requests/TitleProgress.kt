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

import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.OtherReleaseState
import anystream.models.RequestProgress
import anystream.models.WantedState
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AwaitedEpisode
import anystream.models.api.AwaitedState
import anystream.models.api.LoadingEpisodes
import anystream.models.api.MediaRequest
import anystream.models.api.TitleAcquisition
import anystream.models.api.WantedStatus
import anystream.presentation.server.availabilityText
import anystream.presentation.server.formatTimeLeft
import anystream.presentation.server.label
import anystream.presentation.server.shownProgress
import anystream.presentation.server.text
import anystream.presentation.settings.things.currentZone
import kotlinx.datetime.TimeZone
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

private const val STARTING = "Starting the download"
internal const val IMPORTING = "Adding to your library"

enum class TitleStep {
    /** For a person, a release or its day. */
    WAITING,
    SEARCHING,
    DOWNLOADING,
    IMPORTING,

    /** Nothing goes on without a person. */
    PROBLEM,
}

/** What happens for a title that is on its way, in parts that a page can arrange. */
data class TitleProgress(
    val step: TitleStep,
    /** Like "Downloading". */
    val label: String,
    /** From 0 to 1, null when it isn't known. */
    val fraction: Float? = null,
    /** Like "Season 2 · Episodes 3–5 · 12 min left". */
    val facts: String? = null,
    /** What else is worth knowing, like how many episodes are here already. */
    val note: String? = null,
) {
    /** Whether something is going on right now, which has a bar also without a [fraction]. */
    val isBusy: Boolean
        get() = step == TitleStep.SEARCHING || step == TitleStep.DOWNLOADING || step == TitleStep.IMPORTING

    /** Like "42%". */
    val percent: String? get() = fraction?.let { "${(it * 100).roundToInt()}%" }
}

/**
 * Null when nothing comes anymore, or when it's here.
 *
 * @param issue what has to be done, for those who can.
 */
internal fun MediaRequest.toTitleProgress(
    hasFailed: Boolean = false,
    issue: String? = null,
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): TitleProgress? {
    val here = "$hereCount of ${episodes(dueCount)} are here"
    val count = here.takeIf { mediaKind == MediaKind.TV && hereCount in 1..<dueCount }
    return when (progress) {
        RequestProgress.WAITING_FOR_APPROVAL -> {
            TitleProgress(TitleStep.WAITING, "Waiting for approval", note = count)
        }

        RequestProgress.SEARCHING -> {
            TitleProgress(TitleStep.SEARCHING, "Looking for a download", note = count)
        }

        RequestProgress.NOT_FOUND_YET -> {
            TitleProgress(TitleStep.WAITING, "Not found yet", facts = "The server keeps looking.", note = count)
        }

        RequestProgress.NOT_RELEASED -> {
            TitleProgress(TitleStep.WAITING, NOT_RELEASED, facts = releaseText(now, zone).takeIf { it != NOT_RELEASED }, note = count)
        }

        RequestProgress.PAUSED -> {
            TitleProgress(TitleStep.WAITING, "Downloads are paused", note = count)
        }

        RequestProgress.STARTING -> {
            TitleProgress(TitleStep.DOWNLOADING, STARTING, facts = loading.label(), note = count)
        }

        RequestProgress.DOWNLOADING -> {
            downloading(fraction, secondsLeft, loading, note = count)
        }

        RequestProgress.IMPORTING -> {
            TitleProgress(TitleStep.IMPORTING, IMPORTING, facts = loading.label(), note = count)
        }

        RequestProgress.INCOMPLETE -> {
            TitleProgress(TitleStep.WAITING, here)
        }

        RequestProgress.PROBLEM -> {
            TitleProgress(
                step = TitleStep.PROBLEM,
                label = if (hasFailed) "Download failed" else "The download needs attention",
                facts = issue ?: NEEDS_ADMINISTRATOR,
                note = count,
            )
        }

        RequestProgress.READY, RequestProgress.DENIED, RequestProgress.ENDED, null -> {
            null
        }
    }
}

/** Null when nothing is on its way, like [text]. */
fun TitleAcquisition.toTitleProgress(canPlay: Boolean = false): TitleProgress? {
    val text = text(canPlay) ?: return null
    if (otherRelease != null || isSuperseded) {
        return TitleProgress(if (otherRelease == OtherReleaseState.SEARCHING) TitleStep.SEARCHING else TitleStep.PROBLEM, text)
    }
    return when (state) {
        AcquisitionState.SENDING, AcquisitionState.CHECKING -> {
            TitleProgress(TitleStep.DOWNLOADING, STARTING, facts = episodes.label())
        }

        AcquisitionState.IMPORTING -> {
            TitleProgress(TitleStep.IMPORTING, IMPORTING, facts = episodes.label())
        }

        AcquisitionState.NEEDS_ATTENTION -> {
            if (acquisitionId == null) {
                TitleProgress(TitleStep.PROBLEM, "Downloaded, but not in your library yet", facts = NEEDS_ADMINISTRATOR)
            } else {
                TitleProgress(TitleStep.PROBLEM, "The download needs attention", facts = reason?.text())
            }
        }

        else -> {
            downloading(shownProgress, secondsLeft, episodes)
        }
    }
}

/**
 * For the only episode that a user waits for.
 *
 * @param coming what happens for the whole show.
 */
internal fun AwaitedEpisode.toTitleProgress(
    request: MediaRequest?,
    coming: TitleProgress?,
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): TitleProgress {
    acquisition?.toTitleProgress()?.let { return it.copy(note = coming?.note) }
    val problem = coming?.takeIf { it.step == TitleStep.PROBLEM }?.facts
    val (step, label, facts) = when (state) {
        AwaitedState.WAITING_FOR_APPROVAL -> {
            Triple(TitleStep.WAITING, "Waiting for approval", null)
        }

        AwaitedState.SEARCHING -> {
            Triple(TitleStep.SEARCHING, "Looking for a download", null)
        }

        AwaitedState.NOT_FOUND_YET -> {
            Triple(TitleStep.WAITING, "Not found yet", "The server keeps looking.")
        }

        AwaitedState.NOT_RELEASED -> {
            val day = WantedStatus(WantedState.NOT_RELEASED, availableAt).availabilityText(now, zone, MediaKind.TV)
            Triple(TitleStep.WAITING, NOT_RELEASED, day)
        }

        AwaitedState.PAUSED -> {
            Triple(TitleStep.WAITING, "Downloads are paused", null)
        }

        AwaitedState.PROBLEM -> {
            Triple(TitleStep.PROBLEM, "This episode couldn't be downloaded", problem ?: NEEDS_ADMINISTRATOR)
        }

        AwaitedState.NOT_WANTED -> {
            val isRequested = request?.isRunning == true
            Triple(TitleStep.PROBLEM, if (isRequested) "This episode isn't part of your request" else "This episode isn't on its way", null)
        }

        AwaitedState.LOADING, null -> {
            Triple(TitleStep.IMPORTING, IMPORTING, null)
        }
    }
    val others = coming?.takeIf { it.isBusy && it.step != TitleStep.SEARCHING && step != TitleStep.IMPORTING }
    return TitleProgress(
        step = step,
        label = label,
        facts = facts,
        note = others?.run { listOfNotNull(this.label, this.facts).joinToString(" · ") } ?: coming?.note,
    )
}

private fun downloading(
    fraction: Float?,
    secondsLeft: Long?,
    episodes: List<LoadingEpisodes>,
    note: String? = null,
) = TitleProgress(
    step = TitleStep.DOWNLOADING,
    label = "Downloading",
    fraction = fraction?.coerceIn(0f, 1f),
    facts = listOfNotNull(episodes.label(), secondsLeft?.let(::formatTimeLeft)).joinToString(" · ").ifEmpty { null },
    note = note,
)

/** Like "Season 2 · Episodes 3–5". */
private fun List<LoadingEpisodes>.label(): String? =
    flatMap { part -> part.numbers.map { AcquisitionEpisode(MetadataId(""), part.season, it) } }.label()
