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
    /** What a person calls it, null for the name of the site. */
    val name: String? = null,
    /** Of the browser that the cookies are from, as some sites only accept both together. */
    val userAgent: String? = null,
    /** Whether the site may post thanks with the account, which some need before a download. */
    val allowsThanks: Boolean = false,
    /** The comment that is posted with it, for sites that need one. */
    val thanksComment: String? = null,
)

/** The names of the values that an account can need. As text in the models, because newer servers can have others. */
enum class SiteCredential { API_KEY, PASSKEY, COOKIES, USERNAME, PASSWORD, PIN, CSRF_TOKEN }

/** Who can use a site. */
enum class SiteAccess { PUBLIC, SEMI_PRIVATE, PRIVATE, UNKNOWN }

/** One way to sign in. Without any [fields], no account is needed. */
@Poko
@Serializable
class SiteSignIn(
    /** Of [SiteCredential]. All are needed. */
    val fields: List<String> = emptyList(),
)

/** One way to connect to a site, such as its API or its pages. */
@Poko
@Serializable
class SiteRoute(
    val id: String,
    /** Tells it from the other routes of the same site, like "API". Only the name of the site when it has a single one. */
    val name: String,
    @Serializable(DownloadProtocolSerializer::class)
    val protocol: DownloadProtocol?,
    /** The usual one first. */
    val addresses: List<String> = emptyList(),
    /** Of [SiteAccess]. */
    val access: String = SiteAccess.UNKNOWN.name,
    /** As ISO 639-1 codes, empty when nobody knows. */
    val languages: List<String> = emptyList(),
    /** Of [SearchCategory]. */
    val categories: List<String> = emptyList(),
    /** The best one first. */
    val signIns: List<SiteSignIn> = emptyList(),
    /** Of [SiteCredential], which aren't necessary. */
    val optionalFields: List<String> = emptyList(),
    /** Whether the account posts thanks before each download, see [ReleaseProviderSettings.allowsThanks]. */
    val needsThanks: Boolean = false,
    val needsThanksComment: Boolean = false,
    /** Why it can't be added, in words for people. Null when it can. */
    val problem: String? = null,
)

/** A site that can be added. */
@Poko
@Serializable
class CatalogSite(
    val id: String,
    val name: String,
    /** The usual one first. */
    val routes: List<SiteRoute> = emptyList(),
    /** Other names that people search for. */
    val aliases: List<String> = emptyList(),
)

@Poko
@Serializable
class SiteCatalog(
    /** By name. */
    val sites: List<CatalogSite> = emptyList(),
    /** The one that is set for the server, as an ISO 639-1 code. Null for older servers. */
    val language: String? = null,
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
    /** Whether the stored key or account can't be read, like after restoring a backup on another server. */
    val isKeyUnreadable: Boolean = false,
    val status: ReleaseProviderStatus = ReleaseProviderStatus(),
    /** Null when the server doesn't know the site anymore, or is an older one. */
    val route: SiteRoute? = null,
    /** Of the [CatalogSite]. */
    val siteId: String? = null,
    /** Of the site itself, while [name] can be one that a person gave the account. Null like [route]. */
    val siteName: String? = null,
    /** Of [SiteCredential], those that are stored. Their values are never part of an answer. */
    val savedFields: List<String> = emptyList(),
    /** Whether the server doesn't know the site anymore, so it can only be removed. */
    val isGone: Boolean = false,
    /** What the owner should know about its settings, a complete sentence. */
    val warning: String? = null,
)

@Poko
@Serializable
class ReleaseProvidersResponse(
    /** Those that were added, also when they're off. Older servers have all that they know. */
    val providers: List<ReleaseProviderInfo> = emptyList(),
)

/** Replaces or checks the settings of a site. */
@Serializable
class ReleaseProviderBody(
    val settings: ReleaseProviderSettings,
    /** Null keeps the present one, which only works for the same address. An empty one removes it. */
    val key: String? = null,
    /**
     * By the name of the [SiteCredential]. Those that are missing stay, empty ones are removed. Older apps don't send this at all,
     * then everything stays that they don't know about.
     */
    val credentials: Map<String, String> = emptyMap(),
) {
    override fun toString(): String = "ReleaseProviderBody(settings=$settings)"
}

/** Adds a site, or another account of it. */
@Serializable
class NewReleaseProviderBody(
    /** Of the [SiteRoute]. */
    val routeId: String,
    val settings: ReleaseProviderSettings,
    /** By the name of the [SiteCredential]. */
    val credentials: Map<String, String> = emptyMap(),
) {
    override fun toString(): String = "NewReleaseProviderBody(routeId=$routeId, settings=$settings)"
}

/** One of the files that a release has at its site. */
@Poko
@Serializable
class ReleaseFileOption(
    val id: String,
    val title: String,
    val sizeBytes: Long? = null,
)

/** The answer instead of a download when a person has to choose one of several files. */
@Poko
@Serializable
class ReleaseFileChoice(
    val files: List<ReleaseFileOption>,
)

/** The result of a small search. */
@Poko
@Serializable
class ReleaseProviderCheck(
    /** False together with a null [problem] is one that only newer servers know. */
    val isWorking: Boolean,
    @Serializable(ProviderProblemSerializer::class)
    val problem: ProviderProblem? = null,
    val resultCount: Int = 0,
    /** The same as [ReleaseProviderInfo.warning] when it's saved like this. */
    val warning: String? = null,
)
