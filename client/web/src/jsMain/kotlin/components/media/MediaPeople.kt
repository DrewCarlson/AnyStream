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
import org.jetbrains.compose.web.dom.*

@Composable
internal fun MediaPeople(details: MediaDetails) {
    MediaShelf("Cast & crew", details.people, key = { (person) -> person.id.value }) { (person, part) -> PersonCard(person, part) }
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
    var failed by remember(person.id) { mutableStateOf(false) }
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
