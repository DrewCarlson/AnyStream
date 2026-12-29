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

import anystream.models.RequestNews
import anystream.models.RequestProgress
import anystream.models.api.MediaRequest
import anystream.presentation.newepisodes.toBadge
import anystream.routing.Routes
import kotlin.time.Instant

/** What a message tells the user about requests. */
data class RequestNotice(
    val title: String,
    val text: String? = null,
    val opens: Routes = Routes.Requests,
    /** Identifies it together with the user. Later news are another one. */
    val until: Instant,
)

/** A message above all screens. It isn't shown before a player is closed. */
data class RequestMessage(
    val notice: RequestNotice,
    /** Each one is only shown once on a device, whether or not somebody looks at it. */
    val onShown: () -> Unit = {},
    val onOpen: () -> Unit = {},
)

/** What waits for the user in the lists of requests. */
data class RequestCounts(
    /** Own requests with something new. */
    val news: Int = 0,
    /** Those that somebody who manages downloads has to look at. Always 0 for others. */
    val waiting: Int = 0,
)

/** @param since the latest news that this device has shown. */
fun List<MediaRequest>.toNotice(since: Instant): RequestNotice? {
    val new = filter { it.isUnseen && it.news != null && (it.newsAt ?: return@filter false) > since }
    val until = new.mapNotNull { it.newsAt }.maxOrNull() ?: return null
    val single = new.singleOrNull() ?: return RequestNotice("${new.size} updates to your requests", until = until)
    val title = "\"${single.title}\""
    return when (single.news) {
        RequestNews.APPROVED -> {
            val text = "It's downloading now".takeIf { single.progress == RequestProgress.DOWNLOADING }
            RequestNotice("$title was approved", text, single.route, until)
        }

        RequestNews.DENIED -> {
            RequestNotice("$title was denied", single.answer?.takeIf(String::isNotBlank), until = until)
        }

        RequestNews.READY -> {
            RequestNotice("$title is ready to watch", single.partText, single.route, until)
        }

        RequestNews.ENDED, null -> {
            RequestNotice("$title is no longer available", until = until)
        }
    }
}

/** Like "Season 5 · 3 of 10 episodes", null for movies. */
private val MediaRequest.partText: String?
    get() {
        val scope = scopeLabel ?: return null
        val episodes = when {
            dueCount == 0 -> null
            hereCount < dueCount -> "$hereCount of ${episodes(dueCount)}"
            else -> episodes(dueCount)
        }
        return listOfNotNull(scope, episodes).joinToString(" · ")
    }

/** What there is little room for. */
data class TabBadge(
    val text: String,
    /** The same in words, like "New episodes: 3. Requests: 1". */
    val spoken: String,
)

/** Of the tab with the libraries and lists. */
fun libraryBadge(
    newEpisodes: Int?,
    requests: Int,
): TabBadge? = badge("New episodes" to (newEpisodes ?: 0), "Requests" to requests)

/** Of the tab with the settings, where the downloads of the server are. */
fun serverBadge(
    attention: Int,
    requests: Int,
): TabBadge? = badge("Needs attention" to attention, "Requests" to requests)

private fun badge(vararg parts: Pair<String, Int>): TabBadge? {
    val text = parts.sumOf { it.second }.toBadge() ?: return null
    return TabBadge(text, parts.mapNotNull { (name, count) -> count.toBadge()?.let { "$name: $it" } }.joinToString(". "))
}
