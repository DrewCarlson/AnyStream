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
package anystream.presentation.server

import anystream.models.AutomationMode
import anystream.models.StartObstacle
import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.MonitoringPreview
import anystream.presentation.account.count
import anystream.presentation.downloads.formatBytes
import anystream.presentation.settings.things.currentZone
import kotlinx.datetime.TimeZone
import kotlin.time.Clock
import kotlin.time.Instant

val AutomationMode.label: String
    get() = when (this) {
        AutomationMode.OFF -> "Off"
        AutomationMode.SUGGEST -> "Suggest"
        AutomationMode.ON -> "On"
    }

val AutomationMode.help: String
    get() = when (this) {
        AutomationMode.OFF -> "Only downloads that you start."
        AutomationMode.SUGGEST -> "Finds releases for monitored movies and episodes. You choose which to download."
        AutomationMode.ON -> "Downloads monitored movies and episodes as soon as a good release is found."
    }

/** What becomes of releases for monitored titles, for those who may expect something else. */
val AutomationMode.effect: String
    get() = when (this) {
        AutomationMode.OFF -> "Automatic downloads are off, so AnyStream doesn't look for releases."
        AutomationMode.SUGGEST -> "Automatic downloads are set to Suggest, so you choose each release yourself."
        AutomationMode.ON -> "Good releases are downloaded as soon as they are found, also when they are better than a present file."
    }

/**
 * What keeps the server from finding or downloading something.
 *
 * @param resumeLabel the button that makes it go on, null when somebody has to change something else.
 */
data class AutomationNotice(
    val text: String,
    val resumeLabel: String? = null,
)

/** Nothing else matters while it's off. */
fun AutomationInfo.notices(
    now: Instant = Clock.System.now(),
    zone: TimeZone = currentZone(),
): List<AutomationNotice> {
    if (mode == AutomationMode.OFF) return listOf(AutomationNotice("Automatic downloads are off"))
    return listOfNotNull(
        when {
            stoppedAt != null || obstacle == StartObstacle.STOPPED -> {
                AutomationNotice("Stopped because several downloads failed or need attention", "Continue")
            }

            pausedAt != null || obstacle == StartObstacle.PAUSED -> {
                val end = resumeAt?.let { " until ${it.toUntilText(now, zone)}" }.orEmpty()
                AutomationNotice("Automatic downloads are paused$end" + pausedBy?.let { " · by $it" }.orEmpty(), "Resume")
            }

            else -> {
                null
            }
        },
        AutomationNotice("The clock of the server is wrong").takeIf { obstacle == StartObstacle.CLOCK_WRONG },
        AutomationNotice("No site to search").takeUnless { hasProviders },
        AutomationNotice("No download client is on").takeUnless { hasClients },
        AutomationNotice("Not enough space on ${fullFolders.joinToString()}").takeIf { fullFolders.isNotEmpty() },
    )
}

/** Like "4 downloads · 12 suggestions · 1 failure", null when nothing happened. */
fun AutomationInfo.lastDayText(): String? =
    listOfNotNull(
        lastDay.downloads.counted("download"),
        lastDay.suggestions.counted("suggestion"),
        lastDay.failures.counted("failure"),
    ).joinToString(" · ").ifEmpty { null }

private fun Int.counted(unit: String): String? = takeIf { it > 0 }?.let { count(it.toLong(), unit) }

/** Like "312 monitored movies and episodes are missing, about 2.5 TB. 1.1 TB is free." */
val AutomationPreview.text: String get() = missingText(missingCount, missingBytes, freeBytes)

/** Null when no file could be better. */
val AutomationPreview.upgradeText: String?
    get() = when (upgradeCount) {
        0 -> null
        1 -> "1 movie or episode in your library could get a better file. Its file is replaced when one is found."
        else -> "$upgradeCount movies and episodes in your library could get a better file. Theirs are replaced when one is found."
    }

/**
 * What monitoring [count] movies means.
 *
 * @param mode null when it isn't known.
 */
fun MonitoringPreview.sentences(
    count: Int,
    mode: AutomationMode?,
): List<String> {
    val missing = when {
        missingCount == 0 -> null
        count == 1 -> "It's missing"
        else -> "$missingCount ${if (missingCount == 1) "is" else "are"} missing"
    }
    val size = if (missingBytes > 0) ", ${estimateText(missingBytes)}" else ""
    val upgrades = when {
        upgradeCount == 0 -> null
        count == 1 -> "It could get a better file."
        else -> "$upgradeCount could get a better file."
    }
    // Those that aren't released yet have no file either.
    val present = listOfNotNull(missing?.let { "$it$size." }, upgrades).ifEmpty { listOf("Nothing is missing at the moment.") }
    return present + listOfNotNull(mode?.effect)
}

/** Like "62 aired episodes are missing, about 90 GB. 1.1 TB is free.", null when none is. */
val MonitoringPreview.airedText: String?
    get() {
        if (missingCount == 0) return null
        val episodes = if (missingCount == 1) "1 aired episode is missing" else "$missingCount aired episodes are missing"
        return episodes + sizeText(missingBytes, freeBytes)
    }

/** What else follows for the episodes of a show. */
val MonitoringPreview.otherTexts: List<String>
    get() = listOfNotNull(
        when (goneCount) {
            0 -> null
            1 -> "1 deleted episode stays away."
            else -> "$goneCount deleted episodes stay away."
        },
        when (upgradeCount) {
            0 -> null
            1 -> "1 episode could get a better file."
            else -> "$upgradeCount episodes could get a better file."
        },
    )

internal fun missingText(
    count: Int,
    bytes: Long,
    freeBytes: Long?,
    one: String = "1 monitored movie or episode is missing",
    several: String = "$count monitored movies and episodes are missing",
): String = (if (count == 1) one else several) + sizeText(bytes, freeBytes)

/** Like "about 90 GB". An estimate isn't so exact that it has a zero behind the point. */
private fun estimateText(bytes: Long): String = "about ${formatBytes(bytes).replace(".0 ", " ")}"

private fun sizeText(
    bytes: Long,
    freeBytes: Long?,
): String {
    val size = if (bytes > 0) ", ${estimateText(bytes)}" else ""
    return "$size." + freeBytes?.let { " ${formatBytes(it)} is free." }.orEmpty()
}
