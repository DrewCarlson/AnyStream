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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.SettingsAnswer
import anystream.models.DownloadProtocol
import anystream.models.KNOWN_LANGUAGES
import anystream.models.ProviderProblem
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
import anystream.models.api.SiteCredential
import anystream.models.api.formatSettingNumber
import anystream.models.languageName
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private const val GONE = "This site no longer exists."
private const val UNSUPPORTED = "Your server doesn't support this site anymore. It can only be removed."
private const val OLDER_SERVER = "Update your server to add sites."

private const val ON = "on"
private const val PRIORITY = "priority"
private const val SEEDERS = "seeders"
private const val SEEDING = "seeding"
private const val SEASONS = "seasons"
private const val LANGUAGES = "languages"
private const val SEARCHES = "searches"
private const val DOWNLOADS = "downloads"
private const val THANKS = "thanks"
private const val THANKS_COMMENT = "thanks-comment"

private const val CONNECTION = "connection"
private const val CHOICE = "choice"
private const val LIMITS = "limits"
private const val TEST = "test"

private const val OWN = "own"
private const val EITHER = "either"
private const val BOTH = "both"
private const val NONE = "0"

private const val LOST_KEY = "The saved API key can't be read anymore. Enter it again."
private const val LOST_SIGN_IN = "What you sign in with can't be read anymore. Enter it again."
private const val NEW_CODE = "If your account asks for a two-factor code, enter a new one"
private const val NO_THANKS = "Only searched, as thanks are off"
private const val NO_THANKS_WARNING = "Nothing is downloaded from this site until you allow thanks."
private const val REMOVE_TEXT = "Its settings and what you sign in with are deleted. Downloads and the files in your libraries stay."
private const val REMOVE_BUSY_TEXT = "Removing it. This can take up to 90 seconds while the site is being searched."
private const val KEY_AGAIN = "Enter it again for this address"
private const val OPTIONAL_AGAIN = "Enter it again for this address, or remove it"
private const val LANGUAGES_HELP = "The languages of releases from this site that are only marked as MULTI."
private const val PRIORITY_HELP = "Between equally good releases, the site with the higher priority is used."

private const val SECONDS_PER_MINUTE = 60
private const val MINUTES_PER_HOUR = 60
private const val MINUTES_PER_DAY = 24 * MINUTES_PER_HOUR
private const val LANGUAGES_MAX = 20
private const val THANKS_LENGTH_MAX = 500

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

private val ReleaseProviderInfo.address: String get() = settings.address ?: addresses.firstOrNull().orEmpty()

private val ReleaseProviderInfo.hasTorrents: Boolean get() = protocol != DownloadProtocol.USENET

/** The one of the site itself. Older servers don't send it, then only the host tells it from a name that a person gave the account. */
private val ReleaseProviderInfo.ownName: String
    get() = siteName ?: if (settings.name == null) name else address.host.ifEmpty { name }

private val onField = switchField(ON, "On")

/** What an account can sign in with, and what of it is saved. */
private class SiteSignIns(
    info: ReleaseProviderInfo,
) {
    private val all: List<List<SiteCredential>> = when {
        info.route != null -> {
            info.route
                ?.knownSignIns
                .orEmpty()
                .ifEmpty { listOf(emptyList()) }
        }

        info.needsKey -> {
            listOf(listOf(SiteCredential.API_KEY))
        }

        else -> {
            listOf(emptyList())
        }
    }
    private val optional = info.route
        ?.optionalFields
        .orEmpty()
        .toCredentials()

    /** With an old two-factor code, which is of no use anymore. */
    val stored: List<SiteCredential> =
        info.savedFields
            .toCredentials()
            .union(listOfNotNull(SiteCredential.API_KEY.takeIf { info.hasKey }))
            .toList()
    val saved: List<SiteCredential> = if (info.isKeyUnreadable) emptyList() else stored - SiteCredential.PIN

    /** The one that has everything it needs, null without one. */
    private val complete: Int? = all.indices
        .filter { saved.containsAll(all[it] - SiteCredential.PIN) }
        .maxByOrNull { all[it].size }
    val present: Int = complete ?: 0
    val isComplete: Boolean = complete != null

    /** All that a form can ask for. */
    val credentials: List<SiteCredential> = (all.flatten() + optional).map { it.name }.toCredentials()
    val texts: List<String> = all.map(::signInText)

    fun find(index: String?): Int = index?.toIntOrNull()?.takeIf { it in all.indices } ?: present

    fun needed(index: Int): List<SiteCredential> = all[index]

    /** With those that aren't necessary. */
    fun shown(index: Int): List<SiteCredential> = (all[index] + optional).distinct()

    fun isOptional(credential: SiteCredential): Boolean = all.none { credential in it }

    /** What the account signs in with at the moment. The code isn't the one that the site refuses later. */
    val used: List<SiteCredential> = (needed(present) + optional.filter { it in saved }).distinct() - SiteCredential.PIN

    /** What the entered values sign in with. */
    fun findUsed(entered: FormValues): List<SiteCredential> {
        val index = find(entered.text(SITE_SIGN_IN))
        return shown(index).filter { credential ->
            val isEmpty = if (entered.isChanged(credential.id)) entered.text(credential.id).isBlank() else credential !in saved
            credential in needed(index) || !isEmpty
        }
    }
}

private fun Map<String, List<String>>.first(id: String): String? = get(id)?.firstOrNull()

/** The present answer in all fields. */
private fun Map<String, List<String>>.toAddress(): String =
    first(SITE_ADDRESS)?.takeUnless { it == SITE_OTHER } ?: first(SITE_OTHER_ADDRESS).orEmpty()

private fun connectionFields(info: ReleaseProviderInfo): List<FormField> {
    val signIns = SiteSignIns(info)
    val choice = choiceField(
        id = SITE_SIGN_IN,
        title = "Sign in with",
        options = signIns.texts.mapIndexed { index, text -> SettingOption("$index", text) },
    )

    fun find(all: Map<String, List<String>>): Int = signIns.find(all.first(SITE_SIGN_IN))
    val credentials = signIns.credentials.map { credential ->
        credentialField(
            credential = credential,
            site = info.ownName,
            isOptional = signIns.isOptional(credential),
            isShown = { all -> credential in signIns.shown(find(all)) },
        ) { all ->
            // The switch isn't in every form.
            val isOn = (all.first(ON) ?: info.settings.isEnabled.toString()) == "true"
            val isKnown = credential == SiteCredential.PIN && credential in signIns.stored
            isOn && !isKnown && credential in signIns.needed(find(all))
        }
    }
    val userAgent = userAgentField { all -> SiteCredential.COOKIES in signIns.shown(find(all)) }
    val notEncrypted = notEncryptedField { all ->
        val index = find(all)
        // A saved one has no values here.
        val isUsed = signIns.needed(index).isNotEmpty() || signIns.shown(index).any { all[it.id]?.all(String::isBlank) != true }
        isUsed && !all.toAddress().isEncrypted
    }
    return listOfNotNull(choice.takeIf { signIns.texts.size > 1 }) +
        credentials +
        listOfNotNull(userAgent.takeIf { SiteCredential.COOKIES in signIns.credentials }) +
        addressFields(info.addresses) +
        listOfNotNull(notEncrypted.takeIf { signIns.credentials.isNotEmpty() })
}

private fun thanksFields(info: ReleaseProviderInfo): List<FormField> {
    val site = info.ownName
    val comment = FormField(
        SettingField(
            id = THANKS_COMMENT,
            type = SettingFieldType.TEXT,
            title = "Comment",
            help = "$site shows it to everyone, with the name of your account.",
            example = "Thank you!",
            shownIf = SettingCondition(THANKS, "true"),
        ),
        isRequired = true,
        requiredText = "Enter a comment.",
        maxLength = THANKS_LENGTH_MAX,
    )
    return listOfNotNull(
        switchField(
            THANKS,
            "Post thanks before a download",
            "$site only gives out a file after your account has thanked for it, which others can see. Until you allow it, the site is " +
                "searched but nothing is downloaded from it.",
        ),
        comment.takeIf { info.route?.needsThanksComment == true },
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
    val time = "$id.time"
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
                all[id]?.firstOrNull() == OWN && value == NONE && all[time]?.firstOrNull() == NONE
            }
        },
        FormField(
            SettingField(
                id = time,
                type = SettingFieldType.DURATION,
                title = "Time",
                min = "${1.hours.inWholeSeconds}",
                max = "${365.days.inWholeSeconds}",
                units = listOf(SettingUnit.HOURS.name, SettingUnit.DAYS.name),
                named = listOf(SettingOption(NONE, "Any")),
                presets = listOf(1, 3, 7, 14, 30).map { "${it.days.inWholeSeconds}" },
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
            time to valueOf("${(goal?.minutes ?: 0).minutes.inWholeSeconds}"),
            stop to valueOf(if (goal?.needsBoth == true) BOTH else EITHER),
        )

    /** What wasn't changed stays as exact as it was. */
    fun read(
        entered: FormValues,
        saved: SeedingGoalSettings?,
    ): SeedingGoalSettings? =
        when {
            !entered.isAnyChanged(id, ratio, time, stop) -> {
                saved
            }

            entered.text(id) != OWN -> {
                null
            }

            else -> {
                SeedingGoalSettings(
                    ratio = if (entered.isChanged(ratio)) entered.number(ratio)?.takeIf { it > 0 } else saved?.ratio,
                    minutes = if (entered.isChanged(time)) {
                        entered.number(time)?.takeIf { it > 0 }?.let { (it / SECONDS_PER_MINUTE).roundToInt() }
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

/** The sites that were added to be searched for releases. Older servers have all that they know, and none can be added or removed. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.SEARCH_SITE)
@SingleIn(AppScope::class)
@Inject
class SearchSitesPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
    private val sites: AddSitePresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { client.releaseProviders.getAll() }
        val checks = remember(props.openId) { mutableStateMapOf<ReleaseProviderId, ReleaseProviderCheck>() }
        val info = state.content?.find { it.id.value == props.openId }
        state.CloseWhenMissing(props, isKnown = info != null, GONE)
        val catalog = remember { SiteCatalogState() }
        val isOlderServer = state.content?.isOfOlderServer
        val isAdding = props.openId == NEW_THING
        LaunchedEffect(isAdding, isOlderServer) {
            if (isAdding && isOlderServer == true) state.close(OLDER_SERVER, isError = true)
        }
        return state
            .toModel(
                props = props,
                items = state.content?.map { state.item(it) },
                emptyTitle = "No sites yet",
                emptyText = "Add the sites that your server searches for movies and shows.",
                add = if (isOlderServer == false) addAction(props, "Add a site") else null,
                open = info?.let { state.page(props, it, checks, form(props, state, it)) },
            ).copy(addSite = if (isAdding && isOlderServer == false) addSite(props, state, catalog) else null)
    }

    @Composable
    private fun addSite(
        props: ThingsProps,
        state: ThingsState<List<ReleaseProviderInfo>>,
        catalog: SiteCatalogState,
    ): AddSiteModel =
        sites.model(
            AddSiteProps(
                catalog = catalog,
                added = state.content.orEmpty(),
                onAdded = { added ->
                    state.update { sites -> sites.filter { it.id != added.id } + added }
                    // Another site can be open by then.
                    val next = " Allow thanks in its settings to download from it.".takeIf { added.lacksThanks }.orEmpty()
                    state.tell("${added.name} was added.$next")
                    state.reload()
                },
                onClose = props.onClose,
                onLateProblem = state::tellProblem,
                numbers = props.numbers,
            ),
        )

    private fun ThingsState<List<ReleaseProviderInfo>>.item(info: ReleaseProviderInfo): ThingItem {
        val isOn = info.settings.isEnabled
        val problem = info.problemText.takeIf { isOn }
        val canTurnOn = SiteSignIns(info).isComplete
        if (info.isGone) {
            return ThingItem(
                id = info.id.value,
                title = info.name,
                text = UNSUPPORTED,
                state = ThingState.WARNING,
                icon = ThingKind.SEARCH_SITE.path,
                actions = listOf(remove(info)),
            )
        }
        // The host tells which site it is when it has a name of its own.
        val details = listOfNotNull(
            info.address.host.takeIf { info.settings.name != null && it.isNotEmpty() },
            info.contentText,
            NO_THANKS.takeIf { isOn && info.lacksThanks },
            "Off".takeUnless { isOn },
        )
        return ThingItem(
            id = info.id.value,
            title = info.name,
            text = problem ?: details.joinToString(" · "),
            state = when {
                !isOn -> ThingState.OFF
                info.isKeyUnreadable || info.route?.problem != null || info.status.needsAttention -> ThingState.WARNING
                else -> ThingState.NORMAL
            },
            icon = ThingKind.SEARCH_SITE.path,
            actions = listOfNotNull(
                test(info).takeIf { canTurnOn },
                ThingAction("turn", if (isOn) "Turn off" else "Turn on", icon = "power", isBusy = isBusy("$ON.${info.id}")) {
                    runExplained("$ON.${info.id}") { save(info, info.settings.with(isEnabled = !isOn)) }
                }.takeIf { isOn || canTurnOn },
                remove(info).takeUnless { info.isOfOlderServer },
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
        if (info.isGone) {
            return ThingPage(
                id = info.id.value,
                title = info.name,
                text = null,
                icon = ThingKind.SEARCH_SITE.path,
                warning = UNSUPPORTED,
                groups = if (props.isOneForm) emptyList() else listOf(dangerGroup(remove(info))),
                question = question,
                actions = listOf(remove(info)),
            )
        }
        val remove = remove(info).takeUnless { info.isOfOlderServer }
        val test = test(info, checks)
        val result = checks[info.id]?.toResult(info) ?: findProblem(TEST)?.let(::failed)
        return ThingPage(
            id = info.id.value,
            title = info.name,
            text = info.contentText,
            icon = ThingKind.SEARCH_SITE.path,
            warning = when {
                info.isKeyUnreadable -> info.lostText
                info.settings.isEnabled -> info.problemText ?: NO_THANKS_WARNING.takeIf { info.lacksThanks }
                else -> null
            },
            groups = if (props.isOneForm) emptyList() else groups(info, test, result) + listOfNotNull(remove?.let { dangerGroup(it) }),
            advanced = if (props.isOneForm) emptyList() else advanced(info),
            form = form,
            question = question,
            // The form of the web has its own test.
            actions = listOfNotNull(test.takeUnless { props.isOneForm }, remove),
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
                rows = listOfNotNull(
                    switchRow(ON, "On", null, settings.isEnabled) { save(info, settings.with(isEnabled = it)) },
                    topicRow(CONNECTION, "Connection", info.address, isMono = true),
                    topicRow(SITE_NAME, "Name", settings.name ?: "Not set").takeUnless { info.isOfOlderServer },
                    ThingRow.Run(test, result),
                ),
            ),
            ThingGroup(
                title = null,
                help = null,
                rows = listOfNotNull(
                    topicRow(CHOICE, "Choice of releases", priority),
                    topicRow(SEEDING, "Seeding", settings.seedingGoal.text).takeIf { info.hasTorrents },
                    topicRow(THANKS, "Thanks", if (settings.allowsThanks) "On" else "Off").takeIf { info.needsThanks },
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
    ) = save(info, ReleaseProviderBody(settings))

    private suspend fun ThingsState<List<ReleaseProviderInfo>>.save(
        info: ReleaseProviderInfo,
        body: ReleaseProviderBody,
    ) {
        val saved = client.releaseProviders.update(info.id, body)
        update { sites -> sites.map { if (it.id == saved.id) saved else it } }
    }

    private fun ThingsState<List<ReleaseProviderInfo>>.remove(info: ReleaseProviderInfo) =
        ThingAction("remove", "Remove site", icon = "trash", isDangerous = true) {
            ask("Remove ${info.name}?", REMOVE_TEXT, "Remove", busyText = REMOVE_BUSY_TEXT) {
                client.releaseProviders.remove(info.id)
                update { sites -> sites.filter { it.id != info.id } }
                close("${info.name} was removed", startedAt = info.id.value)
            }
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
                if (checks !=
                    null
                ) {
                    checks[info.id] = check
                } else {
                    check.toResult(info).run { tell(if (isSuccessful) text else "${info.name}: $text", isError = !isSuccessful) }
                }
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
        if (info.isGone) return null
        val connection = remember(info) { connectionFields(info) }
        val seeding = if (info.hasTorrents) seedingGoal.all + seasonGoal.all else emptyList()
        val name = listOf(siteNameField(info.name.takeIf { info.settings.name == null })).takeUnless { info.isOfOlderServer }.orEmpty()
        val thanks = if (info.needsThanks) thanksFields(info) else emptyList()
        val (title, help, fields) = when (topic) {
            "all" -> {
                val first = listOf(onField) + connection + name + thanks
                Triple(info.name, null, first + choiceFields(info) + seeding + languagesField + limitFields)
            }

            CONNECTION -> {
                Triple("Connection", null, connection)
            }

            SITE_NAME -> {
                Triple("Name", null, name)
            }

            THANKS -> {
                Triple("Thanks", null, thanks)
            }

            CHOICE -> {
                Triple("Choice of releases", null, choiceFields(info))
            }

            SEEDING -> {
                Triple("Seeding", null, seeding)
            }

            LANGUAGES -> {
                Triple(languagesField.field.title, null, listOf(languagesField))
            }

            LIMITS -> {
                Triple("Limits", null, limitFields)
            }

            else -> {
                return null
            }
        }
        val values = info.toValues()
        val warnings = remember(info.id, topic) { SiteWarnings() }

        suspend fun save(changes: List<SettingChange>): SettingRejection? {
            val entered = FormValues(fields, values, changes)
            return state.saveForm(GONE, changes.changedField) {
                entered.findMissing(info)?.let { return@saveForm it }
                val body = entered.toBody(info)
                findObjection(info, entered, body, warnings)?.let { return@saveForm it }
                state.save(info, body)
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
                onTest = if (isConnection) ({ changes -> state.test(info, FormValues(fields, values, changes), warnings) }) else null,
                onSaveAnyway = if (warnings.isAny) {
                    (
                        { changes ->
                            warnings.accept()
                            save(changes)
                        }
                    )
                } else {
                    null
                },
            ) { changes ->
                warnings.forgetAccepted()
                save(changes)
            }.copy(sections = if (topic == "all") sections() else emptyList())
    }

    /** What a person should know before it's saved. */
    private suspend fun findObjection(
        info: ReleaseProviderInfo,
        entered: FormValues,
        body: ReleaseProviderBody,
        warnings: SiteWarnings,
    ): SettingRejection? {
        warnings.warned = null
        val signIns = SiteSignIns(info)
        val changed = signIns.shown(signIns.find(entered.text(SITE_SIGN_IN))).filter {
            entered.text(it.id).isNotBlank() &&
                entered.isChanged(it.id)
        }
        val address = body.settings.address ?: info.addresses.firstOrNull().orEmpty()
        val hasSignIn = signIns.needed(signIns.find(entered.text(SITE_SIGN_IN))).isNotEmpty()
        val isNew = changed.isNotEmpty() || (hasSignIn && address != info.address)
        if (isNew && !address.isEncrypted && warnings.accepted == null) {
            warnings.warned = SiteWarning.NOT_ENCRYPTED
            return refused(
                if (entered.text(SITE_ADDRESS) == SITE_OTHER ||
                    info.addresses.isEmpty()
                ) {
                    SITE_OTHER_ADDRESS
                } else {
                    SITE_ADDRESS
                },
                NOT_ENCRYPTED_TEXT,
            )
        }
        // A wrong key would only be noticed at the next search.
        val first = changed.firstOrNull() ?: return null
        if (warnings.accepted == SiteWarning.TEST_FAILED || warnings.isTested(body)) return null
        val check = client.releaseProviders.check(info.id, body)
        warnings.keep(body, check)
        if (check.isWorking) return null
        warnings.warned = SiteWarning.TEST_FAILED
        return refused(first.id, "${check.problem.siteText(signIns.findUsed(entered))}.")
    }

    private fun sections() =
        listOf(
            FormSection("Choice of releases", listOf(PRIORITY, SEEDERS)),
            FormSection("Seeding", (seedingGoal.all + seasonGoal.all).map { it.field.id }),
            FormSection("Advanced", listOf(LANGUAGES, SEARCHES, DOWNLOADS), isAdvanced = true),
        )

    private suspend fun ThingsState<List<ReleaseProviderInfo>>.test(
        info: ReleaseProviderInfo,
        entered: FormValues,
        warnings: SiteWarnings,
    ): SettingsAnswer<SettingActionResult> {
        entered.findMissing(info)?.let { return SettingsAnswer.Refused(it) }
        val body = entered.toBody(info)
        return try {
            val check = client.releaseProviders.check(info.id, body)
            warnings.keep(body, check)
            SettingsAnswer.Done(check.toResult(info.name, SiteSignIns(info).findUsed(entered)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (leaveWhenGone(e, startedAt = info.id.value)) return SettingsAnswer.Refused(refused("", GONE))
            SettingsAnswer.Refused(refused("", e.explanation ?: throw e))
        }
    }
}

/** What the person was told in one form, and what was tried there. */
@Stable
private class SiteWarnings {
    /** The one of the last try. */
    var warned: SiteWarning? by mutableStateOf(null)

    /** What the person wants anyway. */
    var accepted: SiteWarning? = null
        private set

    /** Of the last test that worked, so that it isn't repeated. A two-factor code is only valid once. */
    private var tested: List<Any?>? = null

    /** Whether there is something to agree to. */
    val isAny: Boolean get() = warned != null

    fun accept() {
        accepted = warned ?: accepted
    }

    fun forgetAccepted() {
        accepted = null
    }

    fun isTested(body: ReleaseProviderBody): Boolean = tested == body.tried

    fun keep(
        body: ReleaseProviderBody,
        check: ReleaseProviderCheck,
    ) {
        tested = if (check.isWorking) body.tried else null
    }

    /** Nothing else matters for a test. */
    private val ReleaseProviderBody.tried: List<Any?> get() = listOf(settings.address, settings.userAgent, credentials, key)
}

private val ReleaseProviderInfo.contentText: String? get() = siteContentText(protocol, categories)

private val ReleaseProviderInfo.isOfOlderServer: Boolean get() = route == null && siteId == null && !isGone

/** They always have some sites, so without any it's a newer one. */
private val List<ReleaseProviderInfo>.isOfOlderServer: Boolean get() = isNotEmpty() && all { it.isOfOlderServer }

private val ReleaseProviderInfo.needsThanks: Boolean get() = route?.needsThanks == true

private val ReleaseProviderInfo.lacksThanks: Boolean get() = needsThanks && !settings.allowsThanks

private val ReleaseProviderInfo.lostText: String get() = if (SiteSignIns(this).credentials ==
    listOf(SiteCredential.API_KEY)
) {
    LOST_KEY
} else {
    LOST_SIGN_IN
}

private val ReleaseProviderInfo.problemText: String?
    get() {
        if (isKeyUnreadable) return lostText
        // It could be added before something about the site has changed.
        route?.problem?.let { return it }
        val success = status.succeededAt
        val failure = status.failedAt
        // Without a problem it's an old failure, or a new one that only newer clients know.
        if (status.problem == null && (failure == null || (success != null && success >= failure))) return null
        val pause = status.pausedUntil?.takeIf { it > Clock.System.now() }?.let { "Paused until ${it.toDayAndTime()}" }
        val signIns = SiteSignIns(this)
        val code = NEW_CODE.takeIf { status.problem == ProviderProblem.LOGIN_REFUSED && SiteCredential.PIN in signIns.credentials }
        return listOfNotNull(status.problem.siteText(signIns.used), code, pause).joinToString(" · ")
    }

private fun seedersText(minimum: Int): String =
    when (minimum) {
        0 -> "no minimum of seeders"
        1 -> "at least 1 seeder"
        else -> "at least $minimum seeders"
    }

private fun timeText(minutes: Int): String {
    val isWhole = minutes % MINUTES_PER_DAY == 0
    val number = formatSettingNumber(minutes / (if (isWhole) MINUTES_PER_DAY else MINUTES_PER_HOUR).toDouble())
    val unit = if (isWhole) SettingUnit.DAYS else SettingUnit.HOURS
    return "$number ${if (number == "1") unit.singular else unit.plural}"
}

private val SeedingGoalSettings?.text: String
    get() {
        val goals = listOfNotNull(
            this?.ratio?.let { "a ratio of ${formatSettingNumber(it)}" },
            this?.minutes?.let(::timeText),
        )
        if (this == null || goals.isEmpty()) return "As set for the download client"
        return "Until " + goals.joinToString(if (needsBoth) " and " else " or ")
    }

private fun ReleaseProviderCheck.toResult(info: ReleaseProviderInfo) = toResult(info.name, SiteSignIns(info).used)

private fun ReleaseProviderInfo.toValues(): Map<String, SettingValue> {
    val isKnownAddress = settings.address.let { if (it == null) addresses.isNotEmpty() else it in addresses }
    val signIns = SiteSignIns(this)
    return mapOf(
        ON to valueOf(settings.isEnabled),
        SITE_SIGN_IN to valueOf("${signIns.present}"),
        SITE_USER_AGENT to valueOf(settings.userAgent.orEmpty()),
        NOT_ENCRYPTED to valueOf(NOT_ENCRYPTED_TEXT),
        SITE_NAME to valueOf(settings.name.orEmpty()),
        THANKS to valueOf(settings.allowsThanks),
        THANKS_COMMENT to valueOf(settings.thanksComment.orEmpty()),
        SITE_ADDRESS to valueOf(if (isKnownAddress) address else SITE_OTHER),
        SITE_OTHER_ADDRESS to valueOf(if (isKnownAddress) "" else address),
        PRIORITY to valueOf(SitePriority.of(settings.priority).name),
        SEEDERS to valueOf("${settings.minimumSeeders}"),
        LANGUAGES to valueOf(settings.multiLanguages),
        SEARCHES to valueOf("${settings.searchLimit ?: 0}"),
        DOWNLOADS to valueOf("${settings.downloadLimit ?: 0}"),
    ) + signIns.credentials.associate { it.id to secretValue(it in signIns.saved) } +
        seedingGoal.toValues(settings.seedingGoal) + seasonGoal.toValues(settings.packSeedingGoal)
}

private fun FormValues.toAddress(info: ReleaseProviderInfo): String? =
    when {
        !isAnyChanged(SITE_ADDRESS, SITE_OTHER_ADDRESS) -> info.settings.address
        info.addresses.isEmpty() || text(SITE_ADDRESS) == SITE_OTHER -> text(SITE_OTHER_ADDRESS).trim()
        else -> text(SITE_ADDRESS)
    }

private fun FormValues.isOtherOrigin(info: ReleaseProviderInfo): Boolean =
    (toAddress(info) ?: info.addresses.firstOrNull().orEmpty()).siteOrigin != info.address.siteOrigin

/** What has to be entered again, as everything that is saved is only for its address. */
private fun FormValues.findMissing(info: ReleaseProviderInfo): SettingRejection? {
    if (!isOtherOrigin(info)) return null
    val signIns = SiteSignIns(info)
    val index = signIns.find(text(SITE_SIGN_IN))
    val needed = signIns.needed(index)
    val missing = signIns.shown(index).find { credential ->
        !isChanged(credential.id) && credential in (if (credential in needed) signIns.stored else signIns.saved)
    } ?: return null
    return refused(missing.id, if (missing in needed) KEY_AGAIN else OPTIONAL_AGAIN)
}

/** By the name of the credential. Those that stay as they are aren't in it. */
private fun FormValues.toCredentials(info: ReleaseProviderInfo): Map<String, String> {
    val signIns = SiteSignIns(info)
    val shown = signIns.shown(signIns.find(text(SITE_SIGN_IN)))
    val entered = shown.filter { isChanged(it.id) }.associateWith { text(it.id) }
    val removed = signIns.stored.filter { it !in entered && (isOtherOrigin(info) || (isChanged(SITE_SIGN_IN) && it !in shown)) }
    return (entered + removed.associateWith { "" }).mapKeys { (credential, _) -> credential.name }
}

private fun FormValues.toBody(info: ReleaseProviderInfo): ReleaseProviderBody {
    val saved = info.settings

    fun limit(
        id: String,
        saved: Int?,
    ) = if (isChanged(id)) number(id)?.roundToInt()?.takeIf { it > 0 } else saved
    val settings = saved.with(
        isEnabled = if (isChanged(ON)) isOn(ON) else saved.isEnabled,
        address = toAddress(info),
        priority = if (isChanged(PRIORITY)) SitePriority.valueOf(text(PRIORITY)).number else saved.priority,
        minimumSeeders = if (isChanged(SEEDERS)) number(SEEDERS)?.roundToInt() ?: saved.minimumSeeders else saved.minimumSeeders,
        seedingGoal = seedingGoal.read(this, saved.seedingGoal),
        packSeedingGoal = seasonGoal.read(this, saved.packSeedingGoal),
        multiLanguages = if (isChanged(LANGUAGES)) list(LANGUAGES) else saved.multiLanguages,
        searchLimit = limit(SEARCHES, saved.searchLimit),
        downloadLimit = limit(DOWNLOADS, saved.downloadLimit),
        name = if (isChanged(SITE_NAME)) text(SITE_NAME).trim().ifEmpty { null } else saved.name,
        userAgent = if (isChanged(SITE_USER_AGENT)) text(SITE_USER_AGENT).trim().ifEmpty { null } else saved.userAgent,
        allowsThanks = if (isChanged(THANKS)) isOn(THANKS) else saved.allowsThanks,
        thanksComment = if (isChanged(THANKS_COMMENT)) text(THANKS_COMMENT).trim().ifEmpty { null } else saved.thanksComment,
    )
    val credentials = toCredentials(info)
    // Older servers only know the key.
    return if (info.isOfOlderServer) {
        ReleaseProviderBody(settings, key = credentials[SiteCredential.API_KEY.name])
    } else {
        ReleaseProviderBody(settings, credentials = credentials)
    }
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
    name: String? = this.name,
    userAgent: String? = this.userAgent,
    allowsThanks: Boolean = this.allowsThanks,
    thanksComment: String? = this.thanksComment,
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
    name = name,
    userAgent = userAgent,
    allowsThanks = allowsThanks,
    thanksComment = thanksComment,
)
