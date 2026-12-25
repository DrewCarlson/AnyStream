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
package anystream.presentation.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.MINUTES_PER_DAY
import anystream.models.api.Profile
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import anystream.models.api.minutesLabel
import anystream.models.api.timeOfDayLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZoneContext

/** In the order of [ViewingLimits.days]. */
val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

private val MAX_MINUTES = listOf(0, 15, 30, 45, 60, 75, 90, 105, 120, 150, 180, 240, 300)

private const val HOUR_STEP = 30

/** How long and when a managed profile may watch, and what is left of today. */
data class ViewingTimeModel(
    val name: String,
    /** Null until it is loaded. */
    val viewingTime: ViewingTime? = null,
    /** As they are edited, from Monday to Sunday. */
    val days: List<ViewingDay> = emptyList(),
    val timeZone: String = "",
    /** Of this device, null when it is already used. */
    val otherTimeZone: String? = null,
    val failure: String? = null,
    val isBusy: Boolean = false,
    /** Whether the user who manages the profile needs a PIN, otherwise the limits are easy to avoid. */
    val hasOwnerPin: Boolean = true,
    val onDayChange: (index: Int, day: ViewingDay) -> Unit = { _, _ -> },
    val onCopyMonday: () -> Unit = {},
    val onUseOtherTimeZone: () -> Unit = {},
    val onExtend: (minutes: Int) -> Unit = {},
    val onSave: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onClose: () -> Unit = {},
) {
    val pinHint: String?
        get() = if (hasOwnerPin) null else "Set a PIN for yourself. Otherwise, $name can switch to your profile and keep watching."
    val canExtend: Boolean get() = !isBusy && viewingTime?.minutesLeft != null
    val canCopyMonday: Boolean get() = days.distinct().size > 1
}

/** What can be chosen as [ViewingDay.maxMinutes]. */
val ViewingDay.maxMinutesOptions: List<Pair<Int?, String>>
    get() = listOf<Pair<Int?, String>>(null to "No limit") +
        (MAX_MINUTES + listOfNotNull(maxMinutes)).distinct().sorted().map { it to if (it == 0) "None" else minutesLabel(it) }

val ViewingDay.fromOptions: List<Pair<Int, String>> get() = timeOptions(0..<MINUTES_PER_DAY, fromMinute)

val ViewingDay.untilOptions: List<Pair<Int, String>> get() = timeOptions(fromMinute + 1..MINUTES_PER_DAY, untilMinute)

private fun timeOptions(
    range: IntRange,
    selected: Int,
): List<Pair<Int, String>> =
    ((0..MINUTES_PER_DAY step HOUR_STEP).filter { it in range } + selected).distinct().sorted().map { it to timeOfDayLabel(it) }

/** With an end after [minute]. */
fun ViewingDay.startingAt(minute: Int): ViewingDay =
    copy(fromMinute = minute, untilMinute = if (untilMinute > minute) untilMinute else MINUTES_PER_DAY)

@Composable
fun produceViewingTime(
    client: AnyStreamClient,
    profile: Profile,
    hasOwnerPin: Boolean,
    onClose: () -> Unit,
    deviceTimeZone: String = TimeZoneContext.System.currentTimeZone().id,
): ViewingTimeModel {
    val scope = rememberCoroutineScope()
    val userId = profile.user.id
    var loads by remember(userId) { mutableIntStateOf(0) }
    var viewingTime by remember(userId) { mutableStateOf<ViewingTime?>(null) }
    var limits by remember(userId) { mutableStateOf(ViewingLimits()) }
    var failure by remember(userId) { mutableStateOf<String?>(null) }
    var isBusy by remember(userId) { mutableStateOf(false) }

    LaunchedEffect(userId, loads) {
        failure = null
        try {
            val loaded = client.household.getViewingTime(userId)
            limits = loaded.limits.copy(timeZone = loaded.limits.timeZone ?: deviceTimeZone)
            viewingTime = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            failure = "Couldn't load the viewing time."
        }
    }

    fun change(
        onChanged: () -> Unit = {},
        request: suspend () -> ViewingTime,
    ) {
        if (isBusy) return
        isBusy = true
        failure = null
        scope.launch {
            try {
                // Closing the dialog doesn't take it back.
                viewingTime = withContext(NonCancellable) { request() }
                onChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failure = "Couldn't save your change. Try again."
            } finally {
                isBusy = false
            }
        }
    }

    return ViewingTimeModel(
        name = profile.user.displayName,
        viewingTime = viewingTime,
        days = limits.days,
        timeZone = limits.timeZone.orEmpty(),
        otherTimeZone = deviceTimeZone.takeIf { it != limits.timeZone },
        failure = failure,
        isBusy = isBusy,
        hasOwnerPin = hasOwnerPin,
        onDayChange = { index, day ->
            limits = limits.copy(days = limits.days.mapIndexed { other, current -> if (other == index) day else current })
        },
        onCopyMonday = { limits = limits.copy(days = limits.days.map { limits.days.first() }) },
        onUseOtherTimeZone = { limits = limits.copy(timeZone = deviceTimeZone) },
        onExtend = { minutes -> change { client.household.addViewingTime(userId, minutes) } },
        onSave = { change(onClose) { client.household.setViewingLimits(userId, limits) } },
        onRetry = { loads += 1 },
        onClose = onClose,
    )
}
