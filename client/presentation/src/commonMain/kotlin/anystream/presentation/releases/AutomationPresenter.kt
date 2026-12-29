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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.AutomationMode
import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.UpdateAutomationBody
import anystream.presentation.core.Presenter
import anystream.presentation.server.AutomationNotice
import anystream.presentation.server.ServerContent
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.lastDayText
import anystream.presentation.server.notices
import anystream.presentation.server.text
import anystream.presentation.server.upgradeText
import anystream.presentation.settings.pages.startToFinish
import anystream.presentation.settings.things.currentZone
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val REFRESH_INTERVAL = 1.minutes
private const val CHANGE_FAILED = "Couldn't change automatic downloads"

/** Whoever pauses until tomorrow isn't awake at midnight. */
private val MORNING = LocalTime(6, 0)

/** @param isEnabled false for users who can't manage downloads. */
data class AutomationProps(
    val isEnabled: Boolean = true,
)

class AutomationModel(
    /** Null until it's loaded, and on servers that download nothing by themselves. */
    val mode: AutomationMode?,
    /** What nothing or not everything starts for. */
    val notices: List<AutomationNotice>,
    /** Like "4 downloads · 12 suggestions", null when nothing happened. */
    val lastDay: String?,
    val hasFailed: Boolean,
    /** Whether this user may not see it, which also [hasFailed]. */
    val isForbidden: Boolean,
    val isSaving: Boolean,
    /** What didn't work, and why. */
    val error: String?,
    /** Asked before it's turned on, null otherwise. */
    val question: AutomationQuestion?,
    /** Whether [onPause] makes sense at the moment. */
    val canPause: Boolean,
    /** Only for users who can configure the server. */
    val onSelectMode: (AutomationMode) -> Unit,
    val onPause: (AutomationPause) -> Unit,
    /** Also continues after too many failures. */
    val onResume: () -> Unit,
    val onRetry: () -> Unit,
)

class AutomationQuestion(
    /** Like "312 monitored movies are missing, about 2.5 TB. 1.1 TB is free.", null when there is nothing to choose. */
    val missing: String?,
    /** What becomes of files that could be better, null when there are none. */
    val upgrades: String?,
    val includesMissing: Boolean,
    val onSelect: (includesMissing: Boolean) -> Unit,
    val onConfirm: () -> Unit,
    val onDismiss: () -> Unit,
)

enum class AutomationPause(
    val label: String,
) {
    ONE_HOUR("For an hour"),
    UNTIL_TOMORROW("Until tomorrow"),
    UNTIL_RESUMED("Until I resume it"),
    ;

    /** Null when it has no end. */
    internal fun endAfter(
        now: Instant,
        zone: TimeZone,
    ): Instant? =
        when (this) {
            ONE_HOUR -> {
                now + 1.hours
            }

            UNTIL_TOMORROW -> {
                now
                    .toLocalDateTime(zone)
                    .date
                    .plus(1, DateTimeUnit.DAY)
                    .atTime(MORNING)
                    .toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
            }

            UNTIL_RESUMED -> {
                null
            }
        }
}

/** Whether turning it on does more than what somebody expects. */
private val AutomationPreview.hasQuestion: Boolean get() = missingCount > 0 || upgradeCount > 0

/** Whether the server downloads something by itself, and what keeps it from doing so. */
@SingleIn(AppScope::class)
@Inject
class AutomationPresenter(
    private val client: AnyStreamClient,
) : Presenter<AutomationProps, AutomationModel> {
    @Composable
    override fun model(props: AutomationProps): AutomationModel {
        val scope = rememberCoroutineScope()
        val content = remember { ServerContent { client.automation.get() } }
        var isSaving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var preview by remember { mutableStateOf<AutomationPreview?>(null) }
        var includesMissing by remember { mutableStateOf(false) }
        LaunchedEffect(props.isEnabled) {
            while (props.isEnabled && !content.isForbidden) {
                content.load()
                delay(REFRESH_INTERVAL)
            }
        }

        fun change(
            failure: String,
            action: suspend () -> AutomationInfo?,
        ) {
            if (isSaving) return
            isSaving = true
            error = null
            scope.startToFinish {
                try {
                    action()?.let {
                        content.replace(it)
                        preview = null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = "$failure. ${e.acquisitionExplanation()}"
                } finally {
                    isSaving = false
                }
            }
        }

        fun select(mode: AutomationMode) {
            if (mode == content.value?.mode) return
            change(CHANGE_FAILED) {
                val found = if (mode == AutomationMode.ON) client.automation.preview().takeIf { it.hasQuestion } else null
                if (found == null) return@change client.automation.update(UpdateAutomationBody(mode))
                includesMissing = false
                preview = found
                null
            }
        }
        val info = content.value
        return AutomationModel(
            mode = info?.mode,
            notices = info?.notices().orEmpty(),
            lastDay = info?.lastDayText(),
            hasFailed = info == null && content.hasFailed,
            isForbidden = content.isForbidden,
            isSaving = isSaving,
            error = error,
            question = preview?.let { found ->
                AutomationQuestion(
                    missing = found.text.takeIf { found.missingCount > 0 },
                    upgrades = found.upgradeText,
                    includesMissing = includesMissing,
                    onSelect = { includesMissing = it },
                    onConfirm = {
                        change(CHANGE_FAILED) { client.automation.update(UpdateAutomationBody(AutomationMode.ON, includesMissing)) }
                    },
                    onDismiss = {
                        preview = null
                        error = null
                    },
                )
            },
            canPause = info != null && info.mode != AutomationMode.OFF && info.pausedAt == null && info.stoppedAt == null,
            onSelectMode = ::select,
            onPause = { pause ->
                change("Couldn't pause automatic downloads") {
                    client.automation.pause(pause.endAfter(Clock.System.now(), currentZone()))
                }
            },
            onResume = { change("Couldn't resume automatic downloads") { client.automation.resume() } },
            onRetry = { scope.launch { content.load() } },
        )
    }
}
