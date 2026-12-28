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
package anystream.acquisition.importing

import anystream.acquisition.decision.toText
import anystream.acquisition.release.ReleaseName
import anystream.json
import anystream.models.MediaLinkReleaseRow
import anystream.models.WantedVersionId
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What is stored with a file in the recycle bin: the whole record of its import, or only what the name said. */
internal fun findRecycledRelease(text: String?): ReleaseName? {
    if (text == null) return null
    val release = readObject(text)?.get("release") as? JsonPrimitive ?: return decodeRelease(text)
    return if (release.isString) decodeRelease(release.content) else null
}

/** Null when it isn't a record, or has no name. */
internal fun findRecycledTitle(text: String?): String? {
    val title = text?.let(::readObject)?.get(MediaLinkReleaseRow::releaseTitle.name) as? JsonPrimitive
    return title?.takeIf { it.isString }?.content
}

/** The wanted version that the file belonged to. It doesn't have to exist anymore. */
internal fun findRecycledVersion(text: String?): WantedVersionId? {
    val id = text?.let(::readObject)?.get(MediaLinkReleaseRow::versionId.name) as? JsonPrimitive
    return id?.takeIf { it.isString }?.let { WantedVersionId(it.content) }
}

/** Like it's shown to users, for example `WEB-DL 1080p`. */
internal fun findQuality(recycledRelease: String?): String? = findRecycledRelease(recycledRelease)?.quality?.toText()

private fun readObject(text: String): JsonObject? =
    try {
        json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }
