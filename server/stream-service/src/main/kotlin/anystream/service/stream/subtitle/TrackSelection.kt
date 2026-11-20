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
package anystream.service.stream.subtitle

import anystream.models.AudioTrack
import anystream.models.SubtitleMode
import anystream.models.SubtitleTrack
import anystream.models.TrackPreferences
import anystream.models.isSameLanguage

/** The best track in a preferred language, or the default track of the file. */
fun selectAudioTrack(
    tracks: List<AudioTrack>,
    preferences: TrackPreferences,
): AudioTrack? {
    return tracks.minWithOrNull(
        compareBy<AudioTrack> { it.isCommentary || it.isAudioDescription }
            .thenBy { languageRank(it.language, preferences.audioLanguages) }
            .thenBy { !it.isDefault }
            .thenBy { it.index },
    )
}

/**
 * Null when no subtitles should be shown. Images have to be drawn into the video, so they are only
 * selected when there is no text and either full subtitles are wanted or the video is encoded anyway.
 * Those of a commentary are never worth it.
 */
fun selectSubtitleTrack(
    tracks: List<SubtitleTrack>,
    audioLanguage: String?,
    preferences: TrackPreferences,
    isVideoEncoded: Boolean = false,
): SubtitleTrack? {
    val understood = preferences.audioLanguages.ifEmpty { preferences.subtitleLanguages }
    val isForeign = audioLanguage != null && understood.isNotEmpty() && understood.none { isSameLanguage(it, audioLanguage) }
    val wantsFull = when (preferences.subtitleMode) {
        SubtitleMode.OFF -> return null
        SubtitleMode.FORCED -> false
        SubtitleMode.FOREIGN_AUDIO -> isForeign
        SubtitleMode.ALWAYS -> true
    }
    val affordable = tracks.filter { !it.isImage || (!it.isCommentary && (wantsFull || isVideoEncoded)) }
    return (if (wantsFull) selectFullSubtitle(affordable, preferences) else null)
        ?: selectForcedSubtitle(affordable, audioLanguage, preferences)
}

private fun selectFullSubtitle(
    tracks: List<SubtitleTrack>,
    preferences: TrackPreferences,
): SubtitleTrack? {
    val languages = preferences.subtitleLanguages.ifEmpty { preferences.audioLanguages }
    return tracks
        // A track without a language can still be the right one, but ranks last.
        .filter { !it.isForced && (languages.isEmpty() || it.isInAny(languages)) }
        .minWithOrNull(
            compareBy<SubtitleTrack> { it.isCommentary }
                .thenBy { it.isImage }
                .thenBy { languageRank(it.language, languages) }
                .thenBy { it.isHearingImpaired != preferences.prefersHearingImpaired }
                .thenBy { !it.isDefault },
        )
}

private fun selectForcedSubtitle(
    tracks: List<SubtitleTrack>,
    audioLanguage: String?,
    preferences: TrackPreferences,
): SubtitleTrack? {
    val forced = tracks.filter { it.isForced }
    val languages = audioLanguage?.let(::listOf) ?: (preferences.audioLanguages + preferences.subtitleLanguages)
    val candidates = when {
        languages.isNotEmpty() -> forced.filter { it.isInAny(languages) }

        forced.distinctBy { it.language }.size == 1 -> forced

        // Nothing tells which language is the right one.
        else -> forced.filter { it.isDefault || it.language == null }
    }
    return candidates.minWithOrNull(compareBy<SubtitleTrack> { it.isImage }.thenBy { languageRank(it.language, languages) })
}

private fun SubtitleTrack.isInAny(languages: List<String>): Boolean = language == null || languages.any { isSameLanguage(it, language) }

/** The track that matches one of another file best, null when none has the same language and purpose. */
fun findSimilarAudio(
    tracks: List<AudioTrack>,
    other: AudioTrack,
): AudioTrack? {
    return tracks
        .filter {
            matchesLanguage(it.language, other.language) &&
                it.isCommentary == other.isCommentary &&
                it.isAudioDescription == other.isAudioDescription
        }.minWithOrNull(
            compareBy<AudioTrack> { it.title != other.title }
                .thenBy { it.channels != other.channels }
                .thenBy { it.index != other.index }
                .thenBy { !it.isDefault },
        )
}

/** Like [findSimilarAudio], text is preferred. */
fun findSimilarSubtitle(
    tracks: List<SubtitleTrack>,
    other: SubtitleTrack,
): SubtitleTrack? {
    return tracks
        .filter {
            matchesLanguage(it.language, other.language) &&
                it.isForced == other.isForced &&
                it.isCommentary == other.isCommentary
        }.minWithOrNull(
            compareBy<SubtitleTrack> { it.isImage }
                .thenBy { it.isHearingImpaired != other.isHearingImpaired }
                .thenBy { it.title != other.title }
                .thenBy { it.isExternal != other.isExternal }
                .thenBy { it.id != other.id },
        )
}

private fun matchesLanguage(
    first: String?,
    second: String?,
): Boolean = if (first == null || second == null) first == second else isSameLanguage(first, second)

private fun languageRank(
    language: String?,
    preferred: List<String>,
): Int = preferred.indexOfFirst { isSameLanguage(it, language) }.takeIf { it >= 0 } ?: preferred.size
