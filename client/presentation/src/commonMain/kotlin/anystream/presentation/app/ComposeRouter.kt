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
package anystream.presentation.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import anystream.routing.CommonRouter
import anystream.routing.Routes

private const val FIRST_SETTINGS_PAGE = "account"

/**
 * What is open in all tabs.
 *
 * @param tab the selected one. The pages of the login also have one, which is their first page.
 * @param stacks each begins with its tab. Tabs that were never opened are missing.
 */
internal data class OpenScreens(
    val tab: Routes,
    val stacks: Map<Routes, List<Routes>>,
    /** Where the user was before the settings, which take the place of the menu on wide windows. */
    val tabBeforeSettings: Routes = Routes.Home,
    /** The page of the settings that was open last. The list has one beside it that nobody opened. */
    val lastSettingsPage: Routes.SettingsPage = Routes.SettingsPage(FIRST_SETTINGS_PAGE),
) {
    /** The screens of the selected tab, the last one is shown. */
    val stack: List<Routes> get() = stacks.getValue(tab)

    val canGoBack: Boolean get() = stack.size > 1 || (Routes.isTab(tab) && tab != Routes.Home)

    /** The library that is shown, or that led to what is shown. */
    val library: Routes.Library? get() = stack.filterIsInstance<Routes.Library>().lastOrNull()?.let { Routes.Library(it.libraryId) }

    /** The pages of the settings at the end of [stack], without their list. Null when none of them is shown. */
    val settingsPages: List<Routes>?
        get() {
            if (Routes.settingsPath(stack.last()) == null) return null
            return stack.takeLastWhile { Routes.settingsPath(it) != null } - Routes.Settings
        }

    /** What is shown again when the settings are closed. */
    val routeBeforeSettings: Routes
        get() = when (tab) {
            Routes.Settings -> stacks[tabBeforeSettings].orEmpty()
            else -> stack
        }.lastOrNull { Routes.settingsPath(it) == null } ?: tabBeforeSettings

    /** Identifies every page that is open, see [keyOf]. */
    fun keys(): Set<String> = stacks.flatMapTo(mutableSetOf<String>()) { (tab, routes) -> routes.map { keyOf(tab, it) } }

    companion object {
        fun of(stack: List<Routes>) = OpenScreens(stack.first(), mapOf(stack.first() to stack))

        /** A page can be open in several tabs, but only once in each of them. */
        fun keyOf(
            tab: Routes,
            route: Routes,
        ): String = "${tab.path}/${route.path}"
    }
}

internal class ComposeRouter(
    initialScreens: OpenScreens,
) : CommonRouter {
    // The same page can be asked to show another place, which makes no difference for equals.
    var screens by mutableStateOf(initialScreens, referentialEqualityPolicy())
        private set

    private fun setStack(stack: List<Routes>) {
        screens = screens.copy(stacks = screens.stacks + (screens.tab to stack), lastSettingsPage = stack.settingsPage())
    }

    /** Without the place that it was opened at. */
    private fun List<Routes>.settingsPage(): Routes.SettingsPage =
        lastOrNull { it is Routes.SettingsPage }?.let { Routes.SettingsPage((it as Routes.SettingsPage).page) } ?: screens.lastSettingsPage

    /** Never replaces the first page of a tab. */
    override fun replaceTop(route: Routes) {
        val stack = screens.stack
        setStack((if (stack.size > 1) stack.dropLast(1) else stack).openOnTop(route))
    }

    override fun replaceAiring(route: Routes.Player): Boolean {
        val isOpen = (screens.stack.last() as? Routes.Player)?.airing != null
        if (isOpen) replaceTop(route)
        return isOpen
    }

    /** Returns to [route] when it is already open, so repeated taps and links between titles don't pile up. */
    override fun pushRoute(route: Routes) {
        val settings = Routes.settingsPath(route)
        when {
            Routes.isFirstPage(route) -> openTab(listOf(route))

            // The list chooses one of its pages, they don't pile up.
            settings != null -> setStack(settings.fold(screens.stackBelowSettings()) { stack, page -> stack.openOnTop(page) })

            else -> setStack(screens.stack.openOnTop(route))
        }
    }

    /** Closes everything else, also in the other tabs. */
    override fun replaceStack(routes: List<Routes>) {
        screens = OpenScreens.of(routes)
    }

    /** From the first page of a tab back leads to Home, and from there out of the app. */
    override fun popCurrentRoute(): Boolean {
        when {
            screens.stack.size > 1 -> setStack(screens.stack.dropLast(1))
            screens.canGoBack -> selectTab(Routes.Home)
            else -> return false
        }
        return true
    }

    override fun closeDeleted(
        route: Routes,
        list: Routes?,
    ) {
        screens = screens.copy(stacks = screens.stacks.mapValues { (_, stack) -> stack - route })
    }

    /** Returns to where the user left [tab], or to its first page when it is already selected. */
    fun selectTab(tab: Routes) {
        openTab(screens.stacks[tab].takeIf { tab != screens.tab } ?: listOf(tab))
    }

    /** Opens [route] with the pages it belongs to in the tab of the settings. */
    fun openSettings(route: Routes) {
        openTab(listOf(Routes.Settings) + Routes.settingsPath(route).orEmpty())
    }

    /** Closes all pages of the settings at once and returns to where they were opened. */
    fun leaveSettings() {
        if (screens.tab == Routes.Settings) selectTab(screens.tabBeforeSettings)
        // That tab can have one on top as well.
        setStack(screens.stackBelowSettings())
    }

    /** Beside the list there is a page that nobody has opened. Once something is changed there, it isn't left by itself. */
    fun keepShownPage(isListBeside: Boolean) {
        if (isListBeside && screens.stack.last() == Routes.Settings) pushRoute(screens.lastSettingsPage)
    }

    private fun OpenScreens.stackBelowSettings(): List<Routes> =
        if (tab == Routes.Settings) listOf(tab) else stack.dropLastWhile { Routes.settingsPath(it) != null }

    /** Shows [stack], which begins with its tab, instead of what was open in that tab. */
    fun openTab(stack: List<Routes>) {
        val others = screens.stacks
            .filterKeys { Routes.isTab(it) }
            // They would start again as soon as the user returns.
            .mapValues { (_, routes) -> routes.dropLastWhile { Routes.isPlayer(it) || it is Routes.PairingScanner } }
        val tab = stack.first()
        screens = OpenScreens(
            tab = tab,
            stacks = others + (tab to stack),
            tabBeforeSettings = when {
                tab != Routes.Settings -> Routes.Home
                screens.tab == Routes.Settings -> screens.tabBeforeSettings
                else -> screens.tab.takeIf { Routes.isTab(it) } ?: Routes.Home
            },
            lastSettingsPage = stack.settingsPage(),
        )
    }

    private fun List<Routes>.openOnTop(route: Routes): List<Routes> = takeWhile { it != route } + route
}
