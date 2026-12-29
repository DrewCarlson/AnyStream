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
package anystream.presentation.manage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.ImagesApiClient
import anystream.models.ImageType
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import anystream.models.api.LOCAL_IMAGE_PREFIX
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.models.languageName
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The pictures that a title can have, to choose from. */
data class ArtworkModel(
    /** Null until they are loaded. */
    val sections: List<ArtworkSection>? = null,
    val isBusy: Boolean = false,
    val message: String? = null,
    /** Null when there is nothing to try again. */
    val onRetry: (() -> Unit)? = null,
    val onDismiss: () -> Unit = {},
)

data class ArtworkSection(
    val type: ImageType,
    val name: String,
    /** The width of the pictures divided by their height. */
    val ratio: Float,
    val options: List<ArtworkOption>,
    /** Null when nobody has chosen one. */
    val onReset: (() -> Unit)? = null,
    /** The first parameter is the size in bytes. */
    val onUpload: (Long, suspend () -> ByteArray) -> Unit = { _, _ -> },
)

data class ArtworkOption(
    val url: String,
    val origin: ImageOrigin,
    /** Its language and size, as far as they are known. */
    val details: List<String>,
    /** Has to be shown with it. */
    val credit: String?,
    val isShown: Boolean,
    val onChoose: () -> Unit = {},
) {
    /** Most are from a provider, which isn't worth telling. */
    val caption: String
        get() = listOfNotNull(originLabel.takeIf { origin != ImageOrigin.PROVIDER }, *details.toTypedArray()).joinToString(" · ")

    val originLabel: String
        get() = when (origin) {
            ImageOrigin.PROVIDER -> "Provider"
            ImageOrigin.LOCAL -> "Local file"
            ImageOrigin.UPLOAD -> "Uploaded"
        }
}

/** @param onChange after each change, it stays open. */
@Composable
fun produceArtwork(
    client: AnyStreamClient,
    id: MetadataId,
    mediaType: MediaType,
    onChange: () -> Unit,
    onDismiss: () -> Unit,
): ArtworkModel {
    val scope = rememberCoroutineScope()
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var images by remember(id) { mutableStateOf<ImageOptionsResponse?>(null) }
    var isBusy by remember(id) { mutableStateOf(false) }
    var message by remember(id) { mutableStateOf<String?>(null) }

    suspend fun load() {
        message = null
        try {
            images = client.mediaEdit.findImages(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            message = "Couldn't load the artwork. Check your connection and try again."
        }
    }

    fun change(block: suspend () -> Unit) {
        if (isBusy) return
        isBusy = true
        message = null
        scope.launch {
            try {
                block()
                currentOnChange()
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                message = when (e.status) {
                    HttpStatusCode.UnsupportedMediaType -> "This file type isn't supported. Choose a JPEG, PNG or WebP image."
                    HttpStatusCode.PayloadTooLarge -> TOO_LARGE
                    HttpStatusCode.UnprocessableEntity -> "Couldn't read this image. Choose another one."
                    else -> "Couldn't change the artwork. Check your connection and try again."
                }
            }
            isBusy = false
        }
    }

    LaunchedEffect(id) { load() }
    val loaded = images
    return ArtworkModel(
        sections = loaded?.types?.map { type ->
            ArtworkSection(
                type = type,
                name = artworkName(type, mediaType),
                ratio = artworkRatio(type, mediaType),
                options = loaded.options.filter { it.type == type }.map { option ->
                    ArtworkOption(
                        url = client.images.thumbnailUrl(id, option),
                        origin = option.origin,
                        details = option.describe(),
                        credit = option.credit,
                        isShown = option.isShown,
                        onChoose = { if (!option.isShown) change { client.mediaEdit.chooseImage(id, option) } },
                    )
                },
                onReset = { change { client.mediaEdit.resetImage(id, type) } }.takeIf { type in loaded.chosenTypes },
                onUpload = { size, read ->
                    if (size > MAX_IMAGE_BYTES) message = TOO_LARGE else change { client.mediaEdit.uploadImage(id, type, read()) }
                },
            )
        },
        isBusy = isBusy,
        message = message ?: "Some artwork is missing because a provider didn't respond.".takeIf { loaded?.isComplete == false },
        onRetry = {
            scope.launch { load() }
            Unit
        }.takeIf { loaded == null && message != null },
        onDismiss = { currentOnDismiss() },
    )
}

private val WIDE_TYPES = setOf(ImageType.BACKDROP, ImageType.LOGO)

private const val TOO_LARGE = "This file is too large. Choose an image up to 20 MB."

private fun artworkName(
    type: ImageType,
    mediaType: MediaType,
): String =
    when {
        type == ImageType.BACKDROP -> "Background"
        type == ImageType.LOGO -> "Logo"
        mediaType == MediaType.TV_EPISODE -> "Image"
        mediaType == MediaType.MUSIC_ARTIST -> "Photo"
        mediaType in listOf(MediaType.MUSIC_ALBUM, MediaType.BOOK, MediaType.AUDIOBOOK) -> "Cover"
        else -> "Poster"
    }

private fun artworkRatio(
    type: ImageType,
    mediaType: MediaType,
): Float =
    when {
        type in WIDE_TYPES || mediaType == MediaType.TV_EPISODE -> 16f / 9
        mediaType in listOf(MediaType.MUSIC_ALBUM, MediaType.MUSIC_ARTIST, MediaType.AUDIOBOOK) -> 1f
        else -> 2f / 3
    }

private fun ImageOption.describe(): List<String> {
    val width = width
    val height = height
    return listOfNotNull(
        language?.let(::languageName),
        if (width != null && height != null) "$width × $height" else null,
    )
}

/** The server only has the pictures that were chosen before and those next to the files. */
private fun ImagesApiClient.thumbnailUrl(
    titleId: MetadataId,
    option: ImageOption,
): String {
    val onServer = buildImageUrl(option.type.name.lowercase(), titleId, if (option.type in WIDE_TYPES) 640 else 300)
    val url = option.url.orEmpty()
    return when {
        option.id != null -> "$onServer&image=${option.id}"
        url.startsWith(LOCAL_IMAGE_PREFIX) -> "$onServer&file=${url.removePrefix(LOCAL_IMAGE_PREFIX)}"
        else -> option.thumbnailUrl ?: url
    }
}
