/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import kotlinx.serialization.Serializable

/** Identifiers are scoped to a server. All intervals are half-open UTC epoch milliseconds. */
@Serializable
data class TvChannel(
    val id: String,
    val name: String,
    val number: String = "",
    val kind: String = "library",
    val logo: String = "",
    val groups: List<String> = emptyList(),
    val actions: Set<String> = emptySet(),
    val unavailable: String? = null,
    val revision: Long = 0,
    val watermark: Boolean = false,
    val logoPath: String? = null,
)

@Serializable
data class TvAiring(
    val id: String,
    val channelId: String,
    val start: Long,
    val end: Long,
    val title: String,
    val episode: String? = null,
    val metadataId: MetadataId? = null,
    val rating: String? = null,
    val art: String? = null,
    val actions: Set<String> = emptySet(),
    val revision: Long = 0,
) {
    operator fun contains(time: Long): Boolean = time >= start && time < end
}

@Serializable
data class TvPreference(
    val favorite: Boolean = false,
    val hidden: Boolean = false,
    val position: Int? = null,
    val lastViewed: Long? = null,
    val reminders: Set<String> = emptySet(),
    val revision: Long = 0,
)

@Serializable
data class TvRow(
    val channel: TvChannel,
    val programs: List<TvAiring> = emptyList(),
    val preference: TvPreference = TvPreference(),
)

@Serializable
data class TvGuide(
    val now: Long,
    val rows: List<TvRow>,
    val canManage: Boolean = false,
    val nextPage: Int? = null,
)

@Serializable
data class TvTune(
    val channelId: String,
    val at: Long? = null,
)

/** While nothing can be played now, [file] and [session] are null and [airing] tells until when. */
@Serializable
data class TvPlayback(
    val channel: TvChannel,
    val airing: TvAiring,
    val now: Long,
    val position: Long,
    val file: MediaLinkId? = null,
    val session: String? = null,
    val availableFrom: Long = airing.start,
    val availableUntil: Long = airing.end,
    /** What this viewer can watch next. Only while nothing can be played now. */
    val next: TvAiring? = null,
) {
    val isPlayable: Boolean get() = file != null || session != null
}

/** A program that somebody wants to be reminded of, at its present time. */
@Serializable
data class TvReminder(
    val channel: TvChannel,
    val airing: TvAiring,
)

@Serializable
data class ChannelTemplate(
    val id: String,
    val name: String,
    val revision: Int = 1,
    val shows: Set<Int> = emptySet(),
    val movies: Set<Int> = emptySet(),
    val networks: Set<Int> = emptySet(),
    val genres: Set<String> = emptySet(),
    val excludeShows: Set<Int> = emptySet(),
    val formats: Set<String> = setOf("Shows", "Movies"),
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val maxMinutes: Int? = null,
    val maxAge: Int? = null,
    val turns: Int = 1,
    val color: String = "#80305c",
    val initials: String = "",
    val blocks: List<ChannelBlock> = emptyList(),
    val continuous: Boolean = true,
    val minimumRuleVersion: Int = 1,
    val allOf: Set<String> = emptySet(),
    val logoPath: String? = null,
    val category: String = "Themes",
)

@Serializable
data class ChannelCatalog(
    val version: Int,
    val templates: List<ChannelTemplate>,
)

@Serializable
data class ChannelBlock(
    val startMinute: Int,
    val days: Set<Int> = (1..7).toSet(),
    val date: String? = null,
    val minutes: Int = 120,
    val exact: Boolean = true,
    val titles: List<String> = emptyList(),
    val label: String = "",
)

@Serializable
data class ChannelDefinition(
    val id: String = "",
    val revision: Long = 0,
    val name: String = "",
    val number: String = "",
    val logo: String = "",
    val group: String = "",
    val shared: Boolean = false,
    val viewers: Set<String> = emptySet(),
    val template: ChannelTemplate? = null,
    val previousTemplate: ChannelTemplate? = null,
    val format: String = "Both",
    val include: List<String> = emptyList(),
    val exclude: Set<String> = emptySet(),
    val libraries: Set<String> = emptySet(),
    val requiredGenres: Set<String> = emptySet(),
    val excludedGenres: Set<String> = emptySet(),
    val turns: Int = 1,
    val movieEvery: Int = 4,
    val order: String = "Rotate",
    val specials: Boolean = false,
    val weights: Map<String, Int> = emptyMap(),
    val cooldownMinutes: Int = 0,
    val continuous: Boolean = true,
    val zone: String = "UTC",
    val blocks: List<ChannelBlock> = emptyList(),
    val filler: List<String> = emptyList(),
    val bumpers: List<String> = emptyList(),
    val watermark: Boolean = false,
)

@Serializable
data class ChannelPick(
    val id: String,
    val title: String,
    val reason: String,
    val minutes: Long = 0,
)

@Serializable
data class ChannelPreview(
    val matches: List<ChannelPick>,
    val programs: List<TvAiring>,
    val hours: Long,
    val firstRepeat: Long? = null,
    /** Titles that are longer than every time they could be played in. */
    val omitted: List<String> = emptyList(),
    val added: List<String> = emptyList(),
    val removed: List<String> = emptyList(),
)

@Serializable
data class ChannelEditor(
    val definitions: List<ChannelDefinition>,
    val templates: List<ChannelTemplate>,
    val counts: Map<String, Int>,
    val zone: String,
    val genres: List<String> = emptyList(),
    val libraries: Map<String, String> = emptyMap(),
    val profiles: Map<String, String> = emptyMap(),
    val labels: Map<String, String> = emptyMap(),
    /** The names of the owners of those [definitions] that other administrators share. */
    val owners: Map<String, String> = emptyMap(),
    /** How many titles are still being updated, after which more templates can have programs. */
    val pendingTitles: Int = 0,
    /** Who edits. They are among the [profiles] too, for the channels of others. */
    val userId: String = "",
)
