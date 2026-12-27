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
package anystream.models.api

import anystream.models.TolerantEnumSerializer
import dev.zacsweers.redacted.annotations.Redacted
import kotlinx.serialization.Serializable

/**
 * All settings that the user may see and where they are, see [SettingValues] for what they are set to. It only changes with
 * the version of the server and the permissions of the user, so clients can keep it.
 */
@Serializable
data class SettingPages(
    val sections: List<SettingSection>,
    /** Null when it isn't known. */
    val serverVersion: String? = null,
)

@Serializable
data class SettingSection(
    val id: String,
    val title: String,
    /** For whom its pages apply, for example "Applies to everyone". */
    val note: String? = null,
    val pages: List<SettingPage>,
)

@Serializable
data class SettingPage(
    val id: String,
    val title: String,
    /** What is on it, for a line below [title]. */
    val help: String? = null,
    /** A name. Clients show a neutral icon for the ones that they don't know. */
    val icon: String? = null,
    /** Further words that the search finds it with. */
    val words: List<String> = emptyList(),
    val groups: List<SettingGroup>,
)

/**
 * Has either [fields] or a [screen]. A group with neither is only the heading of the groups that are saved together
 * after it.
 */
@Serializable
data class SettingGroup(
    val id: String,
    val title: String? = null,
    val help: String? = null,
    /** Null when this version doesn't know it. */
    @Serializable(SettingScopeSerializer::class)
    val scope: SettingScope? = null,
    /** Rarely needed, so it is folded. */
    val isAdvanced: Boolean = false,
    /** One row that opens a form, which sends all changed fields at once. */
    val saveTogether: Boolean = false,
    /** Tries out the values of the form, see [SettingActionRequest]. */
    val testAction: String? = null,
    val shownIf: SettingCondition? = null,
    val fields: List<SettingField> = emptyList(),
    /** What the client draws itself, for example a list. */
    val screen: String? = null,
)

/** Where the values of a group apply. */
enum class SettingScope { SERVER, ACCOUNT, DEVICE }

/** Only shown while the field [id] has this [value]. */
@Serializable
data class SettingCondition(
    val id: String,
    val value: String,
)

/**
 * All values are texts in the unit that is shown, with a period in front of decimals. Durations are in seconds, whatever
 * unit is shown.
 */
@Serializable
data class SettingField(
    val id: String,
    /** Null when this version doesn't know it. Then the setting can only be shown, with [SettingValue.text]. */
    @Serializable(SettingFieldTypeSerializer::class)
    val type: SettingFieldType?,
    val title: String,
    val help: String? = null,
    /** Null for secrets, and for types with several values, which have [defaults]. */
    val default: String? = null,
    val defaults: List<String>? = null,
    /** The smallest and largest value, for lists of each entry. The values in [named] are allowed as well. */
    val min: String? = null,
    val max: String? = null,
    /** What is next to a number, the name of a [SettingUnit]. */
    val unit: String? = null,
    /** The units to choose from for a duration, smallest first. */
    val units: List<String> = emptyList(),
    /** Only whole numbers. */
    val isWhole: Boolean = false,
    /** The duration is the time between two runs, as in "Every day". */
    val isInterval: Boolean = false,
    /** Values that have a name, for example "No limit" for 0. For several values, an empty one names none and `*` all. */
    val named: List<SettingOption> = emptyList(),
    /** Useful values. Others can be entered, too. */
    val presets: List<String> = emptyList(),
    /** All values to choose from. Those that depend on the present state of the server are in [SettingValue.options]. */
    val options: List<SettingOption> = emptyList(),
    /** What the entries of a list are. */
    @Serializable(SettingFieldTypeSerializer::class)
    val itemType: SettingFieldType? = null,
    val example: String? = null,
    /** Further words that the search finds it with. */
    val words: List<String> = emptyList(),
    val shownIf: SettingCondition? = null,
    /** Changes apply after the server was started again. */
    val needsRestart: Boolean = false,
    /** What a button does, see [SettingActionRequest]. */
    val action: String? = null,
    val link: String? = null,
)

@Serializable
data class SettingOption(
    val value: String,
    val title: String,
)

/** Newer servers can have more of them. */
enum class SettingFieldType {
    /** `true` or `false`. */
    SWITCH,

    /** One of the options. */
    CHOICE,

    /** Several of the options. */
    CHOICES,
    NUMBER,
    DURATION,

    /** Two different full hours like `22:00-06:00`, or empty for all day. */
    TIME_RANGE,
    TEXT,

    /** The server never sends it, only whether there is one. */
    SECRET,

    /** Several values of [SettingField.itemType] in this order. */
    LIST,

    /** The path of a folder on the server, or empty. */
    FOLDER,
    INFO,
    ACTION,
    LINK,
}

/** What the caller may see of the present values, by the id of their field. */
@Serializable
data class SettingValues(
    val values: Map<String, SettingValue>,
)

@Serializable
data class SettingValue(
    val value: String? = null,
    /** For types with several values. */
    val values: List<String>? = null,
    /** For secrets, which are never sent. */
    val hasValue: Boolean? = null,
    /** The value in words, also for types that the client doesn't know. */
    val text: String,
    /** Replaces the options of the field. */
    val options: List<SettingOption>? = null,
    /** Why it can't be changed. */
    val lockedBy: String? = null,
    /** What is wrong with the present value. */
    val note: String? = null,
    /** Only for [SettingChange.version]. */
    val version: String,
)

/** All of them are saved, or none. */
@Serializable
data class SettingChanges(
    val changes: List<SettingChange>,
)

/** Restores the default when it has neither a [value] nor [values], which removes a secret. */
@Serializable
data class SettingChange(
    val id: String,
    /** Can be a secret, so it isn't in texts for logs. */
    @Redacted
    val value: String? = null,
    @Redacted
    val values: List<String>? = null,
    /** What was changed, so that the change of somebody else isn't lost. Null overwrites it. */
    val version: String? = null,
)

/** Why nothing was saved. */
@Serializable
data class SettingRejection(
    val problems: List<SettingProblem>,
    /** The present values of those that were changed meanwhile. */
    val values: Map<String, SettingValue> = emptyMap(),
)

@Serializable
data class SettingProblem(
    val id: String,
    /** Null when this version doesn't know it. */
    @Serializable(SettingProblemReasonSerializer::class)
    val reason: SettingProblemReason?,
    val text: String,
)

enum class SettingProblemReason {
    /** There is no such setting. */
    UNKNOWN,

    /** The value doesn't fit the setting. */
    INVALID,
    OUT_OF_RANGE,

    /** It isn't one of the options, or doesn't exist on the server. */
    NOT_AVAILABLE,

    /** The configuration of the server decides it. */
    LOCKED,

    /** Somebody else changed it meanwhile. */
    CHANGED,
}

/** Saves nothing. Fields that aren't part of it have their saved value, so a saved secret doesn't have to be entered. */
@Serializable
data class SettingActionRequest(
    val values: List<SettingChange> = emptyList(),
)

@Serializable
data class SettingActionResult(
    val isSuccessful: Boolean,
    val text: String,
)

internal object SettingScopeSerializer : TolerantEnumSerializer<SettingScope>(SettingScope.entries)

internal object SettingFieldTypeSerializer : TolerantEnumSerializer<SettingFieldType>(SettingFieldType.entries)

internal object SettingProblemReasonSerializer : TolerantEnumSerializer<SettingProblemReason>(SettingProblemReason.entries)
