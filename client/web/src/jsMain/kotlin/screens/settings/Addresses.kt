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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.presentation.settings.things.ThingKind
import anystream.routing.OverviewPage
import anystream.screens.settings.policies.POLICIES_PAGE
import anystream.screens.settings.policies.POLICIES_PATH
import app.softwork.routingcompose.Router
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import kotlinx.browser.window
import org.w3c.dom.events.Event

/** All addresses of the settings. Links are only written with these. */
const val SETTINGS_ADDRESS = "/settings"

/** Of what the user who is signed in has played. */
const val HISTORY_ADDRESS = "/history"
const val OWN_STATISTICS_ADDRESS = "/history/stats"

/** @param place the id of a group or setting to scroll to. */
fun settingsAddress(
    page: String,
    place: String? = null,
): String = "$SETTINGS_ADDRESS/${page.encodeURLPathPart()}" + place?.let { "#${it.encodeURLPathPart()}" }.orEmpty()

/** The [page] with the dialog of a thing. */
fun thingAddress(
    page: String,
    kind: ThingKind,
    id: String,
): String = "${settingsAddress(page)}/${kind.path}/${id.encodeURLPathPart()}"

fun thingAddress(
    kind: ThingKind,
    id: String,
): String = thingAddress(kind.page, kind, id)

fun policiesAddress(): String = "${settingsAddress(POLICIES_PAGE)}/$POLICIES_PATH"

/** @param id of a policy, `NEW_THING` or `POLICY_SETUP`. */
fun policyAddress(id: String): String = "${policiesAddress()}/${id.encodeURLPathPart()}"

internal const val TASK_PARAMETER = "task"

/** @param page null for the overview itself. */
fun overviewAddress(page: OverviewPage? = null): String = settingsAddress("overview") + page?.let { "/${it.path}" }.orEmpty()

/** The activity, with everything about a task. */
fun taskAddress(id: String): String = "${overviewAddress(OverviewPage.ACTIVITY)}?$TASK_PARAMETER=${id.encodeURLParameter()}"

/** @param query without the question mark. */
fun filesAddress(query: String = ""): String = overviewAddress(OverviewPage.FILES) + if (query.isEmpty()) "" else "?$query"

fun fileAddress(id: String): String = "${overviewAddress(OverviewPage.FILES)}/${id.encodeURLPathPart()}"

fun folderAddress(id: String): String = "${overviewAddress(OverviewPage.FILES)}/folders/${id.encodeURLPathPart()}"

fun fileProblemAddress(id: String): String = "${overviewAddress(OverviewPage.FILES)}/problems/${id.encodeURLPathPart()}"

fun storageAddress(): String = overviewAddress(OverviewPage.STORAGE)

fun playingAddress(sessionId: String): String = "${overviewAddress()}/playing/${sessionId.encodeURLPathPart()}"

/** What is behind the # of the address. */
internal class PlaceOnPage(
    val id: String?,
    /** Another one each time, also for the same place. */
    val count: Int,
)

/** The router knows nothing of what is behind the #. */
internal object SettingsPlace {
    var current by mutableStateOf(PlaceOnPage(null, 0))
        private set

    fun open(hash: String) {
        current = PlaceOnPage(hash.removePrefix("#").decoded().ifEmpty { null }, current.count + 1)
    }

    /** Until it is cancelled, for the buttons of the browser and links in it. */
    @Composable
    fun Follow() {
        DisposableEffect(Unit) {
            val update: (Event) -> Unit = { open(window.location.hash) }
            update(Event("load"))
            window.addEventListener("hashchange", update)
            window.addEventListener("popstate", update)
            onDispose {
                window.removeEventListener("hashchange", update)
                window.removeEventListener("popstate", update)
            }
        }
    }
}

/** To one of these. [GuardedRouter] sees to the place behind the #. */
fun Router.navigateTo(
    address: String,
    replace: Boolean = false,
) = navigate(address, replace = replace)

/** What somebody typed can end in the middle of an escaped character. */
private fun String.decoded(): String = runCatching { decodeURLPart() }.getOrDefault(this)

/** The parts of a [path] without the query, like "settings", "users", "user", "1". */
internal fun pathParts(path: String): List<String> =
    path
        .substringBefore('#')
        .substringBefore('?')
        .split('/')
        .filter { it.isNotEmpty() }
        .map { it.decoded() }

internal fun isSettingsPath(path: String): Boolean = pathParts(path).firstOrNull() == "settings"

/** The kind and the id of the thing whose dialog is open at [path]. */
internal fun openThing(path: String): Pair<ThingKind, String>? {
    val parts = pathParts(path)
    if (parts.size != 4 || parts.first() != "settings") return null
    val kind = ThingKind.find(parts[2])?.takeIf { it.page == parts[1] } ?: return null
    return kind to parts[3]
}

/** The same for all addresses of one page, also while a dialog is open on it. */
internal fun pageKey(path: String): String {
    val page = path.substringBefore('#').substringBefore('?')
    return if (openThing(page) == null) page else page.split('/').take(3).joinToString("/")
}
