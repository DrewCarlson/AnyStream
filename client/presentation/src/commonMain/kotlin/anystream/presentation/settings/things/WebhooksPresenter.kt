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
import anystream.client.AnyStreamClientException
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingRejection
import anystream.models.api.WEBHOOK_NAME_LENGTH_MAX
import anystream.models.api.WEBHOOK_URL_LENGTH_MAX
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookEvent
import anystream.models.api.WebhookInfo
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import io.ktor.http.parseUrl

private const val GONE = "This webhook no longer exists."

private const val ON = "on"
private const val URL = "url"
private const val EVENTS = "events"
private const val NAME = "name"
private const val TEST = "test"

private val WEB_ADDRESS = Regex("https?://[^/?#\\s]\\S*", RegexOption.IGNORE_CASE)

private val WebhookEvent.label: String
    get() = when (this) {
        WebhookEvent.PLAYBACK_STARTED -> "Playback started"
        WebhookEvent.PLAYBACK_PAUSED -> "Playback paused"
        WebhookEvent.PLAYBACK_RESUMED -> "Playback resumed"
        WebhookEvent.PLAYBACK_STOPPED -> "Playback stopped"
        WebhookEvent.PLAYBACK_WATCHED -> "Title watched"
        WebhookEvent.TITLES_ADDED -> "Titles added"
        WebhookEvent.USER_NEW_DEVICE -> "Sign-in on a new device"
        WebhookEvent.JOB_FAILED -> "Server task failed"
        WebhookEvent.DOWNLOAD_STARTED -> "Download started"
        WebhookEvent.DOWNLOAD_IMPORTED -> "Download imported"
        WebhookEvent.DOWNLOAD_FAILED -> "Download failed"
        WebhookEvent.DOWNLOAD_NEEDS_ATTENTION -> "Download needs attention"
        WebhookEvent.RELEASES_SUGGESTED -> "Releases suggested"
        WebhookEvent.REQUEST_CREATED -> "Title requested"
    }

private val urlField = FormField(
    SettingField(URL, SettingFieldType.TEXT, "Address", example = "http://192.168.1.10:8123/api/webhook/"),
    kind = FieldKind.URL,
    isRequired = true,
    requiredText = "Enter an address.",
    maxLength = WEBHOOK_URL_LENGTH_MAX,
    check = { value, _ -> if (WEB_ADDRESS.matches(value)) null else "Enter an address that starts with http:// or https://" },
)

private val eventsField = FormField(
    SettingField(EVENTS, SettingFieldType.CHOICES, "Events", options = WebhookEvent.entries.map { SettingOption(it.name, it.label) }),
    isRequired = true,
    requiredText = "Choose at least one event",
)

/** The one that is used when the field stays empty. */
private fun nameField(url: String) =
    FormField(
        SettingField(NAME, SettingFieldType.TEXT, "Name", example = suggestName(url)),
        maxLength = WEBHOOK_NAME_LENGTH_MAX,
    )

private fun suggestName(url: String): String = parseUrl(url.trim())?.host?.ifEmpty { null }?.take(WEBHOOK_NAME_LENGTH_MAX) ?: "Webhook"

private val NEW_VALUES = mapOf(
    URL to valueOf(""),
    EVENTS to valueOf(listOf(WebhookEvent.TITLES_ADDED.name)),
    NAME to valueOf(""),
)

private class LoadedWebhooks(
    val webhooks: List<WebhookInfo>,
)

/** Other apps that are told what happens on the server. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.WEBHOOK)
@SingleIn(AppScope::class)
@Inject
class WebhooksPresenter(
    private val client: AnyStreamClient,
    private val forms: SettingFormPresenter,
    private val steps: StepsPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { LoadedWebhooks(client.admin.getWebhooks()) }
        val tests = remember(props.openId) { mutableStateMapOf<String, SettingActionResult>() }
        val webhooks = state.content?.webhooks
        val webhook = webhooks?.find { it.id == props.openId }
        state.CloseWhenMissing(props, isKnown = webhook != null, GONE)
        return state.toModel(
            props = props,
            items = webhooks?.map { state.item(it, tests) },
            emptyTitle = "No webhooks",
            emptyText = "Webhooks tell other apps what happens on this server.",
            add = addAction(props, "Add webhook"),
            open = webhook?.let {
                val form = produceForm(props, state, it)
                state.page(props, it, tests, form)
            },
            steps = if (props.openId == NEW_THING) produceSteps(props, state) else null,
        )
    }

    @Composable
    private fun produceSteps(
        props: ThingsProps,
        state: ThingsState<*>,
    ): StepsModel =
        steps.model(
            StepsProps(
                id = "webhook",
                title = "Add webhook",
                steps = { values ->
                    listOf(
                        FormStep(URL, "Where should messages go?", fields = listOf(urlField)),
                        FormStep(EVENTS, "Which events?", fields = listOf(eventsField)),
                        FormStep(NAME, "Name", fields = listOf(nameField(values.text(URL)))),
                    )
                },
                values = NEW_VALUES,
                finish = "Add webhook",
                onFinish = { changes -> create(changes).also { state.reload() } },
                onClose = props.onClose,
                isOneForm = props.isOneForm,
                onLateProblem = state::tellProblem,
                numbers = props.numbers,
            ),
        )

    private suspend fun create(changes: List<SettingChange>): StepsResult {
        val values = FormValues(listOf(urlField, eventsField, nameField("")), NEW_VALUES, changes)
        val url = values.text(URL).trim()
        val body = WebhookBody(values.text(NAME).trim().ifEmpty { suggestName(url) }, url, values.events)
        val created = try {
            client.admin.createWebhook(body)
        } catch (e: AnyStreamClientException) {
            return StepsResult.Refused(refused(URL, e.explanation ?: throw e))
        }
        return StepsResult.Done(
            StepsEnd(
                title = "Webhook added",
                text = "This is the secret for ${created.webhook.name}. Use it to verify that messages come from this server. " +
                    "It won't be shown again.",
                secret = created.secret,
                lostText = "The webhook was added, but you didn't see its secret. To get one, delete it and add it again.",
            ),
        )
    }

    @Composable
    private fun produceForm(
        props: ThingsProps,
        state: ThingsState<LoadedWebhooks>,
        webhook: WebhookInfo,
    ): SettingFormModel? {
        val topic = (if (props.isOneForm) "all" else state.topic) ?: return null
        val name = nameField(webhook.url)
        val (title, fields) = when (topic) {
            "all" -> webhook.name to listOf(switchField(ON, "On"), urlField, eventsField, name)
            URL -> "Address" to listOf(urlField)
            EVENTS -> "Events" to listOf(eventsField)
            NAME -> "Name" to listOf(name)
            else -> return null
        }
        val values = mapOf(
            ON to valueOf(webhook.isEnabled),
            URL to valueOf(webhook.url),
            EVENTS to valueOf(WebhookEvent.entries.filter { it in webhook.events }.map { it.name }),
            NAME to valueOf(webhook.name),
        )
        return forms.thingForm(props, state, topic, title, fields, values) { changes ->
            state.saveForm(GONE, changes.changedField) { save(webhook, FormValues(fields, values, changes)) }
        }
    }

    private suspend fun save(
        webhook: WebhookInfo,
        values: FormValues,
    ): SettingRejection? {
        val url = if (values.isChanged(URL)) values.text(URL).trim() else webhook.url
        update(
            webhook = webhook,
            name = if (values.isChanged(NAME)) values.text(NAME).trim().ifEmpty { suggestName(url) } else webhook.name,
            url = url,
            // The server can have some that this version doesn't know.
            events = if (values.isChanged(EVENTS)) values.events else null,
            isEnabled = if (values.isChanged(ON)) values.isOn(ON) else webhook.isEnabled,
        )
        return null
    }

    private suspend fun update(
        webhook: WebhookInfo,
        name: String = webhook.name,
        url: String = webhook.url,
        events: Set<WebhookEvent>? = null,
        isEnabled: Boolean = webhook.isEnabled,
    ) {
        try {
            client.admin.updateWebhook(webhook.id, WebhookBody(name, url, events, isEnabled))
        } catch (e: AnyStreamClientException) {
            // Older servers want them each time. They have no events that this version doesn't know.
            if (events != null || webhook.events.isEmpty() || e.response?.status != HttpStatusCode.UnprocessableEntity) throw e
            client.admin.updateWebhook(webhook.id, WebhookBody(name, url, webhook.events, isEnabled))
        }
    }

    private fun ThingsState<LoadedWebhooks>.item(
        webhook: WebhookInfo,
        tests: MutableMap<String, SettingActionResult>,
    ) = ThingItem(
        id = webhook.id,
        title = webhook.name,
        text = webhook.status,
        state = webhook.state,
        icon = "broadcast",
        actions = listOf(test(webhook, tests, isToldInRow = false), turn(webhook), delete(webhook)),
        words = listOf(webhook.url),
    )

    private fun ThingsState<LoadedWebhooks>.page(
        props: ThingsProps,
        webhook: WebhookInfo,
        tests: MutableMap<String, SettingActionResult>,
        form: SettingFormModel?,
    ): ThingPage {
        val test = test(webhook, tests, isToldInRow = !props.isOneForm)
        val events = WebhookEvent.entries.filter { it in webhook.events }.joinToString { it.label }
        val groups = listOf(
            ThingGroup(
                title = null,
                help = null,
                rows = listOf(
                    switchRow(ON, "On", null, webhook.isEnabled) { update(webhook, isEnabled = it) },
                    topicRow(URL, "Address", webhook.url, isMono = true),
                    topicRow(EVENTS, "Events", events.ifEmpty { "None" }),
                    topicRow(NAME, "Name", webhook.name),
                    ThingRow.Run(test, tests[webhook.id] ?: findProblem(TEST)?.let(::failed)),
                ),
            ),
            dangerGroup(delete(webhook)),
        )
        return ThingPage(
            id = webhook.id,
            title = webhook.name,
            text = webhook.status,
            icon = "broadcast",
            warning = webhook.warning,
            groups = if (props.isOneForm) emptyList() else groups,
            form = form,
            question = question,
            actions = listOf(test, delete(webhook)),
        )
    }

    private fun ThingsState<LoadedWebhooks>.test(
        webhook: WebhookInfo,
        tests: MutableMap<String, SettingActionResult>,
        isToldInRow: Boolean,
    ) = ThingAction(TEST, "Send a test", icon = "send", isBusy = isBusy(TEST)) {
        tests.remove(webhook.id)
        run(TEST) {
            val problem = client.admin.testWebhook(webhook.id).problem
            val result = SettingActionResult(problem == null, problem ?: "The test was delivered")
            if (isToldInRow) tests[webhook.id] = result else tell(result.text, isError = !result.isSuccessful)
        }
    }

    private fun ThingsState<LoadedWebhooks>.turn(webhook: WebhookInfo) =
        ThingAction("turn", if (webhook.isEnabled) "Turn off" else "Turn on", icon = "power", isBusy = isBusy(ON)) {
            runExplained(ON) { update(webhook, isEnabled = !webhook.isEnabled) }
        }

    private fun ThingsState<LoadedWebhooks>.delete(webhook: WebhookInfo) =
        ThingAction("delete", "Delete webhook", icon = "trash", isDangerous = true) {
            ask("Delete ${webhook.name}?", DELETE_TEXT, "Delete") {
                client.admin.deleteWebhook(webhook.id)
                close("Webhook deleted")
            }
        }
}

private val FormValues.events: Set<WebhookEvent>
    get() = list(EVENTS).mapNotNullTo(mutableSetOf()) { name -> WebhookEvent.entries.find { it.name == name } }

private val WebhookInfo.state: ThingState
    get() = when {
        hasGivenUp -> ThingState.WARNING
        !isEnabled -> ThingState.OFF
        lastResult?.problem != null -> ThingState.WARNING
        else -> ThingState.NORMAL
    }

private val WebhookInfo.warning: String?
    get() = when {
        hasGivenUp -> "Turned off because too many deliveries in a row failed."
        isEnabled -> lastResult?.problem?.let { "The last message didn't arrive. $it" }
        else -> null
    }

/** Like "Last sent today, 14:10 (Titles added)". */
private val WebhookInfo.status: String
    get() {
        if (!isEnabled) return "Turned off"
        val last = lastResult ?: return "Nothing sent yet"
        val time = last.sentAt.toDayAndTime()
        return if (last.problem == null) "Last sent $time (${last.event?.label ?: "Test"})" else "Failed $time"
    }
