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
package anystream.acquisition.importing

import anystream.acquisition.decision.AudioLanguage
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.release.ReleaseName
import anystream.library.files.MeasuredFile
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionReason
import anystream.models.isSameLanguage
import anystream.models.normalizeLanguage

/** Shorter ones are only a part of the video. */
private const val MINIMUM_LENGTH_SHARE = 0.5

/** Codes that name no language. */
private val UNKNOWN_LANGUAGES = setOf("und", "mis", "mul", "zxx")

/**
 * Compares what was measured in a video with what was expected.
 *
 * @param profile of the wanted version, null when it's gone.
 * @return why it can't be imported, null when it's fine.
 */
internal fun inspectVideo(
    file: AcquisitionFileRow,
    title: ImportTitle,
    release: ReleaseName,
    measured: MeasuredFile,
    profile: QualityProfile?,
): AcquisitionReason? =
    when {
        measured.mainVideo == null -> AcquisitionReason.BROKEN_FILE

        // A person takes it as it is.
        file.problem in ACCEPTABLE_REASONS -> null

        measured.sounds.isEmpty() -> AcquisitionReason.NO_SOUND

        // A person has seen how long it is.
        !file.isAssigned && isTooShort(file, title, measured) -> AcquisitionReason.SAMPLE

        profile == null -> null

        isWorseThanStated(release, measured, profile) -> AcquisitionReason.WRONG_QUALITY

        isInOtherLanguage(measured, profile.audioLanguage) -> AcquisitionReason.WRONG_LANGUAGE

        else -> null
    }

private fun isTooShort(
    file: AcquisitionFileRow,
    title: ImportTitle,
    measured: MeasuredFile,
): Boolean {
    val duration = measured.duration ?: return false
    val episodes = file.metadataIds.mapNotNull(title::findEpisode)
    val runtime = if (episodes.isEmpty()) {
        title.runtime
    } else {
        // The usual length says nothing about specials.
        episodes
            .map { it.runtime ?: title.runtime?.takeIf { _ -> it.season > 0 } ?: return false }
            .reduce { sum, other -> sum + other }
    }
    return runtime != null && duration < runtime * MINIMUM_LENGTH_SHARE
}

/** The profile decides whether the measured quality is wanted as well. */
private fun isWorseThanStated(
    release: ReleaseName,
    measured: MeasuredFile,
    profile: QualityProfile,
): Boolean {
    val stated = release.quality.resolution ?: return false
    val actual = release.quality.measuredBy(measured)
    return actual.resolution!!.height < stated.height && profile.tierOf(actual) == null
}

private fun isInOtherLanguage(
    measured: MeasuredFile,
    wanted: AudioLanguage,
): Boolean {
    // The original language of titles isn't known here.
    val code = (wanted as? AudioLanguage.Chosen)?.code ?: return false
    val languages = measured.sounds.map { sound -> normalizeLanguage(sound.language)?.takeIf { it !in UNKNOWN_LANGUAGES } ?: return false }
    return languages.none { isSameLanguage(it, code) }
}
