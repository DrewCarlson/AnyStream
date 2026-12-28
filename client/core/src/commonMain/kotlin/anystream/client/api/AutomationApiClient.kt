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

import anystream.models.api.AutomationInfo
import anystream.models.api.AutomationPreview
import anystream.models.api.PauseAutomationBody
import anystream.models.api.UpdateAutomationBody
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import kotlin.time.Instant

private const val AUTOMATION = "/api/automation"

/** What the server downloads by itself. Failures are the same as those of [AcquisitionsApiClient]. */
class AutomationApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun get(): AutomationInfo =
        core.http
            .get(AUTOMATION)
            .checkAcquisition()
            .body()

    /** Starts nothing new, what is loading goes on. @param resumeAt null until somebody resumes it. */
    suspend fun pause(resumeAt: Instant? = null): AutomationInfo =
        core.http
            .post("$AUTOMATION/pause") { jsonBody(PauseAutomationBody(resumeAt)) }
            .checkAcquisition()
            .body()

    /** Also goes on after too many failures. */
    suspend fun resume(): AutomationInfo =
        core.http
            .post("$AUTOMATION/resume")
            .checkAcquisition()
            .body()

    /** What turning it on would mean. This and [update] are only for users who configure the server. */
    suspend fun preview(): AutomationPreview =
        core.http
            .get("$AUTOMATION/preview")
            .checkAcquisition()
            .body()

    suspend fun update(body: UpdateAutomationBody): AutomationInfo =
        core.http
            .put(AUTOMATION) { jsonBody(body) }
            .checkAcquisition()
            .body()
}
