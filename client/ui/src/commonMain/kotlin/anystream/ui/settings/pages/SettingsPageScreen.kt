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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.app.SettingsPlace
import anystream.presentation.policies.PolicyListModel
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.presentation.settings.pages.SettingFeedback
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingGroupModel
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.things.ThingKind
import anystream.routing.Routes
import anystream.ui.components.EmptyState
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.isQrScannerSupported
import anystream.ui.forms.FormSheet
import anystream.ui.forms.LocalFormServer
import anystream.ui.forms.StepsScreen
import anystream.ui.forms.ThingListItems
import anystream.ui.forms.thingIcon
import anystream.ui.policies.PolicyGroups
import anystream.ui.profile.PinDialog
import anystream.ui.profile.ScrobblingRows
import anystream.ui.profile.SignInRows
import anystream.ui.server.HardwareRows
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SubtitlePreview
import anystream.ui.sites.AddSiteScreen
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.bottomInset
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsVertically
import anystream.ui.util.scrollsWithKeys
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/** How long the setting that a link leads to stands out. */
private val MARKED_FOR = 2200.milliseconds

/** With settings of this device and of the account next to each other. */
private val PAGES_WITH_SCOPE = setOf("home", "playback", "subtitles")

private const val HELP_ADDRESS = "https://docs.anystream.dev"

/** Of the server, they aren't there for users without the permission. */
private val SERVER_PAGES = setOf(
    "overview",
    "statistics",
    "libraries",
    "metadata",
    "downloads",
    "transcoding",
    "network",
    "users",
    "integrations",
    "backups",
)

/**
 * A page of the settings, also beside their list.
 *
 * @param onOpen for a thing or another page.
 * @param onBackClick null beside the list.
 * @param place where a link or the search leads to.
 */
@Composable
internal fun SettingsPageScreen(
    model: SettingsPageScreenModel,
    settings: SettingsModel,
    onOpen: (Routes) -> Unit,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    place: SettingsPlace? = null,
    slots: SettingsSlots = rememberSettingsSlots(model.page, onOpen),
) {
    CompositionLocalProvider(LocalFormServer provides (slots.formServer ?: LocalFormServer.current)) {
        val page = settings.findPage(model.page)
        val marked = markedPlace(settings, place)
        Box(modifier.fillMaxSize()) {
            Column {
                ScreenHeader(page?.title.orEmpty(), onBackClick, Modifier.listWidth(), margin = Space.m)
                when {
                    page != null -> {
                        key(page.id) {
                            val scroll = rememberScrollState()
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .fadesAtEnds(scroll)
                                    .scrollsVertically(scroll)
                                    .listWidth()
                                    .bottomInset()
                                    .padding(bottom = Space.l),
                            ) { PageContent(page, model, settings, slots, marked, onOpen) }
                        }
                    }

                    settings.isLoadingPages -> {
                        LoadingRows(LOADING_PAGES)
                    }

                    model.page in SERVER_PAGES -> {
                        EmptyState("You can't change these settings. Ask a server administrator for permission.", Icons.Rounded.Lock)
                    }

                    else -> {
                        EmptyState("Page not found. Choose another page from the settings.", Icons.Rounded.SearchOff)
                    }
                }
            }
            // On a TV it would cover the row with the focus.
            val feedbackPlace = if (LocalKeyFocus.current.isTelevision) {
                Modifier.align(Alignment.TopEnd).padding(top = Space.s, end = screenMargin - Space.s).widthIn(max = 360.dp)
            } else {
                Modifier.align(Alignment.BottomCenter).bottomInset()
            }
            Feedback(settings, model, slots, feedbackPlace)
        }
        settings.form?.let { form -> if (page?.hasForm(form.id) == true) FormSheet(form) }
        model.things.values.forEach { things ->
            things.steps?.let { StepsScreen(it) }
            things.addSite?.let { AddSiteScreen(it) }
        }
    }
}

private val SettingPageModel.everyGroup: List<SettingGroupModel> get() = groups + advanced

private fun SettingPageModel.hasForm(id: String): Boolean = everyGroup.any { it.id == id }

/** The id of what stands out. Unfolds what is advanced and opens the form that it is in, once the page is there. */
@Composable
private fun markedPlace(
    settings: SettingsModel,
    place: SettingsPlace?,
): String? {
    var marked by remember { mutableStateOf<String?>(null) }
    val found = place?.let { settings.findPlace(it.id) }
    LaunchedEffect(place, found != null, settings.isLoadingPages) {
        if (place == null || (found == null && settings.isLoadingPages)) return@LaunchedEffect
        if (found != null) {
            if (found.isAdvanced && !settings.isAdvancedShown) settings.onShowAdvanced(true)
            if (found.isInForm) {
                val group = settings.findPage(found.pageId)?.everyGroup?.find { it.id == found.groupId }
                (group?.content as? SettingGroupContent.Form)?.onOpen?.invoke()
            }
            marked = if (found.isInForm) found.groupId else found.id ?: found.groupId
        }
        place.onShown()
    }
    LaunchedEffect(marked) {
        if (marked == null) return@LaunchedEffect
        delay(MARKED_FOR)
        marked = null
    }
    return marked
}

/** Scrolls to this when it is what a link leads to. */
@Composable
private fun Modifier.showsPlace(isMarked: Boolean): Modifier {
    val place = remember { BringIntoViewRequester() }
    val focus = remember { FocusRequester() }
    val keyFocus = LocalKeyFocus.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    // The page also scrolls behind the bar at the bottom.
    val coveredHeight = with(LocalDensity.current) { (navigationBarHeight() + Space.l).toPx() }
    LaunchedEffect(isMarked) {
        if (!isMarked) return@LaunchedEffect
        // It can be unfolded just now.
        withFrameNanos {}
        withFrameNanos {}
        if (keyFocus.isShown) focus.requestFocus()
        place.bringIntoView(Rect(0f, 0f, size.width.toFloat(), size.height + coveredHeight))
    }
    return onSizeChanged { size = it }.bringIntoViewRequester(place).focusRequester(focus)
}

@Composable
private fun PageContent(
    page: SettingPageModel,
    model: SettingsPageScreenModel,
    settings: SettingsModel,
    slots: SettingsSlots,
    marked: String?,
    onOpen: (Routes) -> Unit,
) {
    if (settings.sections.any { it.id == SERVER_SECTION && page in it.pages }) ListProblem(settings)

    val isAutomationSetUp = model.isAutomationSetUp
    // Afterwards it's rarely needed.
    val pageGroups = if (isAutomationSetUp) page.groups.sortedBy { it.isAutomation } else page.groups
    val first = pageGroups.find { it.content != SettingGroupContent.Heading && it.isShown(model, slots) }

    @Composable
    fun Groups(groups: List<SettingGroupModel>) =
        groups.filter { it.isShown(model, slots) }.toCards().forEach { card ->
            val group = card.groups.first()
            val scope = group.scope?.takeIf { page.id in PAGES_WITH_SCOPE }
            val policies = slots.policies.takeIf { group.isPolicies && it?.list != PolicyListModel.Unsupported }
            if (policies != null) {
                key(group.id) {
                    PolicyGroups(policies, group.title, isFirst = group === first, Modifier.showsPlace(marked == group.id))
                }
                return@forEach
            }
            key(group.id) {
                SettingsGroup(
                    title = card.title,
                    description = listOfNotNull(card.help, scope).joinToString("\n").ifEmpty { null },
                ) {
                    card.groups.forEach { shown ->
                        key(shown.id) {
                            val isRows = shown.content is SettingGroupContent.Rows
                            Column(if (isRows) Modifier else Modifier.showsPlace(marked == shown.id)) {
                                GroupContent(shown, model, slots, marked, isFirst = shown === first, onOpen)
                            }
                        }
                    }
                }
            }
        }

    Groups(pageGroups)
    if (page.advanced.isEmpty()) return
    SettingsGroup(title = null) {
        ExpandableRow(
            label = "Advanced (${page.advancedCount})",
            isExpanded = settings.isAdvancedShown,
            onClick = { settings.onShowAdvanced(!settings.isAdvancedShown) },
            isFirst = first == null,
        )
    }
    if (settings.isAdvancedShown) Groups(page.advanced)
}

/** What is drawn as one block. Forms below each other are only rows, so they share one. */
private class GroupCard(
    val title: String?,
    val help: String?,
    val groups: List<SettingGroupModel>,
)

private fun List<SettingGroupModel>.toCards(): List<GroupCard> {
    val cards = mutableListOf<GroupCard>()
    var heading: SettingGroupModel? = null
    forEach { group ->
        val last = cards.lastOrNull()
        when (group.content) {
            SettingGroupContent.Heading -> {
                heading = group
                return@forEach
            }

            is SettingGroupContent.Form -> {
                if (heading == null && last != null && last.groups.last().content is SettingGroupContent.Form) {
                    cards[cards.lastIndex] = GroupCard(last.title, last.help, last.groups + group)
                } else {
                    cards += GroupCard(heading?.title, heading?.help, listOf(group))
                }
            }

            else -> {
                cards += GroupCard(group.title, group.help, listOf(group))
            }
        }
        heading = null
    }
    return cards
}

/** Older servers have a list of qualities in its place. */
private val SettingGroupModel.isPolicies: Boolean
    get() = (content as? SettingGroupContent.Screen)?.name == ThingKind.QUALITY.screen

private const val AUTOMATION = "downloads.automatic"

private val SettingGroupModel.isAutomation: Boolean get() = (content as? SettingGroupContent.Screen)?.name == AUTOMATION

/** Also while nobody knows it, so that nothing moves on most servers. */
private val SettingsPageScreenModel.isAutomationSetUp: Boolean
    get() = listOf(ThingKind.DOWNLOAD_CLIENT, ThingKind.SEARCH_SITE).none { things[it]?.items?.isEmpty() == true }

/** The overview and the statistics are screens of their own. */
private val OWN_SLOTS = setOf("home.rows", "help", "import", "transcoding.cards", AUTOMATION, "program-imports")

/** Without anything in it a group would only be a title. */
private fun SettingGroupModel.isShown(
    model: SettingsPageScreenModel,
    slots: SettingsSlots,
): Boolean {
    val name = (content as? SettingGroupContent.Screen)?.name ?: return true
    val kind = ThingKind.ofScreen(name)
    val account = slots.account
    return when {
        kind == ThingKind.QUALITY && slots.policies?.list is PolicyListModel.Ready -> true
        kind != null -> model.things[kind]?.isForbidden != true
        name == "account.sign-in" -> account == null || account.hasPassword || account.twoStep.state != null
        name == "account.connections" -> account != null && account.scrobbling.connections.isNotEmpty()
        else -> name in OWN_SLOTS
    }
}

@Composable
private fun GroupContent(
    group: SettingGroupModel,
    model: SettingsPageScreenModel,
    slots: SettingsSlots,
    marked: String?,
    isFirst: Boolean,
    onOpen: (Routes) -> Unit,
) {
    when (val content = group.content) {
        SettingGroupContent.Heading -> {}

        is SettingGroupContent.Rows -> {
            if (group.id == "device.subtitles") slots.subtitles?.let { SubtitlePreview(it) }
            content.rows.forEachIndexed { index, row ->
                key(row.id) {
                    if (index > 0) RowLine()
                    val isMarked = marked == row.id || (index == 0 && marked == group.id)
                    SettingRowItem(row, Modifier.showsPlace(isMarked), isFirst = isFirst && index == 0, isMarked = isMarked)
                }
            }
        }

        is SettingGroupContent.Form -> {
            OpenRow(
                title = group.title.orEmpty(),
                onClick = content.onOpen,
                value = content.text,
                detail = group.help,
                isFirst = isFirst,
                isMarked = marked == group.id,
            )
        }

        is SettingGroupContent.Elsewhere -> {
            WebRow(
                title = "Open in the web app",
                address = slots.serverUrl.orEmpty().trimEnd('/') + content.path,
                isFirst = isFirst,
                isMarked = marked == group.id,
            )
        }

        is SettingGroupContent.Screen -> {
            val kind = ThingKind.ofScreen(content.name)
            if (kind == null) {
                SlotContent(content.name, slots, isFirst, isSetUp = model.isAutomationSetUp, onOpen)
            } else {
                val things = model.things[kind]
                if (things == null) {
                    LoadingRows(count = 2)
                } else {
                    ThingListItems(
                        model = things,
                        isFirst = isFirst,
                        onOpen = { onOpen(Routes.SettingsThing(model.page, kind, it)) },
                        emptyIcon = thingIcon(kind.path).takeIf { kind == ThingKind.SEARCH_SITE },
                        isAddFirst = kind == ThingKind.SEARCH_SITE,
                        moreActions = { id ->
                            slots.backups
                                ?.takeIf { kind == ThingKind.BACKUP }
                                ?.actionsOf(id)
                                .orEmpty()
                        },
                    )
                }
                if (kind == ThingKind.DEVICE) PairRow(onOpen)
            }
        }
    }
}

/** Only for what has a camera. */
@Composable
private fun PairRow(onOpen: (Routes) -> Unit) {
    if (!isQrScannerSupported() || LocalKeyFocus.current.isTelevision) return
    RowLine()
    OpenRow("Pair a device", onClick = { onOpen(Routes.PairingScanner()) }, icon = Icons.Rounded.QrCodeScanner)
}

@Composable
private fun SlotContent(
    name: String,
    slots: SettingsSlots,
    isFirst: Boolean,
    isSetUp: Boolean,
    onOpen: (Routes) -> Unit,
) {
    when (name) {
        "account.sign-in" -> slots.account?.let { SignInRows(it, isFirst) } ?: LoadingRows(count = 2)
        "account.connections" -> slots.account?.let { ScrobblingRows(it.scrobbling) }
        "home.rows" -> slots.home?.let { HomeRowItems(it) } ?: LoadingRows(count = 5)
        "help" -> HelpRows(slots, onOpen)
        "import" -> ImportRow(slots, isFirst)
        "transcoding.cards" -> slots.hardware?.let { HardwareRows(it) }
        AUTOMATION -> AutomationRow(slots, isSetUp, isFirst)
        "program-imports" -> ProgramImportRow(slots, isFirst)
    }
}

@Composable
private fun HelpRows(
    slots: SettingsSlots,
    onOpen: (Routes) -> Unit,
) {
    WebRow("Help", HELP_ADDRESS, isFirst = true)
    RowLine()
    OpenRow(
        title = "Your problem reports",
        onClick = { onOpen(Routes.ProblemReports) },
        value = "${slots.answeredReports} answered".takeIf { slots.answeredReports > 0 },
    )
    slots.serverUrl?.let {
        RowLine()
        RowText("Server", Modifier.scrollsWithKeys(), value = it)
    }
}

/** It needs files and long lists, for which only the web client has a page. */
@Composable
private fun ImportRow(
    slots: SettingsSlots,
    isFirst: Boolean,
) = WebRow(
    title = "Import from another server",
    address = slots.webAddress("/settings/backups#import"),
    detail = "Watch history, ratings and playlists",
    isFirst = isFirst,
)

/** Turning them on shows what it means first, which only the web client can do for now. */
@Composable
private fun AutomationRow(
    slots: SettingsSlots,
    isSetUp: Boolean,
    isFirst: Boolean,
) = WebRow(
    title = if (isSetUp) "Open in the web app" else "Set up automatic downloads",
    address = slots.webAddress("/settings/downloads#downloads.automatic"),
    detail = "Finds releases for monitored movies and episodes",
    isFirst = isFirst,
)

@Composable
private fun ProgramImportRow(
    slots: SettingsSlots,
    isFirst: Boolean,
) = WebRow(
    title = "Import from Radarr, Sonarr or Prowlarr",
    address = slots.webAddress("/settings/backups#program-imports"),
    detail = "Movies, shows, policies and sites",
    isFirst = isFirst,
)

private fun SettingsSlots.webAddress(path: String): String = serverUrl.orEmpty().trimEnd('/') + path

/** What happened last on this page, with a way to undo it. */
@Composable
private fun Feedback(
    settings: SettingsModel,
    model: SettingsPageScreenModel,
    slots: SettingsSlots,
    modifier: Modifier = Modifier,
) {
    val home = slots.home as? HomeSettingsScreenModel.Loaded
    val homeMessage = home?.message?.let { SettingFeedback(it, onShown = home.onMessageShown) }
    val things = model.things.mapValues { (kind, list) -> slots.backups?.takeIf { kind == ThingKind.BACKUP }?.withFeedback(list) ?: list }
    val policyMessage = slots.policies?.let { slot -> slot.message?.let { SettingFeedback(it, onShown = slot.onMessageShown) } }
    settings.pinPrompt?.let {
        PinDialog(it.prompt, isLocked = it.isChecking, title = "PIN for ${it.prompt.profile.user.displayName}", action = "Continue")
    }
    val feedback = settings.feedback ?: policyMessage ?: things.values.firstNotNullOfOrNull { it.feedback } ?: homeMessage
    val left by rememberUpdatedState(settings.feedback)
    // What was saved isn't told on the next page again.
    DisposableEffect(Unit) { onDispose { left?.onShown?.invoke() } }
    // The same text can come twice in a row.
    key(feedback.takeIf { it !== homeMessage && it !== policyMessage }) {
        // A remote control can't reach the button in time.
        val undo = feedback?.onUndo.takeUnless { LocalKeyFocus.current.isTelevision }
        MessageBar(feedback?.text, onDismiss = { feedback?.onShown?.invoke() }, modifier = modifier, onUndo = undo)
    }
}
