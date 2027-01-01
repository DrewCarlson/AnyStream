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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.ServerDownloadsException
import anystream.client.api.SettingsAnswer
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.api.ClientDownloadsProblem
import anystream.models.api.DOWNLOAD_CLIENT_CATEGORY_DEFAULT
import anystream.models.api.DOWNLOAD_CLIENT_METADATA_LIMIT
import anystream.models.api.DOWNLOAD_CLIENT_STALLED_LIMIT
import anystream.models.api.DOWNLOAD_CLIENT_START_LIMIT
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientLimits
import anystream.models.api.DownloadClientSettings
import anystream.models.api.PathMapping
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
import anystream.models.api.limitsOf
import anystream.models.api.roundUpToMinutes
import anystream.models.api.textOf
import anystream.presentation.downloads.formatBytes
import anystream.presentation.server.AcquisitionGroup
import anystream.presentation.server.AdviceReader
import anystream.presentation.server.advice
import anystream.presentation.server.downloadsExplanation
import anystream.presentation.server.folderProblems
import anystream.presentation.server.group
import anystream.presentation.server.label
import anystream.presentation.server.summary
import anystream.presentation.server.text
import anystream.presentation.server.title
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.all
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.parseUrl
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val GONE = "This download client no longer exists."

private const val ON = "on"
private const val TYPE = "type"
private const val URL = "url"
private const val LOGIN = "login"
private const val WITH_PASSWORD = "password"
private const val WITH_KEY = "key"
private const val USERNAME = "username"
private const val PASSWORD = "secret.password"
private const val API_KEY = "secret.key"
private const val SEEDS = "seeds"
private const val UNSEEDED_PRIVATE = "unseeded-private"
private const val RATIO = "ratio"
private const val SEED_TIME = "seed-time"
private const val REMOVES = "removes"
private const val NAME = "name"
private const val CATEGORY = "category"
private const val FOLDER = "folder"

private const val CONNECTION = "connection"
private const val SEEDING = "seeding"
private const val LIMITS = "limits"
private const val MAPPINGS = "mappings"
private const val TEST = "test"
private const val DELETE = "delete"
private const val MORE = "more"

private const val CONNECTION_TEXT = "The address you open its web page with."
private const val SECRET_AGAIN = "Enter it again for this address"
private const val LOST_SECRET = "The saved login can't be read anymore. Enter it again."
private const val MAPPINGS_TEXT = "Only needed if it runs on another computer or in a container."
private const val GOALS_TEXT = "Whichever is reached first. If both are No limit, a ratio of 1 or 7 days."

private const val SECONDS_PER_MINUTE = 60

/** How many path mappings can be added at once. */
private const val NEW_MAPPINGS = 5

private val CONNECTION_IDS = arrayOf(URL, LOGIN, USERNAME, PASSWORD, API_KEY)
private val WEB_ADDRESS = Regex("https?://[^/?#\\s]\\S*", RegexOption.IGNORE_CASE)

/** The part of an address that a login is for. */
private val String.origin: String? get() = parseUrl(trim())?.let { "${it.protocol.name}://${it.host.lowercase()}:${it.port}" }

private val DownloadClientType.isForTorrents: Boolean get() = protocol == DownloadProtocol.TORRENT

private val typeField = choiceField(
    id = TYPE,
    title = "Which client?",
    options = DownloadClientType.entries.map { SettingOption(it.name, it.label) },
    examples = DownloadClientType.entries.associate { it.name to if (it.isForTorrents) "For torrents" else "For Usenet" },
)

private fun urlField(type: DownloadClientType) =
    FormField(
        SettingField(
            id = URL,
            type = SettingFieldType.TEXT,
            title = "Address",
            help = CONNECTION_TEXT,
            example = if (type == DownloadClientType.SABNZBD) "http://192.168.1.10:8085" else "http://192.168.1.10:8080",
        ),
        kind = FieldKind.URL,
        isRequired = true,
        requiredText = "Enter an address.",
    ) { value, _ -> if (WEB_ADDRESS.matches(value)) null else "Enter an address that starts with http:// or https://" }

/** SABnzbd only has API keys. */
private fun loginFields(type: DownloadClientType): List<FormField> {
    if (type == DownloadClientType.SABNZBD) {
        val field = SettingField(API_KEY, SettingFieldType.SECRET, "API key", "The API key is in SABnzbd under Config, General.")
        return listOf(FormField(field, isRequired = true, requiredText = "Enter the API key."))
    }
    val withPassword = SettingCondition(LOGIN, WITH_PASSWORD)
    return listOf(
        choiceField(
            id = LOGIN,
            title = "Sign in with",
            options = listOf(SettingOption(WITH_PASSWORD, "Username and password"), SettingOption(WITH_KEY, "API key")),
            examples = mapOf(WITH_KEY to "Needs qBittorrent 5.2 or later"),
        ),
        FormField(SettingField(USERNAME, SettingFieldType.TEXT, "Username", shownIf = withPassword), kind = FieldKind.USERNAME),
        // Without one when qBittorrent trusts the network.
        FormField(SettingField(PASSWORD, SettingFieldType.SECRET, "Password", shownIf = withPassword)),
        FormField(
            SettingField(API_KEY, SettingFieldType.SECRET, "API key", shownIf = SettingCondition(LOGIN, WITH_KEY)),
            isRequired = true,
            requiredText = "Enter the API key.",
        ),
    )
}

private val NO_LIMIT = listOf(SettingOption("0", "No limit"))
private val seeded = SettingCondition(SEEDS, "true")
private val goalFields = listOf(
    FormField(
        SettingField(
            id = RATIO,
            type = SettingFieldType.NUMBER,
            title = "Stop seeding at a ratio of",
            min = "0.1",
            max = "100",
            named = NO_LIMIT,
            presets = listOf("0.5", "1", "1.5", "2", "3"),
            shownIf = seeded,
        ),
    ),
    FormField(
        SettingField(
            id = SEED_TIME,
            type = SettingFieldType.DURATION,
            title = "Stop seeding after",
            help = GOALS_TEXT,
            min = "${1.hours.inWholeSeconds}",
            max = "${365.days.inWholeSeconds}",
            units = listOf(SettingUnit.HOURS.name, SettingUnit.DAYS.name),
            named = NO_LIMIT,
            presets = listOf(1, 3, 7, 14, 30).map { "${it.days.inWholeSeconds}" },
            shownIf = seeded,
        ),
    ),
)
private val seedingFields = listOf(
    choiceField(
        id = SEEDS,
        title = "After the download",
        options = listOf(SettingOption("true", "Seed"), SettingOption("false", "Don't seed")),
        examples = mapOf("false" to "Stops torrents as soon as they're complete, also those that are seeding now"),
    ),
    switchField(
        id = UNSEEDED_PRIVATE,
        title = "Also for private trackers",
        help = "Most of them require seeding, so this can cost you your account there.",
        shownIf = SettingCondition(SEEDS, "false"),
    ),
) + goalFields

private fun removesText(type: DownloadClientType) =
    if (type.isForTorrents) "Once they are in your library, and seeded ones have reached their goal." else "Once they are in your library."

private fun removesField(type: DownloadClientType) = switchField(REMOVES, "Remove finished downloads", removesText(type))

private fun nameField(type: DownloadClientType) = FormField(SettingField(NAME, SettingFieldType.TEXT, "Name", example = type.label))

private val categoryField = FormField(
    SettingField(
        id = CATEGORY,
        type = SettingFieldType.TEXT,
        title = "Category",
        help = "Downloads added here get this category.",
        example = DOWNLOAD_CLIENT_CATEGORY_DEFAULT,
    ),
) { value, _ -> if (value.any { it in "/\\," }) "Enter it without slashes and commas." else null }
private val folderField = FormField(
    SettingField(FOLDER, SettingFieldType.TEXT, "Download folder", "Leave it empty for the folder set in qBittorrent."),
    kind = FieldKind.PATH,
)

/** Without fields for others than these, as they have no place in the settings that are sent. */
private val LIMIT_IDS = setOf(DOWNLOAD_CLIENT_METADATA_LIMIT, DOWNLOAD_CLIENT_START_LIMIT, DOWNLOAD_CLIENT_STALLED_LIMIT)

/** As the server describes them. Older ones don't, and only have limits for torrents. */
private fun LoadedClients?.limitFields(type: DownloadClientType): List<FormField> {
    val sent = this?.limits?.find { it.type == type }
    val fields = sent ?: limitsOf(type).takeIf { type.isForTorrents }
    return fields
        ?.fields
        .orEmpty()
        .filter { it.id in LIMIT_IDS }
        .map { FormField(it) }
}

private fun clientPath(index: Int) = "mapping-$index.client"

private fun serverPath(index: Int) = "mapping-$index.server"

/** Both of a mapping, or none for one that isn't needed. */
private fun mappingFields(
    type: DownloadClientType,
    count: Int,
): List<FormField> =
    List(count) { index ->
        val number = if (index == 0) "" else " ${index + 1}"

        fun pathField(
            id: String,
            other: String,
            place: String,
            example: String,
        ) = FormField(
            SettingField(id, SettingFieldType.TEXT, "Path$number $place", example = example),
            kind = FieldKind.PATH,
        ) { value, all ->
            val isOtherEmpty = all[other]?.firstOrNull().isNullOrEmpty()
            if (value.isEmpty() && !isOtherEmpty) "Enter both paths, or none." else null
        }
        listOf(
            pathField(clientPath(index), serverPath(index), "in ${type.label}", "/downloads"),
            pathField(serverPath(index), clientPath(index), "on this server", "/mnt/downloads"),
        )
    }.flatten()

private class LoadedClients(
    val clients: List<DownloadClientInfo>,
    val limits: List<DownloadClientLimits> = emptyList(),
)

/** The programs that download for the server. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.DOWNLOAD_CLIENT)
@SingleIn(AppScope::class)
@Inject
class DownloadClientsPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
    private val steps: StepsPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state =
            rememberThings(props, GONE) { client.serverDownloads.getClientsWithLimits().let { LoadedClients(it.clients, it.limits) } }
        val checks = remember(props.openId) { DownloadClientChecks() }
        val clients = state.content?.clients
        val info = clients?.find { it.id.value == props.openId }
        state.CloseWhenMissing(props, isKnown = info != null, GONE)
        return state.toModel(
            props = props,
            items = clients?.map { state.item(it, checks) },
            emptyTitle = "No download clients",
            emptyText = "Add the program that downloads for this server.",
            add = addAction(props, "Add download client"),
            open = info?.let {
                val form = produceForm(props, state, it, checks)
                state.page(props, it, checks, form)
            },
            steps = if (props.openId == NEW_THING) produceSteps(props, state) else null,
        )
    }

    // List and page

    private fun ThingsState<LoadedClients>.item(
        info: DownloadClientInfo,
        checks: DownloadClientChecks,
    ): ThingItem {
        val settings = info.settings
        val type = settings.type
        return ThingItem(
            id = info.id.value,
            title = settings.name,
            text = when {
                type == null -> "Update the app to change this"
                info.needsSecret -> LOST_SECRET
                !settings.isEnabled -> "Off"
                else -> listOfNotNull(type.label.takeIf { it != settings.name }, settings.url).joinToString(" · ")
            },
            state = when {
                !settings.isEnabled -> ThingState.OFF
                info.needsSecret -> ThingState.WARNING
                else -> ThingState.NORMAL
            },
            icon = "cloud-download",
            actions = listOfNotNull(
                type?.let { test(info, checks, isToldInRow = false) },
                type?.let { _ ->
                    ThingAction("turn", if (settings.isEnabled) "Turn off" else "Turn on", icon = "power", isBusy = isBusy(ON)) {
                        turn(info, !settings.isEnabled)
                    }
                },
                delete(info),
            ),
            canOpen = type != null,
            words = listOfNotNull(settings.url, type?.label),
        )
    }

    private fun ThingsState<LoadedClients>.page(
        props: ThingsProps,
        info: DownloadClientInfo,
        checks: DownloadClientChecks,
        form: SettingFormModel?,
    ): ThingPage {
        val settings = info.settings
        val type = settings.type
        val check = checks[info.id]
        val test = test(info, checks, isToldInRow = !props.isOneForm)
        val result = check?.toResult(settings) ?: findProblem(TEST)?.let(::failed)
        return ThingPage(
            id = info.id.value,
            title = settings.name,
            text = if (settings.isEnabled) settings.url else "Off",
            icon = "cloud-download",
            warning = LOST_SECRET.takeIf { info.needsSecret },
            groups = if (props.isOneForm || type == null) emptyList() else groups(info, type, test, result),
            advanced = if (props.isOneForm || type == null) emptyList() else advanced(settings, type, props),
            form = form,
            question = question,
            actions = listOf(test, delete(info)),
        )
    }

    private fun ThingsState<LoadedClients>.groups(
        info: DownloadClientInfo,
        type: DownloadClientType,
        test: ThingAction,
        result: SettingActionResult?,
    ): List<ThingGroup> {
        val settings = info.settings
        val on = ThingRow.Switch(
            id = ON,
            title = "On",
            help = usedForText(type),
            isOn = settings.isEnabled,
            isSaving = isBusy(ON),
            error = findProblem(ON),
            onChange = { turn(info, it) },
        )
        val removes = switchRow(REMOVES, "Remove finished downloads", removesText(type), settings.removesFinished) {
            update(info, settings.with(removesFinished = it))
        }
        return listOf(
            ThingGroup(null, null, listOf(on, topicRow(CONNECTION, "Connection", settings.url, isMono = true), ThingRow.Run(test, result))),
            ThingGroup(
                title = "Finished downloads",
                help = null,
                rows = listOfNotNull(topicRow(SEEDING, "After the download", settings.seedingText).takeIf { type.isForTorrents }, removes),
            ),
            dangerGroup(delete(info)),
        )
    }

    private fun ThingsState<LoadedClients>.advanced(
        settings: DownloadClientSettings,
        type: DownloadClientType,
        props: ThingsProps,
    ): List<ThingGroup> {
        val values = settings.toValues()
        val limits = content.limitFields(type).joinToString { it.field.textOf(values.getValue(it.field.id).all, numbers = props.numbers) }
        val mappings = settings.pathMappings.joinToString { "${it.client} → ${it.server}" }
        return listOf(
            ThingGroup(
                title = null,
                help = null,
                rows = listOfNotNull(
                    topicRow(NAME, "Name", settings.name),
                    topicRow(CATEGORY, "Category", settings.category),
                    topicRow(FOLDER, "Download folder", settings.folder ?: "As set in ${type.label}")
                        .takeIf { type == DownloadClientType.QBITTORRENT },
                    topicRow(LIMITS, "Time limits", limits).takeIf { limits.isNotEmpty() },
                    topicRow(MAPPINGS, "Path mapping", mappings.ifEmpty { "None" }, MAPPINGS_TEXT),
                ),
            ),
        )
    }

    /** Another one with the same protocol, which is turned off when this one is on. */
    private fun List<DownloadClientInfo>.findOther(
        type: DownloadClientType?,
        id: DownloadClientId?,
    ): DownloadClientInfo? = find { it.id != id && it.settings.isEnabled && type != null && it.settings.type?.protocol == type.protocol }

    private fun otherText(
        other: DownloadClientInfo,
        type: DownloadClientType,
    ): String {
        val things = if (type.isForTorrents) "torrents" else "Usenet"
        return "turns off ${other.settings.name}, as only one client for $things can be on."
    }

    private fun ThingsState<LoadedClients>.turn(
        info: DownloadClientInfo,
        isOn: Boolean,
    ) {
        val settings = info.settings.with(isEnabled = isOn)
        val type = settings.type ?: return
        val other = content?.clients.orEmpty().findOther(type, info.id)
        if (!isOn || other == null) return runExplained(ON) { update(info, settings) }
        ask("Turn on ${settings.name}?", "Saving ${otherText(other, type)}", "Turn on", isDangerous = false) {
            explained { update(info, settings) }
        }
    }

    private suspend fun ThingsState<LoadedClients>.update(
        info: DownloadClientInfo,
        settings: DownloadClientSettings,
        secret: String? = null,
    ) {
        val saved = client.serverDownloads.updateClient(info.id, DownloadClientBody(settings, secret, info.id))
        update { loaded -> LoadedClients(loaded.clients.map { if (it.id == saved.id) saved else it }, loaded.limits) }
    }

    private fun ThingsState<LoadedClients>.test(
        info: DownloadClientInfo,
        checks: DownloadClientChecks,
        isToldInRow: Boolean,
    ) = ThingAction(TEST, "Test connection", icon = "activity", isBusy = isBusy(TEST)) {
        checks.remove(info.id)
        run(TEST) {
            val check = check(DownloadClientBody(info.settings, id = info.id))
            if (isToldInRow) checks[info.id] = check else check.toResult(info.settings).run { tell(text, isError = !isSuccessful) }
        }
    }

    private fun ThingsState<LoadedClients>.delete(info: DownloadClientInfo) =
        ThingAction(DELETE, "Delete download client", icon = "trash", isDangerous = true, isBusy = isBusy(DELETE)) {
            var unfinished = 0
            // Not when another one was opened meanwhile.
            run(DELETE, onDone = { askToDelete(info, unfinished) }) { unfinished = countUnfinished(info.id) }
        }

    private fun ThingsState<LoadedClients>.askToDelete(
        info: DownloadClientInfo,
        unfinished: Int,
    ) {
        val lost = when (unfinished) {
            0 -> null
            1 -> "1 unfinished download won't be added to your library."
            else -> "$unfinished unfinished downloads won't be added to your library."
        }
        val text = "Running downloads go on in the client, but are no longer added to your library."
        ask("Delete ${info.settings.name}?", listOfNotNull(text, lost).joinToString(" "), "Delete") {
            client.serverDownloads.deleteClient(info.id)
            close("${info.settings.name} deleted")
        }
    }

    /** 0 when nobody knows, which must not stop anyone from deleting it. */
    private suspend fun countUnfinished(id: DownloadClientId): Int =
        try {
            client.acquisitions.getQueue().acquisitions.count {
                it.clientId == id && it.metadataId != null &&
                    (it.group == AcquisitionGroup.ACTIVE || it.group == AcquisitionGroup.PROBLEM)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            0
        }

    private suspend fun check(body: DownloadClientBody): DownloadClientCheck =
        try {
            client.serverDownloads.checkClient(body)
        } catch (e: ServerDownloadsException) {
            DownloadClientCheck(isWorking = false, problem = e.problem)
        }

    // Forms

    @Composable
    private fun produceForm(
        props: ThingsProps,
        state: ThingsState<LoadedClients>,
        info: DownloadClientInfo,
        checks: DownloadClientChecks,
    ): SettingFormModel? {
        val settings = info.settings
        val type = settings.type ?: return null
        val topic = (if (props.isOneForm) "all" else state.topic) ?: return null
        val name = nameField(type)
        val limits = state.content.limitFields(type)
        // Kept while the form is open, as an answer can have more of them.
        val mappingsCount = remember(props.openId, topic) { settings.pathMappings.size + NEW_MAPPINGS }
        val mappings = mappingFields(type, mappingsCount)
        val connection = listOf(urlField(type)) + loginFields(type)
        val other = state.content
            ?.clients
            .orEmpty()
            .findOther(type, info.id)
        val onHelp = when {
            other != null && !settings.isEnabled -> "Saving ${otherText(other, type)}"
            else -> usedForText(type)
        }
        val (title, help, fields) = when (topic) {
            "all" -> {
                val all = listOf(switchField(ON, "On", onHelp)) + connection + finishedFields(type) + name + categoryField +
                    folderFields(type) + limits + mappings
                Triple(settings.name, null, all)
            }

            CONNECTION -> {
                Triple("Connection", null, connection)
            }

            SEEDING -> {
                Triple("After the download", null, seedingFields)
            }

            NAME -> {
                Triple("Name", null, listOf(name))
            }

            CATEGORY -> {
                Triple("Category", null, listOf(categoryField))
            }

            FOLDER -> {
                Triple("Download folder", null, listOf(folderField))
            }

            LIMITS -> {
                Triple("Time limits", null, limits)
            }

            MAPPINGS -> {
                Triple("Path mapping", MAPPINGS_TEXT, mappings)
            }

            else -> {
                return null
            }
        }
        val values = info.toValues() + mappings.filter { it.field.id !in info.toValues() }.associate { it.field.id to valueOf("") }

        suspend fun save(
            changes: List<SettingChange>,
            isTested: Boolean,
        ): SettingRejection? {
            val entered = FormValues(fields, values, changes)
            return state.saveForm(GONE, changes.changedField) {
                val body = when (val result = entered.toBody(info, type)) {
                    is Entered.Wrong -> return@saveForm result.rejection
                    is Entered.Body -> result.body
                }
                val check = if (isTested && entered.isAnyChanged(*CONNECTION_IDS)) check(body) else null
                if (check?.isWorking == false) return@saveForm check.toRejection(body.settings)
                state.update(info, body.settings, body.secret)
                when {
                    check != null -> checks[info.id] = check
                    body.secret != null || !body.settings.isCheckedLike(settings) -> checks.remove(info.id)
                }
                null
            }
        }
        val isConnection = topic == CONNECTION || topic == "all"
        val form = forms
            .thingForm(
                props = props,
                state = state,
                id = topic,
                title = title,
                fields = fields,
                values = values,
                help = help,
                mainText = if (topic == CONNECTION) "Test and save" else "Save",
                onTest = if (isConnection) ({ changes -> test(info, type, FormValues(fields, values, changes)) }) else null,
                onSaveAnyway = if (isConnection) ({ changes -> save(changes, isTested = false) }) else null,
            ) { changes -> save(changes, isTested = true) }
            .copy(sections = if (topic == "all") sections(type, limits, mappingsCount) else emptyList())
        return form.without(form.unusedMappings(mappingsCount))
    }

    private fun sections(
        type: DownloadClientType,
        limits: List<FormField>,
        mappingsCount: Int,
    ): List<FormSection> {
        fun List<FormField>.ids() = map { it.field.id }
        return listOf(
            FormSection("Finished downloads", finishedFields(type).ids()),
            FormSection("Advanced", listOf(NAME, CATEGORY, FOLDER), isAdvanced = true),
            FormSection("Time limits", limits.ids(), isAdvanced = true),
            FormSection("Path mapping", mappingFields(type, mappingsCount).ids(), help = MAPPINGS_TEXT, isAdvanced = true),
        )
    }

    private suspend fun test(
        info: DownloadClientInfo,
        type: DownloadClientType,
        entered: FormValues,
    ): SettingsAnswer<SettingActionResult> =
        when (val result = entered.toBody(info, type)) {
            is Entered.Wrong -> SettingsAnswer.Refused(result.rejection)
            is Entered.Body -> test(result.body)
        }

    private suspend fun test(body: DownloadClientBody): SettingsAnswer<SettingActionResult> =
        try {
            SettingsAnswer.Done(check(body).toResult(body.settings))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SettingsAnswer.Refused(refused("", e.explanation ?: throw e))
        }

    /** One empty mapping is enough at a time. */
    private fun SettingFormModel.unusedMappings(count: Int): List<String> {
        val last = (0..<count).lastOrNull { !present(clientPath(it)).isNullOrEmpty() || !present(serverPath(it)).isNullOrEmpty() } ?: -1
        return (last + 2..<count).flatMap { listOf(clientPath(it), serverPath(it)) }
    }

    // A new one

    @Composable
    private fun produceSteps(
        props: ThingsProps,
        state: ThingsState<LoadedClients>,
    ): StepsModel {
        var check by remember { mutableStateOf<DownloadClientCheck?>(null) }
        val model = steps.model(
            StepsProps(
                id = "download-client",
                title = "Add download client",
                steps = { present -> stepsOf(present, state.content, props) { check = it } },
                values = NEW_VALUES,
                finish = "Add download client",
                onFinish = { changes ->
                    val type = changes.type
                    val body = FormValues(fieldsOf(type, state.content), NEW_VALUES, changes).toNewBody(type)
                    // One more try can work without what was tested before.
                    create(body, check).also { if (it is StepsResult.Done) state.reload() }
                },
                onClose = props.onClose,
                isOneForm = props.isOneForm,
                onTest = { changes ->
                    val body = FormValues(fieldsOf(changes.type, state.content), NEW_VALUES, changes).toNewBody(changes.type)
                    test(body)
                },
                onLateProblem = state::tellProblem,
                numbers = props.numbers,
            ),
        )
        val type = model.form.present(TYPE)?.let(::findType) ?: DownloadClientType.QBITTORRENT
        val sections = if (props.isOneForm) sections(type, state.content.limitFields(type), NEW_MAPPINGS) else emptyList()
        val form = model.form.copy(sections = sections)
        return model.copy(form = form.without(form.unusedMappings(NEW_MAPPINGS)))
    }

    private fun stepsOf(
        present: FormValues,
        loaded: LoadedClients?,
        props: ThingsProps,
        onChecked: (DownloadClientCheck?) -> Unit,
    ): List<FormStep> {
        val type = findType(present.text(TYPE))
        val other = loaded?.clients.orEmpty().findOther(type, id = null)
        val onHelp = other?.let { "Adding it ${otherText(it, type)}" } ?: usedForText(type)
        val on = switchField(ON, "On", onHelp)
        val more =
            listOf(nameField(type), categoryField) + folderFields(type) + loaded.limitFields(type) + mappingFields(type, NEW_MAPPINGS)
        return listOf(
            // Without steps it's where the form for changes has it.
            FormStep(TYPE, "Which client?", fields = listOfNotNull(typeField, on.takeIf { props.isOneForm })),
            FormStep(URL, "Where does it run?", fields = listOf(urlField(type))),
            FormStep(
                id = LOGIN,
                title = "Sign in to ${type.label}",
                fields = loginFields(type),
                next = "Connect",
                onNext = { changes ->
                    val body = FormValues(fieldsOf(type, loaded), NEW_VALUES, changes).toNewBody(type)
                    connect(body, type, props.isOneForm, onChecked)
                },
            ),
            FormStep(SEEDING, "After the download", fields = finishedFields(type)),
            FormStep(MORE, "More settings", fields = listOfNotNull(on.takeIf { !props.isOneForm }) + more),
        )
    }

    private suspend fun connect(
        body: DownloadClientBody,
        type: DownloadClientType,
        isOneForm: Boolean,
        onChecked: (DownloadClientCheck?) -> Unit,
    ): StepProblem? {
        onChecked(null)
        val result = try {
            check(body)
        } catch (e: AnyStreamClientException) {
            val change = "Change address".takeIf { !isOneForm }
            return StepProblem(e.explanation ?: throw e, backTo = change?.let { URL }, backText = change)
        }
        onChecked(result)
        return if (result.isWorking) null else result.toProblem(body.settings, type, isOneForm)
    }

    private fun DownloadClientCheck.toProblem(
        settings: DownloadClientSettings,
        type: DownloadClientType,
        isOneForm: Boolean,
    ): StepProblem {
        val isAddress = problem == ClientDownloadsProblem.UNREACHABLE || problem == ClientDownloadsProblem.UNEXPECTED_ANSWER
        return StepProblem(
            text = if (problem == ClientDownloadsProblem.UNREACHABLE) {
                "There was no answer from ${settings.url}. Check the address and that ${type.label} is running."
            } else {
                failureText(settings)
            },
            backTo = URL.takeIf { isAddress && !isOneForm },
            backText = "Change address".takeIf { isAddress && !isOneForm },
            skipText = if (isOneForm) "Save anyway" else "Continue anyway",
        )
    }

    private suspend fun create(
        body: DownloadClientBody,
        check: DownloadClientCheck?,
    ): StepsResult {
        val saved = try {
            client.serverDownloads.createClient(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServerDownloadsException) {
            return StepsResult.Failed(StepProblem(e.downloadsExplanation(body.settings.name)))
        } catch (e: Throwable) {
            // The address was tested, so it's about something else.
            return StepsResult.Refused(refused("", e.explanation ?: throw e))
        }
        val warnings = check?.takeIf { it.isWorking }?.warnings(saved.settings).orEmpty()
        if (warnings.isEmpty()) return StepsResult.Done()
        return StepsResult.Done(StepsEnd("${saved.settings.name} added", warnings.joinToString("\n\n")))
    }

    private fun fieldsOf(
        type: DownloadClientType,
        loaded: LoadedClients?,
    ) = listOf(typeField, switchField(ON, "On"), urlField(type)) + loginFields(type) + finishedFields(type) + nameField(type) +
        categoryField + folderFields(type) + loaded.limitFields(type) + mappingFields(type, NEW_MAPPINGS)

    private val List<SettingChange>.type: DownloadClientType get() = findType(find { it.id == TYPE }?.value)
}

private fun findType(name: String?): DownloadClientType =
    DownloadClientType.entries.find { it.name == name } ?: DownloadClientType.QBITTORRENT

private fun usedForText(type: DownloadClientType) = if (type.isForTorrents) "Used for all torrents." else "Used for everything from Usenet."

private fun finishedFields(type: DownloadClientType): List<FormField> =
    if (type.isForTorrents) seedingFields + removesField(type) else listOf(removesField(type))

private fun folderFields(type: DownloadClientType): List<FormField> =
    listOfNotNull(folderField.takeIf { type == DownloadClientType.QBITTORRENT })

private val NEW_VALUES = DownloadClientSettings(DownloadClientType.QBITTORRENT, name = "", url = "", username = "").toValues() + mapOf(
    TYPE to valueOf(DownloadClientType.QBITTORRENT.name),
    PASSWORD to secretValue(isSaved = false),
    API_KEY to secretValue(isSaved = false),
) + mappingFields(DownloadClientType.QBITTORRENT, NEW_MAPPINGS).associate { it.field.id to valueOf("") }

private fun DownloadClientSettings.toValues(): Map<String, SettingValue> =
    mapOf(
        ON to valueOf(isEnabled),
        URL to valueOf(url),
        LOGIN to valueOf(if (username == null) WITH_KEY else WITH_PASSWORD),
        USERNAME to valueOf(username.orEmpty()),
        SEEDS to valueOf(seeds),
        UNSEEDED_PRIVATE to valueOf(!seedsPrivate),
        RATIO to valueOf(formatSettingNumber(ratioGoal ?: 0.0)),
        SEED_TIME to valueOf("${(seedMinutesGoal ?: 0).minutes.inWholeSeconds}"),
        REMOVES to valueOf(removesFinished),
        NAME to valueOf(name),
        CATEGORY to valueOf(category),
        FOLDER to valueOf(folder.orEmpty()),
        DOWNLOAD_CLIENT_METADATA_LIMIT to valueOf("${metadataLimit.inWholeSeconds}"),
        DOWNLOAD_CLIENT_START_LIMIT to valueOf("${startLimit.inWholeSeconds}"),
        DOWNLOAD_CLIENT_STALLED_LIMIT to valueOf("${stalledLimit.inWholeSeconds}"),
    ) + pathMappings.flatMapIndexed { index, mapping ->
        listOf(clientPath(index) to valueOf(mapping.client), serverPath(index) to valueOf(mapping.server))
    }

private fun DownloadClientInfo.toValues(): Map<String, SettingValue> {
    val isSaved = hasSecret && !needsSecret
    return settings.toValues() + mapOf(
        PASSWORD to secretValue(isSaved && settings.username != null),
        API_KEY to secretValue(isSaved && settings.username == null),
    )
}

/** What is sent, or why it can't be. */
private sealed interface Entered {
    class Body(
        val body: DownloadClientBody,
    ) : Entered

    class Wrong(
        val rejection: SettingRejection,
    ) : Entered
}

private fun FormValues.usesApiKey(type: DownloadClientType) = type == DownloadClientType.SABNZBD || text(LOGIN) == WITH_KEY

private fun FormValues.toNewBody(type: DownloadClientType): DownloadClientBody {
    val base = DownloadClientSettings(type, type.label, url = text(URL).trim())
    val secret = text(if (usesApiKey(type)) API_KEY else PASSWORD)
    return DownloadClientBody(toSettings(base, type), secret.ifEmpty { null })
}

/** The saved secret is only for the server that it was entered for, and only used there. */
private fun FormValues.toBody(
    info: DownloadClientInfo,
    type: DownloadClientType,
): Entered {
    val settings = toSettings(info.settings, type)
    val field = if (usesApiKey(type)) API_KEY else PASSWORD
    val secret = text(field)
    val isOtherLogin = isChanged(LOGIN) && usesApiKey(type) != (info.settings.username == null)
    val isRemoved = isChanged(field) && secret.isEmpty()
    return when {
        secret.isNotEmpty() -> Entered.Body(DownloadClientBody(settings, secret, info.id))
        !info.hasSecret -> Entered.Body(DownloadClientBody(settings, id = info.id))
        isRemoved || isOtherLogin -> Entered.Body(DownloadClientBody(settings, secret = "", info.id))
        settings.url.origin != info.settings.url.origin -> Entered.Wrong(refused(field, SECRET_AGAIN))
        info.needsSecret && isAnyChanged(*CONNECTION_IDS) -> Entered.Wrong(refused(field, "Enter it again. The saved one can't be read."))
        else -> Entered.Body(DownloadClientBody(settings, id = info.id))
    }
}

/** What wasn't changed stays as exact as it was. */
private fun FormValues.toSettings(
    base: DownloadClientSettings,
    type: DownloadClientType,
): DownloadClientSettings {
    fun limit(
        id: String,
        saved: Duration,
    ) = if (isChanged(id)) number(id)?.seconds ?: saved else saved
    val mappingIds = generateSequence(0) { it + 1 }.takeWhile { isKnown(clientPath(it)) }.toList()
    return base.with(
        name = if (isChanged(NAME)) text(NAME).trim().ifEmpty { type.label } else base.name,
        isEnabled = if (isChanged(ON)) isOn(ON) else base.isEnabled,
        url = if (isChanged(URL)) text(URL).trim() else base.url,
        username = when {
            !isKnown(URL) -> base.username
            usesApiKey(type) -> null
            else -> text(USERNAME).trim()
        },
        category = if (isChanged(CATEGORY)) text(CATEGORY).trim().ifEmpty { DOWNLOAD_CLIENT_CATEGORY_DEFAULT } else base.category,
        folder = if (isChanged(FOLDER)) text(FOLDER).trim().ifEmpty { null } else base.folder,
        pathMappings = if (mappingIds.any { isAnyChanged(clientPath(it), serverPath(it)) }) {
            mappingIds.map { PathMapping(text(clientPath(it)).trim(), text(serverPath(it)).trim()) }.filter { it.client.isNotEmpty() }
        } else {
            base.pathMappings
        },
        ratioGoal = if (isChanged(RATIO)) number(RATIO)?.takeIf { it > 0 } else base.ratioGoal,
        seedMinutesGoal = if (isChanged(SEED_TIME)) {
            number(SEED_TIME)?.takeIf { it > 0 }?.let { (it / SECONDS_PER_MINUTE).roundToInt() }
        } else {
            base.seedMinutesGoal
        },
        seeds = if (isChanged(SEEDS)) isOn(SEEDS) else base.seeds,
        seedsPrivate = if (isChanged(UNSEEDED_PRIVATE)) !isOn(UNSEEDED_PRIVATE) else base.seedsPrivate,
        metadataLimit = limit(DOWNLOAD_CLIENT_METADATA_LIMIT, base.metadataLimit),
        startLimit = limit(DOWNLOAD_CLIENT_START_LIMIT, base.startLimit),
        stalledLimit = limit(DOWNLOAD_CLIENT_STALLED_LIMIT, base.stalledLimit),
        removesFinished = if (isChanged(REMOVES)) isOn(REMOVES) else base.removesFinished,
    )
}

/** Whether the form has the field. */
private fun FormValues.isKnown(id: String): Boolean = id in all

private fun DownloadClientSettings.with(
    name: String = this.name,
    isEnabled: Boolean = this.isEnabled,
    url: String = this.url,
    username: String? = this.username,
    category: String = this.category,
    folder: String? = this.folder,
    pathMappings: List<PathMapping> = this.pathMappings,
    ratioGoal: Double? = this.ratioGoal,
    seedMinutesGoal: Int? = this.seedMinutesGoal,
    metadataLimit: Duration = this.metadataLimit,
    startLimit: Duration = this.startLimit,
    stalledLimit: Duration = this.stalledLimit,
    removesFinished: Boolean = this.removesFinished,
    seeds: Boolean = this.seeds,
    seedsPrivate: Boolean = this.seedsPrivate,
) = DownloadClientSettings(
    type = type,
    name = name,
    isEnabled = isEnabled,
    url = url,
    username = username,
    category = category,
    folder = folder,
    pathMappings = pathMappings,
    ratioGoal = ratioGoal,
    seedMinutesGoal = seedMinutesGoal,
    metadataLimitMinutes = metadataLimit.roundUpToMinutes(),
    startLimitMinutes = startLimit.roundUpToMinutes(),
    stalledLimitMinutes = stalledLimit.roundUpToMinutes(),
    metadataLimitSeconds = metadataLimit.inWholeSeconds.toInt(),
    startLimitSeconds = startLimit.inWholeSeconds.toInt(),
    stalledLimitSeconds = stalledLimit.inWholeSeconds.toInt(),
    removesFinished = removesFinished,
    seeds = seeds,
    seedsPrivate = seedsPrivate,
)

/** Like "Seed, stop at a ratio of 2 or after 7 days". */
private val DownloadClientSettings.seedingText: String
    get() {
        if (!seeds) return "Don't seed"
        val values = toValues()

        fun text(field: FormField) = field.field.textOf(values.getValue(field.field.id).all)
        val (ratio, days) = goalFields
        val goals = listOfNotNull(
            "at a ratio of ${text(ratio)}".takeIf { ratioGoal != null },
            "after ${text(days)}".takeIf { seedMinutesGoal != null },
        )
        return "Seed, stop ${goals.ifEmpty { listOf("at a ratio of 1", "after 7 days") }.joinToString(" or ")}"
    }

private fun DownloadClientCheck.failureText(settings: DownloadClientSettings): String =
    listOfNotNull("${problem.title(settings.name)}.", problem?.advice(settings.type, AdviceReader.SETTINGS)).joinToString(" ")

private fun DownloadClientCheck.warnings(settings: DownloadClientSettings): List<String> =
    warnings.mapNotNull { it.text(settings.name, settings.category) } + folderProblems.distinct()

private fun DownloadClientCheck.toResult(settings: DownloadClientSettings): SettingActionResult {
    if (!isWorking) return failed(failureText(settings))
    val lines = listOf(summary(settings.name, ::formatBytes)) + warnings(settings)
    return SettingActionResult(isSuccessful = true, lines.joinToString("\n"))
}

private fun DownloadClientCheck.toRejection(settings: DownloadClientSettings): SettingRejection {
    val field = when (problem) {
        ClientDownloadsProblem.UNREACHABLE, ClientDownloadsProblem.UNEXPECTED_ANSWER -> URL
        ClientDownloadsProblem.LOGIN_REFUSED, ClientDownloadsProblem.KEY_TOO_LIMITED -> if (settings.username == null) API_KEY else PASSWORD
        else -> ""
    }
    return refused(field, failureText(settings))
}

/** Whether a check of the [other] ones says the same about these. */
private fun DownloadClientSettings.isCheckedLike(other: DownloadClientSettings): Boolean =
    url == other.url && username == other.username && category == other.category && folder == other.folder &&
        pathMappings == other.pathMappings

private class DownloadClientChecks {
    private val checks = mutableStateMapOf<DownloadClientId, DownloadClientCheck>()

    operator fun get(id: DownloadClientId): DownloadClientCheck? = checks[id]

    operator fun set(
        id: DownloadClientId,
        check: DownloadClientCheck,
    ) {
        checks[id] = check
    }

    fun remove(id: DownloadClientId) {
        checks.remove(id)
    }
}
