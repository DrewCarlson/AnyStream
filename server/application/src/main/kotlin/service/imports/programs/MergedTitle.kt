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
package anystream.service.imports.programs

import anystream.acquisition.migration.ValueChange
import anystream.acquisition.migration.merge
import anystream.acquisition.migration.toCleanText
import anystream.models.ImportProgram
import anystream.models.LibraryId
import anystream.models.MonitoringRule
import anystream.models.QualityProfileId
import anystream.models.ReleaseNumbering
import anystream.models.TitleAvailability
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionRow
import anystream.models.api.ProgramPreviewValue

/** What movies and shows both have. */
internal data class TitleState(
    val isMonitored: Boolean,
    val profileId: QualityProfileId,
    val folder: FolderOfTitle,
)

/** @param known null when it wasn't taken over from there. What a present version has then stays. */
internal class MergedTitle(
    known: TitleValues?,
    private val remoteProfileId: Int,
    private val remote: TitleState,
    private val version: WantedVersionRow?,
) {
    private val base = known?.let { TitleState(it.isMonitored, it.profileId, it.folder) } ?: remote
    private val knownProfileId = known?.remoteProfileId ?: remoteProfileId
    private val present = version
        ?.let { TitleState(it.isMonitored == true, it.qualityProfileId, FolderOfTitle(it.directoryId, it.folder)) }
        ?: remote

    val isMonitored = merge(base.isMonitored, remote.isMonitored, present.isMonitored)
    val profileId = merge(base.profileId, remote.profileId, present.profileId)
    val folder = merge(base.folder, remote.folder, present.folder)

    val hasVersion: Boolean get() = version != null
    val changes: List<ValueChange> = listOf(isMonitored.change, profileId.change, folder.change)

    /** The one of the program that belongs to the known one here. */
    val remoteProfile: Int get() = if (profileId.change == ValueChange.BOTH) knownProfileId else remoteProfileId

    /** @param special what only movies or only shows have. */
    fun describe(
        texts: ValueTexts,
        profileNames: Map<QualityProfileId, String>,
        special: ProgramPreviewValue?,
    ): List<ProgramPreviewValue> {
        fun value(
            name: String,
            change: ValueChange,
            show: (TitleState) -> String,
        ) = texts.describe(name, change, show(remote), version?.let { show(present) })

        return listOfNotNull(
            value("Monitored", isMonitored.change) { if (it.isMonitored) "Yes" else "No" },
            value("Quality profile", profileId.change) { profileNames[it.profileId] ?: "Another one" },
            special,
            value("Folder", folder.change) {
                it.folder.name
                    .orEmpty()
                    .toCleanText()
            }?.takeUnless {
                (it.value.isEmpty() && it.present.isNullOrEmpty()) ||
                    (texts.isFirst && version != null && present.folder.name == null)
            },
        )
    }
}

/** Everything at first, later only what differs. What the server has stays at first, whatever the other program says. */
internal class ValueTexts(
    private val program: ImportProgram,
    val isFirst: Boolean,
) {
    fun describe(
        name: String,
        change: ValueChange,
        there: String,
        here: String?,
    ): ProgramPreviewValue? =
        when {
            isFirst && here != null && here != there -> ProgramPreviewValue(name, "$here (stays, $there in ${program.label})")
            isFirst || change == ValueChange.THERE || change == ValueChange.BOTH -> ProgramPreviewValue(name, there, here)
            else -> null
        }
}

internal class MergedMovie(
    known: MovieValues?,
    private val title: MergedTitle,
    private val remote: TitleAvailability,
    present: TitleAvailability?,
) {
    // It's the same for all versions of a movie.
    private val present = present ?: if (title.hasVersion) TitleAvailability.DIGITAL_OR_DISC else remote
    private val availability = merge(known?.availability ?: remote, remote, this.present)

    val changes: List<ValueChange> = title.changes + availability.change

    fun toKnown() =
        MovieValues(
            isMonitored = title.isMonitored.known,
            availability = availability.known,
            remoteProfileId = title.remoteProfile,
            profileId = title.profileId.known,
            folder = title.folder.known,
        )

    fun toTarget(libraryId: LibraryId) =
        MovieTarget(libraryId, title.folder.value, title.profileId.value, title.isMonitored.value, availability.value)

    fun describe(
        texts: ValueTexts,
        profileNames: Map<QualityProfileId, String>,
    ): List<ProgramPreviewValue> {
        val here = present.describe().takeIf { title.hasVersion }
        return title.describe(texts, profileNames, texts.describe("Search from", availability.change, remote.describe(), here))
    }
}

internal class MergedShow(
    known: ShowValues?,
    private val title: MergedTitle,
    private val remote: ReleaseNumbering,
    present: WantedTitleRow?,
) {
    private val base = known?.numbering ?: remote

    // It's the same for all versions of a show. As long as nobody has set it, the one of the other program is as good as any.
    private val present = present?.numbering ?: if (title.hasVersion) base else remote
    private val numbering = merge(base, remote, this.present)

    val changes: List<ValueChange> = title.changes + numbering.change

    fun toKnown(episodes: KnownEpisodes) =
        ShowValues(
            isMonitored = title.isMonitored.known,
            numbering = numbering.known,
            remoteProfileId = title.remoteProfile,
            profileId = title.profileId.known,
            folder = title.folder.known,
            episodes = episodes,
        )

    /** @param episodes null when they aren't known yet. */
    fun toTarget(
        libraryId: LibraryId,
        episodes: MergedMonitoring?,
        order: String,
    ) = ShowTarget(
        libraryId = libraryId,
        folder = title.folder.value,
        profileId = title.profileId.value,
        isMonitored = title.isMonitored.value,
        numbering = numbering.value,
        monitoring = episodes?.target,
        episodeOrder = order,
    )

    fun describe(
        texts: ValueTexts,
        profileNames: Map<QualityProfileId, String>,
    ): List<ProgramPreviewValue> {
        val here = present.describe().takeIf { title.hasVersion }
        return title.describe(texts, profileNames, texts.describe("Numbering", numbering.change, remote.describe(), here))
    }
}

internal fun MergedMonitoring.describe(
    texts: ValueTexts,
    present: PresentMonitoring,
    monitoring: RemoteMonitoring,
): List<ProgramPreviewValue> {
    val regular = monitoring.episodes.filter { it.season != 0 && it.isMonitored != null }
    val there = regular.count { it.isMonitored == true }
    val changed = regular.mapNotNull { episodes[it.id] }.filter { it.remote != it.present }
    val here = there - changed.count { it.remote } + changed.count { it.present }
    val isPresent = present.isDecided || !texts.isFirst
    val change = if (episodes.values.any { it.change == ValueChange.THERE }) ValueChange.THERE else ValueChange.NONE
    return listOfNotNull(
        texts.describe(
            name = "New episodes",
            change = rule.change,
            there = describeNew(monitoring.monitorsNewSeasons),
            here = describeNew((present.rule ?: MonitoringRule.NONE) != MonitoringRule.NONE).takeIf { isPresent },
        ),
        texts.describe(
            name = "Monitored episodes",
            change = change,
            there = "$there of ${regular.size}",
            here = "$here of ${regular.size}".takeIf { isPresent },
        ),
    )
}

/** Only for those that are added later, the others are chosen one by one. */
private fun describeNew(isMonitored: Boolean): String = if (isMonitored) "Monitored" else "Not monitored"

private fun TitleAvailability.describe(): String =
    when (this) {
        TitleAvailability.DIGITAL_OR_DISC -> "Digital or disc release"
        TitleAvailability.CINEMA -> "Cinema release"
        TitleAvailability.ANY_TIME -> "Any time"
    }

private fun ReleaseNumbering.describe(): String =
    when (this) {
        ReleaseNumbering.STANDARD -> "Standard"
        ReleaseNumbering.DAILY -> "Daily"
        ReleaseNumbering.ABSOLUTE -> "Absolute (anime)"
    }
