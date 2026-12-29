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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.client.api.SettingsConnection
import anystream.presentation.app.SignOutModel
import anystream.presentation.settings.pages.SettingResult
import anystream.presentation.settings.pages.SettingSearchModel
import anystream.presentation.settings.pages.SettingSectionModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.routing.PlaceRequest
import anystream.routing.Routes
import anystream.ui.components.TextFieldKeys
import anystream.ui.components.rememberFieldText
import anystream.ui.forms.OptionCorners
import anystream.ui.forms.PressSurface
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.detailColor
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.keepsFocus
import anystream.ui.util.scrollsVertically

private const val SEARCH_LABEL = "Search settings"

/** Whoever has it can configure something for everyone. */
internal const val SERVER_SECTION = "server"

/** Rows after those of the server that are known, until it has told which pages it has. */
internal const val LOADING_PAGES = 5

/**
 * All pages of the settings beside the one that is open, on tablets, desktops and TVs. The way back is above it.
 *
 * @param onPage gets the id of the page. On a TV also of each one that gets the focus.
 * @param onLeave closes the settings after the user has signed out.
 * @param onOpen for a result of the search, which can be a single setting.
 * @param onEnter leads into the page when it is pressed with a remote control.
 * @param signOut null to leave it out.
 */
@Composable
internal fun SettingsList(
    model: SettingsModel,
    activePage: String?,
    onPage: (String) -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier,
    onOpen: (Routes) -> Unit = { route -> (route as? Routes.SettingsPage)?.let { onPage(it.page) } },
    onEnter: () -> Unit = {},
    signOut: SignOutModel? = null,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    val scroll = rememberScrollState()
    Column(
        modifier
            .fillMaxSize()
            .fadesAtEnds(scroll)
            .scrollsVertically(scroll)
            .padding(bottom = Space.m),
    ) {
        SettingsSearch(model, Modifier.padding(bottom = Space.xs))
        val results = model.search.results
        if (results != null) {
            SearchResults(model.search, results, onOpen)
            return@Column
        }
        ListProblem(model)
        model.sections.forEach { section ->
            if (section.title != null) SectionTitle(section, Modifier.padding(horizontal = Space.s))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                section.pages.forEach { page ->
                    ListEntry(
                        title = page.title,
                        icon = pageIcon(page.icon),
                        isActive = page.id == activePage,
                        requests = page.requests,
                        onClick = {
                            onPage(page.id)
                            if (isTelevision) onEnter()
                        },
                        onFocus = { if (isTelevision) onPage(page.id) },
                    )
                }
            }
            if (section.id == SERVER_SECTION && model.isLoadingPages) LoadingRows(LOADING_PAGES)
        }
        if (signOut != null) {
            var isAsking by rememberSaveable { mutableStateOf(false) }
            ListEntry(
                title = signOut.label,
                icon = Icons.AutoMirrored.Rounded.Logout,
                isActive = false,
                onClick = { if (!signOut.isRunning) isAsking = true },
                modifier = Modifier.padding(top = Space.m),
            )
            if (isAsking) {
                SignOutQuestion(signOut, onDismiss = { isAsking = false }) {
                    onLeave()
                    signOut.onSignOut()
                }
            }
        }
    }
}

internal val SignOutModel.label: String get() = if (isRunning) "Signing out…" else "Sign out"

@Composable
internal fun SignOutQuestion(
    signOut: SignOutModel,
    onDismiss: () -> Unit,
    onSignOut: () -> Unit = signOut.onSignOut,
) = QuestionDialog(
    title = "Sign out?",
    text = signOut.warning,
    confirm = "Sign out",
    onDismiss = onDismiss,
    onConfirm = {
        onDismiss()
        onSignOut()
    },
)

/** Why the pages of the server are missing or can't be changed. */
@Composable
internal fun ListProblem(
    model: SettingsModel,
    modifier: Modifier = Modifier,
) {
    val problem = model.problem ?: return
    if (model.connection == SettingsConnection.OFFLINE || model.connection == SettingsConnection.FAILED) {
        RetryMessage(problem, model.onRetry, modifier)
    } else {
        SettingsMessage(problem, modifier)
    }
}

@Composable
internal fun SectionTitle(
    section: SettingSectionModel,
    modifier: Modifier = Modifier,
) {
    Text(
        text = section.title.orEmpty(),
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier.fillMaxWidth().padding(top = Space.m, bottom = Space.xs).semantics { heading() },
    )
}

@Composable
private fun ListEntry(
    title: String,
    icon: ImageVector,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    requests: Int = 0,
    onFocus: () -> Unit = {},
) {
    PressSurface(
        pressModifier = Modifier
            .selectable(selected = isActive, role = Role.Tab, onClick = onClick)
            .semantics { if (requests > 0) stateDescription = "Requests: $requests" },
        modifier = modifier
            .onFocusChanged { if (it.isFocused) onFocus() }
            .keepsFocus(isFirst = isActive),
        shape = OptionCorners,
        color = if (isActive) Color.White.copy(alpha = 0.1f) else Color.Transparent,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (LocalKeyFocus.current.isTelevision) 46.dp else 48.dp)
                .padding(horizontal = Space.s, vertical = Space.xxs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = detailColor, modifier = Modifier.size(22.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            CountBadge(requests)
        }
    }
}

/** What is typed stays in the model, so it is still there after a result was opened. */
@Composable
internal fun SettingsSearch(
    model: SettingsModel,
    modifier: Modifier = Modifier,
) {
    val search = model.search
    val focusManager = LocalFocusManager.current
    val keyFocus = LocalKeyFocus.current
    var hasFocus by remember { mutableStateOf(false) }
    val text = rememberFieldText(search.query, search.onQuery)
    Column(modifier.fillMaxWidth().onFocusChanged { hasFocus = it.hasFocus }) {
        TextFieldKeys { keys, isReadOnly ->
            OutlinedTextField(
                state = text.state,
                readOnly = isReadOnly,
                placeholder = { Text(SEARCH_LABEL, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (text.state.text.isEmpty()) {
                    null
                } else {
                    { IconButton(onClick = { text.state.clearText() }) { Icon(Icons.Rounded.Close, contentDescription = "Clear search") } }
                },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                onKeyboardAction = {
                    // A remote control continues with the results.
                    if (!keyFocus.isShown || !focusManager.moveFocus(FocusDirection.Down)) focusManager.clearFocus()
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                shape = Corners.medium,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.onBackground,
                    unfocusedBorderColor = Color.Transparent,
                    unfocusedContainerColor = colors.surfaceContainer,
                    focusedPlaceholderColor = colors.onSurfaceVariant,
                    unfocusedPlaceholderColor = colors.onSurfaceVariant,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .keepsFocus()
                    .then(keys)
                    // The placeholder is gone when something is typed.
                    .semantics { contentDescription = SEARCH_LABEL },
            )
        }
        val canConfigure = model.sections.any { it.id == SERVER_SECTION }
        if (canConfigure && (hasFocus || search.results != null)) {
            FilterChip(
                selected = search.isChangedOnly,
                onClick = { search.onChangedOnly(!search.isChangedOnly) },
                label = { Text("Only changed settings") },
                leadingIcon = if (search.isChangedOnly) {
                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                } else {
                    null
                },
                modifier = Modifier.keepsFocus(),
            )
        }
    }
}

/** In the place of the list. */
@Composable
internal fun SearchResults(
    search: SettingSearchModel,
    results: List<SettingResult>,
    onOpen: (Routes) -> Unit,
) {
    if (results.isEmpty()) {
        Box(Modifier.fillMaxWidth().padding(vertical = Space.xl), contentAlignment = Alignment.Center) {
            Text(
                text = search.emptyText,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        return
    }
    results.forEach { result -> ResultRow(result, onClick = { onOpen(result.route) }) }
}

/** Where a result leads to: the page of a thing, or a page of the settings that scrolls to it. */
private val SettingResult.route: Routes
    get() {
        val entry = entry
        val kind = entry?.thing
        val place = place
        return when {
            entry != null && kind != null -> Routes.SettingsThing(kind.page, kind, entry.id)
            entry?.overviewPage != null -> Routes.Overview(requireNotNull(entry.overviewPage))
            place != null -> Routes.SettingsPage(place.pageId, PlaceRequest(place.id ?: place.groupId))
            else -> Routes.SettingsPage(entry?.id.orEmpty())
        }
    }

@Composable
private fun ResultRow(
    result: SettingResult,
    onClick: () -> Unit,
) {
    val titleLines = if (LocalKeyFocus.current.isTelevision) 2 else 1
    val detail = (listOfNotNull(result.text) + result.path).filter { it.isNotBlank() }.joinToString(" · ")
    PressSurface(
        pressModifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        modifier = Modifier.keepsFocus(),
        shape = OptionCorners,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = settingRowHeight).padding(horizontal = Space.s, vertical = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(result.image, contentDescription = null, tint = detailColor, modifier = Modifier.size(22.dp))
            Column {
                Text(result.title, style = MaterialTheme.typography.bodyLarge, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
                if (detail.isNotEmpty()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = detailColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** How many things wait for the user. */
@Composable
internal fun CountBadge(count: Int) {
    if (count > 0) Badge(containerColor = colors.primary, contentColor = Color.White) { Text(if (count > 99) "99+" else "$count") }
}
