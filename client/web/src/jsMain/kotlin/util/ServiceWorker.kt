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
package anystream.util

import kotlinx.browser.window
import kotlin.js.Promise

/** It keeps the files of the build and has a page for when the server is away, see `resources/public/service-worker.js`. */
internal fun registerServiceWorker() {
    // Browsers only have it with https and on localhost.
    val workers = window.navigator.asDynamic().serviceWorker ?: return
    workers.register("/service-worker.js").unsafeCast<Promise<Unit>>().catch {
        println("[app] no service worker: ${it.message}")
    }
}
