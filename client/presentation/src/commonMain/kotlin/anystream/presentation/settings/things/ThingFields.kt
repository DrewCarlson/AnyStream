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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClientException
import anystream.client.api.SettingsAnswer
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingProblem
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import anystream.presentation.profile.maxAgeOptions
import anystream.presentation.server.toMonthDay
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SAVE_FAILED
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.SettingFormProps
import anystream.presentation.settings.pages.toProblem
import anystream.presentation.statistics.shortMonth
import anystream.presentation.statistics.toClock
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

internal const val DELETE_TEXT = "This can't be undone."

/** The one of the present time zone. */
internal fun currentZone(): TimeZone = TimeZoneContext.System.currentTimeZone()

/** Like "today, 14:10" or "Dec 13, 14:10", with the year when it is another one. */
internal fun Instant.toDayAndTime(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String {
    val today = now.toLocalDateTime(zone).date
    val name = when (val day = toLocalDateTime(zone).date) {
        today -> "today"
        today.minus(1, DateTimeUnit.DAY) -> "yesterday"
        else -> "${shortMonth(day.month.number)} ${day.day}" + if (day.year != today.year) ", ${day.year}" else ""
    }
    return "$name, ${toClock(zone)}"
}

/** Like "December 27", with the year when it is another one. */
internal fun Instant.toDateText(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): String = toLocalDateTime(zone).date.toMonthDay(now.toLocalDateTime(zone).date)

internal fun valueOf(value: String) = SettingValue(value = value, text = value, version = "")

internal fun valueOf(isOn: Boolean) = valueOf(isOn.toString())

internal fun valueOf(values: List<String>) = SettingValue(values = values, text = values.joinToString(), version = "")

internal fun secretValue(isSaved: Boolean) = SettingValue(hasValue = isSaved, text = if (isSaved) "Saved" else "Not set", version = "")

internal fun switchField(
    id: String,
    title: String,
    help: String? = null,
    shownIf: SettingCondition? = null,
    check: (value: String, all: Map<String, List<String>>) -> String? = { _, _ -> null },
) = FormField(SettingField(id, SettingFieldType.SWITCH, title, help, shownIf = shownIf), check = check)

internal fun choiceField(
    id: String,
    title: String,
    options: List<SettingOption>,
    help: String? = null,
    shownIf: SettingCondition? = null,
    examples: Map<String, String> = emptyMap(),
) = FormField(SettingField(id, SettingFieldType.CHOICE, title, help, options = options, shownIf = shownIf), examples = examples)

/** At its field when the form has it, and else at the end of the form. */
internal fun refused(
    id: String,
    text: String,
) = SettingRejection(listOf(SettingProblem(id, SettingProblemReason.INVALID, text)))

/** What the server says is wrong, null when it is something else. */
internal val Throwable.explanation: String?
    get() {
        val error = this as? AnyStreamClientException ?: return null
        if (error.response?.status != HttpStatusCode.UnprocessableEntity) return null
        // An empty answer has its status as the message, and some have something else than a text.
        val text = error.message.trim().takeUnless { it.isEmpty() || it.startsWith("422") || it.first() in "{[<" } ?: return null
        return if (text.last().isLetterOrDigit()) "$text." else text
    }

/** Of the only field that was changed, so that a problem is shown there. */
internal val List<SettingChange>.changedField: String get() = singleOrNull()?.id.orEmpty()

/** Leaves the form open with the reason when the server explains why it refused the change. */
internal suspend fun ThingsState<*>.saveForm(
    gone: String,
    field: String = "",
    action: suspend () -> SettingRejection?,
): SettingRejection? {
    val startedAt = openId
    return try {
        action().also { reload() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        if (leaveWhenGone(e, startedAt)) {
            refused("", gone)
        } else {
            reload()
            refused(field, e.explanation ?: throw e)
        }
    }
}

/** One of several requests that a form needs. */
internal class SavePart(
    /** Like "The limits weren't saved." */
    val failure: String,
    /** Where a refusal is shown, the end of the form without one. */
    val field: String = "",
    /** Returns why it was refused. Puts what was saved into the content, so that the next try doesn't send it again. */
    val save: suspend () -> String?,
)

/** Stops at the first of the [parts] that fails, and says which one it was. */
internal suspend fun ThingsState<*>.saveParts(
    gone: String,
    parts: List<SavePart>,
): SettingRejection? {
    var isAnySaved = false
    val startedAt = openId
    val problem = parts.firstNotNullOfOrNull { part ->
        try {
            val refusal = part.save()
            if (refusal == null) isAnySaved = true
            refusal?.let { refused(part.field, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val text = "${part.failure} Try again."
            if (leaveWhenGone(e, startedAt)) {
                refused("", gone)
            } else {
                refused("", if (isAnySaved) text else e.explanation ?: e.toProblem(text))
            }
        }
    }
    reload()
    return problem
}

/** Like [ThingsState.run], but tells what the server explains. */
internal fun ThingsState<*>.runExplained(
    id: String,
    failure: String = SAVE_FAILED,
    onDone: () -> Unit = {},
    action: suspend () -> Unit,
) = run(id, failure, onDone) { explained(action) }

internal suspend fun ThingsState<*>.explained(action: suspend () -> Unit) {
    try {
        action()
    } catch (e: AnyStreamClientException) {
        tell(e.explanation ?: throw e, isError = true)
    }
}

internal fun failed(text: String) = SettingActionResult(isSuccessful = false, text)

internal fun ThingsState<*>.switchRow(
    id: String,
    title: String,
    help: String?,
    isOn: Boolean,
    isEnabled: Boolean = true,
    onChange: suspend (Boolean) -> Unit,
) = ThingRow.Switch(
    id = id,
    title = title,
    help = help,
    isOn = isOn,
    isEnabled = isEnabled,
    isSaving = isBusy(id),
    error = findProblem(id),
    onChange = { value -> runExplained(id) { onChange(value) } },
)

internal fun ThingsState<*>.topicRow(
    id: String,
    title: String,
    text: String?,
    help: String? = null,
    isMono: Boolean = false,
    lockedBy: String? = null,
) = ThingRow.Topic(id, title, text, help, isMono, lockedBy, onOpen = { if (lockedBy == null) topic = id })

/**
 * The form of a topic, or on the web of the whole thing.
 *
 * @param isWhole whether closing it closes the thing as well.
 * @param isNew whether it is also saved without changes.
 */
@Composable
internal fun SettingFormPresenter.thingForm(
    props: ThingsProps,
    state: ThingsState<*>,
    id: String,
    title: String,
    fields: List<FormField>,
    values: Map<String, SettingValue>,
    help: String? = null,
    isWhole: Boolean = props.isOneForm,
    mainText: String = "Save",
    isNew: Boolean = false,
    onTest: (suspend (List<SettingChange>) -> SettingsAnswer<SettingActionResult>)? = null,
    onSaveAnyway: (suspend (List<SettingChange>) -> SettingRejection?)? = null,
    onSave: suspend (List<SettingChange>) -> SettingRejection?,
): SettingFormModel =
    model(
        SettingFormProps(
            id = "${props.openId}/$id",
            title = title,
            help = help,
            fields = fields,
            values = values,
            isNew = isNew,
            onSave = onSave,
            onTest = onTest,
            onClose = { if (isWhole) props.onClose() else state.topic = null },
            numbers = props.numbers,
            mainText = mainText,
            onSaveAnyway = onSaveAnyway,
            onLateProblem = state::tellProblem,
        ),
    )

/** For fields that depend on more than one value of another one, see [SettingField.shownIf]. */
internal fun SettingFormModel.without(ids: Collection<String>): SettingFormModel =
    if (ids.isEmpty()) {
        this
    } else {
        copy(rows = rows.filterNot { it.id in ids }, hasHiddenRows = hasHiddenRows || rows.any { it.id in ids })
    }

/** What is entered in a switch, choice or text, null when the form doesn't have it. */
internal fun SettingFormModel.present(id: String): String? =
    when (val control = rows.find { it.id == id }?.control) {
        is SettingControl.Switch -> control.isOn.toString()
        is SettingControl.Choice -> control.selected
        is SettingControl.Text -> control.text
        is SettingControl.FileName -> control.pattern
        else -> null
    }

/** With a question from the menu of the list, which is on a page without anything else. */
internal fun ThingsState<*>.toModel(
    props: ThingsProps,
    items: List<ThingItem>?,
    emptyTitle: String,
    emptyText: String,
    add: ThingAction?,
    actions: List<ThingAction> = emptyList(),
    fold: ThingFold? = null,
    banner: ThingBanner? = null,
    open: ThingPage? = null,
    steps: StepsModel? = null,
): ThingsModel {
    val asked = question.takeIf { props.openId == null && open == null }?.let {
        ThingPage(id = "question", title = it.title, text = null, icon = "", question = it)
    }
    return ThingsModel(
        items = items,
        hasFailed = hasFailed,
        emptyTitle = emptyTitle,
        emptyText = emptyText,
        add = add,
        actions = actions,
        fold = fold,
        banner = banner,
        open = open ?: asked,
        steps = steps,
        feedback = feedback,
        isForbidden = isForbidden,
        onRetry = this::reload,
    )
}

/** Leads back to the list when something else is open than what the server has. */
@Composable
internal fun ThingsState<*>.CloseWhenMissing(
    props: ThingsProps,
    isKnown: Boolean,
    gone: String,
) {
    // What was loaded by an earlier page can be older than the thing.
    val former = remember { content }
    val isMissing = props.openId != null && props.openId != NEW_THING && content != null && content !== former && !isKnown
    LaunchedEffect(isMissing) { if (isMissing) close(gone, isError = true) }
}

internal fun addAction(
    props: ThingsProps,
    title: String,
    isEnabled: Boolean = true,
    help: String? = null,
) = ThingAction("add", title, icon = "plus", help = help, isEnabled = isEnabled) { if (isEnabled) props.onOpen(NEW_THING) }

internal fun dangerGroup(vararg actions: ThingAction) = ThingGroup(title = null, help = null, rows = actions.map { ThingRow.Run(it) })

internal const val ACCESS_ALL_LIBRARIES = "all-libraries"
internal const val ACCESS_LIBRARIES = "libraries"
internal const val ACCESS_AGE = "age"
internal const val ACCESS_UNRATED = "unrated"
internal val ACCESS_FIELDS = listOf(ACCESS_ALL_LIBRARIES, ACCESS_LIBRARIES, ACCESS_AGE, ACCESS_UNRATED)

internal const val UNRATED_HELP = "Music, audiobooks and books have no ratings, so they're hidden unless you turn this on."

/** What somebody can see. The first two are about libraries, and the last one only makes sense with an age limit, see [withoutUnrated]. */
internal fun accessFields(
    libraries: List<Library>,
    access: ContentAccess,
): List<FormField> =
    listOf(
        switchField(ACCESS_ALL_LIBRARIES, "All libraries, including new ones"),
        FormField(
            SettingField(
                id = ACCESS_LIBRARIES,
                type = SettingFieldType.CHOICES,
                title = "Libraries",
                named = listOf(SettingOption("", "No libraries")),
                options = libraries.map { SettingOption(it.id.value, it.name) },
                shownIf = SettingCondition(ACCESS_ALL_LIBRARIES, "false"),
            ),
        ),
        choiceField(
            id = ACCESS_AGE,
            title = "Age limit",
            options = access.maxAgeOptions.map { (age, label) -> SettingOption(age?.toString().orEmpty(), label) },
        ),
        switchField(ACCESS_UNRATED, "Show unrated titles", UNRATED_HELP),
    )

internal fun ContentAccess.toValues(libraries: List<Library>): Map<String, SettingValue> =
    mapOf(
        ACCESS_ALL_LIBRARIES to valueOf(libraryIds == null),
        ACCESS_LIBRARIES to valueOf(libraries.filter { allowsLibrary(it.id) }.map { it.id.value }),
        ACCESS_AGE to valueOf(maxAge?.toString().orEmpty()),
        ACCESS_UNRATED to valueOf(allowsUnrated),
    )

/** Choosing each library isn't the same as all of them, which also includes those that are added later. */
internal fun FormValues.toAccess(saved: ContentAccess): ContentAccess {
    if (ACCESS_FIELDS.none { isChanged(it) }) return saved
    val age = text(ACCESS_AGE).toIntOrNull()
    return ContentAccess(
        libraryIds = when {
            !isAnyChanged(ACCESS_ALL_LIBRARIES, ACCESS_LIBRARIES) -> saved.libraryIds
            isOn(ACCESS_ALL_LIBRARIES) -> null
            else -> list(ACCESS_LIBRARIES).mapTo(mutableSetOf(), ::LibraryId)
        },
        maxAge = age,
        allowsUnrated = age != null && isOn(ACCESS_UNRATED),
    )
}

internal fun SettingFormModel.withoutUnrated(): SettingFormModel =
    if (present(ACCESS_AGE)?.isEmpty() == true) without(listOf(ACCESS_UNRATED)) else this

/** Like "Movies, Shows" or "All libraries". */
internal fun ContentAccess.librariesText(libraries: List<Library>): String {
    val ids = libraryIds ?: return "All libraries"
    return libraries.filter { it.id in ids }.joinToString { it.name }.ifEmpty { "No libraries" }
}

internal val ContentAccess.ageText: String get() = maxAgeOptions.first { it.first == maxAge }.second
