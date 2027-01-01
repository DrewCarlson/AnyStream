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
package anystream.service.rename

import anystream.db.MediaLinkDao
import anystream.db.RenameDao
import anystream.di.ServerScope
import anystream.json
import anystream.models.ContentAccess
import anystream.models.LibraryRename
import anystream.models.UserId
import anystream.models.api.RENAME_PAGE_SIZE
import anystream.models.api.RenameFilter
import anystream.models.api.RenameItem
import anystream.models.api.RenameKind
import anystream.models.api.RenamePage
import anystream.models.api.RenameRequest
import anystream.models.api.RenameReview
import anystream.models.api.RenameRun
import anystream.models.api.RenameScope
import anystream.models.api.RenameSelection
import anystream.models.api.RenameTab
import anystream.models.api.RenameToken
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.nio.file.FileSystem
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private fun token() = UUID.randomUUID().toString()

private const val EXPIRED = "This preview has changed or expired. Find changes again."

private class Draft(
    val owner: UserId,
    val inventory: Inventory,
    val created: Long,
) {
    val id = token()
    val selected = mutableSetOf<String>()
    val edits = mutableMapOf<String, String>()
    val lock = Mutex()
    var revision = 0
    var reviewed: String? = null

    private val items = inventory.candidates.values
        .map { it.item }
        .sortedWith(compareBy(RenameItem::group, RenameItem::path, RenameItem::kind))

    private fun matching(filter: RenameFilter) =
        items.filter {
            (if (filter.selectedOnly) it.key in selected else it.tab == filter.tab) &&
                (filter.group == null || it.group == filter.group) &&
                (filter.query.isBlank() || listOf(it.title, it.path, it.proposed).any { text -> text.contains(filter.query, true) })
        }

    fun update(request: RenameRequest) {
        ensureRename(revision == request.revision, EXPIRED)
        val keys = request.keys
        val rows = keys.map { inventory.candidates[it] ?: throw RenameProblem(EXPIRED) }
        when (request.selection) {
            null -> {
                return
            }

            RenameSelection.INCLUDE -> {
                ensureRename(rows.all { it.item.tab == RenameTab.READY || it.item.key in edits }, CHANGED)
                selected += keys
            }

            RenameSelection.EXCLUDE -> {
                selected -= keys
            }

            RenameSelection.CLEAR -> {
                selected.clear()
            }

            RenameSelection.ALL_MATCHING_FILES -> {
                matching(request.filter)
                    .filter { it.tab == RenameTab.READY && it.kind == RenameKind.VIDEO }
                    .mapTo(selected) { it.key }
            }

            RenameSelection.EDIT -> {
                val row = rows.singleOrNull() ?: throw RenameProblem(EXPIRED)
                val name = request.name.orEmpty()
                ensureRename(
                    row.item.canEdit && safeName(name),
                    "Use a single file or folder name without slashes.",
                )
                ensureRename(name != row.path.name, "Choose a different name or reset this suggestion.")
                if (row.item.kind == RenameKind.VIDEO) {
                    ensureRename(name.endsWith(".${row.path.extension}"), "Keep the .${row.path.extension} extension.")
                }
                edits[row.item.key] = name
                selected += row.item.key
            }

            RenameSelection.RESET -> {
                keys.forEach(edits::remove)
                selected -= keys
            }
        }
        revision++
        reviewed = null
    }

    fun page(
        filter: RenameFilter,
        supported: Boolean,
    ): RenamePage {
        val found = matching(filter)
        val visible = found
            .drop(filter.offset.coerceAtLeast(0))
            .take(RENAME_PAGE_SIZE)
            .map { row -> edits[row.key]?.let { row.copy(proposed = it) } ?: row }
        val files = found.filter { it.kind == RenameKind.VIDEO && it.tab == RenameTab.READY }
        return RenamePage(
            id,
            revision,
            inventory.renderer.mode,
            inventory.renderer.rules,
            visible,
            items.groupingBy { it.tab }.eachCount(),
            found.size,
            visible.map { it.key }.filter { it in selected }.toSet(),
            selected.size,
            files.size,
            files.count { it.key in selected },
            UNSUPPORTED.takeUnless { supported },
        )
    }
}

private class Review(
    val owner: UserId,
    val groups: List<Manifest>,
    val created: Long,
    val draft: Draft? = null,
) {
    val id = token()
    val changes = groups.flatMap { it.changes() }

    fun page(offset: Int): RenameReview {
        val folders = changes.count { it.folder }
        return RenameReview(id, changes.drop(offset).take(RENAME_PAGE_SIZE), changes.size - folders, folders, offset, draft == null)
    }
}

private class Run(
    val owner: UserId,
    initial: RenameRun,
) {
    @Volatile var state = initial

    @Volatile var stop = false
}

@SingleIn(ServerScope::class)
@Inject
class RenamePlans(
    private val inventory: RenameInventory,
    private val executor: RenameExecutor,
    private val dao: RenameDao,
    private val media: MediaLinkDao,
    private val fs: FileSystem,
    private val clock: Clock,
    private val scope: CoroutineScope,
) {
    private val drafts = ConcurrentHashMap<String, Draft>()
    private val reviews = ConcurrentHashMap<String, Review>()
    private val runs = ConcurrentHashMap<String, Run>()
    private val logger = LoggerFactory.getLogger(RenamePlans::class.java)

    private fun now() = clock.now().toEpochMilliseconds()

    private fun cutoff() = now() - 30.days.inWholeMilliseconds

    suspend fun start(
        owner: UserId,
        access: ContentAccess,
        request: RenameScope,
    ): RenamePage {
        val oldest = now() - 1.days.inWholeMilliseconds
        drafts.values.removeIf { it.created < oldest || (it.owner == owner && it.inventory.scope == request) }
        reviews.values.removeIf { it.created < oldest || it.draft?.let { draft -> draft.id !in drafts.keys } == true }
        runs.values.removeIf { it.state.finished && it.state.startedAt < cutoff() }
        dao.prune(cutoff())
        val draft = Draft(owner, inventory.read(request, access), now())
        drafts.values
            .filter { it.owner == owner }
            .sortedByDescending { it.created }
            .drop(7)
            .forEach { drafts.remove(it.id) }
        drafts[draft.id] = draft
        return draft.page(RenameFilter(), executor.supported)
    }

    private fun draft(
        owner: UserId,
        request: RenameRequest,
    ): Draft =
        drafts[request.plan]?.takeIf { it.owner == owner && it.created >= now() - 1.days.inWholeMilliseconds }
            ?: throw RenameProblem(EXPIRED)

    suspend fun page(
        owner: UserId,
        request: RenameRequest,
    ): RenamePage {
        val draft = draft(owner, request)
        return draft.lock.withLock {
            val previous = draft.reviewed
            draft.update(request)
            if (previous != null && previous != draft.reviewed) reviews.remove(previous)
            draft.page(request.filter, executor.supported)
        }
    }

    suspend fun review(
        owner: UserId,
        request: RenameRequest,
    ): RenameReview {
        val draft = draft(owner, request)
        return draft.lock.withLock {
            ensureRename(draft.revision == request.revision, EXPIRED)
            val groups = draft.inventory.manifests(draft.selected, draft.edits)
            draft.reviewed?.let(reviews::remove)
            val review = Review(owner, groups, now(), draft)
            reviews[review.id] = review
            draft.reviewed = review.id
            review.page(0)
        }
    }

    private fun reviewFor(
        owner: UserId,
        id: String,
    ): Review =
        reviews[id]?.takeIf { it.owner == owner && it.created >= now() - 1.days.inWholeMilliseconds }
            ?: throw RenameProblem(EXPIRED)

    fun changes(
        owner: UserId,
        request: RenameToken,
    ): RenameReview = reviewFor(owner, request.token).page(request.offset.coerceAtLeast(0))

    suspend fun apply(
        owner: UserId,
        id: String,
    ): RenameRun {
        runs[id]?.takeIf { it.owner == owner }?.let { return it.state }
        val review = reviewFor(owner, id)
        ensureRename(executor.supported, UNSUPPORTED)
        review.draft?.let { draft ->
            draft.lock.withLock {
                ensureRename(draft.reviewed == id && drafts[draft.id] === draft, EXPIRED)
                inventory.validate(draft.inventory, review.groups)
                draft.reviewed = null
            }
        }
        val run = Run(owner, RenameRun(id, review.groups.size, startedAt = now()))
        runs.putIfAbsent(id, run)?.let { return it.state }
        scope.launch(Dispatchers.IO) {
            try {
                for ((index, group) in review.groups.withIndex()) {
                    if (run.stop) break
                    run.state = run.state.copy(activePath = group.entries.first().from)
                    val row = LibraryRename("$id/$index", owner.value, run.state.startedAt, json.encodeToString(group), false)
                    try {
                        executor.apply(row, group)
                        run.state = run.state.copy(completed = run.state.completed + 1)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logger.warn("Couldn't apply library rename {}", row.token, e)
                        val reason = (e as? RenameProblem)?.message ?: "Couldn't rename these files. Check the folder and try again."
                        run.state = run.state.copy(issues = run.state.issues + "${group.entries.first().from} — $reason")
                    }
                }
            } finally {
                run.state = run.state.copy(
                    finished = true,
                    activePath = null,
                    canUndo = run.state.completed > 0 && review.draft != null,
                    stopped = run.stop,
                )
            }
        }
        return run.state
    }

    fun status(
        owner: UserId,
        id: String,
        stop: Boolean,
    ): RenameRun {
        val run = runs[id]?.takeIf { it.owner == owner } ?: throw RenameProblem(EXPIRED)
        if (stop) run.stop = true
        return run.state
    }

    suspend fun history(owner: UserId): List<RenameRun> {
        val saved = dao.history(owner, cutoff()).groupBy { it.token.substringBefore('/') }.map { (id, rows) ->
            val done = rows.filter { it.committed == true }
            val issues = rows.filter { it.committed != true }.map { row ->
                "Check recovery for " + json
                    .decodeFromString<Manifest>(row.manifest)
                    .entries
                    .first()
                    .from
            }
            RenameRun(
                id,
                rows.size,
                done.size,
                issues,
                finished = true,
                canUndo = done.isNotEmpty() && !json.decodeFromString<Manifest>(done.first().manifest).undo,
                startedAt = rows.first().started,
            )
        }
        return (
            runs.values
                .filter {
                    it.owner == owner
                }.map { it.state } + saved
        ).distinctBy { it.token }.sortedByDescending { it.startedAt }
    }

    suspend fun undo(
        owner: UserId,
        id: String,
    ): RenameReview {
        val saved = dao.history(owner, cutoff()).filter { it.token.substringBefore('/') == id && it.committed == true }
        ensureRename(saved.isNotEmpty() && runs[id]?.state?.finished != false, EXPIRED)
        val groups = saved.map { row ->
            val group = json.decodeFromString<Manifest>(row.manifest)
            ensureRename(!group.undo, EXPIRED)
            val root = fs.getPath(group.root.filePath)
            val links = group.entries
                .mapNotNull { it.link?.id }
                .chunked(500)
                .flatMap { media.findByIds(it) }
                .associateBy { it.id }
            val entries = group.entries.map { entry ->
                val path = root.resolve(entry.to)
                path.checkParent(root)
                val original = root.resolve(entry.from)
                if (!Files.notExists(original, NOFOLLOW_LINKS)) {
                    ensureRename(original.comparisonKey() == path.comparisonKey() && Files.isSameFile(original, path), OCCUPIED)
                }
                val link = entry.link?.let { links[it.id] ?: throw RenameProblem(CHANGED) }
                ensureRename(path.identity() == entry.identity && (link == null || link.filePath == path.toString()), CHANGED)
                entry.copy(from = entry.to, to = entry.from, link = link)
            }
            group.copy(entries = entries, moves = group.moves.asReversed().map(Move::inverse), create = emptyList(), undo = true)
        }
        val review = Review(owner, groups, now())
        reviews[review.id] = review
        return review.page(0)
    }
}
