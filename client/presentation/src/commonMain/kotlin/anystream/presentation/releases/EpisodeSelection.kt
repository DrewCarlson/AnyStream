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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.models.MonitoringRule
import anystream.models.ReleaseNumbering
import anystream.models.TvSeason
import anystream.models.api.MonitoringPreview
import anystream.presentation.account.count
import anystream.presentation.server.airedText
import anystream.presentation.server.otherTexts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.milliseconds

/** Whoever ticks several seasons doesn't need an answer for each of them. */
private val PREVIEW_DELAY = 300.milliseconds

internal const val PREVIEW_OUTDATED = "What is missing has changed meanwhile. Check it and try again."

/** Which episodes of a show are wanted. */
enum class EpisodeSelection(
    val label: String,
    val rule: MonitoringRule,
) {
    ALL("All episodes", MonitoringRule.ALL),
    NEW("New episodes", MonitoringRule.NEW),
    NONE("None", MonitoringRule.NONE),

    /** New seasons aren't one of them. */
    SEASONS("Choose seasons", MonitoringRule.NONE),
}

internal fun MonitoringRule.toSelection(): EpisodeSelection =
    when (this) {
        MonitoringRule.ALL -> EpisodeSelection.ALL
        MonitoringRule.NEW -> EpisodeSelection.NEW
        MonitoringRule.NONE -> EpisodeSelection.NONE
    }

class SeasonOption(
    val number: Int,
    val label: String,
    /** Like "2019 · 10 episodes", null when nothing is known. */
    val details: String?,
    val switch: VersionSwitch,
)

/** The specials come last, as hardly anybody wants them. */
internal fun List<TvSeason>.toOptions(
    chosen: Set<Int>,
    onChange: (Set<Int>) -> Unit,
): List<SeasonOption> =
    sortedBy { if (it.seasonNumber == 0) Int.MAX_VALUE else it.seasonNumber }.map { season ->
        val number = season.seasonNumber
        SeasonOption(
            number = number,
            label = seasonLabel(number),
            details = listOfNotNull(
                season.airDate
                    ?.toLocalDateTime(TimeZone.UTC)
                    ?.year
                    ?.toString(),
                season.episodeCount?.let { count(it.toLong(), "episode") },
            ).joinToString(" · ").ifEmpty { null },
            switch = VersionSwitch(number in chosen) { isOn -> onChange(if (isOn) chosen + number else chosen - number) },
        )
    }

internal fun seasonLabel(number: Int): String = if (number == 0) "Specials" else "Season $number"

val ReleaseNumbering?.label: String
    get() = when (this) {
        null -> "Automatic"
        ReleaseNumbering.STANDARD -> "By season and episode"
        ReleaseNumbering.DAILY -> "By date"
        ReleaseNumbering.ABSOLUTE -> "Through all seasons"
    }

internal fun numberingChoice(
    selected: ReleaseNumbering?,
    onSelect: (ReleaseNumbering?) -> Unit,
): VersionChoice<ReleaseNumbering?> =
    VersionChoice((listOf<ReleaseNumbering?>(null) + ReleaseNumbering.entries).map { it to it.label }, selected, onSelect)

/** What becomes of episodes that have aired already when they are turned on. */
class MissingEpisodesModel(
    /** Like "62 episodes have aired, about 90 GB. 1.1 TB is free." */
    val text: String?,
    /** Like "3 deleted episodes stay away." */
    val others: List<String>,
    /** Whether they are downloaded too, null when there are none. */
    val includesMissing: Boolean?,
    val onSelect: (includesMissing: Boolean) -> Unit,
    val isLoading: Boolean,
    /** Then they are only suggested. */
    val hasFailed: Boolean,
    val onRetry: () -> Unit,
)

/** What a request would turn on, and whether that also means what is missing already. */
@Stable
internal class TurningOn(
    includesMissing: Boolean,
) {
    private var isMissingWanted by mutableStateOf(includesMissing)
    private var preview by mutableStateOf<MonitoringPreview?>(null)
    private var answeredFor by mutableStateOf<Any?>(null)
    private var failedFor by mutableStateOf<Any?>(null)
    private var request by mutableStateOf<Any?>(null)
    private var attempts by mutableIntStateOf(0)

    /** Null when nobody has seen anything. */
    val expected: MonitoringPreview? get() = preview?.takeIf { request != null && answeredFor == request }

    /** Never without having told how much that is. */
    val includesMissing: Boolean get() = isMissingWanted && (expected?.missingCount ?: 0) > 0

    /** Whether there is something to decide or to know before it's done. */
    val hasQuestion: Boolean get() = expected?.run { missingCount > 0 || upgradeCount > 0 || goneCount > 0 } != false

    val isReady: Boolean get() = request == null || answeredFor == request || failedFor == request

    /** After the server has refused the one that was shown before. */
    fun show(preview: MonitoringPreview) {
        this.preview = preview
        answeredFor = request
        failedFor = null
    }

    fun toModel(): MissingEpisodesModel? {
        val current = request ?: return null
        val shown = expected
        return MissingEpisodesModel(
            text = shown?.airedText,
            others = shown?.otherTexts.orEmpty(),
            includesMissing = isMissingWanted.takeIf { shown != null && shown.missingCount > 0 },
            onSelect = { isMissingWanted = it },
            isLoading = !isReady,
            hasFailed = failedFor == current,
            onRetry = {
                failedFor = null
                attempts += 1
            },
        )
    }

    /** @param request what the preview is for, null when nothing is turned on. */
    @Composable
    fun <T : Any> Load(
        request: T?,
        load: suspend (T) -> MonitoringPreview,
    ) {
        // At once, or the last answer would be taken for the one of this request.
        this.request = request
        val currentLoad by rememberUpdatedState(load)
        LaunchedEffect(request, attempts) {
            if (request == null || answeredFor == request) return@LaunchedEffect
            if (preview != null) delay(PREVIEW_DELAY)
            try {
                show(currentLoad(request))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failedFor = request
            }
        }
    }
}

/** @param includesMissing what is preselected. */
@Composable
internal fun rememberTurningOn(includesMissing: Boolean): TurningOn = remember { TurningOn(includesMissing) }
