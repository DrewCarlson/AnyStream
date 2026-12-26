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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.ImagesApiClient
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.EditedField
import anystream.models.api.ImageOption
import anystream.models.api.ImageOptionsResponse
import anystream.models.api.ImageOrigin
import anystream.models.api.LOCAL_IMAGE_PREFIX
import anystream.models.api.MAX_IMAGE_BYTES
import anystream.models.api.MediaField
import anystream.models.api.Notification
import anystream.models.languageName
import anystream.screens.CancelButton
import anystream.state.LocalMediaImageVersions
import io.ktor.http.HttpStatusCode
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.rows
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.files.Blob
import org.w3c.files.File
import kotlin.js.Date
import kotlin.js.Promise

private val MediaField.label: String
    get() = when (this) {
        MediaField.TITLE -> "Title"
        MediaField.SORT_TITLE -> "Sort title"
        MediaField.ORIGINAL_TITLE -> "Original title"
        MediaField.TAGLINE -> "Tagline"
        MediaField.OVERVIEW -> "Overview"
        MediaField.RELEASE_DATE -> "Release date"
        MediaField.CONTENT_RATING -> "Age rating"
        MediaField.AUTHORS -> "Authors"
        MediaField.NARRATORS -> "Narrators"
        MediaField.SERIES -> "Series"
        MediaField.SERIES_NUMBER -> "Number in the series"
        MediaField.YEAR -> "Year"
        MediaField.PUBLISHER -> "Publisher"
        MediaField.LANGUAGE -> "Language"
        MediaField.ISBN -> "ISBN"
        MediaField.GENRES -> "Genres"
    }

private val MediaField.hint: String?
    get() = when (this) {
        MediaField.AUTHORS, MediaField.NARRATORS, MediaField.GENRES -> "Separate several with commas"
        else -> null
    }

/** Lets the user correct the details of a title. */
@Composable
internal fun EditDetailsDialog(
    id: MetadataId,
    onChanged: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    var fields by remember { mutableStateOf<Map<MediaField, EditedField>?>(null) }
    // Null gives a field back to the provider.
    val changes = remember { mutableStateMapOf<MediaField, String?>() }
    var isSaving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        try {
            fields = client.mediaEdit.find(id).fields
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failure = "Couldn't load the details. Check your connection and try again."
        }
    }

    fun close() {
        // The server may have changed the title already.
        if (isSaving) onChanged()
        onClose()
    }

    fun save() {
        if (isSaving) return
        if (changes.isEmpty()) return onClose()
        isSaving = true
        failure = null
        scope.launch {
            try {
                client.mediaEdit.edit(id, changes.toMap())
                onChanged()
                onClose()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = if (e.status == HttpStatusCode.UnprocessableEntity) {
                    "One of these values isn't valid. Check them and try again."
                } else {
                    "Couldn't save the changes. Check your connection and try again."
                }
            }
            isSaving = false
        }
    }

    Dialog("Edit details", ::close) {
        val loaded = fields
        if (loaded == null && failure == null) MediaLoading("Loading details")
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                save()
            }
        }) {
            loaded?.forEach { (field, stored) ->
                val text = (if (field in changes) changes[field] ?: stored.original else stored.value).orEmpty()
                EditField(
                    field = field,
                    label = if (field == MediaField.OVERVIEW && MediaField.AUTHORS in loaded) "Description" else field.label,
                    text = text,
                    isLocked = if (field in changes) changes[field] != null else stored.isLocked,
                    onChange = {
                        if (it == stored.value.orEmpty()) changes -= field else changes[field] = it
                    },
                    onUnlock = { if (stored.isLocked) changes[field] = null else changes -= field },
                )
            }
            failure?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(::close)
                if (loaded != null) {
                    Button({
                        classes("as-btn-primary")
                        type(ButtonType.Submit)
                        if (isSaving) attr("aria-disabled", "true")
                    }) { Text(if (isSaving) "Saving…" else "Save") }
                }
            }
        }
    }
}

@Composable
private fun EditField(
    field: MediaField,
    label: String,
    text: String,
    isLocked: Boolean,
    onChange: (String) -> Unit,
    onUnlock: () -> Unit,
) {
    val inputId = "edit-${field.name}"
    val noteId = "$inputId-note"
    Div({ classes("as-edit-field") }) {
        Label(null, { classes("as-dialog-field") }) {
            Text(label)
            if (field == MediaField.OVERVIEW) {
                TextArea(text) {
                    id(inputId)
                    classes("form-control")
                    rows(5)
                    maxLength(field.maxLength)
                    if (isLocked) attr("aria-describedby", noteId)
                    onInput { onChange(it.value) }
                }
            } else {
                Input(if (field == MediaField.RELEASE_DATE) InputType.Date else InputType.Text) {
                    id(inputId)
                    classes("form-control")
                    value(text)
                    if (field == MediaField.TITLE) {
                        attr("required", "")
                        attr("pattern", ".*\\S.*")
                        attr("title", "The title can't be empty")
                    }
                    if (field != MediaField.RELEASE_DATE) maxLength(field.maxLength)
                    field.hint?.let { placeholder(it) }
                    if (isLocked) attr("aria-describedby", noteId)
                    onInput { onChange(it.value) }
                }
            }
        }
        if (isLocked) {
            Div({ classes("as-edit-note") }) {
                Span({ id(noteId) }) { Text("Edited by you. Metadata updates won't change it.") }
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    attr("aria-label", "Undo edit of $label")
                    onClick {
                        onUnlock()
                        // The button goes away.
                        (document.getElementById(inputId) as? HTMLElement)?.focus()
                    }
                }) { Text("Undo edit") }
            }
        }
    }
}

/** What the main picture of a title is called and looks like. */
internal enum class ArtworkFormat(
    val label: String,
    val className: String,
) {
    POSTER("Poster", "is-poster"),
    SCENE("Image", "is-backdrop"),
    COVER("Cover", "is-poster"),
    SQUARE_COVER("Cover", "is-square"),
    PHOTO("Photo", "is-square"),
}

/** Whether the user can edit titles and refresh their details. */
@Composable
internal fun canManageCollection(): Boolean {
    val client = LocalAnyStreamClient.current
    val permissions by client.user.permissions.collectAsState(client.user.userPermissions())
    return Permission.check(Permission.ManageCollection, permissions.orEmpty())
}

/** Null for those who can't change it. */
@Composable
internal fun changeArtwork(onClick: () -> Unit): ContextMenuItem? =
    if (canManageCollection()) ContextMenuItem.action("Change artwork", icon = "bi-image", onClick = onClick) else null

/** Lets the user choose or upload the pictures of a title. */
@Composable
internal fun ArtworkDialog(
    id: MetadataId,
    onClose: () -> Unit,
    format: ArtworkFormat = ArtworkFormat.POSTER,
) {
    val client = LocalAnyStreamClient.current
    val versions = LocalMediaImageVersions.current
    val scope = rememberCoroutineScope()
    var images by remember { mutableStateOf<ImageOptionsResponse?>(null) }
    var isBusy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        message = null
        try {
            images = client.mediaEdit.findImages(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "Couldn't load the artwork. Check your connection and try again."
        }
    }
    LaunchedEffect(Unit) { load() }

    fun change(
        type: ImageType,
        block: suspend () -> Unit,
    ) {
        if (isBusy) return
        isBusy = true
        message = "Saving…"
        scope.launch {
            message = try {
                block()
                versions.apply(Notification.MediaImageChanged(id, type, Date.now().toLong()))
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when (e.status) {
                    HttpStatusCode.UnsupportedMediaType -> "This file type isn't supported. Choose a JPEG, PNG or WebP image."
                    HttpStatusCode.PayloadTooLarge -> TOO_LARGE
                    HttpStatusCode.UnprocessableEntity -> "Couldn't read this image. Choose another one."
                    else -> "Couldn't change the artwork. Check your connection and try again."
                }
            }
            if (message == null) load()
            isBusy = false
        }
    }

    ArtworkFrame(onClose) {
        val loaded = images
        if (loaded == null && message == null) MediaLoading("Loading artwork")
        loaded?.types?.forEach { type ->
            ArtworkSection(
                id = id,
                type = type,
                format = format,
                images = loaded,
                isBusy = isBusy,
                onChoose = { option -> change(type) { client.mediaEdit.chooseImage(id, option) } },
                onReset = { change(type) { client.mediaEdit.resetImage(id, type) } },
                onUpload = { file ->
                    if (file.size.toDouble() > MAX_IMAGE_BYTES) {
                        message = TOO_LARGE
                    } else {
                        change(type) { client.mediaEdit.uploadImage(id, type, file.readBytes()) }
                    }
                },
            )
        }
        if (loaded?.isComplete == false) {
            P({ classes("as-media-muted") }) { Text("Some artwork is missing because a provider didn't respond.") }
        }
        P({
            classes("as-artwork-status")
            attr("role", "status")
        }) { message?.let { Text(it) } }
        Div({ classes("as-dialog-actions") }) {
            if (loaded == null && message != null) {
                Button({
                    classes("as-btn-secondary")
                    onClick { scope.launch { load() } }
                }) { Text("Try again") }
            }
            Button({
                classes("as-btn-secondary")
                onClick { onClose() }
            }) { Text("Close") }
        }
    }
}

/** Wider than other dialogs, since there can be many pictures. */
@Composable
private fun ArtworkFrame(
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    val title = "Change artwork"
    DialogFrame(title, onClose, { classes("as-artwork-dialog") }) {
        Div({ classes("as-dialog-content") }) {
            H2 { Text(title) }
            content()
        }
    }
}

private const val TOO_LARGE = "This file is too large. Choose an image up to 20 MB."

@Composable
private fun ArtworkSection(
    id: MetadataId,
    type: ImageType,
    format: ArtworkFormat,
    images: ImageOptionsResponse,
    isBusy: Boolean,
    onChoose: (ImageOption) -> Unit,
    onReset: () -> Unit,
    onUpload: (File) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val name = if (type == ImageType.BACKDROP) "Background" else format.label
    val shape = if (type == ImageType.BACKDROP) "is-backdrop" else format.className
    val options = images.options.filter { it.type == type }
    var input by remember { mutableStateOf<HTMLInputElement?>(null) }
    Section({
        classes("as-artwork")
        attr("aria-label", name)
        attr("aria-busy", isBusy.toString())
    }) {
        H3 { Text(name) }
        if (options.isEmpty()) P({ classes("as-media-muted") }) { Text("No artwork yet") }
        Div({ classes("as-artwork-options", shape) }) {
            options.forEachIndexed { index, option ->
                val origin = when (option.origin) {
                    ImageOrigin.PROVIDER -> "Provider"
                    ImageOrigin.LOCAL -> "Local file"
                    ImageOrigin.UPLOAD -> "Uploaded"
                }
                val details = option.describe()
                Button({
                    classes("as-artwork-option")
                    attr("aria-pressed", option.isShown.toString())
                    attr("aria-label", (listOf("$name ${index + 1} of ${options.size}", origin) + details).joinToString())
                    onClick { if (!option.isShown) onChoose(option) }
                }) {
                    Img(client.images.thumbnailUrl(id, option), "") {
                        attr("loading", "lazy")
                        // The provider doesn't have to know where the server is.
                        attr("referrerpolicy", "no-referrer")
                    }
                    // Most are from a provider.
                    val caption = if (option.origin == ImageOrigin.PROVIDER) details else listOf(origin) + details
                    Span { Text(caption.joinToString(" · ")) }
                    option.credit?.let { Span { Text(it) } }
                }
            }
        }
        Div({ classes("as-artwork-actions") }) {
            Input(InputType.File) {
                classes("d-none")
                attr("accept", "image/jpeg,image/png,image/webp")
                attr("aria-label", "Upload $name")
                ref {
                    input = it
                    onDispose { input = null }
                }
                onChange { event ->
                    event.target.files
                        ?.item(0)
                        ?.let(onUpload)
                    // The same file can be chosen again.
                    event.target.value = ""
                }
            }
            Button({
                classes("as-btn-secondary")
                attr("aria-label", "Upload an image as $name")
                onClick { input?.click() }
            }) { Text("Upload") }
            Button({
                classes("as-btn-secondary")
                attr("aria-label", "Choose $name automatically")
                // It keeps the focus after it was used.
                if (type !in images.chosenTypes) attr("aria-disabled", "true")
                onClick { if (type in images.chosenTypes) onReset() }
            }) { Text("Automatic") }
        }
    }
}

/** Its language and size, as far as they are known. */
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
    val onServer = buildImageUrl(option.type.name.lowercase(), titleId, if (option.type == ImageType.BACKDROP) 640 else 300)
    val url = option.url.orEmpty()
    return when {
        option.id != null -> "$onServer&image=${option.id}"
        url.startsWith(LOCAL_IMAGE_PREFIX) -> "$onServer&file=${url.removePrefix(LOCAL_IMAGE_PREFIX)}"
        else -> option.thumbnailUrl ?: url
    }
}

private val Exception.status: HttpStatusCode? get() = (this as? AnyStreamClientException)?.response?.status

private suspend fun Blob.readBytes(): ByteArray {
    val buffer = asDynamic().arrayBuffer().unsafeCast<Promise<ArrayBuffer>>().await()
    return Int8Array(buffer).unsafeCast<ByteArray>()
}
