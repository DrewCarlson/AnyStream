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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.api.SettingView
import anystream.presentation.core.LastLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val CHANGE_FAILED = "Couldn't change the setting. Try again."

@Composable
internal fun settings(
    client: AnyStreamClient,
    lastLoaded: LastLoaded,
    actions: ServerActions,
): ServerScreenModel.Settings {
    val scope = rememberCoroutineScope()
    val content = lastLoaded.rememberServerContent { client.settings.list().filter { it.isUsed } }
    LaunchedEffect(content) { content.load() }
    var editedKey by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun change(
        setting: SettingView,
        request: suspend () -> SettingView,
    ) {
        actions.run(CHANGE_FAILED) {
            error = null
            try {
                val changed = request()
                content.replace(content.value.orEmpty().map { if (it.key == changed.key) changed else it })
                if (editedKey == setting.key) editedKey = null
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val rejection = e.settingRejection()
                if (editedKey == setting.key) {
                    // What was entered can be corrected there.
                    error = rejection ?: CHANGE_FAILED
                    null
                } else {
                    rejection?.let { "Couldn't change ${setting.label}. $it" } ?: CHANGE_FAILED
                }
            }
        }
    }

    fun save(
        setting: SettingView,
        text: String,
    ) = change(setting) { client.settings.update(setting.key, setting.toValue(text)) }

    val edited = content.value?.firstOrNull { it.key == editedKey }
    return ServerScreenModel.Settings(
        settings = content.value,
        hasFailed = content.hasFailed,
        isBusy = actions.isRunning,
        edit = edited?.let { setting ->
            SettingEdit(
                setting = setting,
                error = error,
                onSave = { save(setting, it) },
                onReset = if (setting.value == setting.defaultValue) {
                    null
                } else {
                    { change(setting) { client.settings.reset(setting.key) } }
                },
                onDismiss = { editedKey = null },
            )
        },
        feedback = actions.feedback,
        onChange = ::save,
        onEdit = { setting ->
            error = null
            editedKey = setting.key
        },
        onRetry = { scope.launch { content.load() } },
    )
}
