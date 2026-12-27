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
package anystream.models.api

import anystream.models.DownloadProtocol
import anystream.models.ProviderProblem
import anystream.models.ProviderProblemSerializer
import anystream.models.ReleaseProviderId
import anystream.models.SearchCategory
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** How long torrents are seeded. Without both values, nothing is set. */
@Poko
@Serializable
class SeedingGoalSettings(
    val ratio: Double? = null,
    val minutes: Int? = null,
    /** Otherwise reaching one of the two is enough. */
    val needsBoth: Boolean = false,
)

/** What can be changed for a site. Its key is never part of an answer, see [ReleaseProviderInfo.hasKey]. */
@Poko
@Serializable
class ReleaseProviderSettings(
    /** All are off until somebody turns them on. */
    val isEnabled: Boolean = false,
    /** Null for the first of [ReleaseProviderInfo.addresses]. */
    val address: String? = null,
    /** The lowest wins between releases that are equally good. */
    val priority: Int = 25,
    /** Only for torrents, like the two goals. */
    val minimumSeeders: Int = 1,
    /** Null for the one of the download client. */
    val seedingGoal: SeedingGoalSettings? = null,
    /** For whole seasons. Null for the same goal. */
    val packSeedingGoal: SeedingGoalSettings? = null,
    /** What a release that only says MULTI has there, as ISO 639-2/T codes like `deu`. */
    val multiLanguages: List<String> = emptyList(),
    /** In 24 hours, null without a limit. */
    val searchLimit: Int? = null,
    val downloadLimit: Int? = null,
)

@Poko
@Serializable
class ReleaseProviderStatus(
    /** Of the last request, null when it worked. Null together with a [failedAt] is one that only newer servers know. */
    @Serializable(ProviderProblemSerializer::class)
    val problem: ProviderProblem? = null,
    val failedAt: Instant? = null,
    val succeededAt: Instant? = null,
    /** Nothing is asked before that. */
    val pausedUntil: Instant? = null,
    /** Whether it hasn't worked for hours, or won't work until somebody changes the settings. */
    val needsAttention: Boolean = false,
    /** In the last 24 hours. */
    val searchCount: Int = 0,
    val downloadCount: Int = 0,
)

@Poko
@Serializable
class ReleaseProviderInfo(
    val id: ReleaseProviderId,
    val name: String,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    /** The known addresses of the site, the usual one first. */
    val addresses: List<String> = emptyList(),
    /** Whether only users with a key can search it. */
    val needsKey: Boolean = false,
    /** Of [SearchCategory], as text because newer servers can have others. */
    val categories: List<String> = emptyList(),
    val settings: ReleaseProviderSettings,
    val hasKey: Boolean = false,
    /** Whether the stored key can't be read, like after restoring a backup on another server. */
    val isKeyUnreadable: Boolean = false,
    val status: ReleaseProviderStatus = ReleaseProviderStatus(),
)

@Poko
@Serializable
class ReleaseProvidersResponse(
    /** All that the server knows, also those that are off. */
    val providers: List<ReleaseProviderInfo> = emptyList(),
)

/** Replaces or checks the settings of a site. */
@Serializable
class ReleaseProviderBody(
    val settings: ReleaseProviderSettings,
    /** Null keeps the present one, which only works for the same address. An empty one removes it. */
    val key: String? = null,
) {
    override fun toString(): String = "ReleaseProviderBody(settings=$settings)"
}

/** The result of a small search. */
@Poko
@Serializable
class ReleaseProviderCheck(
    /** False together with a null [problem] is one that only newer servers know. */
    val isWorking: Boolean,
    @Serializable(ProviderProblemSerializer::class)
    val problem: ProviderProblem? = null,
    val resultCount: Int = 0,
)
