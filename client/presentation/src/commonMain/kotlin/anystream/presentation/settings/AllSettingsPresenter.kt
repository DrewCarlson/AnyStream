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
package anystream.presentation.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.client.findNumberStyle
import anystream.models.api.NumberStyle
import anystream.presentation.app.OVERVIEW_PAGE
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.settings.pages.PinQuestion
import anystream.presentation.settings.pages.SettingEntry
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingSlot
import anystream.presentation.settings.pages.SettingSlots
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.pages.SettingsPlatform
import anystream.presentation.settings.pages.SettingsPresenter
import anystream.presentation.settings.pages.SettingsProps
import anystream.presentation.settings.pages.personalSlots
import anystream.presentation.settings.things.ThingItem
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.settings.things.ThingsProps
import anystream.routing.OverviewPage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

data class AllSettingsProps(
    val numbers: NumberStyle = findNumberStyle(),
)

/** What every client draws itself. */
private val SCREENS = listOf(
    "account.sign-in",
    "account.connections",
    "home.rows",
    "help",
    "statistics",
    "transcoding.cards",
    "import",
    "downloads.automatic",
    "program-imports",
)

/**
 * The settings with everything that this client puts into them. It keeps the search, what is typed and the open form, so
 * there may only be one, which stays while any page of the settings is open.
 */
@SingleIn(AppScope::class)
@Inject
class AllSettingsPresenter(
    private val client: AnyStreamClient,
    private val settingsPresenter: SettingsPresenter,
    private val things: Map<ThingKind, ThingsPresenter>,
    private val downloads: Downloads? = null,
    private val platform: SettingsPlatform = SettingsPlatform(),
) : Presenter<AllSettingsProps, SettingsModel> {
    @Composable
    override fun model(props: AllSettingsProps): SettingsModel {
        val user by client.user.user.collectAsState(client.user.authedUser())
        return key(user?.id) { produceModel(props) }
    }

    @Composable
    private fun produceModel(props: AllSettingsProps): SettingsModel {
        val pinQuestion = remember { PinQuestion(client.household) }
        DisposableEffect(Unit) { onDispose(pinQuestion::close) }
        val own = personalSlots(client, platform, downloads, onConfirm = pinQuestion::ask)
        var searched by remember { mutableStateOf<Set<ThingKind>>(emptySet()) }
        val entries = things.filterKeys { it in searched }.mapValues { (kind, presenter) ->
            key(kind) { findEntries(kind, presenter, props) }
        }
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        val slots = remember(own, entries, permissions) {
            val overview = OverviewPage.allowed(permissions.orEmpty()).map { it.toEntry() }
            val screens = SCREENS.associateWith<String, SettingSlot?> { SettingSlot.Screen() } +
                (OVERVIEW_PAGE to SettingSlot.Screen(overview)) + own +
                ThingKind.entries.associate { kind ->
                    kind.screen to if (kind in things) SettingSlot.Screen(entries[kind].orEmpty()) else null
                }
            SettingSlots(screens, isBrowser = platform.isBrowser)
        }
        val model = settingsPresenter.model(SettingsProps(slots, props.numbers, pinQuestion.shown))

        // Nobody needs them before, and each kind is a request.
        val isSearching = model.search.query.isNotBlank()
        val shown = model.sections
            .flatMap { it.pages }
            .flatMap { it.allGroups }
            .mapNotNull { (it.content as? SettingGroupContent.Screen)?.name }
        val shownKinds = shown.mapNotNullTo(mutableSetOf(), ThingKind::ofScreen)
        LaunchedEffect(isSearching, shownKinds) {
            if (isSearching) searched = searched + shownKinds
        }
        return model
    }

    @Composable
    private fun findEntries(
        kind: ThingKind,
        presenter: ThingsPresenter,
        props: AllSettingsProps,
    ): List<SettingEntry> {
        val lastLoaded = remember { LastLoaded() }
        val model = presenter.model(
            ThingsProps(
                isOneForm = platform.isBrowser,
                openId = null,
                onOpen = {},
                onClose = {},
                lastLoaded = lastLoaded,
                numbers = props.numbers,
            ),
        )
        return model.items.orEmpty().map { it.toEntry(kind) }
    }
}

private fun ThingItem.toEntry(kind: ThingKind) = SettingEntry(id, title, text, words, icon = icon, thing = kind)

private fun OverviewPage.toEntry() = SettingEntry(path, title, words = searchWords, icon = path, overviewPage = this)

private val OverviewPage.searchWords: List<String>
    get() = when (this) {
        OverviewPage.ACTIVITY -> listOf("tasks", "scan", "history")
        OverviewPage.FILES -> listOf("unmatched", "missing", "duplicates", "bitrate", "folders")
        OverviewPage.STORAGE -> listOf("disk", "space", "delete files")
        OverviewPage.OPTIMIZED -> listOf("transcode", "convert")
        OverviewPage.PROBLEMS -> listOf("reports", "issues")
        OverviewPage.HEALTH -> listOf("errors", "warnings", "logs", "database")
    }
