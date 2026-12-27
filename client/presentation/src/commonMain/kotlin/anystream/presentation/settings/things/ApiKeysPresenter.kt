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
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.api.API_KEY_NAME_LENGTH_MAX
import anystream.models.api.ApiKeyInfo
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.presentation.account.details
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormValues
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.HttpStatusCode
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val GONE = "This API key no longer exists."

private const val NAME = "name"
private const val ACCESS = "access"
private const val EXPIRY = "expiry"
private const val READ = "read"
private const val WRITE = "write"

private val FIELDS = listOf(
    FormField(
        SettingField(NAME, SettingFieldType.TEXT, "Name", example = "Home Assistant"),
        isRequired = true,
        requiredText = "Enter a name.",
        maxLength = API_KEY_NAME_LENGTH_MAX,
    ),
    choiceField(
        ACCESS,
        "Access",
        listOf(SettingOption(READ, "Read-only"), SettingOption(WRITE, "Read and write")),
        help = "Keys can't do more than your account or change your password.",
    ),
    choiceField(
        EXPIRY,
        "Expires",
        listOf(
            SettingOption("", "Never"),
            SettingOption("30", "In 30 days"),
            SettingOption("90", "In 90 days"),
            SettingOption("365", "In 1 year"),
        ),
    ),
)

private val DEFAULTS = mapOf(NAME to valueOf(""), ACCESS to valueOf(READ), EXPIRY to valueOf(""))

private class LoadedKeys(
    val keys: List<ApiKeyInfo>,
)

/** The keys of the user for other apps. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.API_KEY)
@SingleIn(AppScope::class)
@Inject
class ApiKeysPresenter(
    private val client: AnyStreamClient,
    private val steps: StepsPresenter,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { LoadedKeys(client.user.getApiKeys()) }
        val keys = state.content?.keys
        val key = keys?.find { it.id == props.openId }
        state.CloseWhenMissing(props, isKnown = key != null, GONE)
        return state.toModel(
            props = props,
            items = keys?.map { state.item(it) },
            emptyTitle = "No API keys",
            emptyText = "Other apps can use your account with an API key.",
            add = addAction(props, "Create API key"),
            open = key?.let { state.page(it) },
            steps = if (props.openId == NEW_THING) produceSteps(props, state) else null,
        )
    }

    @Composable
    private fun produceSteps(
        props: ThingsProps,
        state: ThingsState<*>,
    ): StepsModel {
        val (name, access, expiry) = FIELDS
        val forms = listOf(
            FormStep(NAME, "What's this key for?", fields = listOf(name)),
            FormStep(ACCESS, "Access", fields = listOf(access)),
            FormStep(EXPIRY, "When does it expire?", fields = listOf(expiry)),
        )
        return steps.model(
            StepsProps(
                id = "api-key",
                title = "Create API key",
                steps = { forms },
                values = DEFAULTS,
                finish = "Create key",
                onFinish = { changes -> create(changes).also { state.reload() } },
                onClose = props.onClose,
                isOneForm = props.isOneForm,
                onLateProblem = state::tellProblem,
                numbers = props.numbers,
            ),
        )
    }

    private suspend fun create(changes: List<SettingChange>): StepsResult {
        val values = FormValues(FIELDS, DEFAULTS, changes)
        val body = CreateApiKeyBody(
            name = values.text(NAME).trim(),
            isReadOnly = values.text(ACCESS) != WRITE,
            expiresAt = values.number(EXPIRY)?.let { Clock.System.now() + it.days },
        )
        val created = try {
            client.user.createApiKey(body)
        } catch (e: AnyStreamClientException) {
            // The server explains it, for example that the user has to sign in with their password.
            val reason = e.message.takeIf { e.response?.status == HttpStatusCode.Forbidden && it.isNotBlank() && !it.startsWith("403") }
            return StepsResult.Failed(StepProblem(reason ?: e.explanation ?: throw e))
        }
        return StepsResult.Done(
            StepsEnd(
                title = "Your new key",
                text = "Copy it now. It won't be shown again.",
                secret = created.key,
                lostText = "The API key was created, but you didn't see it. Revoke it and create another one.",
            ),
        )
    }

    private fun ThingsState<LoadedKeys>.item(key: ApiKeyInfo) =
        ThingItem(
            id = key.id,
            title = key.name,
            text = key.details(Clock.System.now()),
            state = if (key.hasExpired) ThingState.OFF else ThingState.NORMAL,
            icon = "key",
            actions = listOf(revoke(key)),
        )

    private fun ThingsState<LoadedKeys>.page(key: ApiKeyInfo) =
        ThingPage(
            id = key.id,
            title = key.name,
            text = key.details(Clock.System.now()),
            icon = "key",
            groups = listOf(
                ThingGroup(
                    title = null,
                    help = null,
                    rows = listOf(
                        ThingRow.Info("Access", if (key.isReadOnly) "Read-only" else "Read and write"),
                        ThingRow.Info("Expires", key.expiresAt?.toDateText() ?: "Never"),
                        ThingRow.Info("Last used", key.lastUsedAt?.toDayAndTime()?.replaceFirstChar(Char::uppercase) ?: "Never"),
                    ),
                ),
                dangerGroup(revoke(key)),
            ),
            question = question,
            actions = listOf(revoke(key)),
        )

    private fun ThingsState<LoadedKeys>.revoke(key: ApiKeyInfo) =
        ThingAction("revoke", "Revoke API key", icon = "trash", isDangerous = true) {
            ask("Revoke ${key.name}?", "Apps that use it will stop working.", "Revoke") {
                client.user.deleteApiKey(key.id)
                close("API key revoked")
            }
        }
}

private val ApiKeyInfo.hasExpired: Boolean get() = expiresAt.let { it != null && it <= Clock.System.now() }
