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
package anystream.service.stats

import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.request.contentLength
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.CountedByteReadChannel
import io.ktor.utils.io.counted

class TrafficMeterConfig {
    var meter: ServerTrafficMeter? = null
}

/**
 * Ktor plugin that feeds [ServerTrafficMeter] with request and response byte counts
 * drawn from `Content-Length`. Files and other readable bodies are counted while they
 * are sent, since players often request a whole file and only read a part of it.
 * Chunked/streamed bodies with no declared length are skipped, they'll undercount
 * but won't misreport.
 */
val TrafficMeter = createApplicationPlugin("TrafficMeter", ::TrafficMeterConfig) {
    val meter = requireNotNull(pluginConfig.meter) {
        "TrafficMeter plugin requires a ServerTrafficMeter instance"
    }

    onCall { call ->
        call.request.contentLength()?.let(meter::addReceived)
    }

    on(ResponseBodyReadyForSend) { _, content ->
        when (content) {
            is OutgoingContent.ReadChannelContent -> transformBodyTo(MeteredContent(content, meter))

            // Includes the answer to HEAD, which has the length of the body it leaves out.
            is OutgoingContent.NoContent -> Unit

            else -> content.contentLength?.let(meter::addSent)
        }
    }
}

private class MeteredContent(
    private val content: OutgoingContent.ReadChannelContent,
    private val meter: ServerTrafficMeter,
) : OutgoingContent.ReadChannelContent() {
    override val contentType get() = content.contentType
    override val contentLength get() = content.contentLength
    override val status get() = content.status
    override val headers get() = content.headers

    // Other plugins read the versions and caching options from the properties.
    override fun <T : Any> getProperty(key: AttributeKey<T>): T? = content.getProperty(key)

    override fun <T : Any> setProperty(
        key: AttributeKey<T>,
        value: T?,
    ) = content.setProperty(key, value)

    override fun readFrom(): ByteReadChannel = MeteredChannel(content.readFrom().counted(), meter)
}

private class MeteredChannel(
    private val channel: CountedByteReadChannel,
    private val meter: ServerTrafficMeter,
) : ByteReadChannel by channel {
    private var reported = 0L

    /** Called for every part of the body, and once more at its end. */
    override suspend fun awaitContent(min: Int): Boolean {
        report()
        return channel.awaitContent(min)
    }

    override fun cancel(cause: Throwable?) {
        report()
        channel.cancel(cause)
    }

    private fun report() {
        val total = channel.totalBytesRead
        meter.addSent(total - reported)
        reported = total
    }
}
