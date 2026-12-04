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
@file:OptIn(ExperimentalForeignApi::class)

package anystream.client

import anystream.models.ServerAnnouncement
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import platform.Foundation.NSData
import platform.Foundation.NSNetService
import platform.Foundation.NSNetServiceBrowser
import platform.Foundation.NSNetServiceBrowserDelegateProtocol
import platform.Foundation.NSNetServiceDelegateProtocol
import platform.darwin.NSObject

/** Network.framework only connects to what it finds. This also tells the addresses, which are saved and shown. */
internal object IosServerDiscovery : ServerDiscovery {
    override fun servers(): Flow<List<DiscoveredServer>> =
        callbackFlow {
            val search = ServiceSearch { trySend(it) }
            search.start()
            awaitClose { search.stop() }
        }.conflate()
            .flowOn(Dispatchers.Main) // Its run loop calls the delegate.
}

/** Nothing is found, without an error for the user, when access to the local network was denied. */
private class ServiceSearch(
    private val onChange: (List<DiscoveredServer>) -> Unit,
) : NSObject(),
    NSNetServiceBrowserDelegateProtocol,
    NSNetServiceDelegateProtocol {
    private val browser = NSNetServiceBrowser()

    /** By name. They have to be kept while their addresses are looked up. */
    private val services = mutableMapOf<String, NSNetService>()
    private val found = mutableMapOf<String, FoundServer>()

    fun start() {
        browser.delegate = this
        browser.searchForServicesOfType("${ServerAnnouncement.SERVICE_TYPE}.", inDomain = "local.")
    }

    fun stop() {
        browser.delegate = null
        browser.stop()
        services.values.forEach(::forget)
        services.clear()
    }

    @ObjCSignatureOverride
    override fun netServiceBrowser(
        browser: NSNetServiceBrowser,
        didFindService: NSNetService,
        moreComing: Boolean,
    ) {
        services.put(didFindService.name, didFindService)?.let(::forget)
        didFindService.delegate = this
        didFindService.resolveWithTimeout(10.0)
    }

    @ObjCSignatureOverride
    override fun netServiceBrowser(
        browser: NSNetServiceBrowser,
        didRemoveService: NSNetService,
        moreComing: Boolean,
    ) {
        services.remove(didRemoveService.name)?.let(::forget)
        if (found.remove(didRemoveService.name) != null) onChange(found.values.toServers())
    }

    override fun netServiceDidResolveAddress(sender: NSNetService) {
        val hosts = sender.addresses
            .orEmpty()
            .filterIsInstance<NSData>()
            .mapNotNull { readSocketAddress(it.toByteArray()) }
        val text = sender.TXTRecordData()?.let { readTextRecord(it.toByteArray()) }.orEmpty()
        val server = readAnnouncement(sender.name, sender.port.toInt(), hosts, text)
        if (server == null) found.remove(sender.name) else found[sender.name] = server
        onChange(found.values.toServers())
    }

    private fun forget(service: NSNetService) {
        service.delegate = null
        service.stop()
    }
}

private fun NSData.toByteArray(): ByteArray = bytes?.readBytes(length.toInt()) ?: ByteArray(0)
