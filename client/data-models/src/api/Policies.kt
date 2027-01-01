/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.TolerantEnumSerializer
import anystream.models.WantedVersionId
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

const val POLICY_POINTS_MAX = 20
const val POLICY_ITEMS_MAX = 30
const val POLICY_CHOICES_MAX = 30
const val POLICY_NAME_LENGTH_MAX = 40

/** Of a choice, like the name of a group. */
const val POLICY_VALUE_LENGTH_MAX = 100

/** 30 days. */
const val POLICY_WAIT_MINUTES_MAX = 43_200

/** What happens when a release doesn't have the first choice of an item. */
enum class PolicyMissing {
    TAKE_OTHER,

    /** Takes another one now, and replaces the file when a better one appears. */
    REPLACE_LATER,

    /** Waits first, see [ReleasePolicy.waitMinutes], then like [REPLACE_LATER]. */
    WAIT,

    /** Everything else is refused. */
    REFUSE,
}

internal object PolicyMissingSerializer : TolerantEnumSerializer<PolicyMissing>(PolicyMissing.entries)

/** One answer to an item, like AV1. */
@Serializable
data class PolicyChoice(
    /** From [PolicyItemInfo.choices], or a text of the user when [PolicyItemInfo.takesText]. */
    val value: String,
    /** Releases with it are refused. */
    val isNever: Boolean = false,
)

/** Something that matters for a release. The first choice gets all points and the last one none. */
@Serializable
data class PolicyItem(
    /** From [PolicyItemInfo.type]. Those that aren't known are kept and don't count. */
    val type: String,
    /** From 0 to [POLICY_POINTS_MAX], how much it counts. */
    val points: Int,
    /** The best one first. */
    val choices: List<PolicyChoice>,
    /** Null when it's of a newer server. */
    @Serializable(PolicyMissingSerializer::class)
    val missing: PolicyMissing? = PolicyMissing.TAKE_OTHER,
)

/** Which release is chosen, and when it's replaced. */
@Serializable
data class ReleasePolicy(
    val items: List<PolicyItem>,
    /** Starts with the first suitable release. */
    val waitMinutes: Int = 10,
    /** How often the server looks for what is missing in a file. */
    val checkMinutes: Int = 30,
    /** Counts from the download. */
    val stopAfterDays: Int = 30,
)

/** What titles without an own policy get. */
enum class PolicyUse { MOVIES, SHOWS, ANIME, SECOND_MOVIES, SECOND_SHOWS }

internal object PolicyUseSerializer : TolerantEnumSerializer<PolicyUse>(PolicyUse.entries)

@Serializable
data class PolicyAssignment(
    @Serializable(PolicyUseSerializer::class)
    val use: PolicyUse?,
    /** Null for none, which only the second versions can have. */
    val policyId: QualityProfileId?,
)

@Poko
@Serializable
class PolicyInfo(
    val id: QualityProfileId,
    val name: String,
    /** For one of an older version, how it looks as a policy. It works like before until it's saved. */
    val policy: ReleasePolicy,
    val isOfOlderVersion: Boolean = false,
    val titleCount: Int = 0,
    val uses: List<
        @Serializable(PolicyUseSerializer::class)
        PolicyUse?,
    > = emptyList(),
    /** Changes with the name and the policy, for [SavePolicyBody.version]. Null for older servers. */
    val version: String? = null,
)

/** An item that a policy can have. The server has the texts, so that clients can show those they don't know. */
@Poko
@Serializable
class PolicyItemInfo(
    val type: String,
    val name: String,
    val help: String,
    /** In the order of a new item. Empty when users write their own. */
    val choices: List<PolicyChoiceInfo> = emptyList(),
    /** Whether users can add their own texts as choices, like names of groups. */
    val takesText: Boolean = false,
    /** What such a text is, like "Group". */
    val textLabel: String? = null,
    /** Whether releases with a value that isn't one of the choices are refused. */
    val refusesOthers: Boolean = false,
    /** Whether there is only yes and no, so the order can't be changed. */
    val isFixed: Boolean = false,
    /** Whether it's only for shows. */
    val isForShows: Boolean = false,
    /** What a new one gets. */
    val item: PolicyItem,
)

@Poko
@Serializable
class PolicyChoiceInfo(
    val value: String,
    val name: String,
    /** A plain explanation, for people who don't know the format. */
    val help: String? = null,
)

@Poko
@Serializable
class PoliciesResponse(
    val policies: List<PolicyInfo> = emptyList(),
    val assignments: List<PolicyAssignment> = emptyList(),
    val items: List<PolicyItemInfo> = emptyList(),
    /** Whether somebody has answered the questions or saved a policy. */
    val isSetUp: Boolean = false,
)

@Poko
@Serializable
class SavePolicyBody(
    val name: String,
    val policy: ReleasePolicy,
    /** The [PolicyInfo.version] that was changed, so that nobody else's changes are lost. Null to replace whatever is there. */
    val version: String? = null,
)

@Poko
@Serializable
class SaveAssignmentsBody(
    /** Those that change. */
    val assignments: List<PolicyAssignment>,
)

/** What a policy would pick. */
@Poko
@Serializable
class PolicyPreviewBody(
    val policy: ReleasePolicy,
    /** A movie or episode with releases that the server has seen, null for examples of the server. */
    val metadataId: MetadataId? = null,
    val isForShows: Boolean = true,
)

@Poko
@Serializable
class PolicyPreviewTitle(
    val metadataId: MetadataId,
    /** Like "Winter Bakery · Season 2, episode 5". */
    val name: String,
)

@Poko
@Serializable
class PolicyPreview(
    /** Null for the examples. */
    val title: PolicyPreviewTitle? = null,
    /** Others that can be tried. */
    val titles: List<PolicyPreviewTitle> = emptyList(),
    /** The best one first, then those that are refused. */
    val releases: List<ScoredRelease> = emptyList(),
)

@Poko
@Serializable
class ScoredRelease(
    /** The complete name of the release. */
    val title: String,
    /** Everything that is worth to know, like `1080p WEB`, `French + English`, `HEVC` and `1.9 GB`. */
    val labels: List<String>,
    val score: ReleaseScore,
    /** Null when the name doesn't have one, and for older servers. */
    val group: String? = null,
)

/** How well a release fits a policy. */
@Poko
@Serializable
class ReleaseScore(
    /** Of all possible points, from 0 to 100. */
    val percent: Int,
    val parts: List<ReleaseScorePart>,
    /** The text of what a policy refuses, like "4K". Null when it's allowed. */
    val refused: String? = null,
    /** Whether it's made for people who speak another language, and so comes after the others. */
    val hasOnlyForeignSubtitles: Boolean = false,
)

@Poko
@Serializable
class ReleaseScorePart(
    val type: String,
    /** Like "Video codec". */
    val name: String,
    /** Rounded to one decimal place. */
    val points: Double,
    val maximum: Int,
    /** What the release has, like "HEVC". Null when its name doesn't say it. */
    val value: String? = null,
)

/** What saving a policy could do with files that are there. Nothing of it happens by itself. */
@Poko
@Serializable
class PolicyEffect(
    val fileCount: Int,
    /** Of the files that would be replaced. */
    val sizeBytes: Long,
    /** Some of the titles. */
    val titles: List<String> = emptyList(),
)

@Poko
@Serializable
class PolicyQuestion(
    val id: String,
    val title: String,
    val text: String,
    val answers: List<PolicyAnswer>,
)

@Poko
@Serializable
class PolicyAnswer(
    val id: String,
    val name: String,
    val text: String,
    /** For the list at the end, like "Small files first: AV1, then HEVC, then H.264." */
    val summary: String,
    val isSelected: Boolean = false,
)

@Poko
@Serializable
class PolicySetup(
    val questions: List<PolicyQuestion>,
)

@Poko
@Serializable
class PolicySetupBody(
    /** The id of the answer to each question. */
    val answers: Map<String, String>,
)

/** What the answers would pick for some titles. */
@Poko
@Serializable
class PolicySetupResult(
    val examples: List<PolicyPreview> = emptyList(),
)

/** How the server treats one movie or show. */
@Poko
@Serializable
class TitlePolicy(
    /** What the metadata says. */
    val isAnimeByMetadata: Boolean = false,
    /** What a person has chosen, null for what the metadata says. */
    val isAnime: Boolean? = null,
    /** Whether files that the server didn't download are replaced too. */
    val replacesOwnFiles: Boolean = false,
)

/** The group that the server prefers for a season. */
@Poko
@Serializable
class SeasonGroup(
    val season: Int,
    /** Null as long as nothing was downloaded. */
    val group: String? = null,
    /** Whether a person has chosen it. */
    val isChosen: Boolean = false,
    /** What it usually makes, like "WEB" and "HEVC". Without the resolution, as most make several. */
    val labels: List<String> = emptyList(),
    /** How many minutes after an episode airs its releases usually appear. Null when too few were seen. */
    val usualDelayMinutes: Int? = null,
    /** The episode it was learned from. */
    val learnedFromEpisode: Int? = null,
    val episodes: List<EpisodeGroup> = emptyList(),
    /** Others with releases of this show, the most likely one first. */
    val otherGroups: List<String> = emptyList(),
    /** Whether the show is over and has a file for each episode, so that usually nothing else is downloaded. */
    val isComplete: Boolean = false,
)

@Poko
@Serializable
class EpisodeGroup(
    val episodeId: MetadataId,
    /** Of the present file. */
    val group: String?,
    /** Until when a release of the season's group is looked for, null when it isn't. */
    val searchesUntil: Instant? = null,
    /** When a file of another group was replaced last. */
    val replacedAt: Instant? = null,
    val replacedGroup: String? = null,
    /** Whether a download waits for the group of the season. */
    val waitsForGroup: Boolean = false,
    /** Whether a file of another group goes for one of the season's group when a person asks for that. Always true for older servers. */
    val canBeReplaced: Boolean = true,
)

@Poko
@Serializable
class SeasonGroupsResponse(
    /** One for each library with the show. */
    val versions: List<SeasonGroupVersion> = emptyList(),
)

@Poko
@Serializable
class SeasonGroupVersion(
    val versionId: WantedVersionId,
    val libraryId: LibraryId,
    val label: String? = null,
    val group: SeasonGroup,
    /** Whether the server downloads episodes of the show by itself. Always true for older servers. */
    val isMonitored: Boolean = true,
)

@Poko
@Serializable
class ChooseGroupBody(
    /** Null to learn it from the next download. */
    val group: String?,
)
