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
import anystream.models.Person
import org.jetbrains.compose.web.dom.*

private const val MAX_PEOPLE = 12

@Composable
internal fun MediaPeople(details: MediaDetails) {
    val cast = remember(details) {
        details.item.cast
            .groupBy({ it.person }, { it.character })
            .map { (person, characters) -> person to characters.filter(String::isNotBlank).distinct().joinToString(" / ") }
    }
    if (cast.isEmpty() && details.crew.isEmpty()) {
        MediaEmpty("No cast information available.")
        return
    }
    PeopleGrid(cast)
    if (details.crew.isNotEmpty()) {
        H2({ classes("as-media-section-title") }) { Text("Crew") }
        PeopleGrid(details.crew.toList())
    }
}

/** @param people with what they did, which may be blank. */
@Composable
private fun PeopleGrid(people: List<Pair<Person, String>>) {
    var isExpanded by remember(people) { mutableStateOf(false) }
    Div({ classes("as-media-cast") }) {
        people.take(if (isExpanded) people.size else MAX_PEOPLE).forEach { (person, part) ->
            key(person.id) { PersonCard(person, part) }
        }
    }
    if (people.size > MAX_PEOPLE && !isExpanded) {
        Button({
            classes("as-btn-secondary", "as-media-show-all")
            onClick { isExpanded = true }
        }) { Text("Show all ${people.size}") }
    }
}

@Composable
internal fun PersonCard(
    person: Person,
    part: String = "",
) {
    LinkedText("/person/${person.id}", attrs = { classes("as-media-person") }) {
        PersonImage(person)
        Div({ classes("as-media-person-name") }) { Text(person.name) }
        if (part.isNotBlank()) Div({ classes("as-media-muted") }) { Text(part) }
    }
}

@Composable
internal fun PersonLink(person: Person) {
    LinkedText("/person/${person.id}") { Text(person.name) }
}

/** Decorative, the name is always next to it. */
@Composable
internal fun PersonImage(person: Person) {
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
            Img(client.images.buildImageUrl("people", person.id, 300), "") {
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
