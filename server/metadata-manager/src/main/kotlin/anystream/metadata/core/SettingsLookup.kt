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
package anystream.metadata.core

import anystream.db.tables.references.SETTING
import anystream.di.ServerScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import kotlin.time.Duration

/**
 * Read-through accessor for the typed `setting` rows seeded by the V2 migration.
 * Returns the seeded defaults when the row is missing.
 *
 * Plan §2.10.
 */
interface SettingsLookup {
    suspend fun refreshAiringLeadWindow(): Duration

    suspend fun refreshAiringTrailWindow(): Duration

    suspend fun refreshUnreleasedFarCadence(): Duration

    suspend fun refreshUnreleasedNearCadence(): Duration

    suspend fun refreshUnreleasedImminentCadence(): Duration

    suspend fun refreshReleasedRecentCadence(): Duration

    suspend fun refreshReleasedOldCadence(): Duration

    suspend fun refreshEndedCadence(): Duration

    suspend fun imagesRefetchActiveCadence(): Duration

    suspend fun imagesRefetchIdleCadence(): Duration
}

/**
 * SQLite-backed implementation that reads the `setting` table directly.
 *
 * Settings are stored as JSON-encoded values per V2 migration. Duration values
 * use the wire form `"<n>{s|m|h|d}"`, e.g. `"24h"` or `"7d"`.
 */
@SingleIn(ServerScope::class)
@ContributesBinding(scope = ServerScope::class, binding = binding<SettingsLookup>())
@Inject
class DatabaseSettingsLookup(
    private val db: DSLContext,
) : SettingsLookup {
    override suspend fun refreshAiringLeadWindow(): Duration = durationOrDefault("refresh.airing_lead_window", DEFAULT_AIRING_LEAD)

    override suspend fun refreshAiringTrailWindow(): Duration = durationOrDefault("refresh.airing_trail_window", DEFAULT_AIRING_TRAIL)

    override suspend fun refreshUnreleasedFarCadence(): Duration =
        durationOrDefault("refresh.unreleased_far_cadence", DEFAULT_UNRELEASED_FAR)

    override suspend fun refreshUnreleasedNearCadence(): Duration =
        durationOrDefault("refresh.unreleased_near_cadence", DEFAULT_UNRELEASED_NEAR)

    override suspend fun refreshUnreleasedImminentCadence(): Duration =
        durationOrDefault("refresh.unreleased_imminent_cadence", DEFAULT_UNRELEASED_IMMINENT)

    override suspend fun refreshReleasedRecentCadence(): Duration =
        durationOrDefault("refresh.released_recent_cadence", DEFAULT_RELEASED_RECENT)

    override suspend fun refreshReleasedOldCadence(): Duration = durationOrDefault("refresh.released_old_cadence", DEFAULT_RELEASED_OLD)

    override suspend fun refreshEndedCadence(): Duration = durationOrDefault("refresh.ended_cadence", DEFAULT_ENDED)

    override suspend fun imagesRefetchActiveCadence(): Duration = durationOrDefault("images.refetch_active_cadence", DEFAULT_IMAGES_ACTIVE)

    override suspend fun imagesRefetchIdleCadence(): Duration = durationOrDefault("images.refetch_idle_cadence", DEFAULT_IMAGES_IDLE)

    private suspend fun durationOrDefault(
        key: String,
        default: Duration,
    ): Duration {
        val raw = db
            .select(SETTING.VALUE)
            .from(SETTING)
            .where(SETTING.KEY.eq(key))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()
            ?: return default
        // Stored as JSON string literal: "24h"
        val unquoted = raw.trim().trim('"')
        return parseDuration(unquoted) ?: default
    }

    companion object {
        private val DEFAULT_AIRING_LEAD: Duration = Duration.parse("24h")
        private val DEFAULT_AIRING_TRAIL: Duration = Duration.parse("6h")
        private val DEFAULT_UNRELEASED_FAR: Duration = Duration.parse("7d")
        private val DEFAULT_UNRELEASED_NEAR: Duration = Duration.parse("1d")
        private val DEFAULT_UNRELEASED_IMMINENT: Duration = Duration.parse("1h")
        private val DEFAULT_RELEASED_RECENT: Duration = Duration.parse("7d")
        private val DEFAULT_RELEASED_OLD: Duration = Duration.parse("90d")
        private val DEFAULT_ENDED: Duration = Duration.parse("90d")
        private val DEFAULT_IMAGES_ACTIVE: Duration = Duration.parse("7d")
        private val DEFAULT_IMAGES_IDLE: Duration = Duration.parse("90d")

        fun parseDuration(s: String): Duration? {
            // Accept "24h", "7d", "30s", "1m"; also ISO/standard form via Duration.parse.
            return runCatching { Duration.parse(s) }.getOrNull()
        }
    }
}
