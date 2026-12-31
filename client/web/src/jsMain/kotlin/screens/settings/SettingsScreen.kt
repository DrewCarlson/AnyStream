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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.LocalMobileNavigation
import anystream.components.TextSkeleton
import anystream.components.settings.SettingsPageView
import anystream.components.settings.ThingDialog
import anystream.components.settings.ThingList
import anystream.presentation.core.LastLoaded
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.policies.PolicyListPresenter
import anystream.presentation.policies.PolicyListProps
import anystream.presentation.policies.PolicyPresenters
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsModel
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.settings.things.ThingsProps
import anystream.screens.settings.overview.BackLink
import anystream.screens.settings.overview.OverviewPages
import anystream.screens.settings.policies.POLICIES_PAGE
import anystream.screens.settings.policies.POLICIES_PATH
import anystream.screens.settings.policies.PoliciesEntry
import anystream.screens.settings.policies.PolicyPages
import anystream.screens.statistics.StatisticsPage
import anystream.util.browserZoneId
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div

private const val STATISTICS_PAGE = "statistics"
private const val FIRST_PAGE = "account"

/** Only those who may see them get them from the server, so these are told apart from pages that don't exist. */
private val SERVER_PAGES = ThingKind.entries.map { it.page }.toSet() - setOf("account", "profiles") +
    setOf(OVERVIEW_PAGE, STATISTICS_PAGE, "metadata", "transcoding", "network")

/** The page of the settings at the present address. The list of all pages is next to it, or a page of its own in narrow windows. */
@Composable
fun SettingsScreen(
    things: Map<ThingKind, ThingsPresenter>,
    policies: PolicyPresenters,
) {
    val model = LocalSettings.current ?: return
    val path by Router.current.getPath("/")
    val isNarrow = LocalMobileNavigation.current?.mobile == true
    val parts = pathParts(path).drop(1)
    val pageId = parts.firstOrNull()
    // What was loaded of each kind is there at once when its page is opened again.
    val lastLoaded = remember { mutableMapOf<ThingKind, LastLoaded>() }
    val lastPolicies = remember { LastLoaded() }
    val policyParts = parts.drop(2).takeIf { pageId == POLICIES_PAGE && parts.getOrNull(1) == POLICIES_PATH }
    when {
        pageId != null -> SettingsFrame(path, isWide = pageId == OVERVIEW_PAGE || policyParts?.isNotEmpty() == true) {
            // The pages below others have a way back of their own.
            if (isNarrow && (parts.size == 1 || openThing(path) != null)) BackLink(SETTINGS_ADDRESS, "Settings")
            key(pageId) {
                OpenPage(
                    model = model,
                    id = pageId,
                    path = path,
                    policyPages = policyParts?.let { { PolicyPages(it, policies, lastPolicies) } },
                    described = { page, opened ->
                        DescribedPage(model, page, opened, things, policies.list, lastPolicies) { kind ->
                            lastLoaded.getOrPut(kind) { LastLoaded() }
                        }
                    },
                )
            }
        }

        isNarrow -> SettingsMenu(model, activePage = null, onLeave = {})

        else -> OpenLastPage(model)
    }
}

@Composable
private fun SettingsFrame(
    path: String,
    isWide: Boolean,
    content: @Composable () -> Unit,
) {
    val page = pageKey(path)
    LaunchedEffect(page) { document.querySelector(".as-settings-page")?.scrollTop = 0.0 }
    Div({ classes("as-settings-page") }) {
        Div({ classes("as-settings-body") }) {
            Div({
                classes("as-settings-content")
                if (isWide) classes("is-wide")
            }) { content() }
        }
    }
}

/** Wide windows always show a page next to the list. */
@Composable
private fun OpenLastPage(model: SettingsModel) {
    val router = Router.current
    val page = LastPlace.page
    val isKnown = model.findPage(page) != null
    LaunchedEffect(isKnown, model.isLoadingPages) {
        when {
            isKnown -> {
                router.navigateTo(settingsAddress(page), replace = true)
            }

            !model.isLoadingPages -> {
                LastPlace.forgetPage()
                router.navigateTo(settingsAddress(FIRST_PAGE), replace = true)
            }
        }
    }
}

@Composable
private fun OpenPage(
    model: SettingsModel,
    id: String,
    path: String,
    policyPages: (@Composable () -> Unit)?,
    described: @Composable (page: SettingPageModel, opened: Pair<ThingKind, String>?) -> Unit,
) {
    val router = Router.current
    val page = model.findPage(id)
    var wasThere by remember { mutableStateOf(false) }
    LaunchedEffect(page != null) {
        if (page != null) {
            wasThere = true
            LastPlace.page = id
        } else if (wasThere) {
            // The user may not see it any more.
            LastPlace.forgetPage()
            router.navigateTo(SETTINGS_ADDRESS, replace = true)
        }
    }
    val parts = pathParts(path).drop(2)
    val opened = openThing(path)
    when {
        page == null -> MissingPage(model, id)
        id == OVERVIEW_PAGE -> OverviewPages(parts)
        policyPages != null -> policyPages()
        parts.isNotEmpty() && opened == null -> PageMissing()
        id == STATISTICS_PAGE -> StatisticsPage(isServer = true)
        else -> described(page, opened)
    }
}

@Composable
private fun MissingPage(
    model: SettingsModel,
    id: String,
) {
    val problem = model.problem
    when {
        model.isLoadingPages -> Div({
            attr("role", "status")
            attr("aria-label", "Loading")
        }) { TextSkeleton(lines = 6) }

        id !in SERVER_PAGES -> PageMissing()

        problem != null -> ErrorBar(problem, model.onRetry)

        else -> PageRefused()
    }
}

@Composable
internal fun PageMissing() {
    EmptyState("bi-gear", "Page not found", "Choose another page from the settings.")
}

@Composable
internal fun PageRefused() {
    EmptyState("bi-lock", "You can't change these settings", "Ask a server administrator for permission.")
}

/** For those who write something with a key. */
private val apiDescription = ThingAction("api-description", "API description", icon = "file-earmark-text", help = "OpenAPI, as JSON") {
    window.open("/api/openapi.json", "_blank", "noopener")
}

/** A page of settings, with the [opened] thing of one of its lists. */
@Composable
private fun DescribedPage(
    model: SettingsModel,
    page: SettingPageModel,
    opened: Pair<ThingKind, String>?,
    things: Map<ThingKind, ThingsPresenter>,
    policyPresenter: PolicyListPresenter,
    lastPolicies: LastLoaded,
    lastLoadedOf: (ThingKind) -> LastLoaded,
) {
    val router = Router.current
    val changes = LocalUnsavedChanges.current
    val address = settingsAddress(page.id)
    val allKinds = (page.groups + page.advanced).mapNotNull { group ->
        (group.content as? SettingGroupContent.Screen)?.let { ThingKind.ofScreen(it.name) }
    }
    val policies = if (ThingKind.QUALITY in allKinds) {
        policyPresenter.model(PolicyListProps(onOpen = { router.navigateTo(policyAddress(it)) }, lastLoaded = lastPolicies))
    } else {
        null
    }
    // Servers with policies have them in place of the qualities.
    val kinds = if (policies == PolicyListModel.Unsupported) allKinds else allKinds - ThingKind.QUALITY
    val openedPolicy = opened?.takeIf { it.first == ThingKind.QUALITY && policies is PolicyListModel.Ready }?.second
    LaunchedEffect(openedPolicy) { if (openedPolicy != null) router.navigateTo(policyAddress(openedPolicy), replace = true) }

    fun close() {
        // It was saved or deleted, or the user has decided about it.
        changes.release()
        router.navigateTo(address, replace = true)
    }
    val lists = mutableMapOf<ThingKind, ThingsModel>()
    kinds.forEach { kind ->
        val presenter = things[kind] ?: return@forEach
        key(kind) {
            lists[kind] = presenter.model(
                ThingsProps(
                    isOneForm = true,
                    openId = opened?.takeIf { it.first == kind }?.second,
                    onOpen = { id -> router.navigateTo(thingAddress(kind, id)) },
                    onClose = ::close,
                    lastLoaded = lastLoadedOf(kind),
                    timeZone = remember { browserZoneId() },
                ),
            )
        }
    }
    val place = SettingsPlace.current
    SettingsPageView(
        page = page,
        model = model,
        place = place.id,
        placeCount = place.count,
        above = { group -> if (group.id == SUBTITLE_STYLE) CurrentSubtitleStyle() },
    ) { name ->
        val kind = ThingKind.ofScreen(name)
        if (kind == null) {
            SettingsSlot(name, model.serverVersion)
        } else if (kind == ThingKind.QUALITY && policies != null && policies != PolicyListModel.Unsupported) {
            PoliciesEntry(policies)
        } else {
            lists[kind]?.let { list ->
                val backupActions = if (kind == ThingKind.BACKUP) rememberBackupDownload() else null
                ThingList(
                    model = if (kind == ThingKind.API_KEY) list.copy(actions = list.actions + apiDescription) else list,
                    onOpen = { id -> router.navigateTo(thingAddress(kind, id)) },
                    moreActions = { backupActions?.invoke(it).orEmpty() },
                    isAddFirst = kind == ThingKind.SEARCH_SITE,
                )
            }
        }
    }
    lists.forEach { (kind, list) ->
        key(kind) {
            val hasChanges = list.open?.form?.hasChanges == true || list.steps?.isUnsaved == true ||
                list.addSite?.form?.isUnsaved == true
            HoldUnsavedChanges(hasChanges, thingAddress(kind, opened?.second.orEmpty()), onDiscard = {})
            ThingDialog(list, onClose = ::close)
        }
    }
    model.pinPrompt?.let { PinDialog("PIN for ${it.prompt.profile.user.displayName}", "Continue", it.prompt, it.isChecking) }
    val form = model.form
    HoldUnsavedChanges(form?.hasChanges == true, address, onDiscard = { form?.onDismiss?.invoke() })
}
