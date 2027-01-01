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
package anystream.presentation.household

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.client.ShownNews
import anystream.models.UserId
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestsResponse
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppNotice
import anystream.presentation.settings.things.ThingKind
import anystream.routing.Routes
import kotlin.time.Instant

/** The id of the page where the user answers, see [ThingKind.PROFILE]. */
internal val JoinRequest.thingId: String get() = "request-$id"

/** What the user is asked, on the page with the answers. */
internal val JoinRequest.question: String get() = "${user.displayName} asks you to join their household"

private val JoinRequestsResponse.latest: Instant
    get() = (received.map { it.createdAt } + joined.mapNotNull { it.decidedAt }).maxOrNull() ?: Instant.fromEpochSeconds(0)

/**
 * @param since the latest news that this device has shown. Null for a new device, where only what needs an answer is told.
 */
internal fun JoinRequestsResponse.toNotice(since: Instant?): AppNotice? {
    val asked = received.filter { since == null || it.createdAt > since }
    val new = joined.filter { since != null && (it.decidedAt ?: return@filter false) > since }
    val list = Routes.SettingsPage(ThingKind.PROFILE.page)
    val joinedText = when (new.size) {
        0 -> null
        1 -> "${new.single().user.displayName} joined your household"
        else -> "${new.size} people joined your household"
    }
    val title = when {
        asked.size == 1 -> asked.single().question
        asked.isNotEmpty() -> "${asked.size} requests to join a household"
        else -> joinedText ?: return null
    }
    val opens = asked.singleOrNull()?.let { Routes.SettingsThing(list.page, ThingKind.PROFILE, it.thingId) } ?: list
    return AppNotice(title, text = joinedText.takeIf { asked.isNotEmpty() }, opens = opens, until = latest)
}

/**
 * What to tell the user about their household.
 *
 * @param openRoute the page that is shown, null when the user sees another one.
 * @return null while there is nothing to tell, or while something is played on its own page.
 */
@Composable
internal fun householdMessage(
    client: AnyStreamClient,
    userId: UserId?,
    openRoute: Routes?,
    onOpen: (Routes) -> Unit,
): AppMessage? {
    if (userId == null) return null
    val latest by client.household.requests.collectAsState()
    val requests = latest?.takeIf { it.userId == userId }?.response
    val store = client.shownHouseholdNews
    val writes by store.writes.collectAsState()
    val shown = remember(userId, writes) { store.read(userId) }
    val notice = remember(requests, shown) { requests?.toNotice(shown) }
    val isOnPage = openRoute.isAboutProfiles
    LaunchedEffect(userId, requests, shown, notice, isOnPage) {
        // The first time there is only something to tell when somebody has to answer. Those who look at the list know it.
        if (requests != null && (notice == null || isOnPage)) store.tell(userId, requests.latest)
    }
    if (notice == null || isOnPage || Routes.isPlayer(openRoute)) return null
    return AppMessage(
        notice = notice,
        wasTold = { store.read(userId)?.let { it >= notice.until } == true },
        onShown = { store.tell(userId, notice.until) },
        onOpen = {
            store.tell(userId, notice.until)
            onOpen(notice.opens)
        },
    )
}

/** An answered request is gone, so the latest one can be older than before. */
private fun ShownNews.tell(
    userId: UserId,
    until: Instant,
) {
    if (read(userId)?.let { it >= until } != true) write(userId, until)
}

private val Routes?.isAboutProfiles: Boolean
    get() = when (this) {
        is Routes.SettingsPage -> page == ThingKind.PROFILE.page
        is Routes.SettingsThing -> kind == ThingKind.PROFILE
        else -> false
    }

/**
 * What the system can tell while the app is closed. Whoever shows it has to write [AppNotice.until] to
 * [AnyStreamClient.shownHouseholdNews], so that the app doesn't tell it again.
 *
 * @param onAllAnswered when no request waits anymore, also because the user has answered on another device.
 */
suspend fun findHouseholdNotice(
    client: AnyStreamClient,
    userId: UserId,
    onAllAnswered: () -> Unit = {},
): AppNotice? {
    val requests = client.household.getRequests()
    // Somebody else can have signed in meanwhile.
    if (client.user.authedUser()?.id != userId) return null
    if (requests?.received.isNullOrEmpty()) onAllAnswered()
    val shown = client.shownHouseholdNews.read(userId)
    val notice = requests?.toNotice(shown)
    if (requests != null && notice == null) client.shownHouseholdNews.tell(userId, requests.latest)
    return notice
}
