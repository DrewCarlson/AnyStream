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
import anystream.acquisition.decision.PolicyType
import anystream.acquisition.decision.PreferenceSubject
import anystream.acquisition.decision.QualityProfile
import anystream.acquisition.decision.grading
import anystream.acquisition.release.ReleaseName
import anystream.library.files.MeasuredFile
import anystream.models.AcquisitionFileRow
import anystream.models.AcquisitionReason
import anystream.models.MediaKind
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
 * @param originalLanguage an ISO 639-2/T code, null when nobody knows it.
 * @return why it can't be imported, null when it's fine. What a person has accepted isn't a reason anymore.
 */
internal fun inspectVideo(
    file: AcquisitionFileRow,
    title: ImportTitle,
    release: ReleaseName,
    measured: MeasuredFile,
    profile: QualityProfile?,
    originalLanguage: String?,
): AcquisitionReason? {
    if (measured.mainVideo == null) return AcquisitionReason.BROKEN_FILE
    val problems = listOfNotNull(
        AcquisitionReason.NO_SOUND.takeIf { measured.sounds.isEmpty() },
        // A person has seen how long it is.
        AcquisitionReason.SAMPLE.takeIf { !file.isAssigned && isTooShort(file, title, measured) },
    ) + profile?.let { findUnwanted(title, release, measured, it, originalLanguage) }.orEmpty()
    // People are asked about one after the other in this order, so they have accepted those before it as well.
    return problems.drop(problems.indexOf(file.problem) + 1).firstOrNull()
}

/** What the profile doesn't want, always in the same order. */
private fun findUnwanted(
    title: ImportTitle,
    release: ReleaseName,
    measured: MeasuredFile,
    profile: QualityProfile,
    originalLanguage: String?,
): List<AcquisitionReason> {
    val found = if (profile.policy != null) {
        findBrokenPromises(title, release, measured, profile, originalLanguage)
    } else {
        listOfNotNull(
            AcquisitionReason.WRONG_QUALITY.takeIf { isWorseThanStated(release, measured, profile) },
            AcquisitionReason.WRONG_LANGUAGE.takeIf { isInOtherLanguage(measured, profile.audioLanguage) },
        )
    }
    // Without sound, there is no language that could be wrong.
    return if (measured.sounds.isEmpty()) found - AcquisitionReason.WRONG_LANGUAGE else found
}

/**
 * What a policy refuses in the measured file, although the name said something else. One that was chosen as it is stays that way, and
 * what is only preferred doesn't matter here.
 */
private fun findBrokenPromises(
    title: ImportTitle,
    release: ReleaseName,
    measured: MeasuredFile,
    profile: QualityProfile,
    originalLanguage: String?,
): List<AcquisitionReason> {
    val stated = PreferenceSubject(release, originalLanguage = originalLanguage, isShow = title.kind != MediaKind.MOVIE)
    val actual = stated.copy(release = release.measuredBy(measured), streams = measured.streams)
    val promised = profile.grading
        .grade(stated)
        .score
        ?.parts
        .orEmpty()
    val refused = profile.grading
        .grade(actual)
        .score
        ?.parts
        .orEmpty()
        .filter { part -> part.isRefused && promised.none { it.item == part.item && it.isRefused } }
    return listOfNotNull(
        AcquisitionReason.WRONG_LANGUAGE.takeIf { refused.any { it.item.type == PolicyType.LANGUAGE } },
        AcquisitionReason.WRONG_QUALITY.takeIf { refused.any { it.item.type != PolicyType.LANGUAGE } },
    )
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
