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
package anystream.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.client.api.SettingsConnection
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingGroupModel
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingResult
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.pages.SettingSearchModel
import anystream.presentation.settings.pages.SettingSectionModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.ui.ScreenFixture

internal fun phone(
    height: Int = 1600,
    content: @Composable () -> Unit,
) = ScreenFixture(390, height, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

internal fun tablet(content: @Composable () -> Unit) =
    ScreenFixture(1000, 1200, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content))

internal fun television(content: @Composable () -> Unit) = ScreenFixture(hasTabs = false, content = content)

/** Everything that a row says. */
internal fun ScreenFixture.textsOf(name: String): List<String> =
    node(name)
        .config
        .getOrNull(SemanticsProperties.Text)
        .orEmpty()
        .map { it.text }

internal fun rowGroup(
    id: String,
    vararg rows: SettingRow,
    title: String? = id,
    scope: String? = null,
) = SettingGroupModel(id, title, null, scope, SettingGroupContent.Rows(rows.toList()))

internal fun screenGroup(
    name: String,
    title: String? = null,
) = SettingGroupModel(name, title, null, null, SettingGroupContent.Screen(name))

internal fun page(
    id: String,
    title: String,
    vararg groups: SettingGroupModel,
    advanced: List<SettingGroupModel> = emptyList(),
    requests: Int = 0,
) = SettingPageModel(id, title, null, id, groups.toList(), advanced, requests)

internal fun settings(
    you: List<SettingPageModel> = emptyList(),
    server: List<SettingPageModel> = emptyList(),
    connection: SettingsConnection = SettingsConnection.READY,
    problem: String? = null,
    query: String = "",
    onQuery: (String) -> Unit = {},
    results: List<SettingResult>? = null,
    isAdvancedShown: Boolean = false,
    onShowAdvanced: (Boolean) -> Unit = {},
    form: SettingFormModel? = null,
    isLoadingPages: Boolean = false,
) = SettingsModel(
    sections = listOfNotNull(
        SettingSectionModel("you", "You", you),
        SettingSectionModel("server", "Server", server).takeIf { server.isNotEmpty() },
    ),
    connection = connection,
    problem = problem,
    search = SettingSearchModel(query, onQuery, isChangedOnly = false, onChangedOnly = {}, results = results),
    isAdvancedShown = isAdvancedShown,
    onShowAdvanced = onShowAdvanced,
    form = form,
    feedback = null,
    onRetry = {},
    isLoadingPages = isLoadingPages,
)

/** What changes while a screen is tested. */
internal class Changing<T>(
    value: T,
) {
    var value by mutableStateOf(value)
}
