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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.ServerDownloadsException
import anystream.components.ContextMenuItem
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.OverflowMenu
import anystream.components.ToastLevel
import anystream.components.activity.Disclosure
import anystream.models.DownloadClientId
import anystream.models.DownloadClientType
import anystream.models.DownloadProtocol
import anystream.models.api.DOWNLOAD_CLIENT_CATEGORY_DEFAULT
import anystream.models.api.DOWNLOAD_CLIENT_NAME_LENGTH_MAX
import anystream.models.api.DownloadClientBody
import anystream.models.api.DownloadClientCheck
import anystream.models.api.DownloadClientInfo
import anystream.models.api.DownloadClientSettings
import anystream.models.api.PathMapping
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
import anystream.presentation.server.transferText
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.SettingsSection
import anystream.screens.settings.SettingsToggleRow
import io.ktor.http.HttpStatusCode
import io.ktor.http.parseUrl
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.onSubmit
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H4
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.math.roundToInt

/** The programs that download for the server. */
@Composable
fun DownloadsSection() {
    SettingsSection("Downloads") {
        SettingsGroup(
            title = "Download clients",
            hint = "The programs that download for this server. One for torrents and one for Usenet can be on at the same time.",
        ) { DownloadClientList() }
        FileNamesGroup()
    }
}

@Composable
private fun DownloadClientList() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val clients = rememberLoaded { client.serverDownloads.getClients() }
    val checks = remember { mutableStateMapOf<DownloadClientId, DownloadClientCheck>() }
    var checked by remember { mutableStateOf<DownloadClientId?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var isAdding by remember { mutableStateOf(false) }
    var edited by remember { mutableStateOf<DownloadClientId?>(null) }

    fun change(
        failure: String,
        request: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        scope.launch {
            try {
                request()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toaster.show(failure, ToastLevel.Error, e.explanation)
            } finally {
                isBusy = false
            }
            clients.load()
        }
    }

    fun check(info: DownloadClientInfo) {
        if (checked != null) return
        checked = info.id
        checks.remove(info.id)
        scope.launch {
            try {
                checks[info.id] = client.check(DownloadClientBody(info.settings, id = info.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toaster.show("Couldn't test ${info.settings.name}", ToastLevel.Error, e.explanation)
            } finally {
                checked = null
            }
        }
    }

    LoadingState(clients, "Couldn't load the download clients.")
    val list = clients.value ?: return
    if (list.isNotEmpty()) {
        Ul({
            classes("list-unstyled", "mb-3")
            attr("aria-label", "Download clients")
        }) {
            list.forEach { info ->
                key(info.id.value) {
                    val name = info.settings.name
                    DownloadClientRow(
                        info = info,
                        check = checks[info.id],
                        isChecking = checked == info.id,
                        isEnabled = !isBusy && checked == null,
                        onTest = { check(info) },
                        onEdit = {
                            isAdding = false
                            edited = info.id
                        },
                        onToggle = {
                            change("Couldn't change $name") {
                                val settings = info.settings.with(isEnabled = !info.settings.isEnabled)
                                client.serverDownloads.updateClient(info.id, DownloadClientBody(settings))
                            }
                        },
                        onDelete = {
                            change("Couldn't delete $name") {
                                if (!window.confirm(deleteQuestion(name, client.countUnfinished(info.id)))) return@change
                                client.serverDownloads.deleteClient(info.id)
                                checks.remove(info.id)
                                if (edited == info.id) edited = null
                            }
                        },
                    )
                }
            }
        }
    }
    val present = list.find { it.id == edited }
    if (present == null && !isAdding && list.isNotEmpty()) {
        SettingsButton("Add a download client") {
            edited = null
            isAdding = true
        }
        return
    }
    val close = {
        isAdding = false
        edited = null
    }
    key(present?.id?.value) {
        DownloadClientForm(
            info = present,
            others = list.filter { it.id != present?.id },
            // Nothing else is there without a client.
            onCancel = close.takeIf { list.isNotEmpty() },
            onSaved = { saved ->
                close()
                clients.show(list.with(saved))
                scope.launch { clients.load() }
                if (saved.settings.isEnabled) check(saved)
            },
        )
    }
}

private fun deleteQuestion(
    name: String,
    unfinished: Int,
): String {
    val lost = when (unfinished) {
        0 -> null
        1 -> "1 unfinished download won't be added to your library."
        else -> "$unfinished unfinished downloads won't be added to your library."
    }
    return listOfNotNull("Delete $name? Its downloads aren't removed, but you can't manage them here anymore.", lost).joinToString(" ")
}

/** 0 when nobody knows, which must not stop anyone from deleting it. */
private suspend fun AnyStreamClient.countUnfinished(id: DownloadClientId): Int =
    try {
        acquisitions
            .getQueue()
            .acquisitions
            .count {
                it.clientId == id && it.metadataId != null &&
                    (it.group == AcquisitionGroup.ACTIVE || it.group == AcquisitionGroup.PROBLEM)
            }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        0
    }

/** As the server stores it, which only keeps one client on for each protocol. */
private fun List<DownloadClientInfo>.with(saved: DownloadClientInfo): List<DownloadClientInfo> {
    val others = map { info ->
        val isReplaced = saved.settings.isEnabled && info.settings.type?.protocol == saved.settings.type?.protocol
        when {
            info.id == saved.id -> saved
            isReplaced -> DownloadClientInfo(info.id, info.settings.with(isEnabled = false), info.hasSecret, info.needsSecret)
            else -> info
        }
    }
    return if (any { it.id == saved.id }) others else others + saved
}

/** The part of an address that a login is for. */
private val String.origin: String? get() = parseUrl(trim())?.let { "${it.protocol.name}://${it.host.lowercase()}:${it.port}" }

@Composable
private fun DownloadClientRow(
    info: DownloadClientInfo,
    check: DownloadClientCheck?,
    isChecking: Boolean,
    isEnabled: Boolean,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val settings = info.settings
    val type = settings.type
    SettingsRow(
        title = settings.name,
        details = listOf(listOfNotNull(type?.label?.takeIf { it != settings.name }, settings.url).joinToString(" · ")),
        problem = if (info.needsSecret) "The saved login can't be read anymore. Edit the client and enter it again." else null,
        label = { if (!settings.isEnabled) Span({ classes("badge", "text-bg-secondary", "ms-2") }) { Text("Off") } },
    ) {
        val toggle = ContextMenuItem.action(
            label = if (settings.isEnabled) "Turn off" else "Turn on",
            icon = "bi-power",
            disabled = !isEnabled || type == null,
            onClick = onToggle,
        )
        val delete = ContextMenuItem.action("Delete", icon = "bi-trash", danger = true, disabled = !isEnabled, onClick = onDelete)
        Div({ classes("as-setting-actions") }) {
            if (type != null) {
                SettingsButton(if (isChecking) "Testing…" else "Test", "Test ${settings.name}", isEnabled, onClick = onTest)
                SettingsButton("Edit", "Edit ${settings.name}", isEnabled, onClick = onEdit)
            }
            OverflowMenu(listOf(listOf(toggle), listOf(delete)), label = "More options for ${settings.name}", tooltip = "More options")
        }
        if (check != null) CheckResult(check, settings.name, type, settings.category)
    }
}

@Composable
private fun CheckResult(
    check: DownloadClientCheck,
    name: String,
    type: DownloadClientType?,
    category: String,
) {
    Div({
        classes("as-download-client-check")
        attr("role", "status")
    }) {
        if (!check.isWorking) {
            Div({ classes("as-setting-problem") }) {
                Text(listOfNotNull("${check.problem.title(name)}.", check.problem?.advice(type, AdviceReader.SETTINGS)).joinToString(" "))
            }
            return@Div
        }
        Div({ classes("as-setting-hint") }) { Text(check.summary(name, ::formatBytes)) }
        val warnings = check.warnings.mapNotNull { it.text(name, category) } + check.folderProblems
        if (warnings.isNotEmpty()) {
            Ul({
                classes("as-setting-hint")
                attr("aria-label", "Warnings")
            }) { warnings.forEach { Li { Text(it) } } }
        }
        if (check.libraryFolders.isNotEmpty()) {
            Disclosure("Library folders") {
                check.libraryFolders.forEach { folder ->
                    Div({ classes("mb-2") }) {
                        Text(folder.path)
                        Div({ classes("as-setting-hint") }) { Text(folder.transferText) }
                    }
                }
            }
        }
    }
}

private class MappingFields(
    mapping: PathMapping? = null,
) {
    var client by mutableStateOf(mapping?.client.orEmpty())
    var server by mutableStateOf(mapping?.server.orEmpty())
    val isEmpty get() = client.isBlank() && server.isBlank()
    val isIncomplete get() = !isEmpty && (client.isBlank() || server.isBlank())
}

/** What is entered for a client. */
private class DownloadClientFields(
    private val info: DownloadClientInfo?,
    type: DownloadClientType,
) {
    private val present = info?.settings
    var type by mutableStateOf(type)
    var name by mutableStateOf(present?.name.orEmpty())
    var url by mutableStateOf(present?.url.orEmpty())
    var hasApiKey by mutableStateOf(present != null && present.username == null)
    var username by mutableStateOf(present?.username.orEmpty())

    /** The server never tells the present one. */
    var secret by mutableStateOf("")
    var category by mutableStateOf(present?.category ?: DOWNLOAD_CLIENT_CATEGORY_DEFAULT)
    var folder by mutableStateOf(present?.folder.orEmpty())
    var ratioGoal by mutableStateOf(present?.ratioGoal?.toString().orEmpty())
    var seedDaysGoal by mutableStateOf(present?.seedMinutesGoal?.let { formatDays(it) }.orEmpty())
    var seeds by mutableStateOf(present?.seeds ?: true)
    var seedsPrivate by mutableStateOf(present?.seedsPrivate ?: true)
    var removesFinished by mutableStateOf(present?.removesFinished ?: true)
    val mappings = mutableStateListOf<MappingFields>().apply { present?.pathMappings?.forEach { add(MappingFields(it)) } }

    val usesApiKey get() = type == DownloadClientType.SABNZBD || hasApiKey

    /** SABnzbd only knows the folder of a category. */
    val hasOwnFolder get() = type == DownloadClientType.QBITTORRENT
    val displayName get() = name.trim().ifEmpty { type.label }

    /** Usenet has nothing to share. */
    val canSeed get() = type.protocol == DownloadProtocol.TORRENT
    val hasSeedingGoal get() = canSeed && seeds

    /** The days are rounded, so what nobody has changed stays as it is. */
    private val seedMinutes: Int?
        get() {
            val saved = present?.seedMinutesGoal
            if (saved != null && seedDaysGoal == formatDays(saved)) return saved
            return seedDaysGoal.toAmount()?.let { (it * MINUTES_OF_DAY).roundToInt().coerceAtLeast(1) }
        }
    val hasWrongGoal get() = hasSeedingGoal &&
        ((ratioGoal.isNotBlank() && ratioGoal.toAmount() == null) || (seedDaysGoal.isNotBlank() && seedMinutes == null))

    /** A saved password isn't an API key. */
    private val isOtherLogin get() = present != null && usesApiKey != (present.username == null)
    private val isOtherServer get() = present != null && (type != present.type || url.origin != present.url.origin)
    val hasSavedSecret get() = info != null && info.hasSecret && !info.needsSecret && !isOtherLogin && !isOtherServer

    /** The saved one is only sent to the server that it was entered for. */
    val needsSecretAgain get() = info != null && info.hasSecret && !info.needsSecret && !isOtherLogin && isOtherServer
    val isComplete get() = url.isNotBlank() && (!usesApiKey || hasSavedSecret || secret.isNotBlank())

    /** @param isEnabled can be changed next to the form. */
    fun toBody(isEnabled: Boolean): DownloadClientBody {
        val base = present ?: DownloadClientSettings(type, displayName, url = url)
        val settings = base.with(
            type = type,
            name = displayName,
            isEnabled = isEnabled,
            url = url.trim(),
            username = if (usesApiKey) null else username.trim(),
            category = category.trim().ifEmpty { DOWNLOAD_CLIENT_CATEGORY_DEFAULT },
            folder = folder.trim().takeIf { it.isNotEmpty() && hasOwnFolder },
            pathMappings = mappings.filterNot { it.isEmpty }.map { PathMapping(it.client.trim(), it.server.trim()) },
            // They come back when it's seeded again.
            ratioGoal = if (hasSeedingGoal) ratioGoal.toAmount() else present?.ratioGoal.takeIf { canSeed },
            seedMinutesGoal = if (hasSeedingGoal) seedMinutes else present?.seedMinutesGoal.takeIf { canSeed },
            seeds = seeds || !canSeed,
            seedsPrivate = seedsPrivate || !canSeed,
            removesFinished = removesFinished,
        )
        val isUseless = info != null && info.hasSecret && (isOtherLogin || info.needsSecret)
        return DownloadClientBody(settings, secret.ifEmpty { if (isUseless) "" else null }, info?.id)
    }
}

private const val MINUTES_OF_DAY = 24 * 60

/** Without decimals that say nothing. */
private fun formatDays(minutes: Int): String = ((minutes * 100.0 / MINUTES_OF_DAY).roundToInt() / 100.0).toString()

/** With a comma or a period. Null when it's no positive number. */
private fun String.toAmount(): Double? = trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }

/** @param info null to add one. */
@Composable
private fun DownloadClientForm(
    info: DownloadClientInfo?,
    others: List<DownloadClientInfo>,
    onCancel: (() -> Unit)?,
    onSaved: (DownloadClientInfo) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val fields = remember {
        val missing = DownloadClientType.entries.firstOrNull { type -> others.none { it.settings.type == type } }
        DownloadClientFields(info, info?.settings?.type ?: missing ?: DownloadClientType.entries.first())
    }
    val present by rememberUpdatedState(info)
    var isBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var check by remember { mutableStateOf<DownloadClientCheck?>(null) }

    fun request(
        failure: String,
        send: suspend (DownloadClientBody) -> Unit,
    ) {
        if (isBusy || !fields.isComplete) return
        check = null
        error = null
        if (fields.mappings.any { it.isIncomplete }) {
            error = "Enter both folders for each path mapping."
            return
        }
        if (fields.hasWrongGoal) {
            error = "Enter a number above 0 for each seeding goal, or leave it empty."
            return
        }
        isBusy = true
        scope.launch {
            try {
                send(fields.toBody(isEnabled = present?.settings?.isEnabled ?: true))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = "$failure ${e.explanation}"
            } finally {
                isBusy = false
            }
        }
    }

    Form(attrs = {
        classes("as-download-client-form")
        attr("aria-label", if (info == null) "Add a download client" else "Edit ${info.settings.name}")
        onSubmit {
            it.preventDefault()
            request("Couldn't save the download client.") { body ->
                onSaved(
                    if (info == null) {
                        client.serverDownloads.createClient(body)
                    } else {
                        client.serverDownloads.updateClient(info.id, body)
                    },
                )
            }
        }
    }) {
        H4({ classes("as-setting-label") }) { Text(if (info == null) "Add a download client" else "Edit ${info.settings.name}") }
        if (info == null) {
            SelectRow(
                label = "Client",
                description = if (fields.type.protocol == DownloadProtocol.TORRENT) "For torrents" else "For Usenet",
                options = DownloadClientType.entries.map { it to it.label },
                selected = fields.type,
                isEnabled = !isBusy,
            ) {
                fields.type = it
                fields.secret = ""
            }
        }
        LoginFields(fields, isEnabled = !isBusy)
        Disclosure("Advanced") { AdvancedFields(fields) }
        val replaced = others.filter { it.settings.isEnabled && it.settings.type?.protocol == fields.type.protocol }
        if (replaced.isNotEmpty() && info?.settings?.isEnabled != false) {
            val kind = if (fields.type.protocol == DownloadProtocol.TORRENT) "torrents" else "Usenet"
            val names = replaced.joinToString { it.settings.name }
            FormMessage("Saving turns off $names, as only one client for $kind can be on.", isError = false)
        }
        error?.let { FormMessage(it, isError = true) }
        check?.let { CheckResult(it, fields.displayName, fields.type, fields.category) }
        Div({ classes("d-flex", "flex-wrap", "gap-2", "mt-3") }) {
            Button({
                type(ButtonType.Submit)
                classes("as-btn-primary")
                if (isBusy || !fields.isComplete) disabled()
            }) { Text("Save") }
            SettingsButton(if (isBusy) "Working…" else "Test", "Test these settings", !isBusy && fields.isComplete) {
                request("Couldn't test the download client.") { check = client.check(it) }
            }
            if (onCancel != null) SettingsButton("Cancel", isEnabled = !isBusy, onClick = onCancel)
        }
    }
}

@Composable
private fun LoginFields(
    fields: DownloadClientFields,
    isEnabled: Boolean,
) {
    val isTorrentClient = fields.type == DownloadClientType.QBITTORRENT
    FormField(
        label = "Address",
        value = fields.url,
        example = "http://192.168.1.10:8080",
        type = InputType.Url,
    ) { fields.url = it }
    if (isTorrentClient) {
        SelectRow(
            label = "Sign in with",
            description = if (fields.hasApiKey) "Needs qBittorrent 5.2 or later" else null,
            options = listOf(false to "Username and password", true to "API key"),
            selected = fields.hasApiKey,
            isEnabled = isEnabled,
        ) {
            fields.hasApiKey = it
            fields.secret = ""
        }
        if (!fields.usesApiKey) FormField("Username", fields.username) { fields.username = it }
    }
    FormField(
        label = if (fields.usesApiKey) "API key" else "Password",
        value = fields.secret,
        hint = if (isTorrentClient) null else "In SABnzbd under Config > General",
        example = when {
            fields.hasSavedSecret -> "Saved. Enter a new one to replace it."
            fields.needsSecretAgain -> "Enter it again for this address"
            else -> null
        },
        type = InputType.Password,
    ) { fields.secret = it }
}

@Composable
private fun AdvancedFields(fields: DownloadClientFields) {
    val client = fields.type.label
    FormField("Name", fields.name, example = client, maxLength = DOWNLOAD_CLIENT_NAME_LENGTH_MAX) { fields.name = it }
    FormField(
        label = "Category",
        value = fields.category,
        hint = "Downloads added here get this category in $client.",
        example = DOWNLOAD_CLIENT_CATEGORY_DEFAULT,
    ) { fields.category = it }
    if (fields.hasOwnFolder) {
        FormField(
            label = "Download folder",
            value = fields.folder,
            hint = "The path that $client uses. Leave it empty to use the folder of the category.",
            example = "/downloads",
        ) { fields.folder = it }
    }
    if (fields.canSeed) {
        SelectRow(
            label = "After the download",
            description = if (fields.seeds) {
                "Torrents are shared with others until they reach a goal."
            } else {
                "Torrents are stopped as soon as they're complete, also those that are seeding now."
            },
            options = listOf(true to "Seed", false to "Don't seed"),
            selected = fields.seeds,
            isEnabled = true,
        ) { fields.seeds = it }
        if (!fields.seeds) {
            SettingsToggleRow(
                label = "Also for private trackers",
                description = "Most of them require seeding, so this can cost you your account there.",
                checked = !fields.seedsPrivate,
            ) { fields.seedsPrivate = !it }
        }
    }
    if (fields.hasSeedingGoal) {
        FormField(
            label = "Seed until this ratio",
            value = fields.ratioGoal,
            hint = "A torrent has finished seeding when it reaches the ratio or the time. If both are empty, that's a ratio of 1 or " +
                "7 days. Torrents of private trackers seed until you remove them.",
            example = "1",
        ) { fields.ratioGoal = it }
        FormField("Seed for this many days", fields.seedDaysGoal, example = "7") { fields.seedDaysGoal = it }
    }
    SettingsToggleRow(
        label = "Remove finished downloads",
        description = when {
            fields.hasSeedingGoal -> {
                "Removes torrents that are in your library and have reached their seeding goal, with their files in the download folder."
            }

            fields.canSeed -> {
                "Removes torrents with their files in the download folder once everything in them is in your library."
            }

            else -> {
                "Removes downloads from the history of $client once they're in your library."
            }
        },
        checked = fields.removesFinished,
    ) { fields.removesFinished = it }
    Div({ classes("mb-3") }) {
        Div({ classes("as-setting-label") }) { Text("Path mapping") }
        Small({ classes("d-block", "text-secondary", "mb-2") }) {
            Text("Only needed if $client runs on another computer or in a container and its folders have other paths there.")
        }
        fields.mappings.forEach { mapping ->
            key(mapping) {
                Div({ classes("as-path-mapping") }) {
                    PathField("Path in $client", mapping.client, "/downloads") { mapping.client = it }
                    PathField("Path on this server", mapping.server, "/mnt/downloads") { mapping.server = it }
                    IconButton("bi-trash", "Remove path mapping") { fields.mappings.remove(mapping) }
                }
            }
        }
        SettingsButton("Add path mapping") { fields.mappings += MappingFields() }
    }
}

@Composable
private fun PathField(
    label: String,
    value: String,
    example: String,
    onValue: (String) -> Unit,
) {
    Label(attrs = {}) {
        Text(label)
        Input(InputType.Text) {
            value(value)
            placeholder(example)
            attr("autocomplete", "off")
            attr("autocapitalize", "off")
            attr("spellcheck", "false")
            classes("form-control", "mt-1")
            onInput { onValue(it.value) }
        }
    }
}

@Composable
internal fun FormField(
    label: String,
    value: String,
    hint: String? = null,
    example: String? = null,
    type: InputType<String> = InputType.Text,
    maxLength: Int? = null,
    /** Why the value can't be saved. */
    problem: String? = null,
    onValue: (String) -> Unit,
) {
    Label(attrs = { classes("d-block", "my-3") }) {
        Span({ classes("as-setting-label") }) { Text(label) }
        Input(type) {
            value(value)
            if (example != null) placeholder(example)
            // It isn't a login of the user, so the browser must not fill it in or offer to save it.
            attr("autocomplete", if (type == InputType.Password) "new-password" else "off")
            attr("autocapitalize", "off")
            attr("spellcheck", "false")
            if (maxLength != null) maxLength(maxLength)
            classes("form-control", "mt-1")
            if (problem != null) attr("aria-invalid", "true")
            onInput { onValue(it.value) }
        }
        if (problem != null) Div({ classes("as-setting-problem") }) { Text(problem) }
        if (hint != null) Small({ classes("d-block", "text-secondary") }) { Text(hint) }
    }
}

/** A client that can't be asked is also a result. */
private suspend fun AnyStreamClient.check(body: DownloadClientBody): DownloadClientCheck =
    try {
        serverDownloads.checkClient(body)
    } catch (e: ServerDownloadsException) {
        DownloadClientCheck(isWorking = false, problem = e.problem)
    }

private fun DownloadClientSettings.with(
    type: DownloadClientType? = this.type,
    name: String = this.name,
    isEnabled: Boolean = this.isEnabled,
    url: String = this.url,
    username: String? = this.username,
    category: String = this.category,
    folder: String? = this.folder,
    pathMappings: List<PathMapping> = this.pathMappings,
    ratioGoal: Double? = this.ratioGoal,
    seedMinutesGoal: Int? = this.seedMinutesGoal,
    seeds: Boolean = this.seeds,
    seedsPrivate: Boolean = this.seedsPrivate,
    removesFinished: Boolean = this.removesFinished,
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
    seeds = seeds,
    seedsPrivate = seedsPrivate,
    metadataLimitMinutes = metadataLimitMinutes,
    startLimitMinutes = startLimitMinutes,
    stalledLimitMinutes = stalledLimitMinutes,
    removesFinished = removesFinished,
)

/** The server only explains what is wrong with the settings themselves. */
private val Throwable.explanation: String
    get() {
        val isExplained = (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.UnprocessableEntity
        return message?.takeIf { isExplained && it.isNotBlank() } ?: downloadsExplanation()
    }
