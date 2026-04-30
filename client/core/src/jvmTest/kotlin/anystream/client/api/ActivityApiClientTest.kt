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
package anystream.client.api

import io.kotest.core.spec.style.FunSpec

/**
 * The repo currently lacks a multiplatform WSS test harness; MockEngine does
 * not implement the WebSockets engine plugin, and no embedded test server is
 * wired into `client/core/jvmTest`. The reference WS-flow client
 * (`AdminApiClient`) ships without tests for the same reason. Once a Ktor
 * test-host setup lands in this module, this spec should assert that
 * collecting [ActivityApiClient.events] opens `/api/ws/admin/activity`.
 */
class ActivityApiClientTest :
    FunSpec({
        test("activity ws scaffolding pending; see file header") {
            // Placeholder. See KDoc above.
        }
    })
