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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.AddProfileResult
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AddAccountBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.EXTRA_VIEWING_MINUTES
import anystream.models.api.FindingUsers
import anystream.models.api.HouseholdError
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestsResponse
import anystream.models.api.MANAGED_PROFILES_MAX
import anystream.models.api.PIN_LENGTH_MAX
import anystream.models.api.PIN_LENGTH_MIN
import anystream.models.api.PROFILE_NAME_LENGTH_MAX
import anystream.models.api.Profile
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import anystream.models.api.isValidPin
import anystream.presentation.household.thingId
import anystream.presentation.profile.ProfileDraft
import anystream.presentation.profile.REMOVE_ACCOUNT_TEXT
import anystream.presentation.profile.WEEKDAYS
import anystream.presentation.profile.fromOptions
import anystream.presentation.profile.label
import anystream.presentation.profile.maxMinutesOptions
import anystream.presentation.profile.message
import anystream.presentation.profile.mustHavePin
import anystream.presentation.profile.pinReason
import anystream.presentation.profile.saveProfile
import anystream.presentation.profile.untilOptions
import anystream.presentation.requests.attempt
import anystream.presentation.settings.pages.ColorField
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormLine
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.FormTable
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.drop

private const val GONE = "This profile no longer exists."

private const val NAME = "name"
private const val COLOR = "color"
private const val PIN = "pin"
private const val OWN_PIN = "own-pin"
private const val WHO = "who"
private const val WITHOUT_ACCOUNT = "profile"
private const val WITH_ACCOUNT = "account"
private const val ASK = "ask"
private const val USERNAME = "username"
private const val PASSWORD = "password"
private const val CODE = "code"

private const val WEEKDAY_GROUP = "weekdays"
private const val WEEKEND_GROUP = "weekend"
private const val ALSO_FOR = "also-for"
private val WORK_DAYS = 0..4
private val WEEKEND = 5..6

private const val WRONG_PIN = "Enter $PIN_LENGTH_MIN to $PIN_LENGTH_MAX digits"
private const val PIN_HELP = "Needed to switch to this profile."
private const val OWN_PIN_TEXT = "Others can't open your profile without it."
private const val ALWAYS_ALLOWED = "Music and audiobooks are always allowed."
private const val DELETE_PROFILE_TEXT = "This also deletes the profile's watch history and lists. It can't be undone."

private val PROFILE_PERMISSIONS = setOf<Permission>(Permission.ViewCollection)

/** As it is sent, like `#1d64c8`. */
private val AvatarColor.hex: String get() = "#" + rgb.toString(radix = 16).padStart(6, '0')

private val nameField = FormField(
    SettingField(NAME, SettingFieldType.TEXT, "Name"),
    isRequired = true,
    requiredText = "Enter a name.",
    maxLength = PROFILE_NAME_LENGTH_MAX,
)
private val colorField = ColorField(
    SettingField(
        id = COLOR,
        type = SettingFieldType.CHOICE,
        title = "Color",
        options = listOf(SettingOption("", "Default")) + AvatarColor.entries.map { SettingOption(it.hex, it.label) },
    ),
)

private fun pinField(
    id: String,
    title: String,
    help: String?,
    /** What is wrong without one, null when it isn't needed. */
    requiredText: String?,
) = FormField(
    SettingField(id, SettingFieldType.SECRET, title, help),
    kind = FieldKind.PIN,
    isRequired = requiredText != null,
    requiredText = requiredText.orEmpty(),
    maxLength = PIN_LENGTH_MAX,
) { value, _ -> if (value.isEmpty() || isValidPin(value)) null else WRONG_PIN }

/** The fields of the rule for one day, or for several with the same one. */
private class DayFields(
    val id: String,
    /** For the web, where all days are in one form. */
    title: String?,
    private val day: ViewingDay,
    /** Their rules can be copied to this day. */
    others: List<ViewingDay> = emptyList(),
) {
    private val days = listOf(day) + others
    private val max = "$id.max"
    private val from = "$id.from"
    private val until = "$id.until"

    val fields: List<FormField> = listOf(
        choiceField(
            id = max,
            title = titleOf(title, "Time per day"),
            options = days.flatMap { it.maxMinutesOptions }.distinct().sortedBy { it.first ?: -1 }.map { (minutes, label) ->
                SettingOption(minutes?.toString().orEmpty(), label)
            },
        ),
        choiceField(from, titleOf(title, "From"), days.flatMap { it.fromOptions }.toOptions()),
        FormField(
            SettingField(
                id = until,
                type = SettingFieldType.CHOICE,
                title = titleOf(title, "Until"),
                options = days.flatMap { it.copy(fromMinute = 0).untilOptions }.toOptions(),
            ),
        ) { value, all ->
            val start = all[from]?.firstOrNull()?.toIntOrNull() ?: 0
            if ((value.toIntOrNull() ?: 0) > start) null else "Choose a later time than the start."
        },
    )

    val line = FormLine(title.orEmpty(), listOf(max, from, until))

    val values: Map<String, SettingValue> = mapOf(
        max to valueOf(day.maxMinutes?.toString().orEmpty()),
        from to valueOf("${day.fromMinute}"),
        until to valueOf("${day.untilMinute}"),
    )

    fun read(values: FormValues): ViewingDay =
        if (values.isAnyChanged(max, from, until)) {
            ViewingDay(
                maxMinutes = values.text(max).toIntOrNull(),
                fromMinute = values.text(from).toIntOrNull() ?: day.fromMinute,
                untilMinute = values.text(until).toIntOrNull() ?: day.untilMinute,
            )
        } else {
            day
        }

    private fun List<Pair<Int, String>>.toOptions(): List<SettingOption> =
        distinct().sortedBy { it.first }.map { (minute, label) -> SettingOption("$minute", label) }

    private fun titleOf(
        day: String?,
        title: String,
    ) = if (day == null) title else "$day, ${title.replaceFirstChar(Char::lowercase)}"
}

/** Null for servers without them. */
private class FoundRequests(
    val response: JoinRequestsResponse?,
)

private class LoadedProfiles(
    val profiles: List<Profile>,
    val libraries: List<Library>,
    /** False with older servers. */
    val isSupported: Boolean,
    /** Null with older servers, and for those who can't use them. */
    val requests: JoinRequestsResponse?,
) {
    /** Null when the user can't ask others to join. */
    val finding: FindingUsers? get() = requests?.finding?.takeIf { it != FindingUsers.OFF }

    fun with(profile: Profile) =
        LoadedProfiles(profiles.map { if (it.user.id == profile.user.id) profile else it }, libraries, isSupported, requests)

    /** Null for users who can't manage the household. */
    fun findOwner(id: UserId?): Profile? = profiles.find { it.user.id == id && !it.user.isManaged && it.addedTo == null }
}

/** What the server asked for after the first try to add this account. */
private data class NeededForAccount(
    val username: String,
    val needsCode: Boolean = false,
    val needsPin: Boolean = false,
)

/** The people who share the devices of the user. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.PROFILE)
@SingleIn(AppScope::class)
@Inject
class ProfilesPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
    private val steps: StepsPresenter,
) : ThingsPresenter {
    /** What is shown of one profile. */
    private class OpenProfile(
        val profile: Profile,
        val loaded: LoadedProfiles,
        val ownId: UserId?,
        /** Null for others than managed ones, and until it is loaded. */
        val viewingTime: ViewingTime?,
        /** Of this device. */
        val timeZone: String,
        val showsEachDay: Boolean,
        val onEachDay: (Boolean) -> Unit,
        val onViewingTime: (ViewingTime) -> Unit,
    ) {
        val id: UserId get() = profile.user.id
        val isOwn: Boolean get() = id == ownId
        val name: String get() = profile.user.displayName
        val pinReason: String? get() = pinReason(profile, loaded.profiles.size)
        val limits: ContentAccess get() = profile.limits ?: ContentAccess.All

        /** Null when the user has a PIN. */
        val pinHint: String?
            get() = "Set a PIN for yourself. Otherwise, $name can switch to your profile and keep watching."
                .takeIf { loaded.findOwner(ownId)?.hasPin == false }

        /** With a time zone, as days depend on it. */
        val viewingLimits: ViewingLimits?
            get() = viewingTime?.limits?.run { copy(timeZone = timeZone ?: this@OpenProfile.timeZone) }
    }

    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) {
            val profiles = client.household.getProfiles()
            // The profiles don't need them.
            val requests = attempt { FoundRequests(client.household.getRequests()) }?.response
            LoadedProfiles(profiles.orEmpty(), client.library.getLibraries(), isSupported = profiles != null, requests)
        }
        LaunchedEffect(state) {
            client.household.changes
                .drop(1)
                .collect { state.reload() }
        }
        val viewingTimes = remember { mutableStateMapOf<UserId, ViewingTime>() }
        var showsEachDay by remember(props.openId) { mutableStateOf(false) }
        val loaded = state.content
        val ownId = client.user.authedUser()?.id
        val owner = loaded?.findOwner(ownId)
        val profile = loaded?.profiles?.find { it.user.id.value == props.openId && canOpen(it, owner, ownId) }
        val request = loaded?.requests?.received?.find { it.thingId == props.openId }
        var isChoosingPin by remember(props.openId) { mutableStateOf(false) }
        val isRequest = props.openId?.startsWith(REQUEST_PREFIX) == true
        state.CloseWhenMissing(props, isKnown = profile != null || request != null, if (isRequest) REQUEST_GONE else GONE)
        LaunchedEffect(profile?.user?.id, state.content) {
            if (profile?.user?.isManaged == true) loadViewingTime(profile.user.id, viewingTimes)
        }
        return state.toModel(
            props = props,
            items = loaded?.run {
                requests?.received.orEmpty().map { it.receivedItem() } +
                    profiles.map { state.item(loaded, it, owner, ownId) } +
                    requests?.sent.orEmpty().map { state.sentItem(client, it) }
            },
            emptyTitle = "No profiles",
            emptyText = if (loaded?.isSupported == false) {
                "Update the server to use profiles."
            } else {
                "Everyone who shares your devices can have their own history, lists and limits."
            },
            add = if (loaded == null || owner == null) {
                null
            } else {
                val isFull = loaded.profiles.size > MANAGED_PROFILES_MAX
                val help = "You can have up to $MANAGED_PROFILES_MAX profiles.".takeIf { isFull }
                addAction(props, "Add profile", isEnabled = !isFull, help = help)
            },
            open = if (request != null) {
                val own = loaded.profiles.find { it.user.id == ownId }
                state
                    .receivedPage(client, props, request, isPinNeeded = own == null || own.hasPin || own.mustHavePin) {
                        if (own?.hasPin == false && own.mustHavePin) isChoosingPin = true else state.join(request)
                    }.takeIf { !isChoosingPin }
            } else if (loaded == null || profile == null) {
                null
            } else {
                val open = OpenProfile(
                    profile = profile,
                    loaded = loaded,
                    ownId = ownId,
                    viewingTime = viewingTimes[profile.user.id],
                    timeZone = props.timeZone,
                    showsEachDay = showsEachDay,
                    onEachDay = { showsEachDay = it },
                    onViewingTime = { viewingTimes[profile.user.id] = it },
                )
                val form = produceForm(props, state, open)
                state.page(props, open, form)
            },
            steps = when {
                loaded == null -> null
                props.openId == NEW_THING -> produceSteps(props, state, loaded, owner)
                request != null && isChoosingPin -> producePinStep(props, state, request) { isChoosingPin = false }
                else -> null
            },
        )
    }

    private fun ThingsState<LoadedProfiles>.join(request: JoinRequest) =
        run("join") {
            val error = client.household.join(request.id)
            if (error == null) close(request.joinedText) else tellProblem(request.explain(error))
        }

    /** Nobody who can manage the server can join without one. */
    @Composable
    private fun producePinStep(
        props: ThingsProps,
        state: ThingsState<LoadedProfiles>,
        request: JoinRequest,
        onClose: () -> Unit,
    ): StepsModel {
        val help = "Others in the household need it to switch to your profile."
        return steps.model(
            StepsProps(
                id = "join-${request.id}",
                title = "Join ${request.user.displayName}'s household",
                steps = {
                    val field = pinField(PIN, "New PIN", null, WRONG_PIN)
                    listOf(FormStep(PIN, "Choose a PIN", help, fields = listOf(field)))
                },
                finish = "Join",
                onFinish = { changes ->
                    val pin = changes.find { it.id == PIN }?.value
                    val error = client.household.join(request.id, pin)
                    if (error == null) {
                        state.close(request.joinedText)
                        StepsResult.Done()
                    } else {
                        StepsResult.Failed(StepProblem(request.explain(error)))
                    }
                },
                onClose = onClose,
                isOneForm = props.isOneForm,
                onLateProblem = state::tellProblem,
                numbers = props.numbers,
            ),
        )
    }

    private suspend fun loadViewingTime(
        id: UserId,
        viewingTimes: MutableMap<UserId, ViewingTime>,
    ) {
        try {
            viewingTimes[id] = client.household.getViewingTime(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The rest of the page doesn't need it.
        }
    }

    /** Accounts that were added only change themselves. */
    private fun canOpen(
        profile: Profile,
        owner: Profile?,
        ownId: UserId?,
    ): Boolean = owner != null || (profile.addedTo != null && profile.user.id == ownId)

    private fun ThingsState<LoadedProfiles>.item(
        loaded: LoadedProfiles,
        profile: Profile,
        owner: Profile?,
        ownId: UserId?,
    ): ThingItem {
        val canOpen = canOpen(profile, owner, ownId)
        val details = listOfNotNull(
            "In use".takeIf { profile.user.id == ownId },
            "Needs a PIN".takeIf { profile.hasPin },
            "Own account".takeIf { profile.addedTo != null },
            profile.access?.label(PROFILE_PERMISSIONS, loaded.libraries),
        )
        return ThingItem(
            id = profile.user.id.value,
            title = profile.user.displayName,
            text = details.joinToString(" · ").ifEmpty { null },
            icon = "person",
            person = profile.user,
            actions = listOfNotNull(remove(profile, isOwn = profile.user.id == ownId).takeIf { canOpen }),
            canOpen = canOpen,
        )
    }

    /** Null for the user who manages the household. */
    private fun ThingsState<LoadedProfiles>.remove(
        profile: Profile,
        isOwn: Boolean,
    ): ThingAction? {
        val name = profile.user.displayName
        return when {
            profile.user.isManaged -> ThingAction("delete", "Delete profile", icon = "trash", isDangerous = true) {
                ask("Delete $name?", DELETE_PROFILE_TEXT, "Delete") {
                    client.household.deleteProfile(profile.user.id)
                    close("$name deleted")
                }
            }

            profile.addedTo == null -> null

            else -> ThingAction(
                id = "remove",
                title = if (isOwn) "Leave this household" else "Remove from this household",
                icon = "box-arrow-right",
                isDangerous = true,
            ) {
                ask(
                    if (isOwn) "Leave ${profile.addedTo}'s household?" else "Remove $name?",
                    REMOVE_ACCOUNT_TEXT,
                    if (isOwn) "Leave" else "Remove",
                ) {
                    client.household.removeAccount(profile.user.id)
                    close(if (isOwn) "You left the household" else "$name removed")
                }
            }
        }
    }

    private fun ThingsState<LoadedProfiles>.page(
        props: ThingsProps,
        open: OpenProfile,
        form: SettingFormModel?,
    ): ThingPage {
        val profile = open.profile
        val remove = remove(profile, open.isOwn)
        val identity = ThingGroup(
            title = null,
            help = null,
            rows = listOf(
                topicRow(NAME, "Name and color", open.name),
                topicRow(PIN, "PIN", if (profile.hasPin) "Set" else "None", PIN_HELP),
            ),
        )
        val groups = when {
            profile.user.isManaged -> {
                listOfNotNull(identity, accessGroup(open), viewingGroup(open))
            }

            open.isOwn -> {
                listOf(identity)
            }

            else -> {
                val note = "${open.name} has their own account, so only they can change it."
                listOf(ThingGroup(null, null, listOf(ThingRow.Info(null, note))))
            }
        }
        val more = if (props.isOneForm) {
            extraTime(open) + listOfNotNull(open.viewingLimits?.let { otherTimeZone(open, it) })
        } else {
            emptyList()
        }
        return ThingPage(
            id = open.id.value,
            title = open.name,
            text = open.viewingTime?.label.takeIf { props.isOneForm },
            icon = "person",
            person = profile.user,
            groups = if (props.isOneForm && form != null) emptyList() else groups + listOfNotNull(remove?.let { dangerGroup(it) }),
            form = form,
            question = question,
            actions = more + listOfNotNull(remove),
        )
    }

    private fun ThingsState<LoadedProfiles>.accessGroup(open: OpenProfile) =
        ThingGroup(
            title = "What the profile can see",
            help = "Never more than you do.",
            rows = listOfNotNull(
                topicRow(ACCESS_LIBRARIES, "Libraries", open.limits.librariesText(open.loaded.libraries)),
                topicRow(ACCESS_AGE, "Age limit", open.limits.ageText),
                switchRow(ACCESS_UNRATED, "Show unrated titles", UNRATED_HELP, open.limits.allowsUnrated) { isOn ->
                    val draft = ProfileDraft(open.profile).copy(limits = open.limits.copy(allowsUnrated = isOn))
                    client.household.saveProfile(open.profile, draft)
                }.takeIf { open.limits.maxAge != null },
            ),
        )

    // Viewing time

    private val List<ViewingDay>.areSameInGroups: Boolean
        get() = slice(WORK_DAYS).distinct().size == 1 && slice(WEEKEND).distinct().size == 1

    private fun ThingsState<LoadedProfiles>.viewingGroup(open: OpenProfile): ThingGroup? {
        val viewingTime = open.viewingTime ?: return null
        val limits = open.viewingLimits ?: return null
        val days = limits.days
        val isEachDay = open.showsEachDay || !days.areSameInGroups
        val rules = if (isEachDay) {
            WEEKDAYS.mapIndexed { index, name -> topicRow(dayId(index), name, days[index].label) }
        } else {
            listOf(
                topicRow(WEEKDAY_GROUP, "Monday to Friday", days[WORK_DAYS.first].label),
                topicRow(WEEKEND_GROUP, "Saturday and Sunday", days[WEEKEND.first].label),
            )
        }
        val split = if (isEachDay) {
            ThingAction("group-days", "Same on weekdays and on weekends", isBusy = isBusy("group-days")) {
                open.onEachDay(false)
                if (!days.areSameInGroups) {
                    val grouped = days.mapIndexed { index, _ -> days[if (index in WORK_DAYS) WORK_DAYS.first else WEEKEND.first] }
                    runExplained("group-days") { open.save(limits.copy(days = grouped)) }
                }
            }
        } else {
            ThingAction("split-days", "Different for each day") { open.onEachDay(true) }
        }
        return ThingGroup(
            title = "Viewing time",
            help = ALWAYS_ALLOWED,
            rows = listOf<ThingRow>(ThingRow.Info("Today", viewingTime.label)) +
                extraTime(open).map { ThingRow.Run(it, findProblem(it.id)?.let(::failed)) } +
                rules + ThingRow.Run(split) + listOfNotNull(
                    open.pinHint?.let { ThingRow.Info(null, it) },
                    otherTimeZone(open, limits)?.let { ThingRow.Run(it) },
                ),
        )
    }

    /** Null when the limits are for the time zone of this device. */
    private fun ThingsState<LoadedProfiles>.otherTimeZone(
        open: OpenProfile,
        limits: ViewingLimits,
    ): ThingAction? {
        val zone = open.timeZone
        if (limits.timeZone == zone) return null
        val help = "The days and hours are for ${limits.timeZone}. This device is in $zone."
        return ThingAction("time-zone", "Use the time zone of this device", help = help, isBusy = isBusy("time-zone")) {
            runExplained("time-zone") { open.save(limits.copy(timeZone = zone)) }
        }
    }

    /** Only when the time of today is limited. */
    private fun ThingsState<LoadedProfiles>.extraTime(open: OpenProfile): List<ThingAction> {
        if (open.viewingTime?.minutesLeft == null) return emptyList()
        return EXTRA_VIEWING_MINUTES.map { minutes ->
            val id = "extra-$minutes"
            ThingAction(id, "$minutes more minutes", icon = "plus", isBusy = isBusy(id)) {
                runExplained(id) { open.onViewingTime(client.household.addViewingTime(open.id, minutes)) }
            }
        }
    }

    private suspend fun OpenProfile.save(limits: ViewingLimits) = onViewingTime(client.household.setViewingLimits(id, limits))

    private fun dayId(index: Int) = "day-$index"

    // Forms

    @Composable
    private fun produceForm(
        props: ThingsProps,
        state: ThingsState<LoadedProfiles>,
        open: OpenProfile,
    ): SettingFormModel? {
        val profile = open.profile
        if (profile.addedTo != null && !open.isOwn) return null
        val topic = (if (props.isOneForm) "all" else state.topic) ?: return null
        val days = open.viewingLimits?.days
        val fields: List<FormField>
        val values = mutableMapOf(
            NAME to valueOf(open.name),
            COLOR to valueOf(
                profile.user.avatarColor
                    ?.hex
                    .orEmpty(),
            ),
            PIN to secretValue(profile.hasPin),
        )
        val title: String
        var rules: List<Pair<List<Int>, DayFields>> = emptyList()
        val access = accessFields(open.loaded.libraries, open.limits)
        values += open.limits.toValues(open.loaded.libraries)
        when {
            topic == "all" -> {
                title = open.name
                if (profile.user.isManaged && days != null) {
                    rules = days.mapIndexed { index, day -> listOf(index) to DayFields(dayId(index), WEEKDAYS[index], day, others = days) }
                }
                val limits = if (profile.user.isManaged) access.sortedBy { ORDER.indexOf(it.field.id) } else emptyList()
                fields = listOf(nameField, colorField) + limits + open.pinField(isAlone = false) + rules.flatMap { it.second.fields }
            }

            topic == NAME -> {
                title = "Name and color"
                fields = listOf(nameField, colorField)
            }

            topic == PIN -> {
                title = "PIN"
                fields = listOf(open.pinField(isAlone = true))
            }

            topic == ACCESS_LIBRARIES -> {
                title = "Libraries"
                fields = access.take(1)
            }

            topic == ACCESS_AGE -> {
                title = "Age limit"
                fields = access.drop(1)
            }

            days == null -> {
                return null
            }

            topic == WEEKDAY_GROUP || topic == WEEKEND_GROUP -> {
                val indices = if (topic == WEEKDAY_GROUP) WORK_DAYS else WEEKEND
                title = if (topic == WEEKDAY_GROUP) "Monday to Friday" else "Saturday and Sunday"
                rules = listOf(indices.toList() to DayFields(topic, null, days[indices.first]))
                fields = rules.single().second.fields
            }

            else -> {
                val index = WEEKDAYS.indices.find { dayId(it) == topic } ?: return null
                title = WEEKDAYS[index]
                rules = listOf(listOf(index) to DayFields(topic, null, days[index]))
                val others = WEEKDAYS.indices.filter { it != index }
                values[ALSO_FOR] = valueOf(others.filter { days[it] == days[index] }.map(::dayId))
                fields = rules.single().second.fields + FormField(
                    SettingField(
                        id = ALSO_FOR,
                        type = SettingFieldType.CHOICES,
                        title = "Also for",
                        named = listOf(SettingOption("", "No other day")),
                        options = others.map { SettingOption(dayId(it), WEEKDAYS[it]) },
                    ),
                )
            }
        }
        rules.forEach { values += it.second.values }
        val form = forms.thingForm(props, state, topic, title, fields, values) { changes ->
            state.save(open, FormValues(fields, values, changes), rules)
        }
        return form.withoutUnrated().copy(
            sections = if (topic == "all" &&
                rules.isNotEmpty()
            ) {
                listOf(open.week(rules.map { it.second }))
            } else {
                emptyList()
            },
        )
    }

    private fun OpenProfile.week(days: List<DayFields>) =
        FormSection(
            title = "Viewing time",
            ids = days.flatMap { it.line.ids },
            help = listOfNotNull(ALWAYS_ALLOWED, pinHint).joinToString(" "),
            table = FormTable(listOf("Time per day", "From", "Until"), days.map { it.line }, "Copy to all days"),
        )

    private fun OpenProfile.pinField(isAlone: Boolean): FormField =
        pinField(
            id = PIN,
            title = if (profile.hasPin) "New PIN" else "PIN",
            help = listOfNotNull(PIN_HELP, pinReason.takeIf { profile.hasPin }).joinToString(" "),
            requiredText = if (profile.hasPin) pinReason else WRONG_PIN.takeIf { isAlone },
        )

    private suspend fun ThingsState<LoadedProfiles>.save(
        open: OpenProfile,
        values: FormValues,
        rules: List<Pair<List<Int>, DayFields>>,
    ): SettingRejection? {
        val profile = content?.profiles?.find { it.user.id == open.id } ?: return refused("", GONE)
        val present = ProfileDraft(profile)
        val draft = ProfileDraft(
            name = values.text(NAME).trim(),
            // One that only newer versions know stays as long as nobody chooses another one.
            avatarColor = if (values.isChanged(COLOR)) AvatarColor.entries.find { it.hex == values.text(COLOR) } else present.avatarColor,
            limits = if (profile.user.isManaged) values.toAccess(open.loaded.libraries, present.limits) else present.limits,
        ).let { if (values.isChanged(NAME)) it else it.copy(name = present.name) }
        val limits = open.viewingLimits
        val days = limits?.days?.toMutableList()
        rules.forEach { (indices, fields) ->
            val chosen = values.list(ALSO_FOR)
            val rule = fields.read(values)
            (indices + WEEKDAYS.indices.filter { dayId(it) in chosen }).forEach { days?.set(it, rule) }
        }
        return saveParts(
            GONE,
            listOfNotNull(
                SavePart("The profile wasn't saved.") {
                    client.household.saveProfile(profile, draft).also { refusal ->
                        if (refusal == null) update { it.with(profile.with(draft)) }
                    }
                }.takeIf { draft != present },
                SavePart("The viewing time wasn't saved.") {
                    if (limits != null && days != null) open.save(limits.copy(days = days))
                    null
                }.takeIf { days != null && days != limits.days },
                SavePart("The PIN wasn't saved.", PIN) {
                    client.household.setPin(open.id, values.text(PIN).ifEmpty { null })
                    null
                }.takeIf { values.isChanged(PIN) },
            ),
        )
    }

    // A new one

    @Composable
    private fun produceSteps(
        props: ThingsProps,
        state: ThingsState<LoadedProfiles>,
        loaded: LoadedProfiles,
        owner: Profile?,
    ): StepsModel {
        var needed by remember { mutableStateOf<NeededForAccount?>(null) }
        var found by remember { mutableStateOf<FoundUsers?>(null) }
        val finding = loaded.finding
        val access = accessFields(loaded.libraries, ContentAccess.All)
        val who = choiceField(
            id = WHO,
            title = "Who is it for?",
            options = listOfNotNull(
                SettingOption(WITHOUT_ACCOUNT, "Someone without an account"),
                SettingOption(ASK, "Someone with an account").takeIf { finding != null },
                SettingOption(WITH_ACCOUNT, if (finding == null) "Someone with an account" else "Someone who signs in here"),
            ),
            examples = mapOf(
                WITHOUT_ACCOUNT to "It has no password. You choose what it can see.",
                ASK to "You ask them to join, and they answer in the app.",
                WITH_ACCOUNT to if (finding == null) {
                    "It keeps its own password and history. It can only watch on your devices."
                } else {
                    "They enter their password on this device instead."
                },
            ),
        )
        val ownPin = FormStep(
            id = OWN_PIN,
            title = "Set a PIN for yourself",
            help = OWN_PIN_TEXT,
            fields = listOf(pinField(OWN_PIN, "Your PIN", OWN_PIN_TEXT.takeIf { props.isOneForm }, WRONG_PIN)),
        ).takeIf { owner?.hasPin == false && owner.mustHavePin }
        val account = accountFields(needed)
        val values = ContentAccess.All.toValues(loaded.libraries) + mapOf(
            WHO to valueOf(WITHOUT_ACCOUNT),
            NAME to valueOf(""),
            COLOR to valueOf(""),
            USERNAME to valueOf(""),
            CODE to valueOf(""),
            FIND to valueOf(""),
            PERSON to valueOf(
                found
                    ?.users
                    ?.singleOrNull()
                    ?.id
                    ?.value
                    .orEmpty(),
            ),
        )
        return steps.model(
            StepsProps(
                id = "profile",
                title = "Add profile",
                steps = { present ->
                    val first = FormStep(WHO, "Who is it for?", fields = listOf(who))
                    if (present.text(WHO) == ASK && finding != null) {
                        // Those who were found are for the name that was entered then.
                        val known = found?.takeIf { it.query == present.text(FIND).trim() }
                        val search: suspend (List<SettingChange>) -> StepProblem? = { changes ->
                            val query = changes.query
                            if (found?.query == query) null else client.findUsers(query) { found = it }
                        }
                        val find = findStep(finding, onNext = search.takeUnless { props.isOneForm })
                        listOfNotNull(first, ownPin, find, personStep(known).takeIf { !props.isOneForm || known != null })
                    } else if (present.text(WHO) == WITH_ACCOUNT) {
                        // The answers were for the account that was entered before.
                        val isSame = present.text(USERNAME).trim() == needed?.username
                        val fields = account.filter { isSame || it.field.id !in listOf(CODE, PIN) }
                        val signIn = FormStep(
                            id = "sign-in",
                            title = "Sign in once to agree",
                            help = "The other person signs in here with their own account.",
                            fields = fields,
                        )
                        listOfNotNull(first, ownPin, signIn)
                    } else {
                        val shown = access.filter { it.field.id != ACCESS_UNRATED || present.text(ACCESS_AGE).isNotEmpty() }
                        listOfNotNull(
                            first,
                            FormStep(NAME, "Name and color", fields = listOf(nameField, colorField)),
                            ownPin,
                            FormStep("access", "What can it see?", help = "Never more than you do.", fields = shown),
                        )
                    }
                },
                values = values,
                finish = "Add profile",
                onFinish = { changes ->
                    val fields = listOf(who, nameField, colorField) + access + account + personField(found?.users.orEmpty())
                    val entered = FormValues(fields, values, changes)
                    val result = when (entered.text(WHO)) {
                        WITH_ACCOUNT -> addAccount(entered, needed) { needed = it }
                        ASK -> ask(changes, entered, found) { found = it }
                        else -> addProfile(entered, loaded.libraries)
                    }
                    if (result is StepsResult.Done) state.reload()
                    result
                },
                onClose = props.onClose,
                isOneForm = props.isOneForm,
                onLateProblem = state::tellProblem,
                numbers = props.numbers,
            ),
        )
    }

    /** Finds the person first when there is a single form for everything. */
    private suspend fun ask(
        changes: List<SettingChange>,
        entered: FormValues,
        found: FoundUsers?,
        onFound: (FoundUsers) -> Unit,
    ): StepsResult {
        val query = changes.query
        if (found?.query != query) {
            val problem = client.findUsers(query, onFound)
            return if (problem == null) StepsResult.Continue else StepsResult.Failed(problem)
        }
        val user = found.users.find { it.id.value == entered.text(PERSON) }
            ?: return StepsResult.Refused(refused(PERSON, "Choose a person."))
        return client.askToJoin(user, entered.text(OWN_PIN).ifEmpty { null })
    }

    private fun accountFields(needed: NeededForAccount?): List<FormField> =
        listOfNotNull(
            FormField(
                SettingField(USERNAME, SettingFieldType.TEXT, "Username"),
                kind = FieldKind.USERNAME,
                isRequired = true,
                requiredText = "Enter a username.",
            ),
            FormField(
                SettingField(PASSWORD, SettingFieldType.SECRET, "Password"),
                isRequired = true,
                requiredText = "Enter the password.",
            ),
            FormField(
                SettingField(CODE, SettingFieldType.TEXT, "Code", "From the authenticator app, or a recovery code."),
                isRequired = true,
                requiredText = "Enter the code.",
            ).takeIf { needed?.needsCode == true },
            pinField(PIN, "New PIN for this account", "Others in the household need it to switch to this account.", WRONG_PIN)
                .takeIf { needed?.needsPin == true },
        )

    private suspend fun addProfile(
        entered: FormValues,
        libraries: List<Library>,
    ): StepsResult {
        val draft = ProfileDraft(
            name = entered.text(NAME).trim(),
            avatarColor = AvatarColor.entries.find { it.hex == entered.text(COLOR) },
            limits = entered.toAccess(libraries, ContentAccess.All),
        )
        val refusal = client.household.saveProfile(profile = null, draft, entered.text(OWN_PIN).ifEmpty { null })
        return if (refusal == null) StepsResult.Done() else StepsResult.Failed(StepProblem(refusal))
    }

    private suspend fun addAccount(
        entered: FormValues,
        needed: NeededForAccount?,
        onNeed: (NeededForAccount) -> Unit,
    ): StepsResult {
        val username = entered.text(USERNAME).trim()
        val result = client.household.addAccount(
            AddAccountBody(
                username = username,
                password = entered.text(PASSWORD),
                code = entered.text(CODE).trim().ifEmpty { null },
                pin = entered.text(PIN).ifEmpty { null },
                ownerPin = entered.text(OWN_PIN).ifEmpty { null },
            ),
        )
        val error = (result as? AddProfileResult.Refused)?.error ?: return StepsResult.Done()
        val known = needed?.takeIf { it.username == username } ?: NeededForAccount(username)
        return when {
            error.reason == HouseholdError.Reason.PIN_REQUIRED -> {
                onNeed(known.copy(needsPin = true))
                StepsResult.Failed(StepProblem("Choose a PIN for this account, which has none yet."))
            }

            error.login?.codeError == CreateSessionResponse.CodeError.REQUIRED -> {
                onNeed(known.copy(needsCode = true))
                StepsResult.Failed(StepProblem("Enter the code from the authenticator app, or a recovery code."))
            }

            error.reason == HouseholdError.Reason.LOGIN_REFUSED -> {
                StepsResult.Refused(refused(PASSWORD, error.message))
            }

            else -> {
                StepsResult.Failed(StepProblem(error.message))
            }
        }
    }
}

private val List<SettingChange>.query: String get() = find { it.id == FIND }?.value.orEmpty().trim()

private const val REQUEST_PREFIX = "request-"

private val JoinRequest.joinedText: String get() = "You joined ${user.displayName}'s household"

/** On the web, where the libraries are the longest. */
private val ORDER = listOf(ACCESS_AGE, ACCESS_UNRATED, ACCESS_LIBRARIES)

private fun Profile.with(draft: ProfileDraft) =
    Profile(
        user = UserPublic(user.id, user.username, draft.name, draft.avatarColor, user.isManaged),
        hasPin = hasPin,
        access = access,
        limits = if (user.isManaged) draft.limits else limits,
        addedTo = addedTo,
        pinVersion = pinVersion,
        needsPin = needsPin,
    )
