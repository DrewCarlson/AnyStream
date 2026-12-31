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
package anystream.service.stream

import anystream.db.TitleTracks
import anystream.models.AudioTrack
import anystream.models.MediaLinkId
import anystream.models.ORIGINAL_LANGUAGE
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TrackPreferences
import anystream.models.findSimilarAudio
import anystream.models.findSimilarSubtitle
import anystream.service.stream.subtitle.selectAudioTrack
import anystream.service.stream.subtitle.selectSubtitleTrack
import java.nio.file.Path

/** The tracks a player can choose from. */
class SessionTracks internal constructor(
    val audio: List<AudioTrack>,
    val subtitles: List<SubtitleTrack>,
    /** The one to show, images are drawn into the video. */
    val subtitle: SubtitleTrack?,
    /** Of the [subtitles] that are not inside of the media file, by [SubtitleTrack.id]. */
    internal val subtitleFiles: Map<String, Path>,
) {
    internal val text: List<SubtitleTrack> get() = subtitles.filterNot(SubtitleTrack::isImage)

    internal fun findText(id: String): SubtitleTrack? = text.find { it.id == id }

    internal fun plus(
        track: SubtitleTrack,
        file: Path,
    ) = SessionTracks(audio, subtitles.filterNot { it.id == track.id } + track, subtitle, subtitleFiles + (track.id to file))

    /** Add what is known of [choice] for the file [mediaLinkId] to the [remembered] tracks. */
    internal fun remember(
        choice: TrackChoice,
        remembered: TitleTracks,
        mediaLinkId: MediaLinkId,
    ): TitleTracks {
        val chosenSubtitle = subtitles.find { it.id == choice.subtitleTrack }
        val tracks = when {
            choice.subtitleTrack == TrackChoice.NO_SUBTITLES -> TitleTracks(hidesSubtitles = true)
            chosenSubtitle == null -> remembered
            else -> TitleTracks(subtitle = chosenSubtitle, imageSubtitleFile = mediaLinkId.takeIf { chosenSubtitle.isImage })
        }
        return tracks.copy(audio = audio.find { it.index == choice.audioTrack } ?: remembered.audio)
    }
}

/**
 * What a user wants to hear and see in [mediaLinkId], the [choice] in the player comes first and [preferences] last.
 *
 * @param originalLanguage of the title, null when it isn't known.
 */
internal class TrackWishes(
    private val mediaLinkId: MediaLinkId,
    private val choice: TrackChoice,
    private val remembered: TitleTracks,
    private val preferences: TrackPreferences,
    private val originalLanguage: String? = null,
) {
    private val audioPreferences = preferences.copy(
        audioLanguages = preferences.audioLanguages.mapNotNull { if (it == ORIGINAL_LANGUAGE) originalLanguage else it },
    )

    /** Who wants to hear the original doesn't always understand it. */
    private val subtitlePreferences = preferences.copy(audioLanguages = preferences.audioLanguages - ORIGINAL_LANGUAGE)

    fun chooseAudio(tracks: List<AudioTrack>): AudioTrack? =
        tracks.find { it.index == choice.audioTrack }
            ?: remembered.audio?.let { findSimilarAudio(tracks, it) }
            ?: selectAudioTrack(tracks, audioPreferences)

    /**
     * Images are only chosen for the user when there is no text.
     *
     * @param tracks that can be shown.
     * @param isVideoEncoded also without a subtitle, adding an image costs little then.
     */
    fun chooseSubtitle(
        tracks: List<SubtitleTrack>,
        audio: AudioTrack?,
        isVideoEncoded: Boolean,
    ): SubtitleTrack? {
        val chosen = tracks.find { it.id == choice.subtitleTrack }
        if (chosen != null) return chosen
        if (choice.subtitleTrack == TrackChoice.NO_SUBTITLES || remembered.hidesSubtitles) return null

        findRememberedSubtitle(tracks, isVideoEncoded)?.let { return it }
        val automatic = selectSubtitleTrack(tracks, audio?.language, subtitlePreferences, isVideoEncoded)
        // An image has to be drawn either way, so it can be the one in the remembered language.
        val image = if (automatic?.isImage == true) findRememberedSubtitle(tracks, isVideoEncoded = true) else null
        return image ?: automatic
    }

    private fun findRememberedSubtitle(
        tracks: List<SubtitleTrack>,
        isVideoEncoded: Boolean,
    ): SubtitleTrack? {
        val subtitle = remembered.subtitle ?: return null
        return tracks.find { it == subtitle && mediaLinkId == remembered.imageSubtitleFile }
            ?: findSimilarSubtitle(tracks.filter { !it.isImage || subtitle.isImage || isVideoEncoded }, subtitle)
    }
}
