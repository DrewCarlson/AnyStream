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

// Keeps the files of one build, and shows a page of its own when the server can't be reached. Everything else, like the app
// page, answers of the API, streams and logins, always comes from the server and is never stored.

// The build fills these in, see vite.config.mjs. The development server doesn't and has no use for a service worker.
const VERSION = ''
const FILES = []

const CACHE_PREFIX = 'anystream-'
const CACHE = CACHE_PREFIX + VERSION
const OFFLINE_PAGE = '/offline.html'
const OFFLINE_FILES = [OFFLINE_PAGE, '/images/as-emblem.svg']

/** What a proxy answers when the server behind it is gone. */
const UNREACHABLE = [502, 503, 504]

const files = new Set(FILES)

self.addEventListener('install', (event) => {
    // It takes over when no page of the version before is open anymore, those can still need their files.
    event.waitUntil(
        caches.open(CACHE).then((cache) => cache.addAll(OFFLINE_FILES.map((path) => new Request(path, { cache: 'reload' })))),
    )
})

self.addEventListener('activate', (event) => {
    const removeOldVersions = async () => {
        const names = await caches.keys()
        await Promise.all(names.filter((name) => name.startsWith(CACHE_PREFIX) && name !== CACHE).map((name) => caches.delete(name)))
        await self.clients.claim()
    }
    event.waitUntil(removeOldVersions())
})

self.addEventListener('fetch', (event) => {
    const { request } = event
    const url = new URL(request.url)
    if (!VERSION || request.method !== 'GET' || url.origin !== self.location.origin || url.pathname.startsWith('/api/')) return
    if (files.has(url.pathname)) {
        event.respondWith(fromCache(event, url.pathname))
    } else if (request.mode === 'navigate') {
        event.respondWith(openPage(request))
    } else if (OFFLINE_FILES.includes(url.pathname)) {
        event.respondWith(fetch(request).catch(() => stored(url.pathname)))
    }
})

async function stored(path) {
    const cache = await caches.open(CACHE)
    return (await cache.match(path)) ?? Response.error()
}

async function fromCache(event, path) {
    const cache = await caches.open(CACHE)
    const known = await cache.match(path)
    if (known) return known
    const response = await fetch(event.request)
    // The server answers with the app page when a file is missing.
    const isFile = response.status === 200 && !response.headers.get('Content-Type')?.startsWith('text/html')
    // It also works without the space for it.
    if (isFile) event.waitUntil(cache.put(path, response.clone()).catch(() => {}))
    return response
}

async function openPage(request) {
    try {
        const response = await fetch(request)
        return UNREACHABLE.includes(response.status) ? await stored(OFFLINE_PAGE) : response
    } catch {
        return stored(OFFLINE_PAGE)
    }
}
