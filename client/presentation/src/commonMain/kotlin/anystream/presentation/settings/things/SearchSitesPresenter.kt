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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.client.api.SettingsAnswer
import anystream.models.DownloadProtocol
import anystream.models.KNOWN_LANGUAGES
import anystream.models.ReleaseProviderId
import anystream.models.api.ReleaseProviderBody
import anystream.models.api.ReleaseProviderCheck
import anystream.models.api.ReleaseProviderInfo
import anystream.models.api.ReleaseProviderSettings
import anystream.models.api.SeedingGoalSettings
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingRejection
import anystream.models.api.SettingUnit
import anystream.models.api.SettingValue
import anystream.models.api.formatSettingNumber
import anystream.models.languageName
import anystream.presentation.server.siteCategoriesText
import anystream.presentation.server.text
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.parseUrl
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Clock

private const val GONE = "This site is no longer supported by your server."

private const val ON = "on"
private const val ADDRESS = "address"
private const val OTHER_ADDRESS = "other-address"
private const val KEY = "key"
private const val PRIORITY = "priority"
private const val SEEDERS = "seeders"
private const val SEEDING = "seeding"
private const val SEASONS = "seasons"
private const val LANGUAGES = "languages"
private const val SEARCHES = "searches"
private const val DOWNLOADS = "downloads"

private const val CONNECTION = "connection"
private const val CHOICE = "choice"
private const val LIMITS = "limits"
private const val TEST = "test"

/** The value of [ADDRESS] for one that isn't known. */
private const val OTHER = "other"
private const val OWN = "own"
private const val EITHER = "either"
private const val BOTH = "both"
private const val NONE = "0"

private const val LOST_KEY = "The saved API key can't be read anymore. Enter it again."
private const val KEY_AGAIN = "Enter it again for this address"
private const val LANGUAGES_HELP = "The languages of releases from this site that are only marked as MULTI."
private const val PRIORITY_HELP = "Between equally good releases, the site with the higher priority is used."

private const val MINUTES_PER_DAY = 24 * 60
private const val LANGUAGES_MAX = 20
private val WEB_ADDRESS = Regex("https?://[^/?#\\s]\\S*", RegexOption.IGNORE_CASE)

/** The server compares numbers, the lowest comes first. */
private enum class SitePriority(
    val number: Int,
    val label: String,
) {
    HIGH(10, "High"),
    NORMAL(25, "Normal"),
    LOW(50, "Low"),
    ;

    companion object {
        fun of(number: Int): SitePriority = entries.minBy { abs(it.number - number) }
    }
}

private val String.host: String get() = parseUrl(this)?.host?.removePrefix("www.") ?: this

private val String.origin: String? get() = parseUrl(trim())?.let { "${it.protocol.name}://${it.host.lowercase()}:${it.port}" }

private val ReleaseProviderInfo.address: String get() = settings.address ?: addresses.firstOrNull().orEmpty()

private val ReleaseProviderInfo.hasTorrents: Boolean get() = protocol != DownloadProtocol.USENET

private val onField = switchField(ON, "On")

private fun connectionFields(info: ReleaseProviderInfo): List<FormField> {
    val key = FormField(
        SettingField(KEY, SettingFieldType.SECRET, "API key", "You find it in your ${info.name} account."),
    ) { value, all ->
        val isOn = all[ON]?.firstOrNull() == "true"
        "Enter the API key.".takeIf { isOn && value.isEmpty() && (!info.hasKey || info.isKeyUnreadable) }
    }
    return listOfNotNull(
        key.takeIf { info.needsKey },
        choiceField(
            id = ADDRESS,
            title = "Address",
            options = info.addresses.map { SettingOption(it, it.host) } + SettingOption(OTHER, "Other address"),
        ),
        FormField(
            SettingField(
                id = OTHER_ADDRESS,
                type = SettingFieldType.TEXT,
                title = "Other address",
                help = "Such as a mirror of the site.",
                shownIf = SettingCondition(ADDRESS, OTHER),
            ),
            kind = FieldKind.URL,
            isRequired = true,
            requiredText = "Enter an address.",
        ) { value, _ -> if (WEB_ADDRESS.matches(value)) null else "Enter an address that starts with http:// or https://" },
    )
}

private val priorityField = choiceField(
    id = PRIORITY,
    title = "Priority",
    help = PRIORITY_HELP,
    options = SitePriority.entries.map { SettingOption(it.name, it.label) },
)
private val seedersField = FormField(
    SettingField(
        id = SEEDERS,
        type = SettingFieldType.NUMBER,
        title = "Minimum seeders",
        min = "1",
        max = "1000",
        isWhole = true,
        named = listOf(SettingOption(NONE, "None")),
        presets = listOf("1", "2", "5", "10"),
    ),
)

private fun choiceFields(info: ReleaseProviderInfo) = listOfNotNull(priorityField, seedersField.takeIf { info.hasTorrents })

/** @param id of the choice, which the others belong to. */
private class GoalFields(
    val id: String,
    title: String,
    standard: String,
    help: String? = null,
) {
    val ratio = "$id.ratio"
    val days = "$id.days"
    val stop = "$id.stop"
    private val isOwn = SettingCondition(id, OWN)
    val all: List<FormField> = listOf(
        choiceField(id, title, options = listOf(SettingOption("", standard), SettingOption(OWN, "Own goal")), help = help),
        FormField(
            SettingField(
                id = ratio,
                type = SettingFieldType.NUMBER,
                title = "Ratio",
                min = "0.1",
                max = "100",
                named = listOf(SettingOption(NONE, "Any")),
                presets = listOf("0.5", "1", "1.5", "2", "3"),
                shownIf = isOwn,
            ),
        ) { value, all ->
            "Enter a ratio or a time.".takeIf {
                all[id]?.firstOrNull() == OWN && value == NONE && all[days]?.firstOrNull() == NONE
            }
        },
        FormField(
            SettingField(
                id = days,
                type = SettingFieldType.NUMBER,
                title = "Time",
                min = "0.5",
                max = "365",
                unit = SettingUnit.DAYS.name,
                named = listOf(SettingOption(NONE, "Any")),
                presets = listOf("1", "3", "7", "14", "30"),
                shownIf = isOwn,
            ),
        ),
        choiceField(
            id = stop,
            title = "Stop seeding when",
            options = listOf(SettingOption(EITHER, "One of them is reached"), SettingOption(BOTH, "Both are reached")),
            shownIf = isOwn,
        ),
    )

    fun toValues(goal: SeedingGoalSettings?): Map<String, SettingValue> =
        mapOf(
            id to valueOf(if (goal == null) "" else OWN),
            ratio to valueOf(formatSettingNumber(goal?.ratio ?: 0.0)),
            days to valueOf(formatSettingNumber((goal?.minutes ?: 0) / MINUTES_PER_DAY.toDouble())),
            stop to valueOf(if (goal?.needsBoth == true) BOTH else EITHER),
        )

    /** What wasn't changed stays as exact as it was. */
    fun read(
        entered: FormValues,
        saved: SeedingGoalSettings?,
    ): SeedingGoalSettings? =
        when {
            !entered.isAnyChanged(id, ratio, days, stop) -> {
                saved
            }

            entered.text(id) != OWN -> {
                null
            }

            else -> {
                SeedingGoalSettings(
                    ratio = if (entered.isChanged(ratio)) entered.number(ratio)?.takeIf { it > 0 } else saved?.ratio,
                    minutes = if (entered.isChanged(days)) {
                        entered.number(days)?.takeIf { it > 0 }?.let { (it * MINUTES_PER_DAY).roundToInt() }
                    } else {
                        saved?.minutes
                    },
                    needsBoth = entered.text(stop) == BOTH,
                )
            }
        }
}

private val seedingGoal = GoalFields(SEEDING, "Seeding goal", "As set for the download client")
private val seasonGoal = GoalFields(SEASONS, "Seeding goal for whole seasons", "Same as above")

private val languagesField = FormField(
    SettingField(
        id = LANGUAGES,
        type = SettingFieldType.CHOICES,
        title = "Languages of MULTI releases",
        help = LANGUAGES_HELP,
        named = listOf(SettingOption("", "Not set")),
        options = KNOWN_LANGUAGES.map { (code, name) -> SettingOption(code, name) },
    ),
) { _, all -> "Choose up to $LANGUAGES_MAX languages.".takeIf { all[LANGUAGES].orEmpty().size > LANGUAGES_MAX } }

private fun limitField(
    id: String,
    title: String,
) = FormField(
    SettingField(
        id = id,
        type = SettingFieldType.NUMBER,
        title = title,
        min = "1",
        max = "100000",
        isWhole = true,
        named = listOf(SettingOption(NONE, "No limit")),
        presets = listOf("10", "50", "100", "500"),
    ),
)

private val limitFields = listOf(limitField(SEARCHES, "Searches in 24 hours"), limitField(DOWNLOADS, "Downloads in 24 hours"))

/** The sites that the server knows and searches for releases. None can be added or deleted. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.SEARCH_SITE)
@SingleIn(AppScope::class)
@Inject
class SearchSitesPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { client.releaseProviders.getAll() }
        val checks = remember(props.openId) { mutableStateMapOf<ReleaseProviderId, ReleaseProviderCheck>() }
        val info = state.content?.find { it.id.value == props.openId }
        state.CloseWhenMissing(props, isKnown = info != null, GONE)
        return state.toModel(
            props = props,
            items = state.content?.map { state.item(it) },
            emptyTitle = "No sites",
            emptyText = "Your server doesn't know any sites to search.",
            add = null,
            open = info?.let { state.page(props, it, checks, form(props, state, it)) },
        )
    }

    private fun ThingsState<List<ReleaseProviderInfo>>.item(info: ReleaseProviderInfo): ThingItem {
        val isOn = info.settings.isEnabled
        val problem = info.problemText.takeIf { isOn }
        val canTurnOn = !info.needsKey || (info.hasKey && !info.isKeyUnreadable)
        return ThingItem(
            id = info.id.value,
            title = info.name,
            text = problem ?: listOfNotNull(info.contentText, "Off".takeUnless { isOn }).joinToString(" · "),
            state = when {
                !isOn -> ThingState.OFF
                info.isKeyUnreadable || info.status.needsAttention -> ThingState.WARNING
                else -> ThingState.NORMAL
            },
            icon = ThingKind.SEARCH_SITE.path,
            actions = listOfNotNull(
                test(info).takeIf { canTurnOn },
                ThingAction("turn", if (isOn) "Turn off" else "Turn on", icon = "power", isBusy = isBusy("$ON.${info.id}")) {
                    runExplained("$ON.${info.id}") { save(info, info.settings.with(isEnabled = !isOn)) }
                }.takeIf { isOn || canTurnOn },
            ),
            words = info.addresses + info.address,
        )
    }

    private fun ThingsState<List<ReleaseProviderInfo>>.page(
        props: ThingsProps,
        info: ReleaseProviderInfo,
        checks: MutableMap<ReleaseProviderId, ReleaseProviderCheck>,
        form: SettingFormModel?,
    ): ThingPage {
        val test = test(info, checks)
        val result = checks[info.id]?.toResult(info) ?: findProblem(TEST)?.let(::failed)
        return ThingPage(
            id = info.id.value,
            title = info.name,
            text = info.contentText,
            icon = ThingKind.SEARCH_SITE.path,
            warning = LOST_KEY.takeIf { info.isKeyUnreadable } ?: info.problemText.takeIf { info.settings.isEnabled },
            groups = if (props.isOneForm) emptyList() else groups(info, test, result),
            advanced = if (props.isOneForm) emptyList() else advanced(info),
            form = form,
            question = question,
            // The form of the web has its own test.
            actions = if (props.isOneForm) emptyList() else listOf(test),
        )
    }

    private fun ThingsState<List<ReleaseProviderInfo>>.groups(
        info: ReleaseProviderInfo,
        test: ThingAction,
        result: SettingActionResult?,
    ): List<ThingGroup> {
        val settings = info.settings
        val priority = listOfNotNull(
            "${SitePriority.of(settings.priority).label} priority",
            seedersText(settings.minimumSeeders).takeIf { info.hasTorrents },
        ).joinToString()
        return listOf(
            ThingGroup(
                title = null,
                help = null,
                rows = listOf(
                    switchRow(ON, "On", null, settings.isEnabled) { save(info, settings.with(isEnabled = it)) },
                    topicRow(CONNECTION, "Connection", info.address, isMono = true),
                    ThingRow.Run(test, result),
                ),
            ),
            ThingGroup(
                title = null,
                help = null,
                rows = listOfNotNull(
                    topicRow(CHOICE, "Choice of releases", priority),
                    topicRow(SEEDING, "Seeding", settings.seedingGoal.text).takeIf { info.hasTorrents },
                ),
            ),
        )
    }

    private fun ThingsState<List<ReleaseProviderInfo>>.advanced(info: ReleaseProviderInfo): List<ThingGroup> {
        val settings = info.settings
        val limits = listOfNotNull(
            settings.searchLimit?.let { "$it searches" },
            settings.downloadLimit?.let { "$it downloads" },
        ).joinToString()
        return listOf(
            ThingGroup(
                title = null,
                help = null,
                rows = listOf(
                    topicRow(
                        LANGUAGES,
                        languagesField.field.title,
                        settings.multiLanguages.joinToString { languageName(it) }.ifEmpty { "Not set" },
                    ),
                    topicRow(LIMITS, "Limits in 24 hours", limits.ifEmpty { "No limit" }),
                ),
            ),
        )
    }

    private suspend fun ThingsState<List<ReleaseProviderInfo>>.save(
        info: ReleaseProviderInfo,
        settings: ReleaseProviderSettings,
        key: String? = null,
    ) {
        val saved = client.releaseProviders.update(info.id, ReleaseProviderBody(settings, key))
        update { sites -> sites.map { if (it.id == saved.id) saved else it } }
    }

    /** @param checks keeps the answer for the open page, without it the list tells it. */
    private fun ThingsState<List<ReleaseProviderInfo>>.test(
        info: ReleaseProviderInfo,
        checks: MutableMap<ReleaseProviderId, ReleaseProviderCheck>? = null,
    ): ThingAction {
        val id = if (checks == null) "$TEST.${info.id}" else TEST
        return ThingAction(TEST, "Test connection", icon = "activity", isBusy = isBusy(id)) {
            checks?.remove(info.id)
            runExplained(id) {
                val check = client.releaseProviders.check(info.id, ReleaseProviderBody(info.settings))
                if (checks != null) checks[info.id] = check else check.toResult(info).run { tell(text, isError = !isSuccessful) }
            }
        }
    }

    @Composable
    private fun form(
        props: ThingsProps,
        state: ThingsState<List<ReleaseProviderInfo>>,
        info: ReleaseProviderInfo,
    ): SettingFormModel? {
        val topic = (if (props.isOneForm) "all" else state.topic) ?: return null
        val connection = remember(info.id, info.addresses, info.needsKey, info.hasKey, info.isKeyUnreadable) { connectionFields(info) }
        val seeding = if (info.hasTorrents) seedingGoal.all + seasonGoal.all else emptyList()
        val (title, help, fields) = when (topic) {
            "all" -> Triple(info.name, null, listOf(onField) + connection + choiceFields(info) + seeding + languagesField + limitFields)
            CONNECTION -> Triple("Connection", null, connection)
            CHOICE -> Triple("Choice of releases", null, choiceFields(info))
            SEEDING -> Triple("Seeding", null, seeding)
            LANGUAGES -> Triple(languagesField.field.title, null, listOf(languagesField))
            LIMITS -> Triple("Limits", null, limitFields)
            else -> return null
        }
        val values = info.toValues()

        suspend fun save(
            changes: List<SettingChange>,
            isTested: Boolean,
        ): SettingRejection? {
            val entered = FormValues(fields, values, changes)
            return state.saveForm(GONE, changes.changedField) {
                val body = entered.toBody(info) ?: return@saveForm refused(KEY, KEY_AGAIN)
                // A wrong key would only be noticed at the next search.
                if (isTested && !body.key.isNullOrEmpty()) {
                    val check = client.releaseProviders.check(info.id, body)
                    if (!check.isWorking) return@saveForm refused(KEY, "${check.problem.text}.")
                }
                state.save(info, body.settings, body.key)
                null
            }
        }
        val isConnection = topic == "all" || topic == CONNECTION
        return forms
            .thingForm(
                props = props,
                state = state,
                id = topic,
                title = title,
                fields = fields,
                values = values,
                help = help,
                onTest = if (isConnection) ({ changes -> test(info, FormValues(fields, values, changes)) }) else null,
                onSaveAnyway = if (isConnection && info.needsKey) ({ changes -> save(changes, isTested = false) }) else null,
            ) { changes -> save(changes, isTested = true) }
            .copy(sections = if (topic == "all") sections() else emptyList())
    }

    private fun sections() =
        listOf(
            FormSection("Choice of releases", listOf(PRIORITY, SEEDERS)),
            FormSection("Seeding", (seedingGoal.all + seasonGoal.all).map { it.field.id }),
            FormSection("Advanced", listOf(LANGUAGES, SEARCHES, DOWNLOADS), isAdvanced = true),
        )

    private suspend fun test(
        info: ReleaseProviderInfo,
        entered: FormValues,
    ): SettingsAnswer<SettingActionResult> {
        val body = entered.toBody(info) ?: return SettingsAnswer.Refused(refused(KEY, KEY_AGAIN))
        return try {
            SettingsAnswer.Done(client.releaseProviders.check(info.id, body).toResult(info))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SettingsAnswer.Refused(refused("", e.explanation ?: throw e))
        }
    }
}

/** Like "Torrents · Movies, shows". */
private val ReleaseProviderInfo.contentText: String
    get() = listOfNotNull(
        when (protocol) {
            DownloadProtocol.TORRENT -> "Torrents"
            DownloadProtocol.USENET -> "Usenet"
            null -> null
        },
        siteCategoriesText(categories),
    ).joinToString(" · ")

private val ReleaseProviderInfo.problemText: String?
    get() {
        if (isKeyUnreadable) return LOST_KEY
        val success = status.succeededAt
        val failure = status.failedAt
        // Without a problem it's an old failure, or a new one that only newer clients know.
        if (status.problem == null && (failure == null || (success != null && success >= failure))) return null
        val pause = status.pausedUntil?.takeIf { it > Clock.System.now() }?.let { "Paused until ${it.toDayAndTime()}" }
        return listOfNotNull(status.problem.text, pause).joinToString(" · ")
    }

private fun seedersText(minimum: Int): String =
    when (minimum) {
        0 -> "no minimum of seeders"
        1 -> "at least 1 seeder"
        else -> "at least $minimum seeders"
    }

private val SeedingGoalSettings?.text: String
    get() {
        val goals = listOfNotNull(
            this?.ratio?.let { "a ratio of ${formatSettingNumber(it)}" },
            this?.minutes?.let { formatSettingNumber(it / MINUTES_PER_DAY.toDouble()) }?.let { if (it == "1") "1 day" else "$it days" },
        )
        if (this == null || goals.isEmpty()) return "As set for the download client"
        return "Until " + goals.joinToString(if (needsBoth) " and " else " or ")
    }

private fun ReleaseProviderCheck.toResult(info: ReleaseProviderInfo): SettingActionResult =
    when {
        !isWorking -> failed("${problem.text}.")
        resultCount == 0 -> SettingActionResult(isSuccessful = true, "${info.name} answers, but the test search found nothing.")
        else -> SettingActionResult(isSuccessful = true, "${info.name} works.")
    }

private fun ReleaseProviderInfo.toValues(): Map<String, SettingValue> {
    val isKnownAddress = settings.address == null || settings.address in addresses
    return mapOf(
        ON to valueOf(settings.isEnabled),
        KEY to secretValue(hasKey && !isKeyUnreadable),
        ADDRESS to valueOf(if (isKnownAddress) address else OTHER),
        OTHER_ADDRESS to valueOf(if (isKnownAddress) "" else address),
        PRIORITY to valueOf(SitePriority.of(settings.priority).name),
        SEEDERS to valueOf("${settings.minimumSeeders}"),
        LANGUAGES to valueOf(settings.multiLanguages),
        SEARCHES to valueOf("${settings.searchLimit ?: 0}"),
        DOWNLOADS to valueOf("${settings.downloadLimit ?: 0}"),
    ) + seedingGoal.toValues(settings.seedingGoal) + seasonGoal.toValues(settings.packSeedingGoal)
}

/** Null when the key has to be entered again, as the saved one is only for its address. */
private fun FormValues.toBody(info: ReleaseProviderInfo): ReleaseProviderBody? {
    val saved = info.settings
    val address = when {
        !isAnyChanged(ADDRESS, OTHER_ADDRESS) -> saved.address
        text(ADDRESS) == OTHER -> text(OTHER_ADDRESS).trim()
        else -> text(ADDRESS)
    }
    val isOtherAddress = (address ?: info.addresses.firstOrNull().orEmpty()).origin != info.address.origin
    val key = text(KEY).trim()
    if (info.needsKey && info.hasKey && isOtherAddress && !isChanged(KEY)) return null

    fun limit(
        id: String,
        saved: Int?,
    ) = if (isChanged(id)) number(id)?.roundToInt()?.takeIf { it > 0 } else saved
    val settings = saved.with(
        isEnabled = if (isChanged(ON)) isOn(ON) else saved.isEnabled,
        address = address,
        priority = if (isChanged(PRIORITY)) SitePriority.valueOf(text(PRIORITY)).number else saved.priority,
        minimumSeeders = if (isChanged(SEEDERS)) number(SEEDERS)?.roundToInt() ?: saved.minimumSeeders else saved.minimumSeeders,
        seedingGoal = seedingGoal.read(this, saved.seedingGoal),
        packSeedingGoal = seasonGoal.read(this, saved.packSeedingGoal),
        multiLanguages = if (isChanged(LANGUAGES)) list(LANGUAGES) else saved.multiLanguages,
        searchLimit = limit(SEARCHES, saved.searchLimit),
        downloadLimit = limit(DOWNLOADS, saved.downloadLimit),
    )
    return ReleaseProviderBody(settings, key.takeIf { isChanged(KEY) })
}

internal fun ReleaseProviderSettings.with(
    isEnabled: Boolean = this.isEnabled,
    address: String? = this.address,
    priority: Int = this.priority,
    minimumSeeders: Int = this.minimumSeeders,
    seedingGoal: SeedingGoalSettings? = this.seedingGoal,
    packSeedingGoal: SeedingGoalSettings? = this.packSeedingGoal,
    multiLanguages: List<String> = this.multiLanguages,
    searchLimit: Int? = this.searchLimit,
    downloadLimit: Int? = this.downloadLimit,
) = ReleaseProviderSettings(
    isEnabled = isEnabled,
    address = address,
    priority = priority,
    minimumSeeders = minimumSeeders,
    seedingGoal = seedingGoal,
    packSeedingGoal = packSeedingGoal,
    multiLanguages = multiLanguages,
    searchLimit = searchLimit,
    downloadLimit = downloadLimit,
)
