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
package anystream.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.ui.components.ScreenHeader
import anystream.ui.theme.Space
import anystream.ui.util.bottomInset
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.listWidth
import anystream.ui.util.scrollsVertically

/**
 * A page with groups of settings.
 *
 * @param actions next to the title, see [ScreenHeader].
 */
@Composable
internal fun SettingsScreen(
    title: String,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxSize()) {
        ScreenHeader(title = title, onBackClick = onBackClick, modifier = Modifier.listWidth(), actions = actions)
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .fadesAtEnds(scroll)
                .scrollsVertically(scroll)
                .listWidth()
                .bottomInset()
                .padding(bottom = Space.l),
            content = content,
        )
    }
}
