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

import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.settings.ServerSettings
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import org.jooq.DSLContext
import kotlin.time.Duration

/** How often metadata is updated, see [ServerSettings]. */
interface SettingsLookup {
    suspend fun refreshAiringLeadWindow(): Duration

    suspend fun refreshAiringTrailWindow(): Duration

    suspend fun refreshUnreleasedFarCadence(): Duration

    suspend fun refreshUnreleasedNearCadence(): Duration

    suspend fun refreshUnreleasedImminentCadence(): Duration

    suspend fun refreshReleasedRecentCadence(): Duration

    suspend fun refreshReleasedOldCadence(): Duration

    suspend fun refreshEndedCadence(): Duration
}

@SingleIn(ServerScope::class)
@ContributesBinding(scope = ServerScope::class, binding = binding<SettingsLookup>())
@Inject
class DatabaseSettingsLookup(
    db: DSLContext,
) : SettingsLookup {
    private val settings = SettingsDao(db)

    override suspend fun refreshAiringLeadWindow(): Duration = settings.get(ServerSettings.AiringLead)

    override suspend fun refreshAiringTrailWindow(): Duration = settings.get(ServerSettings.AiringTrail)

    override suspend fun refreshUnreleasedFarCadence(): Duration = settings.get(ServerSettings.UnreleasedFarRefresh)

    override suspend fun refreshUnreleasedNearCadence(): Duration = settings.get(ServerSettings.UnreleasedNearRefresh)

    override suspend fun refreshUnreleasedImminentCadence(): Duration = settings.get(ServerSettings.UnreleasedImminentRefresh)

    override suspend fun refreshReleasedRecentCadence(): Duration = settings.get(ServerSettings.ReleasedRecentRefresh)

    override suspend fun refreshReleasedOldCadence(): Duration = settings.get(ServerSettings.ReleasedOldRefresh)

    override suspend fun refreshEndedCadence(): Duration = settings.get(ServerSettings.EndedRefresh)
}
