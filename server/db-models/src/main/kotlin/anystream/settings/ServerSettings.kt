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
package anystream.settings

import anystream.db.ASK_WIRE_FOR_BOOKS_SETTING
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.LOOK_UP_MUSIC_SETTING
import anystream.models.KNOWN_LANGUAGES
import anystream.models.LANGUAGES_WITH_SHORT_CODE
import anystream.models.ServerAnnouncement
import anystream.models.api.ALL_OPTIONS
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * All settings of the server that do something. Those that are stored but don't are [SETTINGS_WITHOUT_EFFECT].
 *
 * A new one is added here and to the layout of the pages. Its row in the database is created when the server starts.
 */
object ServerSettings {
    private val declared = mutableListOf<Setting<*>>()

    val all: List<Setting<*>> get() = declared

    fun find(key: String): Setting<*>? = declared.firstOrNull { it.key == key }

    // ---- Libraries -----------------------------------------------------------------------------------------------------

    val WatchFiles = switch(
        key = "libraries.watch_filesystem",
        title = "Watch for new files",
        help = "Changes in your folders appear without a scan.",
        default = true,
    )
    val ScanInterval = interval(
        key = "libraries.scan_interval",
        title = "Scan interval",
        help = "Finds changes that weren't noticed.",
        default = 24.hours,
        max = 30.days,
        presets = listOf(6.hours, 12.hours, 1.days, 3.days, 7.days),
        zero = "Off",
        words = listOf("schedule", "rescan", "how often"),
    )
    val MissingFileDays = wholeNumber(
        key = "libraries.trash_days",
        title = "Keep missing files",
        help = "Keeps the watch history of files that disappear.",
        range = 1..3650,
        default = 30,
        unit = SettingUnit.DAYS,
        zero = "Until I remove them",
        presets = listOf(7, 30, 90, 365),
        words = listOf("trash", "deleted"),
    )
    val DetectMarkers = switch(
        key = "markers.enabled",
        title = "Detect intros and credits",
        help = "Analyzes your videos so you can skip these parts.",
        default = true,
        words = listOf("skip", "recap"),
    )
    val CreatePreviews = switch(
        key = "previews.enabled",
        title = "Preview thumbnails",
        help = "Creates small images of every video to show while seeking.",
        default = true,
        words = listOf("pictures", "seeking"),
    )
    val MeasureLoudness = switch(
        key = "loudness.enabled",
        title = "Analyze music loudness",
        help = "Lets apps play all tracks at a similar volume.",
        default = true,
        words = listOf("replaygain", "normalize"),
    )
    val PreRollFolder = declare(
        SettingField(
            id = "cinema.pre_roll_folder",
            type = SettingFieldType.FOLDER,
            title = "Pre-roll folder",
            help = "Plays a video from this folder before movies for users with cinema mode on.",
            named = listOf(option("", "None")),
        ),
        TextFormat(hasQuotes = false),
        default = "",
    )
    val WatcherDelay = declare(
        SettingField(
            id = "watcher.debounce_ms",
            type = SettingFieldType.NUMBER,
            title = "Delay before reading changed files",
            help = "Gives files time to finish copying.",
            min = "0",
            max = "60",
            unit = SettingUnit.SECONDS.name,
            words = listOf("debounce"),
        ),
        MillisecondsFormat,
        default = 2.seconds,
    )
    val RetryDelays = declare(
        SettingField(
            id = "jobs.retry_backoff",
            type = SettingFieldType.LIST,
            itemType = SettingFieldType.DURATION,
            title = "Retry delays",
            help = "One for each attempt. The last one is used for all later attempts.",
            min = "1",
            max = 24.hours.inWholeSeconds.toString(),
            units = listOf(SettingUnit.SECONDS.name, SettingUnit.MINUTES.name, SettingUnit.HOURS.name),
            words = listOf("backoff", "attempts"),
        ),
        RetryDelaysFormat,
        default = listOf(30.seconds, 2.minutes, 10.minutes, 1.hours),
    )
    val DiscoverWorkers = workers("workers.discover", "Folders to read at once", default = 1)
    val IdentifyWorkers = workers("workers.identify", "Titles to match at once", default = 4)
    val AnalyzeWorkers = workers("workers.analyze", "Files to analyze at once", default = 1)
    val EnrichWorkers = workers("workers.enrich", "Titles to update at once", default = 1)
    val ImageWorkers = workers("workers.images", "Images to download at once", default = 4, max = 64)
    val TasksPerScan = wholeNumber(
        key = "jobs.scan_inflight_cap",
        title = "Tasks per scan",
        help = "Keeps a large scan from blocking other work.",
        range = 1..256,
        default = 16,
        needsRestart = true,
    )

    // ---- Metadata and subtitles ----------------------------------------------------------------------------------------

    val LookUpMusic = switch(
        key = LOOK_UP_MUSIC_SETTING,
        title = "Look up music online",
        help = "Gets missing covers, genres, and years of albums, and photos and biographies of artists, from AnyStream's metadata " +
            "service, which receives the names of your albums and their artists.",
        default = false,
    )
    val LookUpBooks = switch(
        key = LOOK_UP_BOOKS_SETTING,
        title = "Look up books online",
        help = "Gets missing details from Open Library, which receives the titles, authors and ISBNs of your books and audiobooks.",
        default = false,
    )
    val UseMetadataServiceForBooks = switch(
        key = ASK_WIRE_FOR_BOOKS_SETTING,
        title = "Use AnyStream's metadata service for books",
        help = "It's asked before Open Library and receives the same details.",
        default = false,
        shownIf = SettingCondition(LOOK_UP_BOOKS_SETTING, "true"),
    )
    val OpenSubtitlesKey = secret(
        key = "subtitles.opensubtitles_key",
        title = "API key",
        help = "Get one for free in your account at opensubtitles.com, under \"API consumers\".",
        words = listOf("opensubtitles"),
    )
    val OpenSubtitlesUser = declare(
        SettingField(
            id = "subtitles.opensubtitles_user",
            type = SettingFieldType.TEXT,
            title = "Username",
            help = "Lets you download more subtitles per day. Don't use your email address.",
            named = listOf(option("", "Not set")),
            words = listOf("opensubtitles"),
        ),
        TextFormat(),
        default = "",
    )
    val OpenSubtitlesPassword = secret(
        key = "subtitles.opensubtitles_password",
        title = "Password",
        words = listOf("opensubtitles"),
    )

    /** An ISO 639-1 code, as older versions have stored it. */
    val Language = declare(
        SettingField(
            id = "metadata.preferred_language",
            type = SettingFieldType.CHOICE,
            title = "Language",
            help = "The language of your household. Policies prefer it for audio and subtitles.",
            options = LANGUAGES_WITH_SHORT_CODE.map { (code, name) -> option(code, name) },
            words = listOf("dubbed", "audio"),
        ),
        TextFormat(allowed = LANGUAGES_WITH_SHORT_CODE.keys, isJson = true),
        default = "en",
    )
    val SubtitleLanguages = declare(
        SettingField(
            id = "subtitles.auto_languages",
            type = SettingFieldType.CHOICES,
            title = "Download subtitles automatically",
            help = "For videos added in the last 7 days.",
            named = listOf(option("", "Off")),
            options = KNOWN_LANGUAGES.map { (code, name) -> option(code, name) },
        ),
        LanguagesFormat,
        default = emptyList(),
    )
    val AiringLead = duration(
        key = "refresh.airing_lead_window",
        title = "Start updating before a new episode",
        default = 24.hours,
        max = 30.days,
        presets = listOf(6.hours, 12.hours, 1.days, 2.days),
    )
    val AiringTrail = duration(
        key = "refresh.airing_trail_window",
        title = "Stop updating after a new episode",
        default = 6.hours,
        max = 30.days,
        presets = listOf(3.hours, 6.hours, 12.hours, 1.days),
    )
    val UnreleasedFarRefresh = refreshInterval(
        key = "refresh.unreleased_far_cadence",
        title = "More than 30 days before release",
        default = 7.days,
        presets = listOf(1.days, 3.days, 7.days, 30.days),
    )
    val UnreleasedNearRefresh = refreshInterval(
        key = "refresh.unreleased_near_cadence",
        title = "Last 30 days before release",
        default = 1.days,
        presets = listOf(12.hours, 1.days, 3.days, 7.days),
        storedDefault = "\"1d\"",
    )
    val UnreleasedImminentRefresh = refreshInterval(
        key = "refresh.unreleased_imminent_cadence",
        title = "Day before release",
        default = 1.hours,
        presets = listOf(1.hours, 3.hours, 6.hours, 12.hours),
    )
    val ReleasedRecentRefresh = refreshInterval(
        key = "refresh.released_recent_cadence",
        title = "First 90 days after release",
        default = 7.days,
        presets = listOf(1.days, 3.days, 7.days, 30.days),
    )
    val ReleasedOldRefresh = refreshInterval(
        key = "refresh.released_old_cadence",
        title = "More than 90 days after release",
        default = 90.days,
        presets = listOf(30.days, 90.days, 180.days),
    )
    val EndedRefresh = refreshInterval(
        key = "refresh.ended_cadence",
        title = "Ended shows",
        default = 90.days,
        presets = listOf(30.days, 90.days, 180.days),
    )

    // ---- Transcoding ---------------------------------------------------------------------------------------------------

    val UseHardware = switch(
        key = "hardware.enabled",
        title = "Use hardware acceleration",
        help = "Transcodes videos on your graphics card instead of the CPU.",
        default = true,
        words = listOf("gpu"),
    )
    val EfficientCodecs = switch(
        key = "hardware.efficient_codecs",
        title = "Use efficient codecs",
        help = "Use HEVC or AV1 to save bandwidth when the graphics card and player support it. Applies to new streams.",
        default = true,
        words = listOf("h.265", "hevc", "av1"),
    )
    val MaxTranscodes = wholeNumber(
        key = "streaming.max_video_encodings",
        title = "Simultaneous transcodes",
        help = "How many videos the server can transcode at the same time.",
        range = 1..100,
        default = 0,
        zero = NO_LIMIT,
        presets = listOf(1, 2, 3, 4, 6, 8),
    )
    val DownloadStorage = number(
        key = "downloads.max_gb",
        title = "Space for transcoded files",
        help = "For files waiting to be saved on a device.",
        range = 1..1_000_000,
        default = 50.0,
        unit = SettingUnit.GB,
        presets = listOf(25, 50, 100, 250, 500),
        words = listOf("downloads", "offline"),
    )
    val AutomaticDownloadsAtOnce = wholeNumber(
        key = "downloads.automatic_at_once",
        title = "Downloads at once",
        help = "New automatic downloads wait until one is finished.",
        range = 1..20,
        default = 5,
        presets = listOf(1, 2, 3, 5, 10, 20),
        words = listOf("simultaneous", "automatic downloads"),
    )
    val KeptFreeSpace = number(
        key = "downloads.keep_free",
        title = "Keep free on each disk",
        help = "Automatic downloads wait when there is less.",
        range = 0..1_000,
        default = 20.0,
        unit = SettingUnit.GB,
        presets = listOf(10, 20, 50, 100, 200),
        zero = null,
        words = listOf("free space", "automatic downloads"),
    )

    /** The name of a [anystream.models.RequestMode] in lower case. A change only counts for new requests. */
    val RequestMode: Setting<String> = choice(
        key = "requests.mode",
        title = "New requests",
        help = null,
        options = listOf(option("approve", "Approve requests"), option("automatic", "Auto download")),
        default = "approve",
        words = listOf("approve", "approval", "wishes"),
    )

    const val FIND_USERS_OFF = "off"
    const val FIND_USERS_BY_USERNAME = "username"
    const val FIND_USERS_BY_PART = "part"

    /** Everyone can still hide themself. */
    val FindUsers: Setting<String> = choice(
        key = "users.finding",
        title = "Finding users",
        help = "To ask them to join a household",
        options = listOf(
            option(FIND_USERS_BY_PART, "By part of the name"),
            option(FIND_USERS_BY_USERNAME, "By full username"),
            option(FIND_USERS_OFF, "Off"),
        ),
        default = FIND_USERS_BY_PART,
        formerDefault = FIND_USERS_BY_USERNAME,
        words = listOf("search", "household", "privacy"),
    )

    val OptimizedStorage = number(
        key = "prepared.max_gb",
        title = "Space for optimized versions",
        help = null,
        range = 1..1_000_000,
        default = 100.0,
        unit = SettingUnit.GB,
        presets = listOf(25, 50, 100, 250, 500, 1000, 2000),
    )

    /** Clients get it together with [OptimizeUntilHour]. The same hour means all day. */
    val OptimizeFromHour = hour(
        key = "prepared.start_hour",
        title = "Start optimizing at",
        help = "Hour of the day in the server's time zone. Use the same start and end hour to run all day.",
    )
    val OptimizeUntilHour = hour(
        key = "prepared.end_hour",
        title = "Stop optimizing at",
        help = "Hour of the day in the server's time zone.",
    )

    /** The id of a device, or its name. */
    val PreferredCard = declare(
        SettingField(
            id = "hardware.preferred_device",
            type = SettingFieldType.CHOICE,
            title = "Preferred graphics card",
            help = "Other cards help when it's busy.",
            named = listOf(option("", "Least busy")),
            words = listOf("gpu"),
        ),
        TextFormat(),
        default = "",
    )
    val TranscodesPerCard = wholeNumber(
        key = "hardware.max_conversions",
        title = "Simultaneous transcodes per graphics card",
        help = "Extra videos use another card or the CPU.",
        range = 1..100,
        default = 0,
        zero = NO_LIMIT,
        presets = listOf(1, 2, 3, 4, 6, 8, 12),
    )
    val HardwareToneMapping = switch(
        key = "hardware.tone_mapping",
        title = "Hardware tone mapping",
        help = "Converts HDR to SDR faster than the CPU. Turn this off if colors look wrong.",
        default = true,
        words = listOf("hdr"),
    )
    val HardwareDecoding = declare(
        SettingField(
            id = "hardware.decoded_codecs",
            type = SettingFieldType.CHOICES,
            title = "Hardware decoding",
            help = "Turn off a codec that causes errors or a distorted picture.",
            named = listOf(option("", "Off"), option(ALL_OPTIONS, "All codecs")),
            options = HARDWARE_CODECS.map { (codec, name) -> option(codec, name) },
            words = listOf("codec"),
        ),
        CodecsFormat,
        default = HARDWARE_CODECS.keys,
    )
    val LowPowerEncoding = choice(
        key = "hardware.low_power",
        title = "Intel low-power encoding",
        help = "Some models are faster with it.",
        options = listOf(option("auto", "When needed"), option("on", "Always"), option("off", "Never")),
        default = "auto",
    )

    // ---- Network -------------------------------------------------------------------------------------------------------

    val ServerName = declare(
        SettingField(
            id = "discovery.name",
            type = SettingFieldType.TEXT,
            title = "Server name",
            help = "Shown to everyone on your network.",
        ),
        TextFormat(emptyValue = ServerAnnouncement.DEFAULT_NAME),
        default = ServerAnnouncement.DEFAULT_NAME,
    )
    val AnnounceServer = switch(
        key = "discovery.enabled",
        title = "Local network discovery",
        help = "Lets apps on your network find this server.",
        default = true,
    )

    /** Clients get it together with [DlnaUser]. */
    val DlnaEnabled = switch(
        key = "dlna.enabled",
        title = "DLNA server",
        help = "Lets TVs and other DLNA devices on your home network play from this server. " +
            "They don't sign in, so everyone at home sees what the user below can see.",
        default = false,
    )
    val DlnaUser = declare(
        SettingField(
            id = "dlna.user",
            type = SettingFieldType.TEXT,
            title = "DLNA user",
            help = "The username whose libraries, age limit, and streaming limits apply to DLNA devices.",
        ),
        TextFormat(),
        default = "",
    )
    val RemoteBandwidth = number(
        key = "streaming.remote_max_mbps",
        title = "Remote bandwidth limit",
        help = "For each stream outside your home network.",
        range = 1..1000,
        default = 0.0,
        unit = SettingUnit.MBPS,
        presets = listOf(2, 4, 8, 12, 20, 40),
        words = listOf("bitrate", "upload"),
    )
    val HomeNetworks = declare(
        SettingField(
            id = "streaming.local_networks",
            type = SettingFieldType.LIST,
            itemType = SettingFieldType.TEXT,
            title = "Home network",
            help = "Addresses and networks that count as home.",
            named = listOf(option("", "None")),
            example = "192.168.1.0/24",
            words = listOf("ip address", "lan"),
        ),
        NetworksFormat,
        default = listOf(
            "127.0.0.0/8",
            "10.0.0.0/8",
            "172.16.0.0/12",
            "192.168.0.0/16",
            "169.254.0.0/16",
            "::1",
            "fc00::/7",
            "fe80::/10",
        ),
    )

    // ---- Integrations --------------------------------------------------------------------------------------------------

    val LastFmKey = secret(
        key = "scrobbling.lastfm_key",
        title = "API key",
        help = "Create one at last.fm/api/account/create. You don't need a callback address.",
        words = listOf("last.fm", "scrobbling"),
    )
    val LastFmSecret = secret(
        key = "scrobbling.lastfm_secret",
        title = "Shared secret",
        help = "Shown with your API key.",
        words = listOf("last.fm"),
    )
    val TraktId = secret(
        key = "scrobbling.trakt_id",
        title = "Client ID",
        help = "Create an app at trakt.tv/oauth/applications and enter \"urn:ietf:wg:oauth:2.0:oob\" as the redirect URI.",
        words = listOf("trakt", "scrobbling"),
    )
    val TraktSecret = secret(
        key = "scrobbling.trakt_secret",
        title = "Client secret",
        help = "Shown with your client ID.",
        words = listOf("trakt"),
    )

    // ---- Backups -------------------------------------------------------------------------------------------------------

    val BackupInterval = interval(
        key = "backups.interval",
        title = "Automatic backups",
        help = null,
        default = 24.hours,
        max = 30.days,
        presets = listOf(12.hours, 1.days, 3.days, 7.days),
        zero = "Off",
        words = listOf("schedule", "database"),
    )
    val KeptBackups = wholeNumber(
        key = "backups.kept",
        title = "Backups to keep",
        help = "Older automatic backups are deleted. Backups you create yourself are kept.",
        range = 1..100,
        default = 7,
    )

    // ---- Types ---------------------------------------------------------------------------------------------------------

    private fun <T : Any> declare(
        field: SettingField,
        format: SettingFormat<T>,
        default: T,
        storedDefault: String? = null,
        formerDefault: String? = null,
    ): Setting<T> = Setting(field, format, default, storedDefault ?: format.write(default), formerDefault).also(declared::add)

    private fun switch(
        key: String,
        title: String,
        help: String,
        default: Boolean,
        words: List<String> = emptyList(),
        shownIf: SettingCondition? = null,
    ) = declare(
        SettingField(key, SettingFieldType.SWITCH, title, help, words = words, shownIf = shownIf),
        SwitchFormat,
        default,
    )

    private fun choice(
        key: String,
        title: String,
        help: String?,
        options: List<SettingOption>,
        default: String,
        words: List<String> = emptyList(),
        formerDefault: String? = null,
    ) = declare(
        SettingField(key, SettingFieldType.CHOICE, title, help, options = options, words = words),
        TextFormat(oldType = "enum", allowed = options.map { it.value }.toSet()),
        default,
        formerDefault = formerDefault,
    )

    private fun secret(
        key: String,
        title: String,
        help: String? = null,
        words: List<String>,
    ) = declare(SettingField(key, SettingFieldType.SECRET, title, help, words = words), TextFormat(), default = "")

    /** @param zero what 0 means, when that is allowed. */
    private fun wholeNumber(
        key: String,
        title: String,
        help: String?,
        range: IntRange,
        default: Int,
        unit: SettingUnit? = null,
        zero: String? = null,
        presets: List<Int> = emptyList(),
        words: List<String> = emptyList(),
        needsRestart: Boolean = false,
    ) = declare(
        SettingField(
            id = key,
            type = SettingFieldType.NUMBER,
            title = title,
            help = help,
            min = "${range.first}",
            max = "${range.last}",
            unit = unit?.name,
            isWhole = true,
            named = listOfNotNull(zero?.let { option("0", it) }),
            presets = presets.map(Int::toString),
            words = words,
            needsRestart = needsRestart,
        ),
        WholeNumberFormat,
        default,
    )

    private fun workers(
        key: String,
        title: String,
        default: Int,
        max: Int = 32,
    ) = wholeNumber(
        key,
        title,
        help = null,
        range = 1..max,
        default = default,
        words = listOf("workers", "performance"),
        needsRestart = true,
    )

    private fun hour(
        key: String,
        title: String,
        help: String,
    ) = wholeNumber(key, title, help, range = 0..23, default = 0)

    /** An amount. @param zero what 0 stands for, null when it has no special meaning. */
    private fun number(
        key: String,
        title: String,
        help: String?,
        range: IntRange,
        default: Double,
        unit: SettingUnit,
        presets: List<Int>,
        zero: String? = NO_LIMIT,
        words: List<String> = emptyList(),
    ) = declare(
        SettingField(
            id = key,
            type = SettingFieldType.NUMBER,
            title = title,
            help = help,
            min = "${range.first}",
            max = "${range.last}",
            unit = unit.name,
            named = listOfNotNull(zero?.let { option("0", it) }),
            presets = presets.map(Int::toString),
            words = words,
        ),
        NumberFormat,
        default,
    )

    private fun duration(
        key: String,
        title: String,
        help: String? = null,
        default: Duration,
        max: Duration,
        presets: List<Duration>,
        zero: String? = null,
        isInterval: Boolean = false,
        words: List<String> = emptyList(),
        storedDefault: String? = null,
    ) = declare(
        SettingField(
            id = key,
            type = SettingFieldType.DURATION,
            title = title,
            help = help,
            min = 1.hours.inWholeSeconds.toString(),
            max = max.inWholeSeconds.toString(),
            units = listOf(SettingUnit.HOURS.name, SettingUnit.DAYS.name),
            isInterval = isInterval,
            named = listOfNotNull(zero?.let { option("0", it) }),
            presets = presets.map { it.inWholeSeconds.toString() },
            words = words,
        ),
        DurationFormat(allowsZero = zero != null),
        default,
        storedDefault,
    )

    private fun interval(
        key: String,
        title: String,
        help: String?,
        default: Duration,
        max: Duration,
        presets: List<Duration>,
        zero: String,
        words: List<String>,
    ) = duration(key, title, help, default, max, presets, zero, isInterval = true, words = words)

    private fun refreshInterval(
        key: String,
        title: String,
        default: Duration,
        presets: List<Duration>,
        storedDefault: String? = null,
    ) = duration(
        key = key,
        title = title,
        default = default,
        max = 365.days,
        presets = presets,
        isInterval = true,
        words = listOf("metadata", "refresh"),
        storedDefault = storedDefault,
    )
}

private const val NO_LIMIT = "No limit"

/** Rows of older versions that nothing reads. Only older apps still get them. */
val SETTINGS_WITHOUT_EFFECT = setOf(
    "libraries.scan_on_add",
    "libraries.show_unmatched",
    "metadata.preferred_country",
    "metadata.refresh_enabled",
    "metadata.merge_policy",
    "images.refetch_enabled",
    "images.refetch_active_cadence",
    "images.refetch_idle_cadence",
    "ui.recently_added_window",
    "rate_limits.wire_rps",
    "jobs.max_attempts",
    "parsers.movie",
    "parsers.tv",
    "provider_chains.movie",
    "provider_chains.tv",
)
