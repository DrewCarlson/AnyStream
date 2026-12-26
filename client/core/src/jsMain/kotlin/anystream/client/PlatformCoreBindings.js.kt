/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.client

import anystream.JsSessionDataStore
import anystream.client.pairing.NearbyPairing
import anystream.client.pairing.NearbyPairingAnswer
import anystream.client.pairing.NearbyPairingCode
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.js.*
import kotlinx.browser.window
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@BindingContainer
actual object PlatformCoreBindings {
    @Suppress("RedundantNullableReturnType")
    @Named(INITIAL_SERVER_URL)
    @SingleIn(AppScope::class)
    @Provides
    fun provideInitialServerUrl(): String? {
        return window.location.run { "$protocol//$host" }
    }

    @SingleIn(AppScope::class)
    @Provides
    actual fun provideHttpClientEngine(): HttpClientEngine = JsClient().create { }

    @SingleIn(AppScope::class)
    @Provides
    fun provideDataStore(): SessionDataStore = JsSessionDataStore()

    /** Browsers can't search the network, and the web client already knows its server. */
    @SingleIn(AppScope::class)
    @Provides
    fun provideServerDiscovery(): ServerDiscovery = ServerDiscovery { emptyFlow() }

    /** Browsers can't be reached by other devices. */
    @SingleIn(AppScope::class)
    @Provides
    fun provideNearbyPairing(): NearbyPairing =
        object : NearbyPairing {
            override fun codes(onServer: suspend (serverUrl: String) -> NearbyPairingAnswer): Flow<String?> = emptyFlow()

            override suspend fun send(
                code: NearbyPairingCode,
                serverUrl: String,
            ): NearbyPairingAnswer? = null
        }
}
