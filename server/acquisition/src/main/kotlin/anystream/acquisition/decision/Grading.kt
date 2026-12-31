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
package anystream.acquisition.decision

import anystream.acquisition.release.Quality
import anystream.acquisition.release.QualityModifier
import anystream.acquisition.release.ReleaseLanguages
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.ReleasePart
import anystream.acquisition.release.ReleaseSource
import anystream.models.Refusal
import anystream.models.RefusalReason
import anystream.models.api.PolicyMissing
import anystream.models.api.ReleasePolicy
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** How well a release, download or file fits a profile. */
interface Graded {
    /** The place in [QualityProfile.tiers], null when it isn't in them. */
    val tier: Int?

    /** Null when too little is known. In hundredths for a policy. */
    val points: Int?

    /** Null for a profile without a policy, and when nothing is known. */
    val score: PolicyScore?
}

data class Grade(
    override val tier: Int?,
    override val points: Int,
    override val score: PolicyScore? = null,
    /** What the profile has against it. */
    val refusals: List<Refusal> = emptyList(),
) : Graded

/**
 * The time in which a better file is looked for.
 *
 * @property distance how long to wait between two searches at least.
 */
class ImprovingTime(
    val start: Instant,
    val end: Instant,
    val distance: Duration,
)

/** What a profile decides with: its policy, or its tiers and preferences. Everything else asks this one. */
sealed class Grading {
    abstract fun grade(subject: PreferenceSubject): Grade

    /** How long to wait for a better release after the first one. */
    abstract val waitTime: Duration

    /** Whether a release isn't good enough to be taken at once. */
    abstract fun mustWait(grade: Graded): Boolean

    /** Whether files are replaced at all. */
    abstract val replacesFiles: Boolean

    /**
     * Whether only corrections replace a file anymore.
     *
     * @param comparedSince see [PresentFile.comparedSince].
     */
    abstract fun isFinished(
        file: Graded,
        comparedSince: Instant?,
        now: Instant,
    ): Boolean

    /**
     * When a better file is looked for, null when there is no such time.
     *
     * @param comparedSince see [PresentFile.comparedSince].
     */
    abstract fun findImprovingTime(comparedSince: Instant?): ImprovingTime?

    /** Whether a release is better by enough to download it as well. */
    abstract fun isWorthReplacing(
        new: Graded,
        old: Graded,
    ): Boolean

    /** The same for a [file] in the library, about which less can be known. */
    abstract fun improves(
        new: Replacement,
        file: PresentFile,
    ): Boolean

    /** Whether a proper or repack of the same quality is at least as good. */
    abstract fun canCorrect(
        new: Replacement,
        file: PresentFile,
    ): Boolean

    /** The best one first, before everything that doesn't depend on the profile. */
    internal abstract fun compareReleases(wanted: WantedRelease): Comparator<ReleaseDecision>
}

val QualityProfile.grading: Grading get() = policy?.let { PolicyGrading(this, it) } ?: TierGrading(this)

/** The best one first. A file that nobody knows anything about comes last. */
internal val BEST_FIRST: Comparator<Graded> = compareBy<Graded> { if (it.score != null) -1 else it.tier ?: Int.MAX_VALUE }
    .thenByDescending { it.points ?: 0 }

/** Whether single episodes are worth more than a [pack] with all of them. Points alone aren't enough. */
internal fun Graded.isBetterThanPack(pack: Graded): Boolean {
    val own = score
    val other = pack.score
    return if (own != null && other != null) own.improves(other) else (tier ?: Int.MAX_VALUE) < (pack.tier ?: Int.MAX_VALUE)
}

private val ReleaseDecision.realCount: Int
    get() = candidate.name
        ?.revision
        ?.real ?: 0

private val ReleaseDecision.version: Int
    get() = candidate.name
        ?.revision
        ?.version ?: 0

/** For profiles without a policy. */
private class TierGrading(
    private val profile: QualityProfile,
) : Grading() {
    override val waitTime: Duration get() = profile.waitMinutes.minutes

    override val replacesFiles: Boolean get() = profile.targetTier != null

    override fun grade(subject: PreferenceSubject): Grade {
        val name = subject.release
        val tier = profile.tierOf(name.quality)
        val preferences = profile.checkPreferences(subject)
        return Grade(
            tier = tier,
            points = preferences.points,
            refusals = checkQuality(name, tier) + checkPreferences(preferences, profile) + checkLanguages(subject),
        )
    }

    override fun mustWait(grade: Graded): Boolean = !profile.isTargetReached(grade.tier, grade.points)

    override fun isFinished(
        file: Graded,
        comparedSince: Instant?,
        now: Instant,
    ): Boolean = profile.isTargetReached(file.tier, file.points)

    override fun findImprovingTime(comparedSince: Instant?): ImprovingTime? = null

    override fun isWorthReplacing(
        new: Graded,
        old: Graded,
    ): Boolean {
        val newTier = new.tier ?: return false
        val oldTier = old.tier ?: return false
        return isBetter(newTier, new.points ?: 0, oldTier, old.points ?: 0)
    }

    override fun improves(
        new: Replacement,
        file: PresentFile,
    ): Boolean {
        val newTier = new.tier ?: return false
        // The profile has no place for the present file, so the qualities themselves are compared.
        val oldTier = file.tier ?: return file.release != null && compareQualities(new.release.quality, file.release.quality) > 0
        return if (file.points == null) newTier < oldTier else isBetter(newTier, new.points, oldTier, file.points)
    }

    override fun canCorrect(
        new: Replacement,
        file: PresentFile,
    ): Boolean = file.tier != null && (file.points == null || new.points >= file.points)

    override fun compareReleases(wanted: WantedRelease): Comparator<ReleaseDecision> {
        fun ReleaseDecision.checkLanguage(check: ReleaseLanguages.(AudioLanguage, String?, Set<String>) -> Boolean): Boolean =
            candidate.name?.languages?.check(profile.audioLanguage, wanted.originalLanguage, candidate.provider.multiLanguages) == true

        return compareBy<ReleaseDecision> { it.tier ?: Int.MAX_VALUE }
            .thenByDescending { it.candidate.isReliable() }
            .thenByDescending { it.realCount }
            .thenByDescending { it.version }
            .thenByDescending { it.checkLanguage(ReleaseLanguages::has) }
            .thenByDescending { it.checkLanguage(ReleaseLanguages::states) }
            .thenByDescending { it.points }
    }

    private fun checkLanguages(subject: PreferenceSubject): List<Refusal> =
        buildList {
            val name = subject.release
            val language = profile.audioLanguage
            // Dubbed, but in which language? The names of most dubs say it, so that nothing else can be assumed.
            val isUnknown = ReleasePart.LANGUAGES in name.unclear && !name.languages.isStated && language != AudioLanguage.Any
            if (isUnknown || !name.languages.has(language, subject.originalLanguage, subject.multiLanguages)) {
                val expected = if (language is AudioLanguage.Chosen) language.code else subject.originalLanguage
                add(Refusal(RefusalReason.OTHER_LANGUAGE, name.languages.toText(), expected))
            }
            if (name.languages.hasBurnedInSubtitles) add(Refusal(RefusalReason.BURNED_IN_SUBTITLES))
        }
}

/** What isn't replaced later either way has no part in it. */
private val ReleasePolicy.improvedItems get() =
    items.filter { it.points > 0 && (it.missing == PolicyMissing.REPLACE_LATER || it.missing == PolicyMissing.WAIT) }

private class PolicyGrading(
    private val profile: QualityProfile,
    private val policy: ReleasePolicy,
) : Grading() {
    override val waitTime: Duration get() = policy.waitMinutes.minutes

    override val replacesFiles: Boolean get() = policy.improvedItems.isNotEmpty()

    override fun grade(subject: PreferenceSubject): Grade {
        val score = PolicyReader(profile, policy, subject).score()
        return Grade(
            tier = subject.release.quality.let { profile.tierOf(it) ?: profile.tierOf(it.withUsualSource()) },
            points = score.points,
            score = score,
            refusals = findRefusals(subject, score),
        )
    }

    private fun findRefusals(
        subject: PreferenceSubject,
        score: PolicyScore,
    ): List<Refusal> =
        buildList {
            val name = subject.release
            val quality = name.quality.toText()
            val isQualityUnknown = ReleasePart.QUALITY in name.unclear || name.quality.isUnknown
            when {
                isQualityUnknown -> add(Refusal(RefusalReason.QUALITY_UNKNOWN, actual = quality))
                score.unusable != null -> add(Refusal(RefusalReason.QUALITY_NOT_WANTED, actual = score.unusable))
            }
            for (part in score.parts) {
                val isPicture = part.item.type == PolicyType.PICTURE
                when {
                    isPicture && any { it.reason == RefusalReason.QUALITY_UNKNOWN || it.reason == RefusalReason.QUALITY_NOT_WANTED } -> Unit
                    part.isUnsure -> add(Refusal(RefusalReason.UNKNOWN_FOR_POLICY, expected = part.name))
                    !part.isRefused -> Unit
                    isPicture -> add(Refusal(RefusalReason.QUALITY_NOT_WANTED, actual = quality))
                    part.item.type == PolicyType.LANGUAGE -> add(refuseLanguage(name, subject))
                    else -> add(Refusal(RefusalReason.REFUSED_BY_POLICY, actual = part.value, expected = part.name))
                }
            }
            if (name.languages.hasBurnedInSubtitles) add(Refusal(RefusalReason.BURNED_IN_SUBTITLES))
        }

    private fun refuseLanguage(
        name: ReleaseName,
        subject: PreferenceSubject,
    ): Refusal {
        val first = policy.items
            .first { it.type == PolicyType.LANGUAGE }
            .choices
            .firstOrNull { !it.isNever }
            ?.value
        val expected = when (first) {
            PolicyLanguage.ORIGINAL -> subject.originalLanguage
            PolicyLanguage.SERVER -> profile.serverLanguage
            else -> first?.takeIf { '+' !in it }
        }
        return Refusal(RefusalReason.OTHER_LANGUAGE, name.languages.toText(), expected)
    }

    override fun mustWait(grade: Graded): Boolean = grade.score?.mustWait == true

    override fun isFinished(
        file: Graded,
        comparedSince: Instant?,
        now: Instant,
    ): Boolean {
        val isFromBefore = profile.policySavedAt?.let { comparedSince == null || comparedSince < it } == true
        val end = findImprovingTime(comparedSince)?.end
        return isFromBefore || (end != null && end <= now) || file.score?.isFulfilled != false
    }

    override fun findImprovingTime(comparedSince: Instant?): ImprovingTime? =
        listOfNotNull(comparedSince, profile.policyReplacedAt).maxOrNull()?.let { start ->
            ImprovingTime(start, end = start + policy.stopAfterDays.days, distance = policy.checkMinutes.minutes)
        }

    override fun isWorthReplacing(
        new: Graded,
        old: Graded,
    ): Boolean {
        val newScore = new.score ?: return false
        return old.score?.let(newScore::improves) == true
    }

    override fun improves(
        new: Replacement,
        file: PresentFile,
    ): Boolean {
        val present = file.release?.quality ?: return false
        val quality = new.release.quality
        if (quality.height < present.height) return false
        // Somebody has asked for the release group of the season, and for nothing else since.
        if (file.isOnlyForGroup(profile.policyReplacedAt) && !new.release.group.equals(file.followedGroup, ignoreCase = true)) return false
        // The policy has no place for the present picture, so the qualities themselves are compared.
        val picture = file.score?.parts?.find { it.item.type == PolicyType.PICTURE }
        if (picture?.possiblePlace == null && compareQualities(quality, present) < 0) return false
        return isWorthReplacing(new, file)
    }

    override fun canCorrect(
        new: Replacement,
        file: PresentFile,
    ): Boolean {
        val newScore = new.score ?: return false
        val group = new.release.group
        val isOfSameGroup = group != null && group.equals(file.release?.group, ignoreCase = true)
        return file.score?.let { newScore.canCorrect(it, isOfSameGroup) } == true
    }

    override fun compareReleases(wanted: WantedRelease): Comparator<ReleaseDecision> =
        compareByDescending<ReleaseDecision> { it.candidate.isReliable() }
            .thenBy { it.score?.hasOnlyForeignSubtitles == true }
            .thenByDescending { it.points }
            .thenByDescending { it.realCount }
            .thenByDescending { it.version }
            // Those of movies usually say it.
            .thenBy {
                !wanted.isShow && it.candidate.name
                    ?.quality
                    ?.source == null
            }
}

/** Neither the resolution nor where it's from. */
internal val Quality.isUnknown: Boolean get() = resolution == null && source == null && modifier == QualityModifier.NONE

/** Hardly any other release leaves it out. */
private fun Quality.withUsualSource(): Quality =
    if (source == null && resolution != null && modifier == QualityModifier.NONE) copy(source = ReleaseSource.WEB_DL) else this

/** 0 for SD, where names and measured values differ too much. */
private val Quality.height: Int get() = resolution?.takeUnless { it.isSd }?.height ?: 0

private fun checkQuality(
    name: ReleaseName,
    tier: Int?,
): List<Refusal> =
    buildList {
        val quality = name.quality
        if (ReleasePart.QUALITY in name.unclear || (tier == null && quality.source == null && quality.modifier == QualityModifier.NONE)) {
            add(Refusal(RefusalReason.QUALITY_UNKNOWN, actual = quality.toText()))
        } else if (tier == null) {
            add(Refusal(RefusalReason.QUALITY_NOT_WANTED, actual = quality.toText()))
        }
        if (name.is3d) add(Refusal(RefusalReason.QUALITY_NOT_WANTED, actual = "3D"))
    }

private fun checkPreferences(
    result: PreferenceResult,
    profile: QualityProfile,
): List<Refusal> =
    buildList {
        result.missing.forEach { add(Refusal(RefusalReason.REQUIRED_PREFERENCE_MISSING, expected = it.toText())) }
        result.unwanted.forEach { add(Refusal(RefusalReason.UNWANTED_PREFERENCE, actual = it.toText())) }
        val minimum = profile.minimumPoints
        if (minimum != null && result.points < minimum) {
            add(Refusal(RefusalReason.TOO_FEW_POINTS, result.points.toString(), minimum.toString()))
        }
    }

/** Language neutral, null when nothing is stated. */
private fun ReleaseLanguages.toText(): String? =
    (audio.sorted() + listOfNotNull("MULTI".takeIf { hasSeveral })).joinToString(" ").ifEmpty { null }
