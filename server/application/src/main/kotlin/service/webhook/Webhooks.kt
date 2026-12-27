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
package anystream.service.webhook

import anystream.db.WebhookDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.Webhook
import anystream.models.api.CreateWebhookResponse
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookEvent
import anystream.models.api.WebhookInfo
import anystream.models.api.WebhookResult
import anystream.util.ObjectId
import anystream.util.secureRandom
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.net.UnknownHostException
import java.nio.channels.UnresolvedAddressException
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

internal const val TIMESTAMP_HEADER = "AnyStream-Timestamp"
internal const val SIGNATURE_HEADER = "AnyStream-Signature"

/** A webhook is turned off after so many events in a row that didn't arrive. */
internal const val WEBHOOK_FAILURE_LIMIT = 10
private const val SECRET_BYTES = 32
private const val PROBLEM_LENGTH_MAX = 300
private const val HMAC = "HmacSHA256"
private const val ADDRESS_NOT_FOUND = "Couldn't find the address."
private val TIMEOUT = 10.seconds
private val NO_ANSWER = "No response within ${TIMEOUT.inWholeSeconds} seconds."

/** Before each attempt. */
private val WAITS = listOf(ZERO, 5.seconds, 30.seconds)

private val messageJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

/** Addresses that are told when something happens. */
@SingleIn(ServerScope::class)
class Webhooks internal constructor(
    private val webhookDao: WebhookDao,
    http: HttpClient,
    private val scope: CoroutineScope,
    private val waits: List<Duration>,
) {
    @Inject
    constructor(webhookDao: WebhookDao, http: HttpClient, scope: CoroutineScope) : this(webhookDao, http, scope, WAITS)

    private val logger = LoggerFactory.getLogger(this::class.java)

    private val http = http.config {
        // Only the address that an administrator entered may get the message.
        followRedirects = false
        install(HttpTimeout) {
            requestTimeoutMillis = TIMEOUT.inWholeMilliseconds
            connectTimeoutMillis = TIMEOUT.inWholeMilliseconds
            socketTimeoutMillis = TIMEOUT.inWholeMilliseconds
        }
    }

    /** By id. The messages of a webhook arrive one after the other, and never wait for other webhooks. */
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun findAll(): List<WebhookInfo> = webhookDao.findAll().map { it.toInfo() }

    suspend fun create(body: WebhookBody): CreateWebhookResponse {
        val webhook = Webhook(
            id = ObjectId.next(),
            name = body.name,
            url = body.url,
            secret = secureRandom.nextBytes(SECRET_BYTES).toHexString(),
            events = encodeEvents(requireNotNull(body.events)),
            isEnabled = body.isEnabled,
            createdAt = Clock.System.now(),
            failures = 0,
        )
        webhookDao.insert(webhook)
        return CreateWebhookResponse(webhook.secret, webhook.toInfo())
    }

    /** Leaves its events as they are when there are none in the [body]. Returns false when it doesn't exist. */
    suspend fun update(
        id: String,
        body: WebhookBody,
    ): Boolean = webhookDao.update(id, body.name, body.url, body.events?.let(::encodeEvents), body.isEnabled)

    /** Returns false when it doesn't exist. */
    suspend fun delete(id: String): Boolean = webhookDao.delete(id).also { locks.remove(id) }

    /** Sends a message at once and only once, also when the webhook is turned off. Null when it doesn't exist. */
    suspend fun test(id: String): WebhookResult? {
        val webhook = webhookDao.find(id) ?: return null
        val problem = post(webhook, WebhookMessage("test").encode())
        val result = WebhookResult(Clock.System.now(), event = null, problem = problem)
        webhookDao.updateResult(id, null, result.sentAt, problem)
        return result
    }

    internal suspend fun isWanted(event: WebhookEvent): Boolean = webhookDao.findAll().any { it.wants(event) }

    /** Doesn't wait until the message arrives. [createMessage] is only called when a webhook wants the event. */
    internal suspend fun send(
        event: WebhookEvent,
        createMessage: suspend () -> WebhookMessage?,
    ) {
        val receivers = webhookDao.findAll().filter { it.wants(event) }
        if (receivers.isEmpty()) return
        val body = createMessage()?.encode() ?: return
        receivers.forEach { webhook ->
            // Waits for the lock before the next message can, which keeps the order.
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    locks.computeIfAbsent(webhook.id) { Mutex() }.withLock { deliver(webhook.id, event, body) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.warn("Failed to send an event to the webhook '{}'", webhook.name, e)
                }
            }
        }
    }

    private suspend fun deliver(
        id: String,
        event: WebhookEvent,
        body: ByteArray,
    ) {
        for (wait in waits) {
            delay(wait)
            // It can be changed, turned off or deleted at any time.
            val webhook = webhookDao.find(id)?.takeIf { it.wants(event) } ?: return
            val problem = post(webhook, body)
            webhookDao.updateResult(id, event.name, Clock.System.now(), problem)
            if (problem == null) {
                if (webhook.failures != 0) webhookDao.resetFailures(id)
                return
            }
        }
        webhookDao.addFailure(id, WEBHOOK_FAILURE_LIMIT)
        webhookDao.find(id)?.takeIf { it.hasGivenUp }?.let {
            logger.warn("The webhook '{}' was turned off, because {} events in a row didn't arrive", it.name, WEBHOOK_FAILURE_LIMIT)
        }
    }

    /** Returns why it didn't arrive. What the receiver answers isn't read, it could be from any page in the local network. */
    private suspend fun post(
        webhook: Webhook,
        body: ByteArray,
    ): String? {
        val time = Clock.System
            .now()
            .epochSeconds
            .toString()
        return try {
            val status = http
                .preparePost(webhook.url) {
                    header(HttpHeaders.UserAgent, "AnyStream")
                    header(TIMESTAMP_HEADER, time)
                    header(SIGNATURE_HEADER, "sha256=${sign(webhook.secret, time, body)}")
                    setBody(ByteArrayContent(body, ContentType.Application.Json))
                }.execute { it.status }
            when {
                status.isSuccess() -> null
                status.value in 300..399 -> "The address redirects (${status.value}). Enter the final address instead."
                else -> "The receiver returned an error (${status.value})."
            }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            NO_ANSWER
        } catch (_: UnresolvedAddressException) {
            ADDRESS_NOT_FOUND
        } catch (_: UnknownHostException) {
            ADDRESS_NOT_FOUND
        } catch (e: Exception) {
            // Those of timeouts repeat the address.
            if ("timeout" in e::class.simpleName.orEmpty().lowercase()) {
                NO_ANSWER
            } else {
                "The connection failed: ${e.message ?: e::class.simpleName}".take(PROBLEM_LENGTH_MAX)
            }
        }
    }

    private fun WebhookMessage.encode(): ByteArray = messageJson.encodeToString(this).encodeToByteArray()

    private fun Webhook.toInfo() =
        WebhookInfo(
            id = id,
            name = name,
            url = url,
            events = decodeEvents(),
            isEnabled = isEnabled,
            hasGivenUp = hasGivenUp,
            lastResult = lastSentAt?.let { sentAt ->
                WebhookResult(sentAt, WebhookEvent.entries.firstOrNull { it.name == lastEvent }, lastProblem)
            },
        )
}

/** Of what a receiver gets as [TIMESTAMP_HEADER], a dot and the body. */
internal fun sign(
    secret: String,
    time: String,
    body: ByteArray,
): String {
    val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(secret.encodeToByteArray(), HMAC)) }
    mac.update("$time.".encodeToByteArray())
    return mac.doFinal(body).toHexString()
}

private val Webhook.hasGivenUp: Boolean get() = !isEnabled && (failures ?: 0) >= WEBHOOK_FAILURE_LIMIT

private fun Webhook.wants(event: WebhookEvent): Boolean = isEnabled && event in decodeEvents()

private fun encodeEvents(events: Set<WebhookEvent>): String = json.encodeToString(events.map { it.name })

private fun Webhook.decodeEvents(): Set<WebhookEvent> {
    val names = json.decodeFromString<Set<String>>(events)
    return WebhookEvent.entries.filterTo(mutableSetOf()) { it.name in names }
}
