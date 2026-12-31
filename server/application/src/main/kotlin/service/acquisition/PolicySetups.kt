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
package anystream.service.acquisition

import anystream.acquisition.policy.PolicyPreviews
import anystream.acquisition.policy.PreviewKind
import anystream.db.QualityProfileDao
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.KNOWN_LANGUAGES
import anystream.models.QualityProfileId
import anystream.models.QualityProfileRow
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicySetup
import anystream.models.api.PolicySetupResult
import anystream.models.api.PolicyUse
import anystream.models.api.ReleasePolicy
import anystream.models.api.SavePolicyBody
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Of each kind. */
private const val TITLES_SHOWN = 2
private const val DAY_IN_MINUTES = 24 * 60

/** Dubbed versions of anime can come a long time after the others. */
private const val ANIME_DAYS = 365

/** What the answers become. */
private class PlannedPolicy(
    val name: String,
    val use: PolicyUse,
    val policy: ReleasePolicy,
)

/** Makes the policies from a few questions in plain words. */
@SingleIn(ServerScope::class)
@Inject
class PolicySetups(
    private val policies: Policies,
    private val profileDao: QualityProfileDao,
    private val previews: PolicyPreviews,
) {
    private val lock = Mutex()

    suspend fun find(): PolicySetup = PolicySetup(createPolicyQuestions(findLanguageName()))

    private suspend fun findLanguageName(): String = profileDao.findServerLanguage()?.let(KNOWN_LANGUAGES::get) ?: "English"

    /** What the answers would pick for titles that were searched before, or for made-up ones when there are none. */
    suspend fun preview(
        answers: Map<String, String>,
        access: ContentAccess,
    ): PolicySetupResult {
        val policies = plan(answers).associate { it.use to it.policy }
        val kinds = listOf(
            PreviewKind.MOVIES to policies.getValue(PolicyUse.MOVIES),
            PreviewKind.SHOWS to policies.getValue(PolicyUse.SHOWS),
            PreviewKind.ANIME to policies.getValue(PolicyUse.ANIME),
        )
        val real = kinds.flatMap { (kind, policy) ->
            previews
                .findTitles(kind, access)
                .take(TITLES_SHOWN)
                .map { previews.find(policy, it.metadataId, kind, access) }
                .filter { it.title != null }
        }
        return PolicySetupResult(real.ifEmpty { kinds.map { (kind, policy) -> previews.find(policy, itemId = null, kind, access) } })
    }

    /** Files that are there stay, and so does every profile of an older version. */
    suspend fun save(answers: Map<String, String>) {
        val planned = plan(answers)
        lock.withLock {
            val assigned = profileDao.findAssignments()
            val saved = planned.associate { it.use to save(it, assigned[it.use]) }
            policies.assign(PolicyUse.entries.map { PolicyAssignment(it, saved[it]) })
        }
    }

    private suspend fun save(
        planned: PlannedPolicy,
        assigned: QualityProfileId?,
    ): QualityProfileId {
        val profiles = profileDao.findAll()
        val present = profiles
            .filter { it.policy != null && it.name.isNumbered(planned.name) }
            .minWithOrNull(compareBy<QualityProfileRow> { it.id != assigned }.thenBy { it.name.length }.thenBy { it.name })
        if (present != null) {
            policies.update(present.id, SavePolicyBody(present.name, planned.policy))
            return present.id
        }
        val names = profiles.map { it.name.lowercase() }.toSet()
        val free = generateSequence(1) { it + 1 }
            .map { if (it == 1) planned.name else "${planned.name} $it" }
            .first { it.lowercase() !in names }
        return policies.create(SavePolicyBody(free, planned.policy))
    }

    /** Whether it's the [name], or the one that was free when a profile already had that. */
    private fun String.isNumbered(name: String): Boolean =
        startsWith(name, ignoreCase = true) &&
            drop(name.length).let { it.isEmpty() || (it.first() == ' ' && it.drop(1).toIntOrNull() != null) }

    private fun plan(answers: Map<String, String>): List<PlannedPolicy> {
        val chosen = createPolicyQuestions(languageName = "").associate { question ->
            val answer = answers[question.id] ?: question.answers.first { it.isSelected }.id
            if (question.answers.none { it.id == answer }) throw InvalidPolicyException("Unknown answer")
            question.id to answer
        }
        return planPolicies(chosen)
    }
}

private fun planPolicies(answers: Map<String, String>): List<PlannedPolicy> {
    val picture = answers.getValue(PolicyQuestions.PICTURE)
    val hasBoth = picture == PolicyQuestions.PICTURE_BOTH

    fun create(
        isSecond: Boolean,
        isShow: Boolean,
        isAnime: Boolean = false,
    ) = ReleasePolicy(
        items = listOfNotNull(
            createPicture(if (isSecond) SECOND_PICTURE else picture),
            if (isAnime) createAnimeLanguage(answers) else createLanguage(answers),
            createGroupBefore(answers).takeIf { isShow },
            createCodec(answers),
        ) + createSound(answers) + item("extra_languages", 1, "none", "some"),
        waitMinutes = if (isShow && answers[PolicyQuestions.EPISODES] == PolicyQuestions.EPISODES_LONG) DAY_IN_MINUTES else 10,
        stopAfterDays = if (isAnime) ANIME_DAYS else 30,
    )

    return listOfNotNull(
        PlannedPolicy("Movies", PolicyUse.MOVIES, create(isSecond = false, isShow = false)),
        PlannedPolicy("Shows", PolicyUse.SHOWS, create(isSecond = false, isShow = true)),
        PlannedPolicy("Anime", PolicyUse.ANIME, create(isSecond = false, isShow = true, isAnime = true)),
        PlannedPolicy("Movies in 4K", PolicyUse.SECOND_MOVIES, create(isSecond = true, isShow = false)).takeIf { hasBoth },
        PlannedPolicy("Shows in 4K", PolicyUse.SECOND_SHOWS, create(isSecond = true, isShow = true)).takeIf { hasBoth },
    )
}

private const val SECOND_PICTURE = "second"

private fun createPicture(answer: String): PolicyItem {
    val choices = when (answer) {
        // A larger file is better than none.
        PolicyQuestions.PICTURE_720P -> listOf("720p", "1080p")

        PolicyQuestions.PICTURE_4K -> listOf("2160p", "1080p")

        SECOND_PICTURE -> listOf("2160p")

        else -> listOf("1080p", "720p")
    }
    val item = item("picture", 10, *choices.toTypedArray(), missing = PolicyMissing.REPLACE_LATER)
    // It would be refused anyway, but people can see it then.
    return if ("2160p" in choices) item else item.copy(choices = item.choices + PolicyChoice("2160p", isNever = true))
}

private fun createLanguage(answers: Map<String, String>): PolicyItem =
    when (answers[PolicyQuestions.LANGUAGE]) {
        PolicyQuestions.LANGUAGE_ORIGINAL -> languages("original")
        PolicyQuestions.LANGUAGE_SERVER -> languages("server", "original")
        else -> languages("original+server", "original")
    }

private fun createAnimeLanguage(answers: Map<String, String>): PolicyItem =
    when (answers[PolicyQuestions.ANIME]) {
        PolicyQuestions.ANIME_ORIGINAL -> languages("original")
        PolicyQuestions.ANIME_BOTH_ORIGINAL -> languages("original+server", "original")
        else -> languages("original+server", "server", "original")
    }

private fun languages(vararg choices: String) = item("language", 5, *choices, missing = PolicyMissing.REPLACE_LATER)

private fun createGroupBefore(answers: Map<String, String>): PolicyItem? =
    if (answers[PolicyQuestions.EPISODES] == PolicyQuestions.EPISODES_SOON) {
        null
    } else {
        item("group_before", 5, "same", "other", missing = PolicyMissing.WAIT)
    }

private fun createCodec(answers: Map<String, String>): PolicyItem =
    when (answers[PolicyQuestions.FILES]) {
        PolicyQuestions.FILES_MIDDLE -> item("codec", 3, "hevc", "h264", "av1")
        PolicyQuestions.FILES_EVERYWHERE -> item("codec", 3, "h264", "hevc", "av1")
        else -> item("codec", 3, "av1", "hevc", "h264")
    }

private fun createSound(answers: Map<String, String>): List<PolicyItem> =
    when (answers[PolicyQuestions.SOUND]) {
        PolicyQuestions.SOUND_ATMOS -> listOf(
            item("speakers", 3, "5.1", "7.1", "stereo"),
            item("audio", 3, "atmos", "small", "lossless"),
            // Atmos comes in small and in large formats.
            item("size", 1, "small", "large"),
        )

        PolicyQuestions.SOUND_CINEMA -> listOf(
            item("speakers", 3, "7.1", "5.1", "stereo"),
            item("audio", 5, "lossless", "atmos", "dts", "small"),
            // Lossless sound has it or not.
            item("words", 1, "Atmos"),
        )

        else -> listOf(item("speakers", 3, "5.1", "7.1", "stereo"), item("audio", 1, "small", "atmos", "lossless"))
    }

private fun item(
    type: String,
    points: Int,
    vararg choices: String,
    missing: PolicyMissing = PolicyMissing.TAKE_OTHER,
) = PolicyItem(type, points, choices.map { PolicyChoice(it) }, missing)
