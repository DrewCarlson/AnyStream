/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.routing

import anystream.client.pairing.NearbyPairingCode
import anystream.client.together.TogetherClient.Companion.GROUP_PARAMETER
import anystream.client.together.parseGroupId
import anystream.models.MetadataId
import anystream.models.api.PairingLink
import anystream.models.api.WatchGroupId
import anystream.models.api.toServerAddress
import anystream.presentation.settings.things.ThingKind
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.http.encodeURLParameter
import io.ktor.http.parseQueryString
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private val CODE_LIFETIME = 2.minutes
private val LINK = Regex("anystream://open/(media|play)/([A-Za-z0-9_-]{1,64})/?(?:\\?([^#]*))?")

/** A link into the app, which can be written by anyone. */
data class DeepLink(
    val metadataId: MetadataId,
    /** Where the title is, null for the server that the app uses. */
    val server: String? = null,
    /** Whether to play it instead of showing its details. */
    val isPlaying: Boolean = false,
    /** Who the user can watch it with. */
    val groupId: WatchGroupId? = null,
) {
    fun toUrl(): String {
        val query = listOfNotNull(server?.let { "server=${it.encodeURLParameter()}" }, groupId?.let { "$GROUP_PARAMETER=${it.value}" })
            .joinToString("&")
            .let { if (it.isEmpty()) it else "?$it" }
        return "anystream://open/${if (isPlaying) "play" else "media"}/${metadataId.value}$query"
    }
}

/** Returns null unless everything in [url] is as expected. */
fun parseDeepLink(url: String): DeepLink? {
    val (type, id, query) = LINK.matchEntire(url)?.destructured ?: return null
    val parameters = try {
        parseQueryString(query)
    } catch (_: Exception) {
        // It has a broken escape sequence.
        return null
    }
    val servers = parameters.getAll("server").orEmpty()
    if (servers.size > 1) return null
    val server = servers.firstOrNull()?.let { it.toServerAddress() ?: return null }
    return DeepLink(MetadataId(id), server, isPlaying = type == "play", groupId = parseGroupId(parameters[GROUP_PARAMETER]))
}

/** What a shortcut on the home screen of the device, or a notification of the system, leads to. */
enum class AppShortcut(
    /** Begins with the tab. */
    internal val stack: List<Routes>,
) {
    SEARCH(listOf(Routes.Search)),
    DOWNLOADS(listOf(Routes.Libraries, Routes.Saved)),
    REQUESTS(listOf(Routes.Libraries, Routes.Requests)),
    HOUSEHOLD(listOf(Routes.Settings, Routes.SettingsPage(ThingKind.PROFILE.page))),
    ;

    /** Comes from a notification for one person. */
    internal val isPersonal: Boolean get() = this == REQUESTS || this == HOUSEHOLD
}

/** The code of another device, see [PairingLink] and [NearbyPairingCode]. */
class OpenedCode internal constructor(
    val text: String,
    private val openedAt: TimeMark,
) {
    /** The user has done something else since, and the code has probably ended. */
    val isOld: Boolean get() = openedAt.elapsedNow() > CODE_LIFETIME
}

/** Whether [url] comes from the QR code of another device that wants to be signed in. It can still be one that doesn't work. */
fun isPairingCode(url: String): Boolean = NearbyPairingCode.isNearby(url) || PairingLink.parse(url) != null

/** Keeps the last link that was opened until the user is signed in. */
@SingleIn(AppScope::class)
class DeepLinks internal constructor(
    private val timeSource: TimeSource,
) {
    @Inject
    constructor() : this(TimeSource.Monotonic)

    private val _pending = MutableStateFlow<DeepLink?>(null)
    val pending: StateFlow<DeepLink?> = _pending.asStateFlow()

    private val _shortcut = MutableStateFlow<AppShortcut?>(null)
    val shortcut: StateFlow<AppShortcut?> = _shortcut.asStateFlow()

    private val _pairing = MutableStateFlow<OpenedCode?>(null)

    /** Another device that wants to be signed in. Nothing happens to it before the user was asked. */
    val pairing: StateFlow<OpenedCode?> = _pairing.asStateFlow()

    fun open(shortcut: AppShortcut) {
        _shortcut.value = shortcut
    }

    internal fun finish(shortcut: AppShortcut) {
        _shortcut.compareAndSet(shortcut, null)
    }

    /**
     * Returns whether [url] is a link that the app knows.
     *
     * @param canPlay only when the user has chosen to play it, not for links from other apps and pages. Otherwise the
     * details are shown.
     */
    fun open(
        url: String,
        canPlay: Boolean = false,
    ): Boolean {
        if (isPairingCode(url)) {
            _pairing.value = OpenedCode(url, timeSource.markNow())
            return true
        }
        val link = parseDeepLink(url) ?: return false
        _pending.value = link.copy(isPlaying = link.isPlaying && canPlay)
        return true
    }

    /**
     * Runs [switch], after which somebody else may use the app that was just started. They get the link that is waiting when
     * they [canOpen] it, but nothing that was for the person before.
     *
     * @param switch returns whether it worked.
     */
    internal suspend fun handOver(
        canOpen: suspend (DeepLink) -> Boolean,
        switch: suspend () -> Boolean,
    ) {
        val link = _pending.getAndUpdate { null }
        val shortcut = _shortcut.getAndUpdate { null }
        var isKept = true
        var isSwitched = false
        try {
            isSwitched = switch()
            if (isSwitched && link != null) isKept = canOpen(link)
        } finally {
            // Another one may have been opened meanwhile.
            if (isKept) _pending.compareAndSet(null, link)
            if (!isSwitched || shortcut?.isPersonal != true) _shortcut.compareAndSet(null, shortcut)
        }
    }

    /** For another person, who has not opened it. */
    internal fun clear() {
        _pending.value = null
        _shortcut.value = null
        _pairing.value = null
    }

    internal fun finish(code: OpenedCode) {
        _pairing.compareAndSet(code, null)
    }

    /** Another link can have replaced [link]. */
    internal fun finish(
        link: DeepLink,
        next: DeepLink? = null,
    ) {
        _pending.compareAndSet(link, next)
    }
}
