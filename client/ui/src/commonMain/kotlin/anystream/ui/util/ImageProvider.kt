/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.util

import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.models.MetadataId
import anystream.models.TagId
import coil3.getExtra
import coil3.intercept.Interceptor
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ErrorResult
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

val LocalImageProvider = staticCompositionLocalOf<ImageProvider> { StaticImageProvider }

interface ImageProvider {
    @Stable
    fun url(
        imageType: String,
        metadataId: MetadataId,
        width: Int = 0,
    ): String

    @Stable
    fun url(
        imageType: String,
        tagId: TagId,
        width: Int = 0,
    ): String
}

private object StaticImageProvider : ImageProvider {
    override fun url(
        imageType: String,
        metadataId: MetadataId,
        width: Int,
    ): String {
        return when (imageType) {
            "poster" -> "https://image.tmdb.org/t/p/w300/xgAZRY9swQYRkj3waCZeBDBCkuj.jpg"
            "backdrop" -> "https://image.tmdb.org/t/p/w1280/pnIhvvYZytNDoDqwmxItWeSaDbp.jpg"
            else -> "https://image.tmdb.org/t/p/w300/xgAZRY9swQYRkj3waCZeBDBCkuj.jpg"
        }
    }

    override fun url(
        imageType: String,
        tagId: TagId,
        width: Int,
    ): String {
        return when (imageType) {
            "poster" -> "https://image.tmdb.org/t/p/w300/xgAZRY9swQYRkj3waCZeBDBCkuj.jpg"
            "backdrop" -> "https://image.tmdb.org/t/p/w1280/pnIhvvYZytNDoDqwmxItWeSaDbp.jpg"
            else -> "https://image.tmdb.org/t/p/w300/xgAZRY9swQYRkj3waCZeBDBCkuj.jpg"
        }
    }
}

fun AnyStreamClient.asImageProvider(): ImageProvider {
    return object : ImageProvider {
        override fun url(
            imageType: String,
            metadataId: MetadataId,
            width: Int,
        ): String {
            return images.buildImageUrl(imageType, metadataId, width)
        }

        override fun url(
            imageType: String,
            tagId: TagId,
            width: Int,
        ): String {
            return images.buildImageUrl(imageType, tagId, width)
        }
    }
}

private val IMAGE_PATH = "/api/image/([^/]+)/(\\w+)\\.jpg".toRegex()

/** How long to wait for the server, or for what was shown before, until the picture of a download is used. */
private val STORED_PICTURE_DELAY = 1.seconds

/**
 * Loads images as the current user, and those of downloads also without the server.
 *
 * @param findStored the address of the picture of a download, null when there is none.
 * @param onSlow gets the address of a picture that the server didn't send in time.
 */
fun AnyStreamClient.asImageInterceptor(
    findStored: (url: String) -> String?,
    onSlow: (url: String) -> Unit,
) = Interceptor { chain ->
    val url = chain.request.data.toString()
    val headers = NetworkHeaders.Builder()
    images.headersFor(url).forEach { (name, value) -> headers[name] = value }
    val request = chain.request
        .newBuilder()
        .httpHeaders(headers.build())
        .build()
    val storedUrl = if (request.getExtra(IsCheck)) null else findStored(url)
    if (storedUrl == null) return@Interceptor chain.withRequest(request).proceed()
    val result = withTimeoutOrNull(STORED_PICTURE_DELAY) { chain.withRequest(request).proceed() }
    if (result != null && result !is ErrorResult) return@Interceptor result
    if (result == null) onSlow(url)
    val stored = chain.request
        .newBuilder()
        .data(storedUrl)
        .build()
    chain.withRequest(stored).proceed()
}

internal fun Downloads.findStoredPicture(url: String): String? {
    val (id, imageType) = IMAGE_PATH.find(url)?.destructured ?: return null
    return findArtworkUrl(imageType, MetadataId(id))
}
