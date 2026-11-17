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
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.TrackPreferences
import anystream.service.stream.subtitle.findSimilarAudio
import anystream.service.stream.subtitle.findSimilarSubtitle
import anystream.service.stream.subtitle.selectAudioTrack
import anystream.service.stream.subtitle.selectSubtitleTrack
import java.nio.file.Path

/** The tracks a player can choose from. */
class SessionTracks internal constructor(
    val audio: List<AudioTrack>,
    val subtitles: List<SubtitleTrack>,
    /** The one to show. */
    val subtitle: SubtitleTrack?,
    /** Of the [subtitles] that are not inside of the media file, by [SubtitleTrack.id]. */
    internal val subtitleFiles: Map<String, Path>,
) {
    /** Add what is known of [choice] to the [remembered] tracks. */
    internal fun remember(
        choice: TrackChoice,
        remembered: TitleTracks,
    ): TitleTracks {
        val chosenSubtitle = subtitles.find { it.id == choice.subtitleTrack }
        val hidesSubtitles = choice.subtitleTrack == TrackChoice.NO_SUBTITLES
        return TitleTracks(
            audio = audio.find { it.index == choice.audioTrack } ?: remembered.audio,
            subtitle = if (hidesSubtitles) null else chosenSubtitle ?: remembered.subtitle,
            hidesSubtitles = hidesSubtitles || (remembered.hidesSubtitles && chosenSubtitle == null),
        )
    }
}

/** What a user wants to hear and see, the [choice] in the player comes first and [preferences] last. */
internal class TrackWishes(
    private val choice: TrackChoice,
    private val remembered: TitleTracks,
    private val preferences: TrackPreferences,
) {
    fun chooseAudio(tracks: List<AudioTrack>): AudioTrack? =
        tracks.find { it.index == choice.audioTrack }
            ?: remembered.audio?.let { findSimilarAudio(tracks, it) }
            ?: selectAudioTrack(tracks, preferences)

    fun chooseSubtitle(
        tracks: List<SubtitleTrack>,
        audio: AudioTrack?,
    ): SubtitleTrack? {
        // Pictures can't be shown yet.
        val textTracks = tracks.filterNot(SubtitleTrack::isImage)
        val chosen = textTracks.find { it.id == choice.subtitleTrack }
        return when {
            chosen != null -> chosen

            choice.subtitleTrack == TrackChoice.NO_SUBTITLES || remembered.hidesSubtitles -> null

            else -> remembered.subtitle?.let { findSimilarSubtitle(textTracks, it) }
                ?: selectSubtitleTrack(textTracks, audio?.language, preferences)
        }
    }
}
