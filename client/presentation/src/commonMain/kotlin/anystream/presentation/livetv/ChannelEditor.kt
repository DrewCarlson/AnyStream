/*
 * AnyStream
 * Copyright (C) 2027 AnyStream Maintainers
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
package anystream.presentation.livetv

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClientException
import anystream.models.api.ChannelBlock
import anystream.models.api.ChannelDefinition
import anystream.models.api.ChannelEditor
import anystream.models.api.ChannelPick
import anystream.models.api.ChannelPreview
import anystream.models.api.ChannelTemplate
import anystream.presentation.calendar.shortLabel
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.settings.things.currentZone
import io.ktor.http.HttpStatusCode
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** What the definition of a channel calls its formats, and how they are shown. */
internal enum class ChannelFormat(
    val value: String,
    val label: String,
) {
    BOTH("Both", "Shows and movies"),
    SHOWS("Shows", "Shows"),
    MOVIES("Movies", "Movies"),
}

/** What the definition of a channel calls its order, and how it is shown. */
internal enum class ChannelOrder(
    val value: String,
    val label: String,
    val help: String,
) {
    ROTATE("Rotate", "Take turns", "Every show gets its turn, with its episodes in order."),
    SHUFFLE("Shuffle", "Shuffle", "The shows are mixed."),
    IN_ORDER("In order", "In order", "One title after the other, in the order you picked them."),
    MARATHON("Marathon", "Marathon", "All of a show before the next one begins."),
    ;

    /** Otherwise it doesn't matter how often and how long a show gets its turn. */
    val takesTurns: Boolean get() = this == ROTATE || this == SHUFFLE
}

private const val ONE_SHOW = "one-show"
private const val GONE = "No longer available"
private const val CARDS = 24
private const val ALL = "All"
private const val SHOWN_ZONES = 12
private const val SHOWN_OMITTED = 10
private const val MAX_WEIGHT = 5
private const val DAY_MINUTES = 1440

/** In days. */
private val DATE_STEPS = listOf(-7 to "A week earlier", -1 to "A day earlier", 1 to "A day later", 7 to "A week later")

/** When a new block starts. */
private const val EVENING = 19 * 60

enum class EditorTab(
    val label: String,
) {
    CONTENT("Content"),
    SCHEDULE("Schedule"),
    CHANNEL("Channel"),
    PREVIEW("Preview"),
}

/** A part of the editor. The apps and the web client draw the same ones. */
data class EditorLine(
    /** No other line has it. */
    val key: String,
    val text: String = "",
    val detail: String? = null,
    val buttons: List<EditorButton> = emptyList(),
    val field: EditorField? = null,
    val cards: List<TemplateCard> = emptyList(),
    val isHeading: Boolean = false,
)

data class EditorButton(
    val label: String,
    /** Null for something that is done and not chosen. */
    val isOn: Boolean? = null,
    val isMain: Boolean = false,
    /** For screen readers, when the [label] isn't enough. */
    val spoken: String = label,
    val onClick: () -> Unit,
)

data class EditorField(
    val label: String,
    val value: String,
    /** With the key at the end of the keyboard. */
    val onDone: () -> Unit = {},
    val onChange: (String) -> Unit,
)

data class TemplateCard(
    val id: String,
    val initials: String,
    val color: String,
    val name: String,
    val subtitle: String,
    val logo: String?,
    val onClick: () -> Unit,
)

internal class TemplateSearch {
    var query by mutableStateOf("")
    var category by mutableStateOf(ALL)
    var limit by mutableIntStateOf(CARDS)
}

/** Somebody else has saved the channel meanwhile. [current] is null when they deleted it. */
internal class ChannelConflict(
    val current: ChannelDefinition?,
)

/** A channel that is changed or created. */
@Stable
class ChannelDraft internal constructor(
    private val initial: ChannelDefinition,
    names: Map<String, String> = emptyMap(),
) {
    internal var config by mutableStateOf(initial)
        private set
    var tab by mutableStateOf(EditorTab.CONTENT)
        internal set

    /** Of everything that was found or matched, by id. */
    internal var names by mutableStateOf(names)
    internal var query by mutableStateOf("")

    /** Null before the first search. */
    internal var results by mutableStateOf<List<ChannelPick>?>(null)
    internal var preview by mutableStateOf<ChannelPreview?>(null)

    /** Whether the [preview] is one of the channel before its last change. */
    internal var isPreviewOutdated by mutableStateOf(false)
        private set

    /** The shows that matched last. They stay while the preview is out of date. */
    internal var shows by mutableStateOf(emptyList<ChannelPick>())
        private set
    internal var areShowsOpen by mutableStateOf(false)
    internal var showLimit by mutableIntStateOf(CARDS)
    internal var day by mutableIntStateOf(0)
    internal var conflict by mutableStateOf<ChannelConflict?>(null)

    /** What is searched for in the list of the time zones, null while it is closed. */
    internal var zoneQuery by mutableStateOf<String?>(null)

    val title: String get() = config.name.ifBlank { "New channel" }
    val hasChanges: Boolean get() = config != initial

    internal fun update(next: ChannelDefinition) {
        config = next
        isPreviewOutdated = true
    }

    internal fun show(result: ChannelPreview) {
        names += result.matches.associate { it.id to it.title }
        preview = result
        isPreviewOutdated = false
        // Only episodes have a number.
        val showTitles = result.programs.filter { it.episode != null }.mapTo(mutableSetOf()) { it.title }
        shows = result.matches.filter { it.title in showTitles }
    }

    /** Those that come more often are first. They don't move while they are changed. */
    internal fun openShows() {
        shows = shows.sortedByDescending { it.id in config.weights }
        showLimit = CARDS
        areShowsOpen = true
    }
}

private fun <T> Collection<T>.toggle(value: T): Set<T> = if (value in this) toSet() - value else toSet() + value

private val ChannelTemplate.format: String get() = formats.singleOrNull() ?: ChannelFormat.BOTH.value

internal fun ChannelTemplate.toDefinition(zone: String) =
    ChannelDefinition(
        name = name,
        template = this,
        logo = initials,
        zone = zone,
        blocks = blocks,
        continuous = continuous,
        format = format,
        turns = turns,
    )

/** Takes over what [next] has changed, but nothing that the user has set differently than the [former] template. */
internal fun ChannelDefinition.withTemplate(
    former: ChannelTemplate,
    next: ChannelTemplate,
): ChannelDefinition {
    fun <T> T.follow(
        old: T,
        new: T,
    ): T = if (this == old) new else this
    return copy(
        template = next,
        name = name.follow(former.name, next.name),
        logo = logo.follow(former.initials, next.initials),
        blocks = blocks.follow(former.blocks, next.blocks),
        continuous = continuous.follow(former.continuous, next.continuous),
        turns = turns.follow(former.turns, next.turns),
        // With only one of them, nothing of the other one would match.
        format = next.formats.singleOrNull() ?: format.follow(former.format, next.format),
    )
}

/** The name and logo of a network can arrive later without another revision. */
private fun ChannelEditor.updateOf(template: ChannelTemplate): ChannelTemplate? =
    templates.find { it.id == template.id && it.revision >= template.revision && it != template }

/** Like "America/New York". */
private fun zoneName(id: String) = id.replace('_', ' ')

private fun Long.toDay(today: LocalDate): String =
    Instant
        .fromEpochMilliseconds(this)
        .toLocalDateTime(currentZone())
        .date
        .toCalendarDay(today)

private fun Int.titles() = if (this == 1) "1 title" else "$this titles"

fun Television.openTab(tab: EditorTab) {
    val open = draft ?: return
    notice = null
    if (tab == EditorTab.PREVIEW) showPreview(open) else open.tab = tab
}

private fun Television.showPreview(
    open: ChannelDraft,
    tab: EditorTab = EditorTab.PREVIEW,
) = submit("Couldn't load the preview. Check your connection.") {
    var config = open.config
    var result = api.preview(config)
    // Another title can have been excluded meanwhile.
    while (open.tab == EditorTab.PREVIEW && open.config != config) {
        config = open.config
        result = api.preview(config)
    }
    if (open.config == config) {
        open.show(result)
        open.tab = tab
        if (tab == EditorTab.SCHEDULE) open.openShows()
    }
}

fun Television.save() {
    val open = draft ?: return
    if (open.config.name.isBlank()) {
        notice = TvNotice.Message("Enter a name for the channel.")
        return
    }
    submit("Couldn't save the channel. Check your connection.") {
        resolvingConflict(open) {
            api.save(open.config)
            returnToGuide()
        }
    }
}

/** What was entered stays when somebody else was faster. */
private suspend fun Television.resolvingConflict(
    open: ChannelDraft,
    block: suspend () -> Unit,
) {
    try {
        block()
    } catch (failure: AnyStreamClientException) {
        if (!failure.hasStatus(HttpStatusCode.Conflict)) throw failure
        val latest = api.editor()
        editor = latest
        open.conflict = ChannelConflict(latest.definitions.find { it.id == open.config.id })
        // The choice is at the top, which can be out of sight.
        notice = TvNotice.Message("This channel isn't up to date. Choose a version at the top.")
    }
}

private fun Television.askToDelete(open: ChannelDraft) {
    question = TvQuestion(
        title = "Delete \u201c${open.title}\u201d?",
        text = "The channel disappears for everyone who can watch it. Your library stays as it is.",
        confirm = "Delete",
    ) {
        question = null
        submit("Couldn't delete the channel. Check your connection.") {
            resolvingConflict(open) {
                api.delete(open.config)
                returnToGuide()
            }
        }
    }
}

/** Empty while the guide is open. */
fun Television.editorLines(clock: ClockText): List<EditorLine> {
    val editor = editor ?: return emptyList()
    val open = draft ?: return channelLines(editor)
    return buildList {
        open.conflict?.let { add(conflictLine(editor, open, it)) }
        addAll(
            when (open.tab) {
                EditorTab.CONTENT -> contentLines(editor, open)
                EditorTab.SCHEDULE -> scheduleLines(editor, open, clock)
                EditorTab.CHANNEL -> detailLines(editor, open)
                EditorTab.PREVIEW -> previewLines(open, clock)
            },
        )
    }
}

private fun Television.conflictLine(
    editor: ChannelEditor,
    open: ChannelDraft,
    conflict: ChannelConflict,
): EditorLine {
    val current = conflict.current

    fun saveAs(
        id: String,
        revision: Long,
    ) {
        open.conflict = null
        open.update(open.config.copy(id = id, revision = revision))
        save()
    }
    return if (current == null) {
        EditorLine(
            key = "conflict",
            text = "This channel was deleted on another device.",
            buttons = listOf(EditorButton("Save as a new channel") { saveAs(id = "", revision = 0) }),
        )
    } else {
        EditorLine(
            key = "conflict",
            text = "This channel was changed on another device.",
            buttons = listOf(
                EditorButton("Save my version") { saveAs(current.id, current.revision) },
                EditorButton("Use the other version") { draft = ChannelDraft(current, editor.labels) },
            ),
        )
    }
}

// ── All channels ────────────────────────────────────────────────

private fun Television.channelLines(editor: ChannelEditor): List<EditorLine> =
    buildList {
        val zone = timeZones.current
        add(
            EditorLine(
                key = "new",
                buttons = listOf(
                    EditorButton("New channel", isMain = true) { draft = ChannelDraft(ChannelDefinition(zone = zone)) },
                ),
            ),
        )
        editor.definitions.forEach { item ->
            add(
                EditorLine(
                    key = "channel ${item.id}",
                    text = item.name,
                    detail = editor.owners[item.id]?.let { "Created by $it" },
                    buttons = listOf(
                        EditorButton("Edit", spoken = "Edit ${item.name}") { draft = ChannelDraft(item, editor.labels) },
                        EditorButton("Duplicate", spoken = "Duplicate ${item.name}") {
                            val copy = item.copy(
                                id = "",
                                revision = 0,
                                name = item.name + " copy",
                                number = "",
                                shared = false,
                                viewers = emptySet(),
                            )
                            draft = ChannelDraft(copy, editor.labels)
                        },
                    ),
                ),
            )
        }
        val available = editor.templates.filter { (editor.counts[it.id] ?: 0) > 0 }
        if (editor.pendingTitles > 0) {
            val text = "More templates can appear while metadata is updated: ${editor.pendingTitles.titles()} left."
            add(EditorLine(key = "pending titles", text = text))
        }
        if (available.isEmpty()) return@buildList
        add(EditorLine(key = "templates", text = "Start with a template", isHeading = true))
        val search = templates
        val categories = listOf(ALL) + available.map { it.category }.distinct().sorted()
        val category = search.category.takeIf { it in categories } ?: ALL
        add(
            EditorLine(
                key = "template search",
                field = EditorField("Find a template", search.query) {
                    search.query = it
                    search.limit = CARDS
                },
            ),
        )
        if (categories.size > 2) {
            val buttons = categories.map { label ->
                EditorButton(label, category == label) {
                    search.category = label
                    search.limit = CARDS
                }
            }
            add(EditorLine(key = "template categories", buttons = buttons))
        }
        val found = available
            .filter { (category == ALL || it.category == category) && it.name.contains(search.query.trim(), ignoreCase = true) }
            .sortedWith(compareByDescending<ChannelTemplate> { editor.counts[it.id] ?: 0 }.thenBy { it.name })
        if (found.isEmpty()) {
            add(EditorLine(key = "no templates", text = "No template has this name."))
        } else {
            val cards = found.take(search.limit).map { template ->
                TemplateCard(
                    id = template.id,
                    initials = template.initials,
                    color = template.color,
                    name = template.name,
                    subtitle = "${(editor.counts[template.id] ?: 0).titles()} · ${template.category}",
                    logo = networkLogo(template.logoPath),
                ) { draft = ChannelDraft(template.toDefinition(zone)) }
            }
            add(EditorLine(key = "template cards", cards = cards))
        }
        if (found.size > search.limit) {
            add(EditorLine(key = "more templates", buttons = listOf(EditorButton("Show more") { search.limit += CARDS })))
        }
    }

// ── One channel ─────────────────────────────────────────────────

private fun nameLine(open: ChannelDraft) =
    EditorLine(key = "name", field = EditorField("Name", open.config.name) { open.update(open.config.copy(name = it)) })

private fun switchLine(
    key: String,
    label: String,
    isOn: Boolean,
    onChange: (Boolean) -> Unit,
) = EditorLine(key = key, buttons = listOf(EditorButton(label, isOn) { onChange(!isOn) }))

private fun stepLine(
    key: String,
    label: String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    valueText: String = value.toString(),
    onChange: (Int) -> Unit,
) = EditorLine(
    key = key,
    text = "$label: $valueText",
    buttons = listOf(
        EditorButton("\u2212", spoken = "$label, less") { onChange((value - step).coerceIn(range)) },
        EditorButton("+", spoken = "$label, more") { onChange((value + step).coerceIn(range)) },
    ),
)

private fun Television.contentLines(
    editor: ChannelEditor,
    open: ChannelDraft,
): List<EditorLine> =
    buildList {
        val config = open.config
        val template = config.template
        add(nameLine(open))
        if (template != null) add(templateLine(editor, open, template))
        val formats = template
            ?.formats
            ?.singleOrNull()
            ?.let { only -> ChannelFormat.entries.filter { it.value == only } } ?: ChannelFormat.entries
        val formatButtons = formats.map { format ->
            EditorButton(format.label, format.value == config.format) { open.update(config.copy(format = format.value)) }
        }
        add(EditorLine(key = "format", text = "Play", buttons = formatButtons))
        add(switchLine("specials", "Include specials", config.specials) { open.update(config.copy(specials = it)) })
        if (editor.libraries.size > 1) {
            val buttons = editor.libraries.map { (id, name) ->
                EditorButton(name, id in config.libraries) { open.update(config.copy(libraries = config.libraries.toggle(id))) }
            }
            add(EditorLine(key = "libraries", text = "Libraries", detail = "All of them when none is chosen", buttons = buttons))
        }

        fun search() =
            submit("Couldn't search. Check your connection.") {
                val found = api.search(open.query, config.id)
                open.names += found.associate { it.id to "${it.title} · ${it.reason}" }
                open.results = found
            }
        add(
            EditorLine(
                key = "search",
                field = EditorField("Find titles, episodes, playlists and collections", open.query, ::search) { open.query = it },
                buttons = listOfNotNull(
                    EditorButton("Search", onClick = ::search),
                    open.results?.let {
                        EditorButton("Clear results") {
                            open.results = null
                            open.query = ""
                        }
                    },
                ),
            ),
        )
        if (template?.id == ONE_SHOW && config.include.isEmpty()) {
            add(EditorLine(key = "one show", text = "Search for a show and include it to play its episodes in order."))
        }
        if (open.results?.isEmpty() == true) add(EditorLine(key = "no results", text = "Nothing found"))
        val picked = config.include + config.exclude + config.filler + config.bumpers
        (picked + open.results.orEmpty().map { it.id }).distinct().forEach { add(titleLine(open, it)) }
        if (editor.genres.isNotEmpty()) add(genresLine(editor, open))
    }

private fun templateLine(
    editor: ChannelEditor,
    open: ChannelDraft,
    template: ChannelTemplate,
): EditorLine {
    val config = open.config
    val update = editor.updateOf(template)
    return EditorLine(
        key = "template",
        text = "Template: ${template.name}",
        detail = if (update == null) null else "A new version is available. It keeps what you have changed.",
        buttons = listOfNotNull(
            update?.let {
                EditorButton("Update") { open.update(config.withTemplate(template, it).copy(previousTemplate = template)) }
            },
            config.previousTemplate?.let { former ->
                EditorButton("Undo update") { open.update(config.withTemplate(template, former).copy(previousTemplate = null)) }
            },
            EditorButton("Remove template") { open.update(config.copy(template = null, previousTemplate = null)) },
        ),
    )
}

/** What the user has chosen or found. */
private fun titleLine(
    open: ChannelDraft,
    id: String,
): EditorLine {
    val config = open.config
    val name = open.names[id] ?: GONE
    val isIncluded = id in config.include

    fun button(
        label: String,
        isOn: Boolean,
        change: () -> ChannelDefinition,
    ) = EditorButton(label, isOn, spoken = "$label, $name") { open.update(change()) }

    fun include(): ChannelDefinition {
        if (config.template?.id != ONE_SHOW || isIncluded) {
            return config.copy(include = config.include.toggle(id).toList(), exclude = config.exclude - id)
        }
        // The channel is about this show alone.
        val isNamed = config.name != config.template?.name
        return config.copy(
            include = listOf(id),
            exclude = config.exclude - id,
            name = if (isNamed) config.name else name.substringBefore(" · "),
        )
    }
    return EditorLine(
        key = "title $id",
        text = name,
        buttons = buildList {
            add(button("Include", isIncluded, ::include))
            add(
                button("Exclude", id in config.exclude) { config.copy(exclude = config.exclude.toggle(id), include = config.include - id) },
            )
            add(button("Filler", id in config.filler) { config.copy(filler = config.filler.toggle(id).toList()) })
            add(button("Bumper", id in config.bumpers) { config.copy(bumpers = config.bumpers.toggle(id).toList()) })
            if (isIncluded && config.include.first() != id) {
                add(
                    EditorButton("Move to the top", spoken = "Move to the top, $name") {
                        open.update(config.copy(include = listOf(id) + (config.include - id)))
                    },
                )
            }
        },
    )
}

private fun genresLine(
    editor: ChannelEditor,
    open: ChannelDraft,
): EditorLine {
    val config = open.config
    val buttons = editor.genres.map { genre ->
        val isExcluded = genre in config.excludedGenres
        EditorButton(
            label = if (isExcluded) "Not $genre" else genre,
            isOn = genre in config.requiredGenres || isExcluded,
        ) {
            open.update(
                when {
                    genre in config.requiredGenres -> config.copy(
                        requiredGenres = config.requiredGenres - genre,
                        excludedGenres = config.excludedGenres + genre,
                    )

                    isExcluded -> config.copy(excludedGenres = config.excludedGenres - genre)

                    else -> config.copy(requiredGenres = config.requiredGenres + genre)
                },
            )
        }
    }
    return EditorLine(key = "genres", text = "Genres", detail = "Press again to leave a genre out", buttons = buttons)
}

private fun Television.scheduleLines(
    editor: ChannelEditor,
    open: ChannelDraft,
    clock: ClockText,
): List<EditorLine> =
    buildList {
        val config = open.config
        val order = ChannelOrder.entries.find { it.value == config.order }
        val orders = ChannelOrder.entries.map { option ->
            EditorButton(option.label, option == order) { open.update(config.copy(order = option.value)) }
        }
        add(EditorLine(key = "order", text = "Order", detail = order?.help, buttons = orders))
        val takesTurns = order?.takesTurns == true
        if (takesTurns) {
            add(stepLine("turns", "Episodes in a row", config.turns, 1..100) { open.update(config.copy(turns = it)) })
            add(stepLine("movies", "Episodes between movies", config.movieEvery, 1..100) { open.update(config.copy(movieEvery = it)) })
        }
        add(
            stepLine("cooldown", "Minutes before a repeat", config.cooldownMinutes, 0..10_080, step = 30) {
                open.update(config.copy(cooldownMinutes = it))
            },
        )
        if (takesTurns && config.format != ChannelFormat.MOVIES.value) addAll(weightLines(open))
        addAll(zoneLines(editor, open))
        add(
            EditorLine(
                key = "blocks",
                text = "Blocks",
                detail = "Play certain titles at a fixed time",
                buttons = listOf(
                    EditorButton("Play between blocks", config.continuous) { open.update(config.copy(continuous = !config.continuous)) },
                    EditorButton("Add block") { open.update(config.copy(blocks = config.blocks + ChannelBlock(EVENING))) },
                ),
            ),
        )
        config.blocks.forEachIndexed { index, block -> addAll(blockLines(open, index, block, today, clock)) }
    }

/** Which shows come more often. Movies have their own rhythm. */
private fun Television.weightLines(open: ChannelDraft): List<EditorLine> {
    val config = open.config
    val shows = open.shows

    fun weightLine(show: ChannelPick): EditorLine {
        val weight = config.weights[show.id] ?: 1
        return stepLine("weight ${show.id}", show.title, weight, 1..MAX_WEIGHT, valueText = "$weight\u00d7") {
            val weights = if (it == 1) config.weights - show.id else config.weights + (show.id to it)
            open.update(config.copy(weights = weights))
        }
    }
    if (shows.isEmpty() && open.preview != null && !open.isPreviewOutdated) {
        return listOf(EditorLine(key = "weights", text = "Some shows more often", detail = "No shows play on this channel."))
    }
    if (shows.isEmpty() || !open.areShowsOpen) {
        val choose = EditorButton("Choose shows") {
            if (shows.isEmpty()) showPreview(open, tab = EditorTab.SCHEDULE) else open.openShows()
        }
        return listOf(EditorLine(key = "weights", text = "Some shows more often", buttons = listOf(choose))) +
            shows.filter { it.id in config.weights }.map(::weightLine)
    }
    return buildList {
        val done = EditorButton("Done") { open.areShowsOpen = false }
        add(EditorLine(key = "weights", text = "How often a show gets its turn", buttons = listOf(done)))
        shows.take(open.showLimit).mapTo(this, ::weightLine)
        if (shows.size > open.showLimit) {
            add(EditorLine(key = "more shows", buttons = listOf(EditorButton("Show more") { open.showLimit += CARDS })))
        }
    }
}

private fun Television.zoneLines(
    editor: ChannelEditor,
    open: ChannelDraft,
): List<EditorLine> {
    val config = open.config
    val query = open.zoneQuery
    val present = EditorLine(
        key = "zone",
        text = "Time zone: ${zoneName(config.zone)}",
        detail = "This device uses ${zoneName(timeZones.current)}. Blocks start by the clock above.".takeIf {
            config.zone !=
                timeZones.current
        },
        buttons = listOf(
            EditorButton(if (query == null) "Change" else "Done", spoken = if (query == null) "Change the time zone" else "Done") {
                open.zoneQuery = if (query == null) "" else null
            },
        ),
    )
    if (query == null) return listOf(present)
    val likely = listOf(timeZones.current, config.zone, editor.zone, "UTC").distinct()
    val all = if (query.isBlank()) likely else timeZones.all().filter { zoneName(it).contains(zoneName(query.trim()), ignoreCase = true) }
    val buttons = all.take(SHOWN_ZONES).map { zone ->
        EditorButton(zoneName(zone), zone == config.zone) {
            open.zoneQuery = null
            open.update(config.copy(zone = zone))
        }
    }
    val detail = when {
        all.isEmpty() -> "Nothing found"
        query.isBlank() -> "Search for a city to see more"
        all.size > SHOWN_ZONES -> "${all.size - SHOWN_ZONES} more"
        else -> null
    }
    return listOf(
        present,
        EditorLine(key = "zone search", field = EditorField("Find a city or time zone", query) { open.zoneQuery = it }),
        EditorLine(key = "zones", detail = detail, buttons = buttons),
    )
}

private fun blockLines(
    open: ChannelDraft,
    index: Int,
    block: ChannelBlock,
    today: LocalDate,
    clock: ClockText,
): List<EditorLine> {
    val config = open.config
    val number = index + 1
    val end = clock.ofMinute((block.startMinute + block.minutes) % DAY_MINUTES)
    val date = block.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun change(next: ChannelBlock) {
        open.update(config.copy(blocks = config.blocks.mapIndexed { i, other -> if (i == index) next else other }))
    }

    fun start(minute: Int) = change(block.copy(startMinute = minute.mod(DAY_MINUTES)))
    return buildList {
        add(
            EditorLine(
                key = "block $index",
                text = "Block $number: ${clock.ofMinute(block.startMinute)} – $end",
                detail = if (block.exact) null else "Starts after the program before it",
                buttons = listOf(
                    EditorButton("Exact start", block.exact, spoken = "Exact start, block $number") {
                        change(block.copy(exact = !block.exact))
                    },
                    EditorButton("Remove", spoken = "Remove block $number") {
                        open.update(config.copy(blocks = config.blocks.filterIndexed { i, _ -> i != index }))
                    },
                ),
            ),
        )
        add(
            EditorLine(
                key = "block $index start",
                text = "Start: ${clock.ofMinute(block.startMinute)}",
                buttons = listOf(
                    EditorButton("\u2212 1 h", spoken = "One hour earlier") { start(block.startMinute - 60) },
                    EditorButton("\u2212 5 min", spoken = "Five minutes earlier") { start(block.startMinute - 5) },
                    EditorButton("+ 5 min", spoken = "Five minutes later") { start(block.startMinute + 5) },
                    EditorButton("+ 1 h", spoken = "One hour later") { start(block.startMinute + 60) },
                ),
            ),
        )
        add(
            stepLine("block $index length", "Length", block.minutes, 15..DAY_MINUTES, step = 15, valueText = "${block.minutes} min") {
                change(block.copy(minutes = it))
            },
        )
        add(
            EditorLine(
                key = "block $index repeat",
                detail = if (block.date == null) null else "Replaces the weekly blocks that overlap it on that day",
                buttons = listOf(
                    EditorButton("Every week", block.date == null) { change(block.copy(date = null)) },
                    EditorButton("One time only", block.date != null) {
                        if (block.date == null) change(block.copy(date = today.plus(1, DateTimeUnit.DAY).toString()))
                    },
                ),
            ),
        )
        if (block.date == null) {
            val days = DayOfWeek.entries.map { day ->
                val value = day.ordinal + 1
                EditorButton(day.shortLabel, value in block.days) { change(block.copy(days = block.days.toggle(value))) }
            }
            add(EditorLine(key = "block $index days", buttons = days))
        } else {
            val shown = date ?: today
            add(
                EditorLine(
                    key = "block $index date",
                    text = "Day: ${shown.toCalendarDay(today)}",
                    buttons = DATE_STEPS.map { (days, label) ->
                        EditorButton(label) {
                            change(block.copy(date = maxOf(shown.plus(days, DateTimeUnit.DAY), today).toString()))
                        }
                    },
                ),
            )
        }
        val titles = (config.include + block.titles).distinct()
        val buttons = titles.map { id ->
            EditorButton(open.names[id] ?: GONE, id in block.titles) { change(block.copy(titles = block.titles.toggle(id).toList())) }
        }
        val detail = if (titles.isEmpty()) {
            "Plays everything on this channel. Include titles under Content to choose some of them."
        } else {
            "Everything on this channel when none is chosen"
        }
        add(EditorLine(key = "block $index titles", text = "Titles in this block", detail = detail, buttons = buttons))
    }
}

private fun Television.detailLines(
    editor: ChannelEditor,
    open: ChannelDraft,
): List<EditorLine> =
    buildList {
        val config = open.config
        add(nameLine(open))
        add(EditorLine(key = "number", field = EditorField("Number", config.number) { open.update(config.copy(number = it)) }))
        add(EditorLine(key = "logo", field = EditorField("Logo text", config.logo) { open.update(config.copy(logo = it)) }))
        add(EditorLine(key = "group", field = EditorField("Group in the guide", config.group) { open.update(config.copy(group = it)) }))
        add(
            EditorLine(
                key = "audience",
                text = "Who can watch",
                detail = "The libraries and ratings that a profile may see still count",
                buttons = listOf(
                    EditorButton("Everyone", config.shared) { open.update(config.copy(shared = true, viewers = emptySet())) },
                    EditorButton("Only some", !config.shared) { open.update(config.copy(shared = false)) },
                ),
            ),
        )
        val owner = editor.owners[config.id]
        val others = editor.profiles.filter { (id, name) -> if (owner == null) id != editor.userId else name != owner }
        if (!config.shared && others.isNotEmpty()) {
            val buttons = others.map { (id, name) ->
                EditorButton(name, id in config.viewers) { open.update(config.copy(viewers = config.viewers.toggle(id))) }
            }
            add(EditorLine(key = "viewers", text = "Share with", detail = "${owner ?: "You"} can always watch it", buttons = buttons))
        }
        add(switchLine("watermark", "Show the logo while watching", config.watermark) { open.update(config.copy(watermark = it)) })
        if (config.id.isNotEmpty()) {
            add(EditorLine(key = "delete", buttons = listOf(EditorButton("Delete channel") { askToDelete(open) })))
        }
    }

private fun Television.previewLines(
    open: ChannelDraft,
    clock: ClockText,
): List<EditorLine> =
    buildList {
        val config = open.config
        val result = open.preview
        // While a new one is loaded, everything stays where it is.
        if (result == null || (open.isPreviewOutdated && !isBusy)) {
            add(
                EditorLine(
                    key = "outdated",
                    text = "The channel has changed.",
                    buttons = listOf(EditorButton("Update preview") { showPreview(open) }),
                ),
            )
        }
        if (result == null) return@buildList
        val repeat = result.firstRepeat?.let { "First repeat: ${it.toDay(today)}, ${clock.at(it)}" } ?: "No repeats this week"
        add(EditorLine(key = "summary", text = "${result.matches.size.titles()} · ${result.hours} hours · $repeat"))
        if (config.zone != timeZones.current) {
            val text = "Times are for this device (${zoneName(timeZones.current)}). Blocks start by the clock of ${zoneName(config.zone)}."
            add(EditorLine(key = "zone note", detail = text))
        }
        if (result.programs.none { it.actions.isNotEmpty() }) {
            add(EditorLine(key = "nothing", text = "Nothing plays yet. Include titles or remove filters before you save the channel."))
        }
        if (result.omitted.isNotEmpty()) {
            val more = result.omitted.size - SHOWN_OMITTED
            val names = result.omitted.take(SHOWN_OMITTED).joinToString() + if (more > 0) " and $more more" else ""
            add(EditorLine(key = "omitted", text = "Never played, because no block is long enough", detail = names))
        }
        if (result.added.isNotEmpty()) add(EditorLine(key = "added", text = "New with this template", detail = result.added.joinToString()))
        if (result.removed.isNotEmpty()) {
            add(EditorLine(key = "removed", text = "No longer in this template", detail = result.removed.joinToString()))
        }
        val days = result.programs.groupBy { it.start.toDay(today) }
        val day = open.day.takeIf { it < days.size } ?: 0
        val dayButtons = days.keys.mapIndexed { index, label -> EditorButton(label, index == day) { open.day = index } }
        add(EditorLine(key = "days", buttons = dayButtons))
        days.values.elementAtOrNull(day)?.forEach { program ->
            val text = listOfNotNull(program.title, program.episode).joinToString(" · ")
            add(EditorLine(key = "program ${program.start}", text = text, detail = program.timeText(clock)))
        }
        if (result.matches.isNotEmpty()) add(EditorLine(key = "matches", text = "Why they match", isHeading = true))
        result.matches.forEach { match ->
            add(
                EditorLine(
                    key = "match ${match.id}",
                    text = match.title,
                    detail = match.reason,
                    buttons = listOf(
                        EditorButton("Exclude", spoken = "Exclude ${match.title}") {
                            open.update(config.copy(exclude = config.exclude + match.id, include = config.include - match.id))
                            showPreview(open)
                        },
                    ),
                ),
            )
        }
    }
