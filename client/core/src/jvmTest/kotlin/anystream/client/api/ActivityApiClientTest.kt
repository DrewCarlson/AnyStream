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
class ActivityApiClientTest : FunSpec({
    test("activity ws scaffolding pending; see file header") {
        // Placeholder. See KDoc above.
    }
})
