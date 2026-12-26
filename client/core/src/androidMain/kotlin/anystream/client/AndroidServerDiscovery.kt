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
package anystream.client

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import anystream.models.ServerAnnouncement
import anystream.util.ignoreFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

internal class AndroidServerDiscovery(
    private val context: Context,
) : ServerDiscovery {
    override fun servers(): Flow<List<DiscoveredServer>> =
        callbackFlow {
            val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            // Services with whether they were found or lost, in this order.
            val changes = Channel<Pair<NsdServiceInfo, Boolean>>(Channel.UNLIMITED)
            val listener = object : NsdManager.DiscoveryListener {
                override fun onServiceFound(service: NsdServiceInfo) {
                    changes.trySend(service to true)
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    changes.trySend(service to false)
                }

                override fun onDiscoveryStarted(serviceType: String) = Unit

                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onStartDiscoveryFailed(
                    serviceType: String,
                    errorCode: Int,
                ) {
                    println("[discovery] can't search: $errorCode")
                }

                override fun onStopDiscoveryFailed(
                    serviceType: String,
                    errorCode: Int,
                ) = Unit
            }
            launch {
                val found = mutableMapOf<String, FoundServer>()
                // Older versions can only resolve one at a time.
                for ((service, isFound) in changes) {
                    val name = service.serviceName
                    val server = if (isFound) manager?.resolve(service)?.toFoundServer(name) else null
                    if (server == null) found -= name else found[name] = server
                    send(found.values.toServers())
                }
            }
            // Some devices ignore multicast packets without it to save power.
            val lock = allowMulticast()
            try {
                manager?.discoverServices(ServerAnnouncement.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (e: RuntimeException) {
                println("[discovery] can't search: $e")
            }
            awaitClose {
                // Throws when it couldn't start.
                ignoreFailure { manager?.stopServiceDiscovery(listener) }
                ignoreFailure { lock?.release() }
            }
        }.flowOn(Dispatchers.IO)

    private fun allowMulticast(): WifiManager.MulticastLock? =
        try {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifi?.createMulticastLock("anystream-discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: RuntimeException) {
            println("[discovery] multicast isn't allowed: $e")
            null
        }
}

/** Fails while another one runs, which can't be stopped before Android 14 and may be left from the previous search. */
private suspend fun NsdManager.resolve(service: NsdServiceInfo): NsdServiceInfo? {
    repeat(3) { attempt ->
        if (attempt > 0) delay(1.seconds)
        val resolved = withTimeoutOrNull(5.seconds) {
            suspendCancellableCoroutine<NsdServiceInfo?> { continuation ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) = continuation.resume(serviceInfo)

                    override fun onResolveFailed(
                        serviceInfo: NsdServiceInfo,
                        errorCode: Int,
                    ) = continuation.resume(null)
                }
                try {
                    @Suppress("DEPRECATION")
                    resolveService(service, listener)
                } catch (_: RuntimeException) {
                    continuation.resume(null)
                }
            }
        }
        if (resolved != null) return resolved
    }
    return null
}

private fun NsdServiceInfo.toFoundServer(name: String): FoundServer? {
    val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        hostAddresses
    } else {
        @Suppress("DEPRECATION")
        listOfNotNull(host)
    }
    val text = attributes.entries.associate { (key, value: ByteArray?) -> key.lowercase() to value?.decodeToString().orEmpty() }
    return readAnnouncement(name, port, addresses.mapNotNull { it.hostAddress }, text)
}
