/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.routes

import anystream.config.AnyStreamConfig
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.content.CachingOptions
import io.ktor.http.content.LastModifiedVersion
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.versions
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.plugins.cachingheaders.CachingHeaders
import io.ktor.server.request.path
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.routing.*
import io.ktor.util.AttributeKey
import kotlin.io.path.exists

/** Where the build puts the web client into the jar. */
private const val WEB_CLIENT_RESOURCES = "anystream-client-web"

/** The build puts files here whose names change with their content. */
private const val HASHED_FILES = "/assets/"

/** What tells browsers that there is a new version. */
private val UPDATE_FILES = setOf("/service-worker.js", "/manifest.json")

/** These keep their names when they change, which is rare. */
private const val IMAGES = "/images/"

private val WEB_CLIENT_FILE = AttributeKey<Unit>("WebClientFile")

fun Application.installWebClientRoutes(config: AnyStreamConfig) {
    if (!config.web.enable) {
        log.debug("Web client disabled, this instance will serve the API only.")
        return
    }
    install(CachingHeaders) {
        options { call, content ->
            when {
                // Without this, browsers can keep using the page of an older version, which is also sent for missing files.
                content.contentType?.withoutParameters() == ContentType.Text.Html -> CachingOptions(CacheControl.NoCache(null))

                call.request.path().startsWith(HASHED_FILES) -> CachingOptions(CacheControl.MaxAge(365 * 24 * 60 * 60))

                call.request.path() in UPDATE_FILES -> CachingOptions(CacheControl.NoCache(null))

                call.request.path().startsWith(IMAGES) -> CachingOptions(CacheControl.MaxAge(24 * 60 * 60))

                else -> null
            }
        }
    }
    // The files in the jar all have the same date, so browsers would keep the page of an older version.
    sendPipeline.intercept(ApplicationSendPipeline.Before) { content ->
        if (content is OutgoingContent && WEB_CLIENT_FILE in call.attributes) {
            content.versions = content.versions.filterNot { it is LastModifiedVersion }
        }
    }
    val webPath = config.web.path?.takeIf { it.exists() }
    if (webPath != null) {
        log.debug("This instance will serve the web client from '{}'.", webPath)
        routing {
            staticFiles("/", webPath.toFile()) { serveApp() }
        }
    } else if (javaClass.classLoader.getResource("$WEB_CLIENT_RESOURCES/index.html") != null) {
        log.debug("This instance will serve the web client from jar resources.")
        routing {
            staticResources("/", WEB_CLIENT_RESOURCES) { serveApp() }
        }
    } else {
        log.error("Failed to find web client, this instance will serve the API only.")
    }
}

/** The app page answers for all paths that aren't files. The build adds the compressed files, see vite.config.mjs. */
private fun StaticContentConfig<*>.serveApp() {
    default("index.html")
    etag(ETagProvider.StrongSha256)
    modify { _, call -> call.attributes.put(WEB_CLIENT_FILE, Unit) }
    preCompressed(CompressedFileType.BROTLI, CompressedFileType.GZIP)
}
