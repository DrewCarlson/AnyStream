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
package anystream.acquisition.wanted

import anystream.acquisition.search.SearchPlan
import anystream.models.LibraryId
import anystream.models.SuggestReason
import anystream.models.WantedFileState
import anystream.models.WantedItemRow
import anystream.models.WantedVersionRow
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** No plan is longer, so a later time comes from a wrong clock. */
private val LONGEST_PLAN = 31.days

/** The metadata has got or lost an episode before it, so the present file can be another one than its number says. */
internal val WantedItemRow.isRenumbered: Boolean get() = suggestsBecause == SuggestReason.RENUMBERED

/**
 * The file of a movie or episode in a version, or what is known about it when there is none.
 *
 * @property isConnected false when files can't be seen at the moment, so that nobody knows whether one was deleted.
 */
internal class CheckedFile(
    val found: VersionFile,
    val isConnected: Boolean,
) {
    /**
     * For a new item.
     *
     * @param staysDeleted whether a file was deleted before, and has to stay away.
     */
    fun findFirstState(staysDeleted: Boolean): WantedFileState =
        when {
            // It would be downloaded again otherwise.
            !isConnected -> WantedFileState.UNCLEAR

            staysDeleted -> WantedFileState.GONE

            else -> WantedFileState.NONE
        }

    /** @param before the state until now. */
    fun findState(before: WantedFileState): WantedFileState =
        found.state ?: when (before) {
            WantedFileState.NONE, WantedFileState.GONE -> {
                before
            }

            WantedFileState.BELOW_TARGET, WantedFileState.COMPLETE, WantedFileState.UNKNOWN_SOURCE, WantedFileState.UNCLEAR -> {
                if (isConnected) WantedFileState.GONE else before
            }
        }
}

/**
 * @param before null for a new item. Then only a file that is known can be on a disk that is away.
 * @param findMissing the paths of files that were there before.
 */
internal suspend fun CheckedDisks.check(
    file: VersionFile,
    before: WantedFileState?,
    libraryId: LibraryId,
    findMissing: suspend () -> List<String>,
): CheckedFile {
    val isConnected = when {
        // Only without a file that was there it makes a difference.
        file.state != null || before == WantedFileState.NONE || before == WantedFileState.GONE -> true

        before != null && !isConnected(libraryId) -> false

        else -> findMissing().all { isConnected(it) }
    }
    return CheckedFile(file, isConnected)
}

/**
 * The item with its date, the state of its file and the next search as they are now.
 *
 * @param change of what else is different, given the item with its new date and state.
 */
internal fun WantedItemRow.refreshed(
    version: WantedVersionRow,
    availability: Availability,
    file: CheckedFile,
    now: Instant,
    change: (WantedItemRow) -> WantedItemRow = { it },
): WantedItemRow {
    val state = file.findState(fileState)
    val isGone = state == WantedFileState.GONE
    val changed = change(
        copy(
            availableAt = availability.at,
            availabilityBasis = availability.basis,
            fileState = state,
            improvesUntil = file.found.improvingTime?.end,
            // Whoever deleted the file since then doesn't want it back.
            searchRequestedAt = searchRequestedAt.takeUnless { isGone },
            searchRequestedBy = searchRequestedBy.takeUnless { isGone },
            // It's back, or was deleted once more.
            suggestsBecause = suggestsBecause.takeUnless { it == SuggestReason.DELETED && state != WantedFileState.NONE },
        ),
    )
    return changed.copy(nextSearchAt = findNextSearch(version, this, changed, availability, file.found, now))
}

/**
 * When an item is searched by itself, null when it isn't.
 *
 * @param item as it was, [changed] is how it is now.
 */
private fun findNextSearch(
    version: WantedVersionRow,
    item: WantedItemRow,
    changed: WantedItemRow,
    availability: Availability,
    file: VersionFile,
    now: Instant,
): Instant? {
    val importedAt = file.importedAt
    val isMissing = changed.fileState == WantedFileState.NONE
    val hasOwnFile = changed.fileState == WantedFileState.BELOW_TARGET && importedAt != null
    val isSearched = isWanted(version, changed) &&
        version.managedBy == null &&
        !changed.keepsFile &&
        changed.availableAt != null &&
        (isMissing || hasOwnFile)
    if (!isSearched) return null
    // The clock can have been wrong.
    val last = changed.lastSearchAt?.coerceAtMost(now)
    val grantedAt = changed.requestGrantedAt?.coerceAtMost(now)
    // Somebody waits for it.
    val isJustRequested =
        grantedAt != null && changed.availableAt.let { it != null && it <= grantedAt } && (last == null || last < grantedAt)
    if (isJustRequested) return grantedAt
    val replaceAt = changed.replaceRequestedAt?.coerceAtMost(now)
    if (hasOwnFile && replaceAt != null && (last == null || last < replaceAt)) return replaceAt
    // Others choose an earlier time after a promising release, or a later one when no site could be asked.
    val chosen = item.nextSearchAt?.takeIf { next ->
        next <= now + LONGEST_PLAN && (last == null || next > last) && changed.copy(nextSearchAt = next) == item
    }
    if (chosen != null) return chosen
    val wantedAt = grantedAt ?: version.monitoredAt ?: version.createdAt
    return SearchPlan.findNext(availability, wantedAt.coerceAtMost(now), changed.fileState, importedAt, last, file.improvingTime)
}
