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

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.LinkedText
import anystream.components.MediaShelf
import anystream.models.Person
import anystream.presentation.media.PersonModel
import org.jetbrains.compose.web.dom.*

@Composable
internal fun MediaPeople(details: MediaDetails) {
    MediaShelf("Cast & crew", details.people, key = { it.key }) { model ->
        Div({ if (model.startsGroup) classes("as-media-person-group") }) {
            if (model.language == null) PersonCard(model.person, model.role) else VoiceCard(model)
        }
    }
}

/** Somebody who speaks a character. The end of a long name is cut off, but never the language. */
@Composable
private fun VoiceCard(model: PersonModel) {
    LinkedText("/person/${model.person.id}", attrs = {
        classes("as-media-person", "has-language")
        attr("aria-label", listOf(model.spokenName, model.role).filter(String::isNotEmpty).joinToString())
    }) {
        PersonImage(model.person)
        Div({ classes("as-media-person-name") }) {
            Span { Text(model.person.name) }
            Text(" (${model.language?.label})")
        }
        Div({ classes("as-media-person-part", "as-media-muted") }) { Text(model.role) }
    }
}

@Composable
internal fun PersonCard(
    person: Person,
    part: String? = null,
) {
    LinkedText("/person/${person.id}", attrs = { classes("as-media-person") }) {
        PersonImage(person)
        Div({ classes("as-media-person-name") }) { Text(person.name) }
        // Also without one, so that all are as high.
        if (part != null) Div({ classes("as-media-person-part", "as-media-muted") }) { Text(part) }
    }
}

@Composable
internal fun PersonLink(person: Person) {
    LinkedText("/person/${person.id}") { Text(person.name) }
}

/** Decorative, the name is always next to it. */
@Composable
internal fun PersonImage(
    person: Person,
    imageType: String = "people",
) {
    val client = LocalAnyStreamClient.current
    var failed by remember(person) { mutableStateOf(person.hasPicture == false) }
    Div({ classes("as-media-person-image") }) {
        if (failed) {
            Span({ attr("aria-hidden", "true") }) {
                Text(
                    person.name
                        .split(' ')
                        .mapNotNull { it.firstOrNull()?.toString() }
                        .take(2)
                        .joinToString(""),
                )
            }
        } else {
            Img(client.images.buildImageUrl(imageType, person.id, 300), "") {
                attr("loading", "lazy")
                ref { element ->
                    element.onerror = { _, _, _, _, _ ->
                        failed = true
                        null
                    }
                    onDispose { element.onerror = null }
                }
            }
        }
    }
}
