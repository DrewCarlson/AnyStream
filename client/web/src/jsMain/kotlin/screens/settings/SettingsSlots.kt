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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.activity.BiIcon
import anystream.presentation.account.AccountScreenModel
import anystream.presentation.account.AccountScreenPresenter
import anystream.presentation.account.AccountScreenProps
import anystream.presentation.account.ScrobblingModel
import anystream.presentation.account.TwoStepState
import anystream.screens.OwnReports
import anystream.screens.settings.sections.AutomationContent
import anystream.screens.settings.sections.HardwareCards
import anystream.screens.settings.sections.HomeRowsContent
import anystream.screens.settings.sections.ImportContent
import anystream.screens.settings.sections.PasswordDialog
import anystream.screens.settings.sections.ProgramImportContent
import anystream.screens.settings.sections.ScrobblingContent
import anystream.screens.settings.sections.SubtitlePreview
import anystream.screens.settings.sections.TwoStepDialog
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** The group with the style of the subtitles. */
internal const val SUBTITLE_STYLE = "device.subtitles"
private const val HELP_ADDRESS = "https://docs.anystream.dev"
private const val SOURCE_ADDRESS = "https://github.com/DrewCarlson/AnyStream"

/** What a described page leaves to this client. Its titles are drawn by the page. */
@Composable
internal fun SettingsSlot(
    name: String,
    serverVersion: String? = null,
) {
    when (name) {
        "account.sign-in" -> SignIn(accountModel())
        "account.connections" -> Connections(accountModel().scrobbling)
        "home.rows" -> HomeRowsContent()
        "transcoding.cards" -> HardwareCards()
        "import" -> ImportContent()
        "downloads.automatic" -> AutomationContent()
        "program-imports" -> ProgramImportContent()
        "help" -> Help(serverVersion)
    }
}

@Composable
private fun accountModel(): AccountScreenModel {
    val client = LocalAnyStreamClient.current
    return remember(client) { AccountScreenPresenter(client) }.model(AccountScreenProps)
}

@Composable
private fun Connections(model: ScrobblingModel) {
    if (model.connections.isEmpty()) NothingHere() else ScrobblingContent(model)
}

@Composable
private fun SignIn(model: AccountScreenModel) {
    val twoStep = model.twoStep.state
    if (!model.hasPassword && twoStep == null) return NothingHere()
    if (model.hasPassword) {
        val changed = model.passwordResult?.takeIf { it.isChanged }
        SignInRow("Change password", hint = changed?.message) { close -> PasswordDialog(model, close) }
    }
    if (twoStep != null) {
        val value = when (twoStep) {
            is TwoStepState.On, is TwoStepState.RecoveryCodes -> "On"
            TwoStepState.Off, is TwoStepState.Confirming -> "Off"
            TwoStepState.FailedToLoad -> null
        }
        SignInRow("Two-step login", value) { close -> TwoStepDialog(model.twoStep, twoStep, close) }
    }
}

@Composable
private fun SignInRow(
    title: String,
    value: String? = null,
    hint: String? = null,
    dialog: @Composable (onClose: () -> Unit) -> Unit,
) {
    var isOpen by remember { mutableStateOf(false) }
    Button({
        classes("as-setting-row")
        attr("type", "button")
        attr("aria-haspopup", "dialog")
        onClick { isOpen = true }
    }) {
        Span({ classes("as-setting-text") }) {
            Span({ classes("as-setting-label", "d-block") }) { Text(title) }
            Span({
                classes("as-setting-hint", "d-block")
                attr("role", "status")
            }) { if (hint != null) Text(hint) }
        }
        if (value != null) Span({ classes("as-setting-value") }) { Text(value) }
        BiIcon("bi-chevron-right", listOf("as-row-chevron"))
    }
    if (isOpen) dialog { isOpen = false }
}

/** The styles hide the group that it is in, which has the title. */
@Composable
private fun NothingHere() {
    Span({
        classes("as-things-forbidden")
        attr("hidden", "")
    })
}

@Composable
private fun Help(serverVersion: String?) {
    ExternalRow("Documentation", HELP_ADDRESS)
    ExternalRow("Source code", SOURCE_ADDRESS)
    if (serverVersion != null) {
        Div({ classes("as-setting-row") }) {
            Div({ classes("as-setting-text", "as-setting-label") }) { Text("Version") }
            Span({ classes("as-setting-value") }) { Text(serverVersion) }
        }
    }
    SettingsSubheading("Your problem reports")
    OwnReports()
}

@Composable
private fun ExternalRow(
    title: String,
    address: String,
) {
    A(address, {
        classes("as-setting-row")
        attr("target", "_blank")
        attr("rel", "noopener noreferrer")
        attr("aria-label", "$title, opens in a new tab")
    }) {
        Div({ classes("as-setting-text", "as-setting-label") }) { Text(title) }
        BiIcon("bi-box-arrow-up-right")
    }
}

/** Drawn again with the rows below it, which tell about changes. The preferences don't. */
@NonRestartableComposable
@Composable
internal fun CurrentSubtitleStyle() {
    SubtitlePreview(LocalAnyStreamClient.current.playbackPreferences.subtitles.style)
}
