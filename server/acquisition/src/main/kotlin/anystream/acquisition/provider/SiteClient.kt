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
package anystream.acquisition.provider

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.content.OutgoingContent
import io.ktor.http.fromHttpToGmtDate
import io.ktor.http.parseUrlEncodedParameters
import io.ktor.http.takeFrom
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val ASCII = 0..127
private val REDIRECTS = setOf(301, 302, 303, 307, 308)

/**
 * What all sites are asked with. It never follows a redirect: the search library asks again itself, only for the same address and with
 * the session of the account, so each of them is counted here as well.
 *
 * @param reportTime is told the host of each site that answers, and what time it is there.
 */
internal fun createSiteClient(
    engine: HttpClientEngine,
    reportTime: (String, Instant) -> Unit = { _, _ -> },
): HttpClient {
    val client = HttpClient(engine) {
        followRedirects = false
        expectSuccess = false
        install(SafePages)
    }
    client.plugin(HttpSend).intercept { request ->
        countSiteRequest()
        val visit = currentCoroutineContext()[SiteVisit]
        if (visit != null && request.canHave(visit.password)) visit.hasSentPassword = true
        val call = execute(request)
        visit?.isSentAway = call.response.leavesOrigin()
        call.response.findTime()?.let { reportTime(request.url.host, it) }
        call
    }
    return client
}

/** What happens on the way to the answer of a single question, which the search library doesn't tell. */
internal class SiteVisit(
    val password: String?,
) : AbstractCoroutineContextElement(SiteVisit) {
    /** Since the last answer that has shown that the account works. */
    @Volatile
    var hasSentPassword = false

    /** Whether the last answer was a redirect to another address. */
    @Volatile
    var isSentAway = false

    companion object Key : CoroutineContext.Key<SiteVisit>
}

/** True as well when nobody can tell. */
private fun HttpRequestBuilder.canHave(password: String?): Boolean {
    if (password.isNullOrEmpty()) return false
    if (HttpHeaders.Authorization in headers) return true
    val content = body
    val fields = when {
        method != HttpMethod.Post -> url.parameters.build()
        content is FormDataContent -> content.formData
        content is OutgoingContent.ByteArrayContent && content.isForm() -> content.readForm(password) ?: return true
        else -> return content !is OutgoingContent.NoContent
    }
    return fields.entries().any { password in it.value }
}

private fun OutgoingContent.isForm(): Boolean = contentType?.match(ContentType.Application.FormUrlEncoded) == true

/** Null when the [password] can't be found in it. Such forms are in the encoding of the site, but all of them have ASCII in common. */
private fun OutgoingContent.ByteArrayContent.readForm(password: String): Parameters? =
    if (password.any { it.code !in ASCII }) {
        null
    } else {
        runCatching { bytes().decodeToString().parseUrlEncodedParameters(Charsets.ISO_8859_1) }.getOrNull()
    }

private fun HttpResponse.leavesOrigin(): Boolean {
    val location = headers[HttpHeaders.Location]?.takeIf { status.value in REDIRECTS } ?: return false
    val from = request.url
    val target = runCatching { URLBuilder(from).takeFrom(location).build() }.getOrNull() ?: return false
    return target.protocol != from.protocol || !target.host.equals(from.host, ignoreCase = true) || target.port != from.port
}

/** The clock of the site, null when it doesn't say it. An answer from a cache has the time at which it was new. */
private fun HttpResponse.findTime(): Instant? {
    val date = headers[HttpHeaders.Date] ?: return null
    val time = runCatching { Instant.fromEpochMilliseconds(date.fromHttpToGmtDate().timestamp) }.getOrNull() ?: return null
    return time + (headers[HttpHeaders.Age]?.toIntOrNull() ?: 0).seconds
}
