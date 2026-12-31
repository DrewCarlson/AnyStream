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
package anystream.presentation.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AUTOMATIC_QUALITY_DESCRIPTION
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.LeaveAction
import anystream.client.PlaybackPreferences
import anystream.client.RefreshRateMode
import anystream.client.SkipMode
import anystream.client.SubtitleBackground
import anystream.client.SubtitleColor
import anystream.client.SubtitlePosition
import anystream.client.SubtitlePreferences
import anystream.client.SubtitleSize
import anystream.client.SubtitleStyle
import anystream.client.downloads.Downloads
import anystream.client.downloads.KeptShow
import anystream.client.maxQualityOptions
import anystream.client.mobileQualityOptions
import anystream.models.KNOWN_LANGUAGES
import anystream.models.LoudnessMode
import anystream.models.MusicPreferences
import anystream.models.ORIGINAL_LANGUAGE
import anystream.models.SubtitleMode
import anystream.models.TrackPreferences
import anystream.models.VideoQuality
import anystream.models.api.CinemaMode
import anystream.models.api.Profile
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingValue
import anystream.models.api.UserPrivacy
import anystream.presentation.downloads.downloadQualityOptions
import anystream.presentation.downloads.keepEpisodesOptions
import anystream.presentation.music.CROSSFADE_OPTIONS
import anystream.presentation.music.crossfadeLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

private val RETRY_DELAY = 10.seconds
private const val SYSTEM_CAPTIONS = "device.system-captions"
private const val NONE = ""
private const val HTTP_SERVER_ERRORS = 500

private val LeaveAction.label: String
    get() = when (this) {
        LeaveAction.PICTURE_IN_PICTURE -> "Picture-in-picture"
        LeaveAction.SOUND -> "Keep playing audio"
        LeaveAction.PAUSE -> "Pause"
    }

private val SubtitleMode.label: String
    get() = when (this) {
        SubtitleMode.OFF -> "Off"
        SubtitleMode.FORCED -> "Foreign dialogue only"
        SubtitleMode.FOREIGN_AUDIO -> "When audio is in another language"
        SubtitleMode.ALWAYS -> "Always"
    }

/**
 * The settings of the user and of this device, by the name of the screen that they are on. Null for those that this client
 * doesn't have. Clients draw the example above the rows of `device.subtitles`.
 *
 * @param downloads null where nothing can be saved on the device.
 * @param onConfirm asks for the PIN of a profile, and throws when it isn't entered.
 */
@Composable
fun personalSlots(
    client: AnyStreamClient,
    platform: SettingsPlatform,
    downloads: Downloads? = null,
    onConfirm: suspend (Profile) -> Unit = {},
): Map<String, SettingSlot?> {
    val preferences = client.playbackPreferences
    // They have no state of their own.
    var changes by remember { mutableIntStateOf(0) }
    val change = { action: () -> Unit ->
        action()
        changes += 1
    }
    val tracks = rememberStored { client.user.getTrackPreferences() }
    val cinema = rememberStored { client.cinema.getMode() }
    val follows = rememberStored { client.newEpisodes.get().followsWatched }
    val privacy = rememberStored { client.household.getPrivacy() }
    val music = rememberStored { client.music.getPreferences() }
    val hasMobileData = platform.hasMobileData
    return mapOf(
        "device.start" to startRows(client, platform, onConfirm),
        "device.playback.video" to remember(changes, platform) { videoRows(preferences, platform, change) },
        "device.playback.watching" to remember(changes, platform) { watchingRows(preferences, platform, change) },
        "account.playback" to remember(tracks.state, cinema.state, follows.state) {
            rowsOf(audioRow(client, tracks), cinemaRow(client, cinema), followRow(client, follows))
        },
        "account.privacy" to remember(privacy.state) { rowsOf(privacyRow(client, privacy)) },
        "account.music" to remember(music.state) { musicRows(client, music) },
        "account.subtitles" to remember(tracks.state) { subtitleRows(client, tracks) },
        "device.subtitles" to remember(changes, platform) { styleRows(preferences.subtitles, platform, change) },
        "device.downloads" to downloads?.let { savedRows(it, hasMobileData) },
        "device.keep-episodes" to downloads?.let { keptRows(it) },
    )
}

private class Row(
    val field: SettingField,
    /** Null while it isn't known. */
    val value: String?,
    /** Gets the default when it is restored. */
    val onSave: suspend (String) -> Unit,
)

/** Null without any, so that the group isn't shown. */
private fun rowsOf(vararg rows: Row?): SettingSlot.Rows? {
    val shown = rows.filterNotNull().ifEmpty { return null }
    return SettingSlot.Rows(
        fields = shown.map { it.field },
        values = shown.filter { it.value != null }.associate { it.field.id to SettingValue(it.value, text = "", version = "") },
        onSave = { change ->
            val row = shown.first { it.field.id == change.id }
            row.onSave(change.value ?: row.field.default.orEmpty())
        },
    )
}

private fun switch(
    id: String,
    title: String,
    help: String?,
    isOn: Boolean?,
    default: Boolean = false,
    words: List<String> = emptyList(),
    onSave: suspend (Boolean) -> Unit,
) = Row(
    SettingField(id, SettingFieldType.SWITCH, title, help = help, default = "$default", words = words),
    value = isOn?.toString(),
    onSave = { onSave(it == "true") },
)

/** @param selected null while it isn't known. */
private fun <T> choice(
    id: String,
    title: String,
    help: String? = null,
    options: List<Pair<T, String>>,
    selected: String?,
    default: T,
    words: List<String> = emptyList(),
    shownIf: SettingCondition? = null,
    idOf: (T) -> String,
    onSave: suspend (T) -> Unit,
) = Row(
    SettingField(
        id = id,
        type = SettingFieldType.CHOICE,
        title = title,
        help = help,
        default = idOf(default),
        options = options.map { (value, name) -> SettingOption(idOf(value), name) },
        shownIf = shownIf,
        words = words,
    ),
    value = selected,
    onSave = { chosen -> options.find { idOf(it.first) == chosen }?.let { onSave(it.first) } },
)

private fun <T : Enum<T>> enumChoice(
    id: String,
    title: String,
    help: String? = null,
    options: List<T>,
    label: (T) -> String,
    selected: T?,
    default: T,
    words: List<String> = emptyList(),
    shownIf: SettingCondition? = null,
    onSave: suspend (T) -> Unit,
) = choice(id, title, help, options.map { it to label(it) }, selected?.name, default, words, shownIf, { it.name }, onSave)

private val VideoQuality?.id: String get() = if (this == null) "original" else "$height-$bitrate"

private fun videoRows(
    preferences: PlaybackPreferences,
    platform: SettingsPlatform,
    change: (() -> Unit) -> Unit,
): SettingSlot.Rows? {
    val refreshRates = platform.refreshRateModes
    return rowsOf(
        choice(
            id = "device.quality",
            title = "Maximum quality",
            help = "Lower quality uses less data",
            options = maxQualityOptions(preferences.maxQuality),
            selected = preferences.maxQuality.id,
            default = null,
            words = listOf("bitrate", "mbps"),
            idOf = { it.id },
            onSave = { change { preferences.maxQuality = it } },
        ),
        if (!platform.hasMobileData) {
            null
        } else {
            choice(
                id = "device.mobile-quality",
                title = "Maximum quality on mobile data",
                help = "Also used on hotspots and other metered networks",
                options = mobileQualityOptions(preferences.mobileQuality),
                selected = preferences.mobileQuality?.quality?.id ?: if (preferences.mobileQuality == null) NONE else null.id,
                default = null,
                words = listOf("cellular", "bitrate"),
                idOf = { if (it == null) NONE else it.quality.id },
                onSave = { change { preferences.mobileQuality = it } },
            )
        },
        switch("device.automatic-quality", "Automatic quality", AUTOMATIC_QUALITY_DESCRIPTION, preferences.isQualityAutomatic) {
            change { preferences.isQualityAutomatic = it }
        },
        if (refreshRates.isEmpty()) {
            null
        } else {
            enumChoice(
                id = "device.refresh-rate",
                title = "Match refresh rate",
                help = "Matches your screen to the video's frame rate for smoother motion",
                options = refreshRates,
                label = RefreshRateMode::label,
                // Without the chosen one nothing happens.
                selected = preferences.refreshRateMode.takeIf(refreshRates::contains) ?: refreshRates.last(),
                default = RefreshRateMode.SEAMLESS.takeIf(refreshRates::contains) ?: refreshRates.last(),
                onSave = { change { preferences.refreshRateMode = it } },
            )
        },
    )
}

private fun watchingRows(
    preferences: PlaybackPreferences,
    platform: SettingsPlatform,
    change: (() -> Unit) -> Unit,
): SettingSlot.Rows? {
    val leaveActions = platform.leaveActions
    return rowsOf(
        enumChoice(
            id = "device.skip",
            title = "Intros, recaps and credits",
            options = SkipMode.entries,
            label = SkipMode::label,
            selected = preferences.skipMode,
            default = SkipMode.BUTTON,
            words = listOf("skip"),
            onSave = { change { preferences.skipMode = it } },
        ),
        switch(
            id = "device.still-watching",
            title = "Ask if you're still watching",
            help = "After several episodes and two hours without activity",
            isOn = preferences.asksIfStillWatching,
            default = true,
            onSave = { change { preferences.asksIfStillWatching = it } },
        ),
        if (leaveActions.isEmpty()) {
            null
        } else {
            enumChoice(
                id = "device.leave",
                title = "When leaving the app",
                options = leaveActions,
                label = { it.label },
                selected = preferences.findLeaveAction(leaveActions),
                default = LeaveAction.PICTURE_IN_PICTURE.takeIf(leaveActions::contains) ?: LeaveAction.PAUSE,
                words = listOf("background"),
                onSave = { change { preferences.leaveAction = it } },
            )
        },
        switch("device.theme-music", "Theme music", "Plays quietly on movie and show pages", preferences.playsThemeMusic) {
            change { preferences.playsThemeMusic = it }
        },
        if (!platform.asksForGoogleCast) {
            null
        } else {
            switch(
                id = "device.google-cast",
                title = "Google Cast",
                help = "Cast to TVs from Chrome. Loads a script from Google when you play something",
                isOn = preferences.usesGoogleCast,
                words = listOf("chromecast"),
                onSave = { change { preferences.usesGoogleCast = it } },
            )
        },
    )
}

/** What most people look for comes first, the way through all of them is long with a remote control. */
private val COMMON_LANGUAGES =
    listOf("eng", "spa", "fra", "deu", "ita", "por", "nld", "pol", "rus", "tur", "ara", "hin", "zho", "jpn", "kor")

private fun languageOptions(): List<Pair<String, String>> =
    KNOWN_LANGUAGES.toList().sortedBy { (code, _) -> COMMON_LANGUAGES.indexOf(code).let { if (it < 0) COMMON_LANGUAGES.size else it } }

private fun languageChoice(
    id: String,
    title: String,
    none: String,
    languages: List<String>?,
    others: List<Pair<String, String>> = emptyList(),
    onSave: suspend (List<String>) -> Unit,
) = choice(
    id = id,
    title = title,
    options = listOf(NONE to none) + others + languageOptions(),
    selected = languages?.let { it.firstOrNull().orEmpty() },
    default = NONE,
    idOf = { it },
    onSave = { onSave(listOf(it).filter(String::isNotEmpty)) },
)

private fun audioRow(
    client: AnyStreamClient,
    tracks: Stored<TrackPreferences>,
): Row? =
    tracks.row { saved ->
        languageChoice(
            "account.audio-language",
            "Audio language",
            none = "File default",
            saved?.audioLanguages,
            // Older servers refuse it, which is shown like any other setting that isn't saved.
            others = listOf(ORIGINAL_LANGUAGE to "Original language"),
        ) { languages ->
            tracks.save { client.user.updateTrackPreferences(it.copy(audioLanguages = languages)) }
        }
    }

private fun cinemaRow(
    client: AnyStreamClient,
    cinema: Stored<CinemaMode>,
): Row? =
    cinema.row { saved ->
        switch(
            id = "account.cinema",
            title = "Cinema mode",
            help = "Plays up to three trailers for unwatched movies before your movie",
            isOn = saved?.isOn,
            words = listOf("trailers"),
            onSave = { isOn -> cinema.replace { client.cinema.updateMode(CinemaMode(isOn)) } },
        )
    }

private fun privacyRow(
    client: AnyStreamClient,
    privacy: Stored<UserPrivacy>,
): Row? =
    privacy.row { saved ->
        switch(
            id = "account.can-be-found",
            title = "Others can find me",
            help = "To ask you to join their household",
            isOn = saved?.canBeFound,
            default = true,
            words = listOf("household", "search", "username"),
            onSave = { isOn ->
                privacy.replace {
                    val changed = UserPrivacy(isOn)
                    client.household.updatePrivacy(changed)
                    changed
                }
            },
        )
    }

private fun followRow(
    client: AnyStreamClient,
    follows: Stored<Boolean>,
): Row? =
    follows.row { saved ->
        switch(
            id = "account.follow-watched",
            title = "Follow shows you watch",
            help = "Their new episodes appear in New episodes",
            isOn = saved,
            default = true,
            onSave = { isOn ->
                follows.replace {
                    client.newEpisodes.setFollowsWatched(isOn)
                    isOn
                }
            },
        )
    }

private fun musicRows(
    client: AnyStreamClient,
    music: Stored<MusicPreferences>,
): SettingSlot.Rows? =
    rowsOf(
        music.row { saved ->
            enumChoice(
                id = "account.loudness",
                title = "Normalize volume",
                help = "Plays tracks at a similar loudness",
                options = LoudnessMode.entries,
                label = LoudnessMode::label,
                selected = saved?.loudness,
                default = LoudnessMode.TRACK,
                words = listOf("loudness", "replaygain"),
                onSave = { mode -> music.save { client.music.updatePreferences(it.copy(loudness = mode)) } },
            )
        },
        music.row { saved ->
            choice(
                id = "account.crossfade",
                title = "Crossfade",
                help = "Tracks from the same album never overlap",
                options = CROSSFADE_OPTIONS.map { it to it.crossfadeLabel },
                selected = saved?.crossfade?.inWholeSeconds?.toString(),
                default = CROSSFADE_OPTIONS.first(),
                idOf = { "${it.inWholeSeconds}" },
                onSave = { crossfade -> music.save { client.music.updatePreferences(it.copy(crossfade = crossfade)) } },
            )
        },
    )

private fun subtitleRows(
    client: AnyStreamClient,
    tracks: Stored<TrackPreferences>,
): SettingSlot.Rows? {
    suspend fun save(change: (TrackPreferences) -> TrackPreferences) = tracks.save { client.user.updateTrackPreferences(change(it)) }
    return rowsOf(
        tracks.row { saved ->
            enumChoice(
                id = "account.subtitle-mode",
                title = "Show subtitles",
                help = "Choices you make in the player are saved for each title.",
                options = SubtitleMode.entries,
                label = { it.label },
                selected = saved?.subtitleMode,
                default = SubtitleMode.FORCED,
                onSave = { mode -> save { it.copy(subtitleMode = mode) } },
            )
        },
        tracks.row { saved ->
            languageChoice(
                "account.subtitle-language",
                "Subtitle language",
                none = "Same as audio",
                saved?.subtitleLanguages,
            ) { languages ->
                save { it.copy(subtitleLanguages = languages) }
            }
        },
        tracks.row { saved ->
            switch(
                id = "account.sdh",
                title = "Prefer SDH subtitles",
                help = "Includes sound descriptions for viewers who are deaf or hard of hearing",
                isOn = saved?.prefersHearingImpaired,
                onSave = { isOn -> save { it.copy(prefersHearingImpaired = isOn) } },
            )
        },
    )
}

private fun styleRows(
    preferences: SubtitlePreferences,
    platform: SettingsPlatform,
    change: (() -> Unit) -> Unit,
): SettingSlot.Rows? {
    val style = preferences.style
    val default = SubtitleStyle()
    val ownStyle = SettingCondition(SYSTEM_CAPTIONS, "false").takeIf { platform.hasSystemCaptions }

    fun save(changed: SubtitleStyle) = change { preferences.style = changed }
    return rowsOf(
        if (!platform.hasSystemCaptions) {
            null
        } else {
            switch(
                id = SYSTEM_CAPTIONS,
                title = "Use system caption settings",
                help = "Uses the size, colors and font from your device settings",
                isOn = preferences.usesSystemStyle,
                onSave = { change { preferences.usesSystemStyle = it } },
            )
        },
        enumChoice(
            id = "device.subtitle-size",
            title = "Size",
            options = SubtitleSize.entries,
            label = SubtitleSize::label,
            selected = style.size,
            default = default.size,
            words = listOf("subtitle size"),
            shownIf = ownStyle,
            onSave = { save(preferences.style.copy(size = it)) },
        ),
        enumChoice(
            id = "device.subtitle-color",
            title = "Color",
            help = "Gray is easier on the eyes in a dark room",
            options = SubtitleColor.entries,
            label = SubtitleColor::label,
            selected = style.color,
            default = default.color,
            words = listOf("subtitle color"),
            shownIf = ownStyle,
            onSave = { save(preferences.style.copy(color = it)) },
        ),
        enumChoice(
            id = "device.subtitle-background",
            title = "Background",
            options = SubtitleBackground.entries,
            label = SubtitleBackground::label,
            selected = style.background,
            default = default.background,
            shownIf = ownStyle,
            onSave = { save(preferences.style.copy(background = it)) },
        ),
        enumChoice(
            id = "device.subtitle-position",
            title = "Position",
            options = SubtitlePosition.entries,
            label = SubtitlePosition::label,
            selected = style.position,
            default = default.position,
            onSave = { save(preferences.style.copy(position = it)) },
        ),
    )
}

/** Null without a PIN, and with other profiles, as it is always asked then. */
@Composable
private fun startRows(
    client: AnyStreamClient,
    platform: SettingsPlatform,
    onConfirm: suspend (Profile) -> Unit,
): SettingSlot.Rows? {
    val known by client.household.known.collectAsState()
    val currentOnConfirm by rememberUpdatedState(onConfirm)
    val household = known?.takeIf { it.canChoose && it.userId == client.user.authedUser()?.id }
    return remember(household?.own, household?.asksForPin, platform) {
        val profile = household?.own ?: return@remember null
        rowsOf(
            switch(
                id = "device.ask-pin",
                title = "Ask for PIN at start",
                help = if (platform.isBrowser) "After you closed the browser" else "Not when you return to the open app",
                isOn = household.asksForPin,
                default = true,
                words = listOf("lock", "launch", "security"),
                onSave = { isOn ->
                    if (!isOn) currentOnConfirm(profile)
                    client.household.setAsksForPin(isOn)
                },
            ),
        )
    }
}

@Composable
private fun savedRows(
    downloads: Downloads,
    hasMobileData: Boolean,
): SettingSlot.Rows? {
    val quality by remember(downloads) { downloads.quality }.collectAsState(null)
    val allowsMobileData by remember(downloads) { downloads.allowsMobileData }.collectAsState(false)
    return remember(downloads, quality, allowsMobileData, hasMobileData) {
        rowsOf(
            choice(
                id = "device.saved-quality",
                title = "Quality",
                help = "Lower quality takes longer because the server transcodes it first",
                options = downloadQualityOptions,
                selected = quality.id,
                default = null,
                idOf = { it.id },
                onSave = { downloads.setQuality(it) },
            ),
            if (!hasMobileData) {
                null
            } else {
                switch("device.saved-mobile-data", "Save over mobile data", "When off, titles wait for Wi-Fi", allowsMobileData) {
                    downloads.setAllowsMobileData(it)
                }
            },
        )
    }
}

@Composable
private fun keptRows(downloads: Downloads): SettingSlot.Rows? {
    val shows by remember(downloads) { downloads.keptShows }.collectAsState(emptyList<KeptShow>())
    return remember(downloads, shows) {
        val rows = shows.map { show ->
            choice(
                id = "device.keep-episodes.${show.id}",
                title = show.name,
                options = keepEpisodesOptions(show.count),
                selected = "${show.count}",
                default = 0,
                idOf = { "$it" },
                onSave = { downloads.keepEpisodes(show.id, show.name, it) },
            )
        }
        rowsOf(*rows.toTypedArray())
    }
}

/** Settings that the server keeps for the user. */
private class Stored<T : Any>(
    val value: T?,
    /** An older server doesn't have them, or this user can't use them. */
    val isMissing: Boolean,
    private val lock: Mutex,
    private val load: suspend () -> T,
    private val onSaved: (T) -> Unit,
) {
    /** Changes with everything that is shown. */
    val state: Any get() = value ?: isMissing

    /** @param row gets null while it isn't known. */
    fun row(row: (T?) -> Row): Row? = if (isMissing) null else row(value)

    /** Changes a part of what the server has now, as another device can have changed the rest meanwhile. */
    suspend fun save(change: suspend (T) -> T) = lock.withLock { onSaved(change(load())) }

    suspend fun replace(save: suspend () -> T) = onSaved(save())
}

@Composable
private fun <T : Any> rememberStored(load: suspend () -> T): Stored<T> {
    var value by remember { mutableStateOf<T?>(null) }
    var isMissing by remember { mutableStateOf(false) }
    val currentLoad by rememberUpdatedState(load)
    LaunchedEffect(Unit) {
        while (value == null && !isMissing) {
            try {
                value = currentLoad()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e.isTemporary) delay(RETRY_DELAY) else isMissing = true
            }
        }
    }
    val lock = remember { Mutex() }
    return Stored(value, isMissing, lock, load = { currentLoad() }, onSaved = { value = it })
}

/** Without a connection, or when the server has other problems. */
private val Throwable.isTemporary: Boolean
    get() = this is AnyStreamClientException && (response?.status?.value ?: HTTP_SERVER_ERRORS) >= HTTP_SERVER_ERRORS
