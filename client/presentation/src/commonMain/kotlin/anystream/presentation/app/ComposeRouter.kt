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
import androidx.compose.runtime.setValue
import anystream.routing.CommonRouter
import anystream.routing.Routes

/**
 * What is open in all tabs.
 *
 * @param tab the selected one. The pages of the login also have one, which is their first page.
 * @param stacks each begins with its tab. Tabs that were never opened are missing.
 */
internal data class OpenScreens(
    val tab: Routes,
    val stacks: Map<Routes, List<Routes>>,
) {
    /** The screens of the selected tab, the last one is shown. */
    val stack: List<Routes> get() = stacks.getValue(tab)

    val canGoBack: Boolean get() = stack.size > 1 || (Routes.isTab(tab) && tab != Routes.Home)

    /** The library that is shown, or that led to what is shown. */
    val library: Routes.Library? get() = stack.filterIsInstance<Routes.Library>().lastOrNull()?.let { Routes.Library(it.libraryId) }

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
    var screens by mutableStateOf(initialScreens)
        private set

    private fun setStack(stack: List<Routes>) {
        screens = screens.copy(stacks = screens.stacks + (screens.tab to stack))
    }

    /** Never replaces the first page of a tab. */
    override fun replaceTop(route: Routes) {
        val stack = screens.stack
        setStack((if (stack.size > 1) stack.dropLast(1) else stack).openOnTop(route))
    }

    /** Returns to [route] when it is already open, so repeated taps and links between titles don't pile up. */
    override fun pushRoute(route: Routes) {
        if (route in Routes.TABS) openTab(listOf(route)) else setStack(screens.stack.openOnTop(route))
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

    /** Shows [stack], which begins with its tab, instead of what was open in that tab. */
    fun openTab(stack: List<Routes>) {
        val others = screens.stacks
            .filterKeys { Routes.isTab(it) }
            // They would start again as soon as the user returns.
            .mapValues { (_, routes) -> routes.dropLastWhile { it is Routes.Player || it == Routes.PairingScanner } }
        screens = OpenScreens(stack.first(), others + (stack.first() to stack))
    }

    private fun List<Routes>.openOnTop(route: Routes): List<Routes> = takeWhile { it != route } + route
}
