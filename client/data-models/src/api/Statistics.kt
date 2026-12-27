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

import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.TolerantEnumListSerializer
import anystream.models.TolerantEnumSerializer
import anystream.models.TolerantEnumSetSerializer
import anystream.models.UserId
import anystream.models.UserPublic
import kotlinx.datetime.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * What the statistics are about, null doesn't limit it. Every filter can be combined with the others, and what is pressed
 * in a chart is one of them, so that the entries behind a value add up to it.
 */
data class StatsQuery(
    /** Where the days begin, like "Europe/Berlin". */
    val zone: String,
    val from: LocalDate? = null,
    /** The last day, which is part of it. */
    val to: LocalDate? = null,
    /** Only for the statistics of the server. */
    val userId: UserId? = null,
    val kind: StatsKind? = null,
    val libraryId: LibraryId? = null,
    val device: String? = null,
    val genre: String? = null,
    val hours: StatsHours? = null,
    val method: StatsMethod? = null,
    /** Only finds what was transcoded. */
    val reason: StatsReason? = null,
    val isRemote: Boolean? = null,
    /** Only changes the order of lists. */
    val measure: StatsMeasure = StatsMeasure.TIME,
    /** Whether to add the time before. */
    val compares: Boolean = false,
    /** Null for the one that fits to the length. */
    val unit: StatsUnit? = null,
)

/** Only what was played during these hours counts, also of entries that started earlier. */
data class StatsHours(
    /** From 1 for Monday to 7. */
    val weekday: Int,
    val hour: Int,
    val length: Int = 1,
)

enum class StatsKind {
    SHOWS,
    MOVIES,

    /** Like audiobooks only for the users themselves. */
    MUSIC,
    AUDIOBOOKS,
}

enum class StatsMeasure {
    TIME,
    PLAYS,
    TITLES,
}

enum class StatsUnit {
    DAY,

    /** From Monday on. */
    WEEK,
    MONTH,
    QUARTER,
}

enum class StatsMethod {
    DIRECT,

    /** Only the container is changed. */
    STREAM,
    TRANSCODE,
}

/** Groups of [PlaybackReason][anystream.models.PlaybackReason]. */
enum class StatsReason {
    VIDEO,
    AUDIO,
    SUBTITLES,
    BANDWIDTH,
    QUALITY,
    FORMAT,
    PLAYER,
}

enum class StatsTitleSort {
    /** By the [StatsMeasure], where different titles count like the time. */
    MOST,
    LATEST,

    /** Movies and episodes that were finished at least twice. */
    AGAIN,

    /** Movies and shows that nobody has gone on with for 30 days. */
    UNFINISHED,
}

/** All three, so that changing the measure needs no request. */
@Serializable
data class StatsAmount(
    val time: Duration = Duration.ZERO,
    /** Every track is one. */
    val plays: Int = 0,
    /** Different movies, shows, albums and audiobooks. They can't be added up over time. */
    val titles: Int = 0,
)

/** What there is to choose from, in the whole history. */
@Serializable
data class StatsOptions(
    /** Null when there is no history at all. */
    val first: LocalDate? = null,
    /** All that have something in them, the newest is first. */
    val years: List<Int> = emptyList(),
    @Serializable(StatsKindsSerializer::class)
    val kinds: List<StatsKind> = emptyList(),
    /** Those that were used the most are first. */
    val devices: List<String> = emptyList(),
    val libraries: List<StatsLibraryName> = emptyList(),
    /** Only for the server, everyone who has played something. */
    val users: List<UserPublic> = emptyList(),
    /** The last day of what was imported from another server. */
    val importedUntil: LocalDate? = null,
    /** Since when devices and playback are recorded, null when they never were. */
    val detailsSince: LocalDate? = null,
)

@Serializable
data class StatsLibraryName(
    val id: LibraryId,
    val name: String,
    val mediaKind: MediaKind,
)

@Serializable
data class StatsOverview(
    val from: LocalDate,
    val to: LocalDate,
    val total: StatsAmount = StatsAmount(),
    /** On how many of the [days] something was played. */
    val activeDays: Int = 0,
    /** Up to today. */
    val days: Int = 0,
    /** Null when it isn't wanted, when there is nothing before, or when that was imported and can't be compared. */
    val before: StatsBefore? = null,
    /** Whether imported plays are in it. */
    val hasImported: Boolean = false,
    @Serializable(StatsUnitSerializer::class)
    val unit: StatsUnit? = null,
    /** Without gaps, the oldest is first. */
    val buckets: List<StatsBucket> = emptyList(),
    /** Only without a period, the oldest is first. */
    val years: List<StatsYear> = emptyList(),
    /** Every month of the whole history with the other filters, the oldest is first. */
    val months: List<StatsMonth> = emptyList(),
    /**
     * 7 times 24, from Monday 0:00 on. Shorter than the total by imported seasons, for which nobody knows the hour.
     */
    val hours: List<Duration> = emptyList(),
    /** The first eight. A title counts for each of its genres. */
    val genres: List<StatsGenre> = emptyList(),
    /** Five titles of each kind. */
    val top: List<StatsTop> = emptyList(),
    /** Every day with something, only for a whole year. */
    val calendar: List<StatsDay> = emptyList(),
    /** Null for all users together. */
    val highlights: StatsHighlights? = null,
    /** Only for a single day, the first is first. */
    val plays: List<StatsPlay> = emptyList(),
)

/** The month or year before, or as many days. Only as far as the current one has come. */
@Serializable
data class StatsBefore(
    val from: LocalDate,
    val to: LocalDate,
    val total: StatsAmount,
    val activeDays: Int,
    val days: Int,
)

@Serializable
data class StatsBucket(
    val from: LocalDate,
    val to: LocalDate,
    /** Without kinds that have nothing. */
    @Serializable(StatsAmountsSerializer::class)
    val amounts: Map<StatsKind, StatsAmount> = emptyMap(),
    val total: StatsAmount = StatsAmount(),
    /** Null without a [StatsOverview.before]. What the time before has more days for is in the last one. */
    val before: StatsAmount? = null,
)

@Serializable
data class StatsYear(
    val year: Int,
    val amount: StatsAmount,
)

@Serializable
data class StatsMonth(
    val year: Int,
    /** From 1 to 12. */
    val month: Int,
    val amount: StatsAmount,
)

@Serializable
data class StatsDay(
    val date: LocalDate,
    val amount: StatsAmount,
)

@Serializable
data class StatsGenre(
    val name: String,
    val amount: StatsAmount,
)

@Serializable
data class StatsTop(
    @Serializable(StatsKindSerializer::class)
    val kind: StatsKind? = null,
    val titles: List<StatsTitleRow>,
)

/** Imported seasons only count for [again] and [first], as nobody knows the day of their episodes. */
@Serializable
data class StatsHighlights(
    /** Null for less than two days in a row. */
    val streak: StatsStreak? = null,
    val longestDay: StatsDay? = null,
    /** Null for less than three episodes of a show in a day. */
    val binge: StatsBinge? = null,
    /** Null when nothing was finished twice. */
    val again: StatsAgain? = null,
    val first: StatsPlay? = null,
)

@Serializable
data class StatsStreak(
    val days: Int,
    val from: LocalDate,
    val to: LocalDate,
)

@Serializable
data class StatsBinge(
    val title: StatsTitleRow,
    val episodes: Int,
    val date: LocalDate,
)

@Serializable
data class StatsAgain(
    val title: StatsTitleRow,
    /** Only of an episode. */
    val season: Int? = null,
    val episode: Int? = null,
    /** How often it was finished. */
    val times: Int,
)

/** A movie, show, album or audiobook. */
@Serializable
data class StatsTitleRow(
    /** Also its poster is found by it, unless the title is gone. */
    val id: MetadataId,
    @Serializable(StatsKindSerializer::class)
    val kind: StatsKind? = null,
    val title: String,
    /** The artist or authors. */
    val subtitle: String? = null,
    val year: Int? = null,
    /** False when the server doesn't have the title anymore. */
    val exists: Boolean = true,
    val amount: StatsAmount = StatsAmount(),
    val lastPlayed: LocalDate? = null,
    /** How often it was finished, of a show the episode with the most. Not for music and audiobooks. */
    val finished: Int = 0,
    /** Different episodes that were finished, only for shows like [episodeCount]. */
    val episodesFinished: Int? = null,
    /** All that the server has. */
    val episodeCount: Int? = null,
)

/** 48 at a time. */
@Serializable
data class StatsTitles(
    val titles: List<StatsTitleRow> = emptyList(),
    /** Of all pages. */
    val count: Int = 0,
    /** Of all titles without the limit to a genre, those that were played the most are first. */
    val genres: List<String> = emptyList(),
    val nextCursor: String? = null,
)

@Serializable
data class StatsTitle(
    /** Of the whole history, without any filter except the user. */
    val title: StatsTitleRow,
    val genres: List<String> = emptyList(),
    val firstPlayed: LocalDate? = null,
    /** In the period, with all filters like the [buckets]. */
    val total: StatsAmount = StatsAmount(),
    @Serializable(StatsUnitSerializer::class)
    val unit: StatsUnit? = null,
    val buckets: List<StatsBucket> = emptyList(),
    /** Only of shows, with everything that the server has or that was played. */
    val seasons: List<StatsSeason> = emptyList(),
    /** Only for the server, those who played it the most in the period are first. */
    val users: List<StatsUser> = emptyList(),
)

@Serializable
data class StatsSeason(
    val season: Int,
    val episodes: List<StatsEpisode>,
)

@Serializable
data class StatsEpisode(
    val episode: Int,
    val title: String,
    /** How often it was finished. */
    val finished: Int,
)

@Serializable
data class StatsUser(
    val user: UserPublic,
    val amount: StatsAmount,
)

/** One entry of the history, or several tracks of an album in a row. */
@Serializable
data class StatsPlay(
    /** For removing it, which only users can do themselves. */
    val id: String,
    @Serializable(StatsKindSerializer::class)
    val kind: StatsKind? = null,
    /** The movie, episode, album or audiobook. */
    val title: String,
    /** The show, artist or authors. */
    val subtitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** Only for files with several episodes. */
    val lastEpisode: Int? = null,
    /** What the entry counts for, a [StatsTitleRow.id]. */
    val titleId: MetadataId,
    /** False when the server doesn't have the title anymore. */
    val exists: Boolean = true,
    val tracks: Int = 1,
    val startedAt: Instant,
    /** Estimated for older entries. */
    val endedAt: Instant,
    /** Without pauses. */
    val played: Duration,
    val isComplete: Boolean = false,
    /** From another server, which only knew that it was watched. */
    val isImported: Boolean = false,
    /** Only for the server. */
    val user: UserPublic? = null,
    val device: String? = null,
    /** Like Android TV or Web. */
    val client: String? = null,
    val isRemote: Boolean? = null,
    @Serializable(StatsMethodSerializer::class)
    val method: StatsMethod? = null,
    @Serializable(StatsReasonsSerializer::class)
    val reasons: Set<StatsReason> = emptySet(),
    /** Of the video that was sent, in pixels. */
    val height: Int? = null,
)

/** 50 at a time, the newest is first. */
@Serializable
data class StatsPlays(
    val plays: List<StatsPlay> = emptyList(),
    /** All days of these [plays], also with what is on other pages. */
    val days: List<StatsDay> = emptyList(),
    val nextCursor: String? = null,
    val total: StatsAmount = StatsAmount(),
)

/** Everyone on the server, those who have never played anything are last. */
@Serializable
data class StatsPeople(
    val people: List<StatsPerson> = emptyList(),
    val total: StatsAmount = StatsAmount(),
)

@Serializable
data class StatsPerson(
    val user: UserPublic,
    val amount: StatsAmount,
    /** In the whole history, null for never. */
    val lastPlayedAt: Instant? = null,
    /** The one that was used the most. */
    val device: String? = null,
    /** The time in each of the last 24 months, the oldest is first. */
    val months: List<Duration> = emptyList(),
)

/** How it was played. What was played before that was recorded is in the ones with null. */
@Serializable
data class StatsPlayback(
    val total: StatsAmount = StatsAmount(),
    /** They add up to the total, like [networks] and [devices]. */
    val methods: List<StatsMethodAmount> = emptyList(),
    val networks: List<StatsNetworkAmount> = emptyList(),
    val devices: List<StatsDeviceAmount> = emptyList(),
    /** Only of what was transcoded, which can have several. */
    val reasons: List<StatsReasonAmount> = emptyList(),
    /** The most streams at the same time, 0 when nothing was played. */
    val peak: Int = 0,
    val peakDate: LocalDate? = null,
    @Serializable(StatsUnitSerializer::class)
    val unit: StatsUnit? = null,
    /** Without gaps, the oldest is first. */
    val peaks: List<StatsPeak> = emptyList(),
)

@Serializable
data class StatsMethodAmount(
    @Serializable(StatsMethodSerializer::class)
    val method: StatsMethod? = null,
    val amount: StatsAmount,
)

@Serializable
data class StatsNetworkAmount(
    val isRemote: Boolean? = null,
    val amount: StatsAmount,
)

@Serializable
data class StatsDeviceAmount(
    val device: String? = null,
    val amount: StatsAmount,
)

@Serializable
data class StatsReasonAmount(
    @Serializable(StatsReasonSerializer::class)
    val reason: StatsReason? = null,
    val amount: StatsAmount,
)

@Serializable
data class StatsPeak(
    val from: LocalDate,
    val to: LocalDate,
    val streams: Int,
)

@Serializable
data class StatsLibraries(
    val libraries: List<StatsLibrary> = emptyList(),
    /** Of libraries that are gone, or for entries that never had one. With it they add up to the total. */
    val others: StatsAmount = StatsAmount(),
    val neverWatched: StatsNeverWatched = StatsNeverWatched(),
)

@Serializable
data class StatsLibrary(
    val library: StatsLibraryName,
    /** All that it has. */
    val titles: Int,
    /** Of which something was ever played by anybody. */
    val titlesPlayed: Int,
    /** In the period. */
    val amount: StatsAmount,
)

/** What nobody has ever watched, without what is new. The largest is first, 48 at a time. */
@Serializable
data class StatsNeverWatched(
    val count: Int = 0,
    val sizeBytes: Long = 0,
    val titles: List<StatsUnwatchedTitle> = emptyList(),
    val nextCursor: String? = null,
)

@Serializable
data class StatsUnwatchedTitle(
    val title: StatsTitleRow,
    val sizeBytes: Long,
    val addedAt: Instant,
)

@Serializable
data class StatsReview(
    val year: Int,
    /** Up to today for the current year. */
    val to: LocalDate,
    val total: StatsAmount = StatsAmount(),
    /** The same part of the year before, null when that can't be compared. */
    val before: StatsBefore? = null,
    val activeDays: Int = 0,
    /** The title of the year and the four after it, only movies and shows if there are any. */
    val top: List<StatsTitleRow> = emptyList(),
    /** Twelve. */
    val months: List<StatsMonth> = emptyList(),
    val genres: List<StatsGenre> = emptyList(),
    /** Different movies and shows, and how many of them were played for the first time. */
    val videoTitles: Int = 0,
    val newTitles: Int = 0,
    val streak: StatsStreak? = null,
    val longestDay: StatsDay? = null,
    val binge: StatsBinge? = null,
    val artist: StatsArtist? = null,
    /** Every day with something. */
    val calendar: List<StatsDay> = emptyList(),
)

@Serializable
data class StatsArtist(
    val name: String,
    val time: Duration,
    val tracks: Int,
)

// Newer servers can send values that are not known here.

internal object StatsKindSerializer : TolerantEnumSerializer<StatsKind>(StatsKind.entries)

internal object StatsKindsSerializer : TolerantEnumListSerializer<StatsKind>(StatsKind.entries)

internal object StatsUnitSerializer : TolerantEnumSerializer<StatsUnit>(StatsUnit.entries)

internal object StatsMethodSerializer : TolerantEnumSerializer<StatsMethod>(StatsMethod.entries)

internal object StatsReasonSerializer : TolerantEnumSerializer<StatsReason>(StatsReason.entries)

internal object StatsReasonsSerializer : TolerantEnumSetSerializer<StatsReason>(StatsReason.entries)

internal object StatsAmountsSerializer : KSerializer<Map<StatsKind, StatsAmount>> {
    private val delegate = MapSerializer(String.serializer(), StatsAmount.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun serialize(
        encoder: Encoder,
        value: Map<StatsKind, StatsAmount>,
    ) = delegate.serialize(encoder, value.mapKeys { (kind) -> kind.name })

    override fun deserialize(decoder: Decoder): Map<StatsKind, StatsAmount> {
        val amounts = delegate.deserialize(decoder)
        return StatsKind.entries.mapNotNull { kind -> amounts[kind.name]?.let { kind to it } }.toMap()
    }
}
