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

import anystream.models.MetadataId
import anystream.models.QualityProfileId
import anystream.models.api.PoliciesResponse
import anystream.models.api.PolicyAssignment
import anystream.models.api.PolicyChoice
import anystream.models.api.PolicyChoiceInfo
import anystream.models.api.PolicyInfo
import anystream.models.api.PolicyItem
import anystream.models.api.PolicyItemInfo
import anystream.models.api.PolicyMissing
import anystream.models.api.PolicyPreview
import anystream.models.api.PolicyPreviewTitle
import anystream.models.api.PolicyUse
import anystream.models.api.ReleasePolicy
import anystream.models.api.ReleaseScore
import anystream.models.api.ReleaseScorePart
import anystream.models.api.ScoredRelease

/** What a server with policies answers, for the tests of all clients. */
object FakePolicies {
    fun item(
        type: String,
        points: Int,
        vararg choices: String,
        never: List<String> = emptyList(),
        missing: PolicyMissing? = PolicyMissing.TAKE_OTHER,
    ) = PolicyItem(type, points, choices.map { PolicyChoice(it) } + never.map { PolicyChoice(it, isNever = true) }, missing)

    private fun info(
        name: String,
        item: PolicyItem,
        choices: List<Pair<String, String>> = emptyList(),
        textLabel: String? = null,
        refusesOthers: Boolean = false,
        isFixed: Boolean = false,
        isForShows: Boolean = false,
    ) = PolicyItemInfo(
        type = item.type,
        name = name,
        help = "About $name.",
        choices = choices.map { (value, label) -> PolicyChoiceInfo(value, label, "What $label is.") },
        takesText = textLabel != null,
        textLabel = textLabel,
        refusesOthers = refusesOthers,
        isFixed = isFixed,
        isForShows = isForShows,
        item = item,
    )

    val items = listOf(
        info(
            "Picture quality",
            item("picture", 10, "1080p", "720p", missing = PolicyMissing.REPLACE_LATER),
            listOf("2160p" to "4K", "1080p" to "1080p", "720p" to "720p", "1080p/web" to "1080p WEB"),
            refusesOthers = true,
        ),
        info(
            "Language",
            item("language", 5, "original+server", "original"),
            listOf("original+server" to "Original and English", "original" to "Original", "server" to "English only"),
            refusesOthers = true,
        ),
        info(
            "Same group as before",
            item("group_before", 5, "same", "other", missing = PolicyMissing.WAIT),
            listOf("same" to "Same group", "other" to "Other groups"),
            isFixed = true,
            isForShows = true,
        ),
        info("Preferred groups", item("group", 3), textLabel = "Group"),
        info("Video codec", item("codec", 3, "av1", "hevc", "h264"), listOf("av1" to "AV1", "hevc" to "HEVC", "h264" to "H.264")),
        info("Speakers", item("speakers", 3, "5.1", "7.1"), listOf("7.1" to "7.1", "5.1" to "5.1", "stereo" to "Stereo")),
    )

    val shows = PolicyInfo(
        id = QualityProfileId("shows"),
        name = "Shows",
        policy = ReleasePolicy(
            listOf(
                item("picture", 10, "1080p", "720p", never = listOf("2160p"), missing = PolicyMissing.REPLACE_LATER),
                item("language", 5, "original+server", "original", missing = PolicyMissing.REPLACE_LATER),
                item("hologram", 7, "blue", missing = PolicyMissing.REFUSE),
                item("group_before", 5, "same", "other", missing = PolicyMissing.WAIT),
                item("codec", 3, "av1", "hevc", "h264"),
            ),
        ),
        titleCount = 38,
        version = "first",
        uses = listOf(PolicyUse.SHOWS),
    )
    val movies = PolicyInfo(
        id = QualityProfileId("movies"),
        name = "Movies",
        policy = ReleasePolicy(listOf(item("picture", 10, "1080p"), item("codec", 4, "hevc", "h264")), waitMinutes = 90),
        titleCount = 214,
        uses = listOf(PolicyUse.MOVIES),
    )
    val unused = PolicyInfo(
        id = QualityProfileId("4k"),
        name = "4K",
        policy = ReleasePolicy(listOf(item("picture", 10, "2160p"))),
        isOfOlderVersion = true,
    )
    val response = PoliciesResponse(
        policies = listOf(movies, shows, unused),
        assignments = listOf(
            PolicyAssignment(PolicyUse.MOVIES, movies.id),
            PolicyAssignment(PolicyUse.SHOWS, shows.id),
            PolicyAssignment(PolicyUse.ANIME, shows.id),
        ),
        items = items,
        isSetUp = true,
    )

    /** @param points by type, those that aren't there have none. */
    fun release(
        group: String,
        percent: Int,
        points: Map<String, Double>,
        labels: List<String> = listOf("1080p WEB"),
        refused: String? = null,
    ) = ScoredRelease(
        title = "Winter.Bakery.S02E05.1080p.WEB-DL-$group",
        labels = labels,
        score = ReleaseScore(
            percent = percent,
            parts = shows.policy.items.mapNotNull { item ->
                val info = items.find { it.type == item.type } ?: return@mapNotNull null
                ReleaseScorePart(item.type, info.name, points[item.type] ?: 0.0, item.points, "x")
            },
            refused = refused,
        ),
        group = group,
    )

    val fox = release("FOX", 87, mapOf("picture" to 10.0, "language" to 5.0, "group_before" to 5.0))
    val lynx = release("LYNX", 72, mapOf("picture" to 10.0, "language" to 5.0, "codec" to 1.5))
    val heron = release("HERON", 20, emptyMap(), labels = listOf("4K WEB"), refused = "4K")

    val title = PolicyPreviewTitle(MetadataId("episode"), "Winter Bakery · Season 2, episode 5")
    val preview = PolicyPreview(title = title, releases = listOf(fox, lynx, heron))
}
