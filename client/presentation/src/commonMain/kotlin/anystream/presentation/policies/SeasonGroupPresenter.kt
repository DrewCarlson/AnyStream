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
package anystream.presentation.policies

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.WantedVersionId
import anystream.models.api.DownloadLibrary
import anystream.models.api.EpisodeGroup
import anystream.models.api.Notification
import anystream.models.api.SeasonGroup
import anystream.models.api.SeasonGroupVersion
import anystream.models.api.SeasonGroupsResponse
import anystream.models.api.WantedStatus
import anystream.presentation.account.count
import anystream.presentation.core.Presenter
import anystream.presentation.server.KeepUpToDate
import anystream.presentation.server.ServerActions
import anystream.presentation.server.ServerContent
import anystream.presentation.server.ServerFeedback
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingQuestion
import anystream.presentation.settings.things.currentZone
import anystream.presentation.settings.things.toDateText
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

data class SeasonGroupProps(
    val showId: MetadataId,
    val season: Int,
    /** Of the episodes on the page, for those that wait for a release. */
    val statuses: Map<MetadataId, WantedStatus> = emptyMap(),
)

class SeasonGroupsModel(
    /** Usually one, and one for each version when the show has several. */
    val versions: List<SeasonGroupModel>,
    val feedback: ServerFeedback,
)

class SeasonGroupModel(
    val versionId: WantedVersionId,
    /** Like "4K", null when there is only one version. */
    val label: String?,
    /** Like "Following FOX". */
    val title: String,
    /** Like "1080p WEB, H.264. Learned from episode 1. Its releases usually come on the day an episode airs." */
    val text: String,
    val group: String?,
    /** For [changeLabel], with one to learn it from the next download. */
    val options: List<PolicyOptionModel>,
    /** For the name of another one. */
    val onEnterGroup: (String) -> Unit,
    /** "Replace other episodes", null when there are none. */
    val replace: ThingAction?,
    /** Before they are replaced. */
    val question: ThingQuestion?,
    /** Those without anything to tell are missing. */
    val episodes: Map<MetadataId, EpisodeGroupModel>,
    val isBusy: Boolean,
    /** Whether the group still matters: not when nothing is downloaded by itself, and not when a complete show has none. */
    val isShown: Boolean = true,
) {
    val changeLabel: String get() = if (group == null) "Choose group" else "Change group"

    /** For the button that opens all of it, like "FOX" or "4K · No group yet". */
    val buttonText: String get() = listOfNotNull(label, group ?: title).joinToString(" · ")

    /** The same for screen readers. */
    val buttonLabel: String get() = "Release group: $buttonText"
}

class EpisodeGroupModel(
    /** Of the present file. */
    val group: String?,
    /** After what the page says already, like "looking for FOX until January 29" or "replaced OWL on Sunday". */
    val text: String?,
    /** Whether another release is expected, so that the text stands out. */
    val isPending: Boolean,
)

/**
 * The release group that a season follows. Null as long as it isn't loaded, when the show isn't wanted, on older servers and for
 * users who don't manage downloads, so nothing is shown then.
 */
@SingleIn(AppScope::class)
@Inject
class SeasonGroupPresenter(
    private val client: AnyStreamClient,
) : Presenter<SeasonGroupProps, SeasonGroupsModel?> {
    private class Loaded(
        val response: SeasonGroupsResponse?,
    )

    @Composable
    override fun model(props: SeasonGroupProps): SeasonGroupsModel? {
        val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
        if (!Permission.check(Permission.ManageTorrents, permissions.orEmpty())) return null
        return key(props.showId, props.season) { seasonModel(props) }
    }

    @Composable
    private fun seasonModel(props: SeasonGroupProps): SeasonGroupsModel? {
        val scope = rememberCoroutineScope()
        val content = remember { ServerContent { Loaded(client.policies.getGroups(props.showId, props.season)) } }
        KeepUpToDate(client, content) { it is Notification.AcquisitionsChanged }
        val actions = remember { ServerActions(scope) }
        var asked by remember { mutableStateOf<WantedVersionId?>(null) }
        val searches = content.value
            ?.response
            ?.versions
            .orEmpty()
            .flatMap { it.group.episodes }
            .mapNotNull { it.searchesUntil }
        val now = currentTime(props.statuses.values.mapNotNull { it.waitsUntil } + searches)
        val versions = content.value
            ?.response
            ?.versions
            ?.filter { it.group.season == props.season }
            ?.ifEmpty { null } ?: return null
        val labels = versionLabels(versions)

        fun choose(
            version: SeasonGroupVersion,
            group: String?,
        ) = actions.run({ it.policyProblem("Couldn't change the group") }) {
            client.policies.chooseGroup(version.versionId, props.season, group)
            content.load()
            if (group == null) "The next download decides which group is followed" else "Following $group"
        }

        fun replace(
            version: SeasonGroupVersion,
            group: String,
        ) = actions.run({ it.policyProblem("Couldn't replace the episodes") }) {
            client.policies.replaceOtherEpisodes(version.versionId, props.season)
            asked = null
            content.load()
            "Looking for releases of $group"
        }
        return SeasonGroupsModel(
            versions = versions.map { version ->
                val season = version.group
                val group = season.group
                val label = labels[version.versionId]
                val others = season.episodes.count { it.canBeReplaced && it.group != null && !it.group.equals(group, ignoreCase = true) }
                SeasonGroupModel(
                    versionId = version.versionId,
                    label = label,
                    title = if (group == null) "No group yet" else "Following $group",
                    text = season.describe(),
                    group = group,
                    options = groupOptions(season) { choose(version, it) },
                    onEnterGroup = { entered -> entered.trim().takeIf { it.isNotEmpty() }?.let { choose(version, it) } },
                    replace = if (group == null || others == 0) {
                        null
                    } else {
                        ThingAction("replace", "Replace other episodes", isBusy = actions.isRunning) { asked = version.versionId }
                    },
                    question = if (group == null || asked != version.versionId) {
                        null
                    } else {
                        ThingQuestion(
                            title = if (others == 1) "Replace 1 episode of another group?" else "Replace $others episodes of other groups?",
                            text = label?.let { "Only for $it. " }.orEmpty() +
                                "AnyStream looks for releases of $group. Your files stay until a new one is there, " +
                                "and then go to the recycle bin.",
                            confirm = "Replace ${count(others.toLong(), "episode")}",
                            isDangerous = false,
                            isBusy = actions.isRunning,
                            onConfirm = { replace(version, group) },
                            onDismiss = { if (!actions.isRunning) asked = null },
                        )
                    },
                    episodes = season.episodeModels(props.statuses, now),
                    isBusy = actions.isRunning,
                    isShown = version.isMonitored && (group != null || !season.isComplete),
                )
            },
            feedback = actions.feedback,
        )
    }

    /** Tells several versions apart, also those that nobody has named. Empty for a single one. */
    @Composable
    private fun versionLabels(versions: List<SeasonGroupVersion>): Map<WantedVersionId, String> {
        val isNeeded = versions.size > 1 && versions.any { it.label == null }
        var libraries by remember { mutableStateOf(emptyList<DownloadLibrary>()) }
        LaunchedEffect(isNeeded) {
            if (!isNeeded) return@LaunchedEffect
            try {
                libraries = client.acquisitions.getLibraries()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // They have numbers then.
            }
        }
        if (versions.size < 2) return emptyMap()
        val names = versions.map { version -> version.label ?: libraries.find { it.id == version.libraryId }?.name }
        return versions
            .mapIndexed { index, version ->
                val name = names[index]
                val number = index + 1
                version.versionId to when {
                    name == null -> "Version $number"
                    names.count { it == name } > 1 -> "$name, version $number"
                    else -> name
                }
            }.toMap()
    }
}

/** Changes each minute until the last one of [ends], for texts like "6 minutes left". */
@Composable
internal fun currentTime(
    ends: List<Instant>,
    clock: Clock = Clock.System,
): Instant {
    var minutes by remember { mutableIntStateOf(0) }
    LaunchedEffect(ends) {
        while (true) {
            val now = clock.now()
            val left = ends.map { (it - now).inWholeMilliseconds }.filter { it > 0 }
            if (left.isEmpty()) {
                // The last one can have ended before this was started.
                if (ends.isNotEmpty()) minutes += 1
                break
            }
            // The minutes of each of them end at another time.
            delay(left.minOf { it % MILLIS_PER_MINUTE } + 1)
            minutes += 1
        }
    }
    return remember(minutes, ends) { clock.now() }
}

private const val MILLIS_PER_MINUTE = 60_000L

/** The option to learn the group. */
private const val LEARN = ""

private fun groupOptions(
    season: SeasonGroup,
    onChoose: (String?) -> Unit,
): List<PolicyOptionModel> {
    val present = season.group
    val names = (listOfNotNull(present) + season.otherGroups).distinctBy { it.lowercase() }
    return names.map { name ->
        PolicyOptionModel(name, name, isSelected = name == present) { if (name != present || !season.isChosen) onChoose(name) }
    } + PolicyOptionModel(LEARN, "Decide with the next download", isSelected = present == null) { onChoose(null) }
}

internal fun SeasonGroup.describe(): String {
    if (group == null) return "The first download of this season decides which group is followed."
    val origin = when {
        isChosen -> "You chose this group."
        learnedFromEpisode != null -> "Learned from episode $learnedFromEpisode."
        else -> null
    }
    val delay = usualDelayMinutes?.let { "Its releases usually come ${delayText(it)}." }
    return listOfNotNull(labels.joinToString().ifEmpty { null }?.let { "$it." }, origin, delay).joinToString(" ")
}

/** Only the day is known when an episode airs, so hours would be wrong. */
private fun delayText(minutes: Int): String =
    when (val days = minutes / MINUTES_PER_DAY) {
        0 -> "on the day an episode airs"
        1 -> "the day after an episode airs"
        else -> "$days days after an episode airs"
    }

private const val MINUTES_PER_DAY = 1_440

internal fun SeasonGroup.episodeModels(
    statuses: Map<MetadataId, WantedStatus>,
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): Map<MetadataId, EpisodeGroupModel> {
    val present = episodes.associateBy { it.episodeId }
    return (present.keys + statuses.keys)
        .mapNotNull { id ->
            val episode = present[id]
            val waiting = statuses[id]?.takeIf { episode?.waitsForGroup == true }?.waitText(group, now)
            val searching = episode?.searchesUntil?.takeIf { it > now && group != null }?.let {
                "looking for $group until ${it.toDateText(now, zone)}"
            }
            val text = waiting ?: searching ?: episode?.replacedText(now, zone)
            if (text == null && episode?.group == null) return@mapNotNull null
            id to EpisodeGroupModel(episode?.group, text, isPending = waiting != null || searching != null)
        }.toMap()
}

/** Like "Waiting for FOX, 6 minutes left. Then LYNX is taken." Null when the time is over. */
private fun WantedStatus.waitText(
    group: String?,
    now: Instant,
): String? {
    val end = waitsUntil?.takeIf { it > now } ?: return null
    val other = suggestion?.let { groupInName(it.releaseTitle) }
    if (group == null) return null
    // The last minute isn't zero.
    val minutes = ceil((end - now) / 1.minutes).toLong()
    val left = when {
        minutes < 90 -> count(minutes, "minute")
        minutes < 2 * MINUTES_PER_DAY -> count((minutes / 60.0).roundToInt().toLong(), "hour")
        else -> count((minutes.toDouble() / MINUTES_PER_DAY).roundToInt().toLong(), "day")
    }
    val next = other?.takeUnless { it.equals(group, ignoreCase = true) }?.let { " Then $it is taken." }.orEmpty()
    return "Waiting for $group, $left left.$next"
}

private fun EpisodeGroup.replacedText(
    now: Instant,
    zone: TimeZone,
): String? {
    val at = replacedAt ?: return null
    val date = at.toLocalDateTime(zone).date
    val day = when (date.daysUntil(now.toLocalDateTime(zone).date)) {
        0 -> "today"
        1 -> "yesterday"
        in 2..6 -> "on ${date.dayOfWeek.name.lowercase().replaceFirstChar(Char::titlecaseChar)}"
        else -> "on ${at.toDateText(now, zone)}"
    }
    return "replaced ${replacedGroup ?: "another release"} $day"
}
