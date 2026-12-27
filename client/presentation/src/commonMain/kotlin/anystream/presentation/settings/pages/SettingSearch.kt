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
package anystream.presentation.settings.pages

import anystream.models.api.NumberStyle
import anystream.models.api.SettingField
import anystream.models.api.SettingGroup
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages

private val SPACES = Regex("\\s+")

/** How well something fits, the best first. */
private enum class Fit { START, WORD, TITLE, TEXT, GROUP }

/** What is found first, whatever [Fit] the others have. */
private enum class Rank { PAGE, NAME_START, NAME, TEXT, THING }

private val Fit.isName: Boolean get() = this <= Fit.TITLE

private class Search(
    query: String,
) {
    private val query = query.trim().lowercase()
    private val words = this.query.split(SPACES).filter { it.isNotEmpty() }
    val isEmpty: Boolean get() = words.isEmpty()

    /**
     * Each word has to be somewhere, and at least one in the thing itself.
     *
     * @param surroundings what the page and group are called, so "remote network" finds what is on the page Network.
     */
    fun fit(
        title: String,
        texts: List<String?>,
        group: String? = null,
        surroundings: List<String?> = emptyList(),
    ): Fit? {
        val name = title.lowercase()
        val own = texts.filterNotNull().map { it.lowercase() }
        val around = (surroundings + group).filterNotNull().map { it.lowercase() }

        fun isIn(
            word: String,
            texts: List<String>,
        ) = texts.any { word in it }
        if (words.any { !isIn(it, own + around + name) }) return null
        return when {
            name.startsWith(query) -> Fit.START
            name.split(' ').any { it.startsWith(query) } -> Fit.WORD
            words.all { it in name } -> Fit.TITLE
            words.any { it in name || isIn(it, own) } -> Fit.TEXT
            group != null && words.any { it in group.lowercase() } -> Fit.GROUP
            else -> null
        }
    }

    /** Keys start with the names of areas, so they are only meant when the query looks like one. */
    fun keyOf(id: String): String? = id.takeIf { '.' in query || '_' in query }
}

private fun SettingField.searchTexts(options: List<String>): List<String> = listOfNotNull(help) + words + named.map { it.title } + options

/**
 * Searches names, texts, choices and further words in the [pages], which are already filled.
 *
 * @return null when there is nothing to search for.
 */
internal fun searchSettings(
    pages: SettingPages,
    slots: SettingSlots,
    known: KnownSettings,
    numbers: NumberStyle,
    query: String,
    isChangedOnly: Boolean,
): List<SettingResult>? {
    val search = Search(query)
    if (search.isEmpty && !isChangedOnly) return null
    val found = mutableListOf<Triple<Rank, Fit, SettingResult>>()

    fun add(
        fit: Fit?,
        result: () -> SettingResult,
    ) {
        if (fit == null) return
        val shown = result()
        val rank = when {
            shown.entry != null -> Rank.THING
            fit.isName && shown.place?.groupId == null -> Rank.PAGE
            fit == Fit.START -> Rank.NAME_START
            fit.isName -> Rank.NAME
            else -> Rank.TEXT
        }
        found += Triple(rank, fit, shown)
    }

    fun addField(
        page: SettingPage,
        group: SettingGroup,
        field: SettingField,
    ) {
        val setting = known.find(field)
        if (isChangedOnly && !field.isChanged(setting.value)) return
        val options = (setting.value?.options ?: field.options).map { it.title }
        val texts = field.searchTexts(options) + listOfNotNull(search.keyOf(field.id))
        val fit = if (search.isEmpty) Fit.START else search.fit(field.title, texts, group.title, listOf(page.title) + page.words)
        add(fit) {
            SettingResult(
                title = field.title,
                text = field.describe(setting.value, numbers),
                path = listOfNotNull(page.title, group.title.takeIf { group.saveTogether }),
                place = SettingPlace(page.id, group.id, field.id, group.isAdvanced, group.saveTogether),
                icon = page.icon,
            )
        }
    }

    fun addGroup(
        page: SettingPage,
        group: SettingGroup,
    ) {
        val title = group.title
        val isPlace = group.saveTogether || group.screen != null
        if (isPlace && title != null && !isChangedOnly) {
            val fit = search.fit(title, listOf(group.help), surroundings = listOf(page.title) + page.words)
            add(fit) {
                SettingResult(
                    title,
                    null,
                    listOf(page.title),
                    SettingPlace(page.id, group.id, isAdvanced = group.isAdvanced),
                    icon = page.icon,
                )
            }
            // The form is enough, all of its fields have the same name as a word.
            if (fit != null && group.saveTogether) return
        }
        group.fields.forEach { addField(page, group, it) }
        if (isChangedOnly) return
        (slots.screens[group.screen] as? SettingSlot.Screen)?.entries?.forEach { entry ->
            add(search.fit(entry.title, entry.words + entry.text, title, listOf(page.title) + page.words)) {
                SettingResult(
                    title = entry.title,
                    text = entry.text,
                    path = listOf(page.title),
                    place = SettingPlace(page.id, group.id, entry.id, group.isAdvanced),
                    entry = entry,
                    icon = entry.icon,
                )
            }
        }
    }

    pages.sections.forEach { section ->
        section.pages.forEach { page ->
            if (!isChangedOnly) {
                add(search.fit(page.title, page.words + page.help)) {
                    SettingResult(page.title, null, listOf(section.title), SettingPlace(page.id), icon = page.icon)
                }
            }
            page.groups.forEach { addGroup(page, it) }
        }
    }
    if (!isChangedOnly) {
        slots.entries.forEach { entry ->
            add(search.fit(entry.title, entry.words + entry.text, surroundings = entry.path)) {
                SettingResult(entry.title, entry.text, entry.path, place = null, entry = entry, icon = entry.icon)
            }
        }
    }
    return found.sortedWith(compareBy({ it.first }, { it.second })).map { it.third }
}
