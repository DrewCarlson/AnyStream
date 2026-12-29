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
package anystream.service.acquisition

import anystream.acquisition.download.PathMapper
import anystream.models.api.DOWNLOAD_CLIENT_LIMIT_MIN
import anystream.models.api.DOWNLOAD_CLIENT_NAME_LENGTH_MAX
import anystream.models.api.DownloadClientSettings
import anystream.models.api.PathMapping
import io.ktor.http.Url

private const val MAX_TEXT_LENGTH = 1024
private val WEB_ADDRESS = Regex("https?://[^/?#\\s]\\S*", RegexOption.IGNORE_CASE)

/** Clients use these for lists and folders of categories. */
private val NOT_IN_CATEGORIES = setOf('/', '\\', ',')

/** Why these settings can't be saved, null when they can. */
internal fun DownloadClientSettings.findProblem(): String? {
    val address = url.trim()
    val texts = listOfNotNull(address, username, category, folder) + pathMappings.flatMap { listOf(it.client, it.server) }
    val limits = listOf(metadataLimit, startLimit, stalledLimit)
    return when {
        type == null -> {
            "The type of the client isn't known"
        }

        name.trim().length !in 1..DOWNLOAD_CLIENT_NAME_LENGTH_MAX -> {
            "The name is missing or too long"
        }

        texts.any { it.length > MAX_TEXT_LENGTH || it.any(Char::isISOControl) } -> {
            "One of the values is too long or has characters that aren't allowed"
        }

        !WEB_ADDRESS.matches(address) || runCatching { Url(address) }.isFailure -> {
            "The address must start with http:// or https://"
        }

        // It would be shown with the address.
        Url(address).user != null -> {
            "Enter the user name and password in their own fields, not in the address"
        }

        category.isBlank() || category.any(NOT_IN_CATEGORIES::contains) -> {
            "The category is missing, or has a slash or a comma"
        }

        !pathMappings.all { PathMapper.isValid(PathMapping(it.client.trim(), it.server.trim())) } -> {
            "Path mappings need the complete paths of both folders"
        }

        ratioGoal?.let { it.isFinite() && it >= 0 } == false || (seedMinutesGoal ?: 0) < 0 -> {
            "The goals must be positive"
        }

        limits.any { it < DOWNLOAD_CLIENT_LIMIT_MIN } -> {
            "Wait at least ${DOWNLOAD_CLIENT_LIMIT_MIN.inWholeSeconds} seconds before a download is given up"
        }

        else -> {
            null
        }
    }
}
