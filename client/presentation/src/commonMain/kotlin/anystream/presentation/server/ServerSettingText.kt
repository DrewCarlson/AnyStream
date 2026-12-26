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
package anystream.presentation.server

import anystream.client.AnyStreamClientException
import anystream.models.api.SettingView
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The names of the categories on the server, in the order they are shown. */
private val CATEGORIES = listOf(
    "libraries" to "Libraries",
    "metadata" to "Metadata",
    "images" to "Artwork",
    "subtitles" to "Subtitles",
    "streaming" to "Streaming",
    "hardware" to "Hardware acceleration",
    "dlna" to "DLNA",
    "network" to "Network",
    "scrobbling" to "Last.fm and Trakt",
    "backups" to "Backups",
    "performance" to "Performance",
)

/** They are stored, but nothing on the server uses them yet. */
private val UNUSED_SETTINGS = setOf(
    "libraries.scan_on_add",
    "libraries.show_unmatched",
    "metadata.preferred_language",
    "metadata.preferred_country",
    "metadata.refresh_enabled",
    "metadata.merge_policy",
    "images.refetch_enabled",
    "ui.recently_added_window",
    "workers.enrich",
    "rate_limits.wire_rps",
    "jobs.max_attempts",
    "parsers.movie",
    "parsers.tv",
    "provider_chains.movie",
    "provider_chains.tv",
)

private class SettingText(
    val title: String,
    val description: String,
)

/** The server also has texts, which older apps show and which are for settings that this version doesn't know. */
private val TEXTS = mapOf(
    "libraries.watch_filesystem" to SettingText("Watch for new files", "Changes in your folders appear without a scan."),
    "libraries.scan_interval" to SettingText(
        "Scan interval",
        "How often to scan all folders for missed changes, like 12h or 7d. Enter 0 to turn it off.",
    ),
    "libraries.trash_days" to SettingText(
        "Keep missing files",
        "How many days to keep watch history for files that disappear. Enter 0 to keep it until you remove it.",
    ),
    "markers.enabled" to SettingText("Detect intros and credits", "Analyzes your videos so you can skip these parts."),
    "loudness.enabled" to SettingText("Analyze music loudness", "Lets apps play all tracks at a similar volume."),
    "books.look_up_details" to SettingText(
        "Look up books online",
        "Gets missing details from Open Library, which receives the titles, authors and ISBNs of your books and audiobooks.",
    ),
    "books.use_metadata_service" to SettingText(
        "Use AnyStream's metadata service for books",
        "It's asked before Open Library when books are looked up online, and receives the same details.",
    ),
    "music.look_up_details" to SettingText(
        "Look up music online",
        "Gets missing covers, genres, and years of albums, and photos and biographies of artists, from AnyStream's metadata " +
            "service, which receives the names of your albums and their artists.",
    ),
    "previews.enabled" to SettingText("Preview thumbnails", "Creates small images of every video to show while seeking."),
    "watcher.debounce_ms" to SettingText("Delay before reading changed files", "In milliseconds. Gives files time to finish copying."),
    "refresh.airing_lead_window" to SettingText("Before a new episode", "How early to start updating metadata, like 24h."),
    "refresh.airing_trail_window" to SettingText("After a new episode", "How long to keep updating metadata."),
    "refresh.unreleased_far_cadence" to SettingText("More than 30 days before release", "How often to update metadata."),
    "refresh.unreleased_near_cadence" to SettingText("Last 30 days before release", "How often to update metadata."),
    "refresh.unreleased_imminent_cadence" to SettingText("Day before release", "How often to update metadata."),
    "refresh.released_recent_cadence" to SettingText("First 90 days after release", "How often to update metadata."),
    "refresh.released_old_cadence" to SettingText("More than 90 days after release", "How often to update metadata."),
    "refresh.ended_cadence" to SettingText("Ended shows", "How often to update metadata."),
    "images.refetch_active_cadence" to SettingText("Shows with new episodes", "How often to update artwork."),
    "images.refetch_idle_cadence" to SettingText("Everything else", "How often to update artwork."),
    "subtitles.opensubtitles_key" to SettingText(
        "OpenSubtitles.com API key",
        "Needed to search for subtitles. Get one for free in your account at opensubtitles.com, under \"API consumers\".",
    ),
    "subtitles.opensubtitles_user" to SettingText(
        "OpenSubtitles.com username",
        "Lets you download more subtitles per day. Don't use your email address.",
    ),
    "subtitles.opensubtitles_password" to SettingText("OpenSubtitles.com password", ""),
    "subtitles.auto_languages" to SettingText(
        "Download subtitles automatically",
        "Languages to get for videos added in the last 7 days, like en, de. Leave it empty to turn this off.",
    ),
    "streaming.remote_max_mbps" to SettingText(
        "Remote bandwidth limit",
        "Maximum Mbps for each stream outside your home network. Enter 0 for no limit.",
    ),
    "streaming.local_networks" to SettingText("Home network", "Addresses and networks that count as home, separated by commas."),
    "streaming.max_video_encodings" to SettingText(
        "Simultaneous transcodes",
        "How many videos the server can transcode at the same time. Enter 0 for no limit.",
    ),
    "downloads.max_gb" to SettingText(
        "Storage for transcoded downloads",
        "Maximum GB for files waiting to be downloaded. Enter 0 for no limit.",
    ),
    "prepared.start_hour" to SettingText(
        "Start optimizing at",
        "Hour of the day in the server's time zone. Use the same start and end hour to run all day.",
    ),
    "prepared.end_hour" to SettingText("Stop optimizing at", "Hour of the day in the server's time zone."),
    "prepared.max_gb" to SettingText("Storage for optimized versions", "Maximum GB for all optimized versions. Enter 0 for no limit."),
    "cinema.pre_roll_folder" to SettingText(
        "Pre-roll folder",
        "Plays a video from this folder before movies for users with cinema mode on. Leave it empty for none.",
    ),
    "hardware.enabled" to SettingText("Use hardware acceleration", "Transcodes videos on your graphics card instead of the CPU."),
    "hardware.preferred_device" to SettingText(
        "Preferred graphics card",
        "The ID or name of the card to use first. Leave it empty to use the least busy one.",
    ),
    "hardware.max_conversions" to SettingText(
        "Simultaneous transcodes per graphics card",
        "Extra videos use another card or the CPU. Enter 0 for no limit.",
    ),
    "hardware.tone_mapping" to SettingText(
        "Hardware tone mapping",
        "Converts HDR to SDR faster than the CPU. Colors can look slightly different.",
    ),
    "hardware.decoded_codecs" to SettingText(
        "Hardware decoding",
        "Enter all, or some of h264, hevc, av1, vp9, mpeg2video and vc1, separated by commas. Remove a codec that causes errors.",
    ),
    "hardware.low_power" to SettingText("Intel low-power encoding", "Automatic uses it only when needed. Some models are faster with it."),
    "discovery.enabled" to SettingText("Local network discovery", "Lets apps on your network find this server."),
    "discovery.name" to SettingText("Server name", "Shown to everyone on your network."),
    "scrobbling.lastfm_key" to SettingText(
        "Last.fm API key",
        "Create one at last.fm/api/account/create. You don't need a callback address.",
    ),
    "scrobbling.lastfm_secret" to SettingText("Last.fm shared secret", "Shown with your API key."),
    "scrobbling.trakt_id" to SettingText(
        "Trakt client ID",
        "Create an app at trakt.tv/oauth/applications and enter \"urn:ietf:wg:oauth:2.0:oob\" as the redirect URI.",
    ),
    "scrobbling.trakt_secret" to SettingText("Trakt client secret", "Shown with your client ID."),
    "backups.interval" to SettingText("Automatic backups", "How often to back up the database, like 24h. Enter 0 to turn it off."),
    "backups.kept" to SettingText("Backups to keep", "Older automatic backups are deleted. Backups you create yourself are kept."),
    "workers.discover" to SettingText("Folders to read at once", ""),
    "workers.identify" to SettingText("Titles to match at once", ""),
    "workers.analyze" to SettingText("Files to analyze at once", ""),
    "workers.images" to SettingText("Images to download at once", ""),
    "jobs.retry_backoff" to SettingText("Retry delays", "One for each attempt, separated by commas."),
    "jobs.scan_inflight_cap" to SettingText("Tasks per scan", "Keeps a large scan from blocking other work."),
)

/** Whether changing it has an effect. */
val SettingView.isUsed: Boolean get() = key !in UNUSED_SETTINGS

val SettingView.label: String get() = TEXTS[key]?.title ?: title.ifBlank { key }

val SettingView.hint: String? get() = (TEXTS[key]?.description ?: description).ifBlank { null }

/** Texts and times are stored as JSON with quotes, which nobody has to enter. */
val SettingView.text: String get() = value.trim('"')

/** How the server stores the entered [text]. */
fun SettingView.toValue(text: String): String = if (type != "enum" && defaultValue.startsWith('"')) "\"${text.trim()}\"" else text.trim()

private val constraintsJson = Json { ignoreUnknownKeys = true }

private fun SettingView.parseConstraints(): JsonObject? =
    constraints?.let { runCatching { constraintsJson.parseToJsonElement(it).jsonObject }.getOrNull() }

/** The server only tells whether it has a value. */
val SettingView.isSecret: Boolean get() = parseConstraints()?.get("secret")?.jsonPrimitive?.content == "true"

/** The values and their names, empty when anything can be entered. */
val SettingView.choices: List<Pair<String, String>>
    get() {
        val constraints = parseConstraints() ?: return emptyList()
        return (constraints["members"] ?: constraints["values"])
            ?.jsonArray
            ?.map { it.jsonPrimitive.content }
            .orEmpty()
            .map { it to if (it == "auto") "Automatic" else it.replaceFirstChar(Char::uppercase) }
    }

fun List<SettingView>.matching(search: String): List<SettingView> =
    filter { setting -> listOfNotNull(setting.label, setting.hint, setting.key).any { it.contains(search, ignoreCase = true) } }

class SettingCategory(
    val id: String,
    val title: String,
    val basic: List<SettingView>,
    /** Rarely needed. */
    val advanced: List<SettingView>,
)

fun List<SettingView>.toCategories(): List<SettingCategory> {
    val settings = groupBy { it.category }
    val names = CATEGORIES.toMap()
    return (names.keys + settings.keys).mapNotNull { id ->
        val (advanced, basic) = settings[id]?.partition { it.tier == "advanced" } ?: return@mapNotNull null
        SettingCategory(id, names[id] ?: id.replaceFirstChar(Char::uppercase), basic, advanced)
    }
}

/** What is wrong with a value, when the server refused it because of that. */
fun Throwable.settingRejection(): String? =
    message.takeIf { (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.BadRequest }
