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
package anystream.presentation.policies

import anystream.models.api.NumberStyle
import anystream.models.api.POLICY_CHOICES_MAX
import anystream.models.api.POLICY_NAME_LENGTH_MAX
import anystream.models.api.POLICY_POINTS_MAX
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyItemInfo
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import anystream.models.api.SettingUnit
import kotlin.math.roundToInt

private const val MINUTES_PER_DAY = 1_440

/** What each time of a policy can be. */
internal enum class PolicyTime(
    val title: String,
    val help: String,
    val units: List<SettingUnit>,
    /** In minutes, or in days when it only has those. */
    val range: IntRange,
    val rangeText: String,
) {
    WAIT(
        title = "Wait up to",
        help = "Starts with the first suitable release. Then the next best one is taken.",
        units = listOf(SettingUnit.MINUTES, SettingUnit.HOURS, SettingUnit.DAYS),
        range = 0..30 * MINUTES_PER_DAY,
        rangeText = "0 minutes to 30 days",
    ),
    CHECK(
        title = "Check again every",
        help = "Looks for the release you wanted, to replace the other one.",
        units = listOf(SettingUnit.MINUTES, SettingUnit.HOURS, SettingUnit.DAYS),
        range = 1..30 * MINUTES_PER_DAY,
        rangeText = "1 minute to 30 days",
    ),
    STOP(
        title = "Stop looking after",
        help = "Counts from the day it was downloaded.",
        units = listOf(SettingUnit.DAYS),
        range = 1..3_650,
        rangeText = "1 to 3650 days",
    ),
    ;

    /** How many of the numbers in [range] the unit has. */
    fun size(unit: SettingUnit): Int =
        if (units.size ==
            1
        ) {
            1
        } else {
            (checkNotNull(unit.seconds) / checkNotNull(units.first().seconds)).toInt()
        }

    /** The largest unit without decimals. */
    fun split(
        value: Int,
        numbers: NumberStyle,
    ): EnteredTime {
        val unit = units.lastOrNull { value > 0 && value % size(it) == 0 } ?: units.first()
        return EnteredTime(numbers.formatInput(value.toDouble() / size(unit)), unit)
    }

    /** Null when it isn't a time that is possible. */
    fun read(
        entered: EnteredTime,
        numbers: NumberStyle,
    ): Int? = numbers.parse(entered.amount)?.let { (it * size(entered.unit)).roundToInt() }?.takeIf { it in range }
}

/** As it was typed. */
internal data class EnteredTime(
    val amount: String,
    val unit: SettingUnit,
)

/** @param id stays the same while the item is changed, moved or others are removed. */
internal data class DraftItem(
    val id: Int,
    val item: PolicyItem,
)

/** A policy while it's edited. Items of types that only newer servers know stay in their places. */
internal data class PolicyDraft(
    val name: String,
    val items: List<DraftItem>,
    val times: Map<PolicyTime, EnteredTime>,
) {
    val policyItems: List<PolicyItem> get() = items.map { it.item }

    fun change(
        id: Int,
        change: (PolicyItem) -> PolicyItem,
    ) = copy(items = items.map { if (it.id == id) DraftItem(id, change(it.item)) else it })

    fun add(item: PolicyItem) = copy(items = items + DraftItem((items.maxOfOrNull { it.id } ?: 0) + 1, item))

    fun remove(id: Int) = copy(items = items.filterNot { it.id == id })

    fun enter(
        time: PolicyTime,
        entered: EnteredTime,
    ) = copy(times = times + (time to entered))

    /** @param fallback has the times that can't be read, null when they are needed. */
    fun toPolicy(
        numbers: NumberStyle,
        fallback: ReleasePolicy? = null,
    ): ReleasePolicy? {
        fun read(time: PolicyTime) = times[time]?.let { time.read(it, numbers) }
        return ReleasePolicy(
            items = policyItems,
            waitMinutes = read(PolicyTime.WAIT) ?: fallback?.waitMinutes ?: return null,
            checkMinutes = read(PolicyTime.CHECK) ?: fallback?.checkMinutes ?: return null,
            stopAfterDays = read(PolicyTime.STOP) ?: fallback?.stopAfterDays ?: return null,
        )
    }

    val nameProblem: String?
        get() = when {
            name.isBlank() -> "Enter a name."
            name.trim().length > POLICY_NAME_LENGTH_MAX -> "Use at most $POLICY_NAME_LENGTH_MAX characters."
            else -> null
        }

    companion object {
        fun of(
            name: String,
            policy: ReleasePolicy,
            numbers: NumberStyle,
        ) = PolicyDraft(
            name = name,
            items = policy.items.mapIndexed { index, item -> DraftItem(index + 1, item) },
            times = mapOf(
                PolicyTime.WAIT to PolicyTime.WAIT.split(policy.waitMinutes, numbers),
                PolicyTime.CHECK to PolicyTime.CHECK.split(policy.checkMinutes, numbers),
                PolicyTime.STOP to PolicyTime.STOP.split(policy.stopAfterDays, numbers),
            ),
        )
    }
}

internal fun PolicyItem.withPoints(points: Int) = copy(points = points.coerceIn(0, POLICY_POINTS_MAX))

internal fun PolicyItem.withMissing(missing: PolicyMissing) = copy(missing = missing)

/** Where the choice would go, null when it's already at the end. Those that are never taken have no place. */
private fun PolicyItem.neighbour(
    index: Int,
    by: Int,
): Int? = generateSequence(index + by) { it + by }.takeWhile { it in choices.indices }.firstOrNull { !choices[it].isNever }

internal fun PolicyItem.canMove(
    value: String,
    by: Int,
): Boolean {
    val index = choices.indexOfFirst { it.value == value }
    return index >= 0 && !choices[index].isNever && neighbour(index, by) != null
}

/** @param by -1 for up and 1 for down. */
internal fun PolicyItem.move(
    value: String,
    by: Int,
): PolicyItem {
    if (!canMove(value, by)) return this
    val index = choices.indexOfFirst { it.value == value }
    val other = checkNotNull(neighbour(index, by))
    val moved = choices.toMutableList()
    moved[index] = choices[other]
    moved[other] = choices[index]
    return copy(choices = moved)
}

internal fun PolicyItem.withNever(
    value: String,
    isNever: Boolean,
) = copy(choices = choices.map { if (it.value == value) it.copy(isNever = isNever) else it })

/** As the last choice. Names of groups and the like mean the same in capital letters. */
internal fun PolicyItem.withChoice(value: String): PolicyItem {
    val text = value.trim()
    if (text.isEmpty() || choices.size >= POLICY_CHOICES_MAX || choices.any { it.value.equals(text, ignoreCase = true) }) return this
    return copy(choices = choices + PolicyChoice(text))
}

internal fun PolicyItem.withoutChoice(value: String) = copy(choices = choices.filterNot { it.value == value })

/** Why the item can't be saved like this. */
internal fun PolicyItem.findProblem(info: PolicyItemInfo): String? =
    when {
        choices.isEmpty() && !info.isFixed -> "Add at least one choice, or remove this item."
        info.refusesOthers && choices.all { it.isNever } -> "Everything is set to Never, so nothing could be downloaded."
        else -> null
    }
