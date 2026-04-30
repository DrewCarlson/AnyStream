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

import anystream.di.ServerScope
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.models.MediaKind
import anystream.models.RemoteId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

enum class MergePolicy {
    /** Walk providers in declared order; first non-empty result wins. */
    FirstResponderWins,

    /**
     * Local sources (`.nfo`, sidecar JSON) override remote sources at the
     * field level. Today there is only one provider so this behaves
     * identically to [FirstResponderWins].
     */
    LocalOverridesRemote,
}

/**
 * Configured ordered list of providers. Today every chain has a single
 * entry: `wire`. The shape exists so a future `.nfo` provider, TMDB-direct
 * provider, MusicBrainz provider, etc. can be registered without touching
 * the metadata-manager core.
 */
@SingleIn(ServerScope::class)
@Inject
class ProviderChain(
    providerSet: Set<MetadataProvider>,
) {
    val mergePolicy: MergePolicy = MergePolicy.LocalOverridesRemote
    private val providers: List<MetadataProvider> = providerSet.toList()

    val ids: List<ProviderId> get() = providers.map { it.id }

    fun walk(
        mediaKind: MediaKind,
        providerId: ProviderId? = null,
    ): List<MetadataProvider> {
        val matching = providers.filter { it.mediaKinds.contains(mediaKind) }
        return when (providerId) {
            null -> matching
            else -> matching.filter { it.id == providerId }
        }
    }

    fun resolve(remoteId: RemoteId): MetadataProvider? = providers.firstOrNull { it.id.value == remoteId.provider }

    /** Lookup a provider by its [ProviderId.value]. */
    fun byId(providerIdValue: String): MetadataProvider? = providers.firstOrNull { it.id.value == providerIdValue }

    /** First provider in declared order, or null when the chain is empty. */
    fun firstOrNull(): MetadataProvider? = providers.firstOrNull()
}
