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
package anystream.metadata

import anystream.di.ServerScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import wire.client.WireApiClient

internal const val WIRE_URL = "https://wire.anystream.dev"

/** Wire waits up to 30 seconds for others before it answers that something isn't ready. */
private const val WIRE_TIMEOUT_MILLIS = 45_000L

@ContributesTo(ServerScope::class)
@BindingContainer
object MetadataBindings {
    @Provides
    fun provideWireApiClient(http: HttpClient): WireApiClient {
        return WireApiClient(
            http.config {
                // Titles that don't exist are answered with an error.
                expectSuccess = true

                install(HttpTimeout) { socketTimeoutMillis = WIRE_TIMEOUT_MILLIS }
                defaultRequest {
                    url(WIRE_URL)
                }
            },
        )
    }
}
