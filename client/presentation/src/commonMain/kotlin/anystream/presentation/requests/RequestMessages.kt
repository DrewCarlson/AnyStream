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
package anystream.presentation.requests

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import anystream.client.AnyStreamClient
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.api.MediaRequest
import anystream.presentation.app.AppMessage
import anystream.presentation.app.AppNotice
import anystream.routing.Routes
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val COUNT_INTERVAL = 3.seconds

/** @param userId null as long as nobody is signed in. */
@Composable
internal fun requestCounts(
    client: AnyStreamClient,
    userId: UserId?,
): RequestCounts {
    val own by client.requests.own.collectAsState()
    val joining by client.household.requests.collectAsState()
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val isManager = userId != null && Permission.check(Permission.ManageTorrents, permissions.orEmpty())
    val waiting by produceState(0, userId, isManager) {
        value = 0
        if (!isManager) return@produceState
        client.requests.reviewChanges.conflate().collect {
            // Older servers don't know it.
            attempt { client.requests.getCount() }?.let { count -> value = count }
            delay(COUNT_INTERVAL)
        }
    }
    return RequestCounts(
        news = own
            ?.takeIf { userId != null && it.userId == userId }
            ?.news
            .orEmpty()
            .size,
        waiting = waiting,
        household = joining
            ?.takeIf { userId != null && it.userId == userId }
            ?.received
            .orEmpty()
            .size,
    )
}

/**
 * What to tell the user about requests. The first time a device only finds out what is there.
 *
 * @param openRoute the page that is shown, which says it better when it's about the same. Null when the user sees another one.
 * @return null while there is nothing to tell, or while something is played on its own page.
 */
@Composable
internal fun requestMessage(
    client: AnyStreamClient,
    userId: UserId?,
    openRoute: Routes?,
    onOpen: (Routes) -> Unit,
): AppMessage? {
    if (userId == null) return null
    val latest by client.requests.own.collectAsState()
    val own = latest?.takeIf { it.userId == userId }
    val writes by client.shownRequestNews.writes.collectAsState()
    val shown = remember(userId, writes) { client.shownRequestNews.read(userId) }

    fun told(until: Instant) = client.shownRequestNews.write(userId, until)
    LaunchedEffect(userId, own != null, shown == null) {
        val known = own ?: return@LaunchedEffect
        if (shown == null) told(known.news.latestNews)
    }
    val news = own?.news.orEmpty()
    val notice = remember(news, shown) { shown?.let(news::toNotice) } ?: return null
    if (Routes.isPlayer(openRoute) || openRoute == Routes.Requests || openRoute == notice.opens) return null
    return AppMessage(
        notice = notice,
        wasTold = { client.shownRequestNews.read(userId)?.let { it >= notice.until } == true },
        onShown = { told(notice.until) },
        onOpen = {
            told(notice.until)
            onOpen(notice.opens)
        },
    )
}

private val List<MediaRequest>.latestNews: Instant
    get() = mapNotNull { it.newsAt }.maxOrNull() ?: Instant.fromEpochSeconds(0)

/**
 * What the system can tell about requests while the app is closed. Whoever shows it has to write [AppNotice.until] to
 * [AnyStreamClient.shownRequestNews], so that the app doesn't tell it again.
 *
 * @param onAllSeen when there is nothing new anymore, also because the user has seen it on another device.
 */
suspend fun findRequestNotice(
    client: AnyStreamClient,
    userId: UserId,
    onAllSeen: () -> Unit = {},
): AppNotice? {
    val news = client.requests
        .getOwn(isUnseen = true)
        .requests
        .filter { it.isUnseen }
    // Somebody else can have signed in meanwhile.
    if (client.user.authedUser()?.id != userId) return null
    if (news.isEmpty()) onAllSeen()
    val shown = client.shownRequestNews.read(userId)
    if (shown == null) client.shownRequestNews.write(userId, news.latestNews)
    return shown?.let(news::toNotice)
}
