/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import anystream.client.Attention
import anystream.client.util.attentionText
import anystream.models.PreparedVersionState
import anystream.models.api.HealthCheck
import anystream.models.api.HealthStatus
import anystream.models.api.PreparedVersionsResponse
import anystream.presentation.account.count
import anystream.routing.OverviewPage

/** What the web client and the apps say about the server. */
object OverviewText {
    /** Of the page, and of the way back to it. The list of settings says "Overview". */
    const val TITLE = "Server overview"
    const val WORKS = "Everything works"
}

/** Everything that needs somebody, in the order in which it is shown. */
internal fun findAttention(
    attention: Attention,
    health: List<HealthCheck>?,
): List<AttentionItem> =
    listOf(
        OverviewPage.FILES to attention.files,
        OverviewPage.PROBLEMS to attention.reports,
        OverviewPage.HEALTH to health?.failedCount,
    ).mapNotNull { (page, number) ->
        val known = number?.takeIf { it > 0 } ?: return@mapNotNull null
        val text = when (page) {
            OverviewPage.FILES -> attentionText(known)
            OverviewPage.PROBLEMS -> count(known.toLong(), "problem report")
            else -> "${count(known.toLong(), "health check")} failed"
        }
        AttentionItem(page, known, text)
    }

/** A warning, for example that backups are off, can be on purpose, so it isn't one of them. */
internal val List<HealthCheck>.failedCount: Int get() = count { it.status == HealthStatus.ERROR }

private val List<HealthCheck>.warningCount: Int get() = count { it.status != HealthStatus.ERROR && it.status != HealthStatus.OK }

/** Like "1 check failed, 2 warnings", or that only a restart is needed. */
internal val List<HealthCheck>.summary: String
    get() = filter { it.status != HealthStatus.OK }.singleOrNull()?.takeIf { it.name == HealthCheck.RESTART }?.message ?: listOfNotNull(
        failedCount.takeIf { it > 0 }?.let { "${count(it.toLong(), "check")} failed" },
        warningCount.takeIf { it > 0 }?.let { count(it.toLong(), "warning") },
    ).joinToString().ifEmpty { OverviewText.WORKS }

/** Like "12 ready, 3 waiting". Those that aren't needed only count when there are no others. Null without any. */
internal val PreparedVersionsResponse.countsLabel: String?
    get() = listOf(
        PreparedVersionState.READY to "ready",
        PreparedVersionState.QUEUED to "waiting",
        PreparedVersionState.FAILED to "failed",
    ).mapNotNull { (state, label) -> counts[state.name]?.takeIf { it > 0 }?.let { "$it $label" } }
        .ifEmpty { listOfNotNull(counts[PreparedVersionState.UNNEEDED.name]?.takeIf { it > 0 }?.let { "$it not needed" }) }
        .joinToString()
        .ifEmpty { null }
