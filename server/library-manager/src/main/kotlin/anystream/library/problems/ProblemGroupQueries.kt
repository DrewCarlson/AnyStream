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
package anystream.library.problems

import anystream.db.LibraryDao
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.media.file.TvFileNameParser
import anystream.media.file.folderLabel
import anystream.media.file.seasonBehindTitle
import anystream.models.Descriptor
import anystream.models.Directory
import anystream.models.DirectoryId
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.Stage
import anystream.models.api.ProblemFileEpisode
import anystream.models.api.ProblemFileView
import anystream.models.api.ProblemGroupDetailView
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupTitle
import anystream.models.api.ProblemGroupView
import anystream.models.api.ProblemSectionView
import anystream.models.api.fileNameOf
import anystream.models.api.isDiscPath
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.name
import org.jooq.impl.SQLDataType

/** A folder directly below one of a library, with the files of a show for example, or a library folder with all of its files. */
data class ProblemFolder(
    val directory: Directory,
    val library: Library,
)

internal data class FileProblem(
    val code: ProblemCode,
    val stage: Stage,
    val message: String?,
    val retryAt: Long?,
)

/** @property titleId The show, movie or other title of the file. */
internal data class ProblemFile(
    val id: MediaLinkId,
    val directoryId: DirectoryId,
    val path: String,
    val titleId: MetadataId?,
    val problems: List<FileProblem>,
    val isProcessing: Boolean,
) {
    /** Uncertain matches only have to be confirmed. */
    val isUnfinished: Boolean get() = problems.any { it.code != ProblemCode.UNCERTAIN_MATCH }
}

/** Files with a problem by the folder below the library that they are in, which is one per show or title. */
@SingleIn(ServerScope::class)
@Inject
class ProblemGroupQueries(
    private val db: DSLContext,
    private val libraryDao: LibraryDao,
) {
    private val episodeParser = TvFileNameParser()

    /** Those with the most files first, limited to a library, a library folder or a problem. */
    suspend fun list(
        libraryId: LibraryId? = null,
        rootId: DirectoryId? = null,
        problem: ProblemCode? = null,
        limit: Int = 25,
        offset: Int = 0,
        now: Long = System.currentTimeMillis(),
    ): ProblemGroupListView {
        val codes = problem?.let(::listOf) ?: ATTENTION_CODES
        val conditions = listOfNotNull(
            libraryId?.let { "AND folder.library_id = ?" to it.value },
            rootId?.let { "AND folder.id = ?" to it.value },
        )
        val bindings = listOf<Any>(now, now, now) + conditions.map { it.second } + listOf(limit, offset)
        val counts = codes.associateWith { field(name("files_${it.name}"), SQLDataType.INTEGER) }
        val rows = db
            .resultQuery(listQuery(codes, conditions.joinToString(" ") { it.first }), *bindings.toTypedArray())
            .coerce(LIST_FIELDS + counts.values)
            .fetchAsync()
            .await()
        val libraries = libraryDao.fetchLibraries().associateBy { it.id }
        val seasons = seasonsOf(
            rows
                .filter { libraries[it.get(LIBRARY_ID)]?.mediaKind == MediaKind.TV }
                .flatMap { it.get(SEASON_IDS).orEmpty().split(',') }
                .filter(String::isNotEmpty),
        )
        val titles = findTitles(
            rows.map { row ->
                TitleHints(
                    groupId = row.get(GROUP_ID),
                    isShow = libraries[row.get(LIBRARY_ID)]?.mediaKind == MediaKind.TV,
                    titleId = row.get(TITLE_ID),
                    messages = listOfNotNull(row.get(FIRST_MESSAGE), row.get(LAST_MESSAGE)),
                )
            },
        )
        val groups = rows.mapIndexedNotNull { index, row ->
            val library = libraries[row.get(LIBRARY_ID)] ?: return@mapIndexedNotNull null
            val files = row.get(FILES) ?: 0
            ProblemGroupView(
                name = fileNameOf(row.get(PATH).orEmpty()),
                libraryId = library.id,
                libraryName = library.name,
                mediaKind = library.mediaKind,
                files = files,
                problems = counts.mapValues { (_, count) -> row.get(count) ?: 0 }.filterValues { it > 0 },
                directoryId = row.get(GROUP_ID),
                mediaLinkId = row.get(FILE_ID).takeIf { files == 1 },
                processing = row.get(PROCESSING) ?: 0,
                seasons = row
                    .get(SEASON_IDS)
                    .orEmpty()
                    .split(',')
                    .mapNotNull { seasons[it] }
                    .distinct()
                    .sorted(),
                title = titles[index],
                retryAt = row.get(RETRY_AT),
            )
        }
        val total = rows.firstOrNull()?.get(TOTAL) ?: 0
        return ProblemGroupListView(
            groups = groups,
            total = total,
            files = rows.firstOrNull()?.get(TOTAL_FILES) ?: 0,
            nextOffset = (offset + rows.size).takeIf { rows.isNotEmpty() && it < total },
        )
    }

    /** Null for library folders too, as they don't belong to one title. */
    suspend fun findFolder(id: DirectoryId): ProblemFolder? {
        val directory = libraryDao.fetchDirectory(id)?.takeIf { it.parentId != null } ?: return null
        return ProblemFolder(directory, libraryDao.fetchLibrary(directory.libraryId) ?: return null)
    }

    /** All library folders, or those of a library or the one with this [id]. */
    internal suspend fun findRoots(
        libraryId: LibraryId?,
        id: DirectoryId?,
    ): List<ProblemFolder> {
        val libraries = libraryDao.fetchLibraries().associateBy { it.id }
        return libraryDao
            .fetchLibraryRootDirectories(libraryId)
            .filter { id == null || it.id == id }
            .mapNotNull { root -> libraries[root.libraryId]?.let { ProblemFolder(root, it) } }
    }

    suspend fun detail(
        folder: ProblemFolder,
        now: Long = System.currentTimeMillis(),
    ): ProblemGroupDetailView {
        val (directory, library) = folder
        val all = findFiles(folder, section = null, now)
        val files = all.filter { it.problems.isNotEmpty() }
        val messages = files.flatMap { it.problems }.mapNotNull { it.message }
        val title = findTitles(listOf(TitleHints(directory.id, library.mediaKind == MediaKind.TV, titleId = null, messages))).single()
        val sections = all
            .groupBy { sectionOf(folder, it) }
            .mapValues { (_, ofSection) -> ofSection to ofSection.filter { it.problems.isNotEmpty() } }
            .filterValues { (_, affected) -> affected.isNotEmpty() }
            .toList()
            .sortedWith(compareBy({ it.first.season ?: Int.MAX_VALUE }, { it.first.key }))
        return ProblemGroupDetailView(
            group = ProblemGroupView(
                name = fileNameOf(directory.filePath),
                libraryId = library.id,
                libraryName = library.name,
                mediaKind = library.mediaKind,
                files = files.size,
                problems = countProblems(files),
                directoryId = directory.id,
                mediaLinkId = files.singleOrNull()?.id,
                processing = files.count { it.isProcessing },
                seasons = sections.mapNotNull { (section, _) -> section.season }.distinct(),
                title = title,
                retryAt = files
                    .flatMap { it.problems }
                    .mapNotNull { it.retryAt }
                    .filter { it > now }
                    .minOrNull(),
            ),
            path = directory.filePath,
            filesTotal = all.size,
            sections = sections.map { (section, ofSection) ->
                val (inSection, affected) = ofSection
                ProblemSectionView(
                    key = section.key,
                    name = section.name,
                    files = affected.size,
                    unfinished = affected.count { it.isUnfinished },
                    filesTotal = inSection.size,
                    problems = countProblems(affected),
                    processing = affected.count { it.isProcessing },
                    isOneSeason = isOneSeason(folder, inSection),
                )
            },
        )
    }

    /** The files with a problem in a [section], or in the whole [folder]. */
    suspend fun files(
        folder: ProblemFolder,
        section: String?,
        now: Long = System.currentTimeMillis(),
    ): List<ProblemFileView> {
        val files = findFiles(folder, section, now).filter { it.problems.isNotEmpty() }
        val titles = files
            .mapNotNull { it.titleId }
            .distinct()
            .chunked(TITLE_BATCH_SIZE)
            .flatMap { ids -> db.selectFrom(METADATA).where(METADATA.ID.`in`(ids)).awaitInto<Metadata>() }
            .associate { it.id to it.title }
        val episodes = files
            .map { it.id }
            .chunked(TITLE_BATCH_SIZE)
            .flatMap { findEpisodes(it) }
            .toMap()
        return files.map { file ->
            ProblemFileView(
                mediaLinkId = file.id,
                fileName = fileNameOf(file.path),
                problems = file.problems.map { it.code }.distinct(),
                title = titles[file.titleId],
                message = file.problems.firstNotNullOfOrNull { it.message },
                isProcessing = file.isProcessing,
                episode = episodes[file.id],
                isDisc = isDiscPath(file.path),
            )
        }
    }

    private suspend fun findEpisodes(files: List<MediaLinkId>): List<Pair<MediaLinkId, ProblemFileEpisode>> =
        db
            .select(MEDIA_LINK.ID, METADATA.PARENT_INDEX, METADATA.INDEX, METADATA.TITLE)
            .from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .where(MEDIA_LINK.ID.`in`(files), METADATA.MEDIA_TYPE.eq(MediaType.TV_EPISODE))
            .fetchAsync()
            .await()
            .mapNotNull { (id, season, number, title) ->
                id!! to ProblemFileEpisode(season ?: return@mapNotNull null, number ?: return@mapNotNull null, title)
            }

    /**
     * All files that can be played or have a problem, by path. Those of another library folder in this one are left out.
     *
     * @param problem Only finds the files with it, without their other problems.
     */
    internal suspend fun findFiles(
        folder: ProblemFolder,
        section: String?,
        now: Long,
        problem: ProblemCode? = null,
    ): List<ProblemFile> {
        val base = folder.directory.filePath.trimEnd('/', '\\')
        val separator = separatorOf(base)
        val nestedRoots = libraryDao
            .fetchLibraryRootDirectories()
            .filter { it.id != folder.directory.id }
            .map { it.filePath.trimEnd('/', '\\') }
            .filter { it.startsWith("$base$separator") }
        return db
            .resultQuery(filesQuery(problem), now, now, "$base$separator", "$base${separator + 1}")
            .coerce(FILE_ID, FOLDER_ID, PATH, TITLE_ID, CODE, STAGE, MESSAGE, RETRY_AT, PROCESSING)
            .fetchAsync()
            .await()
            .filter { row ->
                val path = row.get(PATH).orEmpty()
                nestedRoots.none { path == it || path.startsWith("$it$separator") }
            }.groupBy { it.get(FILE_ID)!! }
            .map { (id, rows) ->
                ProblemFile(
                    id = id,
                    directoryId = rows.first().get(FOLDER_ID)!!,
                    path = rows.first().get(PATH).orEmpty(),
                    titleId = rows.first().get(TITLE_ID),
                    problems = rows.mapNotNull { row ->
                        val code = row.get(CODE)?.let(ProblemCode::valueOf) ?: return@mapNotNull null
                        FileProblem(code, Stage.valueOf(row.get(STAGE)!!), row.get(MESSAGE), row.get(RETRY_AT))
                    },
                    isProcessing = rows.any { it.get(PROCESSING) == 1 },
                )
            }.filter { section == null || sectionOf(folder, it).key == section }
    }

    /** Whether no two [files] have the same episode number in different seasons. */
    internal fun isOneSeason(
        folder: ProblemFolder,
        files: List<ProblemFile>,
    ): Boolean {
        val separator = separatorOf(folder.directory.filePath)
        val prefix = folder.directory.filePath
            .trimEnd('/', '\\')
            .length + 1
        return files
            .map { file ->
                val names = file.path.drop(prefix).split(separator)
                seasonOfFile(names.last())
                    ?: names.dropLast(1).asReversed().firstNotNullOfOrNull(::seasonOf)
                    // Without any season, only files next to each other can't have the same number.
                    ?: file.directoryId
            }.distinct()
            .size == 1
    }

    private fun seasonOfFile(name: String): Int? = episodeParser.parseFile(name.substringBeforeLast('.'))?.seasonNumber

    private data class Section(
        val key: String,
        val name: String,
        val season: Int?,
    )

    /** The folder in the group, or for files next to these the season in their name. */
    private fun sectionOf(
        folder: ProblemFolder,
        file: ProblemFile,
    ): Section {
        val base = folder.directory.filePath.trimEnd('/', '\\')
        val isShow = folder.library.mediaKind == MediaKind.TV
        val path = file.path.drop(base.length + 1)
        val subfolder = path.substringBefore(separatorOf(base), "")
        if (subfolder.isNotEmpty()) return Section("$subfolder/", subfolder, if (isShow) seasonOf(subfolder) else null)
        val season = if (isShow) seasonOfFile(path) else null
        return when (season) {
            null -> Section("files", "Files", null)
            0 -> Section("s0", "Specials", 0)
            else -> Section("s$season", "Season $season", season)
        }
    }

    private fun countProblems(files: List<ProblemFile>): Map<ProblemCode, Int> =
        files.flatMap { file -> file.problems.map { it.code }.distinct() }.groupingBy { it }.eachCount()

    private suspend fun seasonsOf(directoryIds: List<String>): Map<String, Int> {
        if (directoryIds.isEmpty()) return emptyMap()
        return db
            .select(DIRECTORY.ID, DIRECTORY.FILE_PATH)
            .from(DIRECTORY)
            .where(DIRECTORY.ID.`in`(directoryIds.map(::DirectoryId)))
            .fetchAsync()
            .await()
            .mapNotNull { (id, path) -> seasonOf(fileNameOf(path.orEmpty()))?.let { id!!.value to it } }
            .toMap()
    }

    private fun seasonOf(folderName: String): Int? = folderLabel(folderName, season = null)?.season ?: seasonBehindTitle(folderName)

    private class TitleHints(
        val groupId: DirectoryId?,
        val isShow: Boolean,
        val titleId: MetadataId?,
        val messages: List<String>,
    )

    /**
     * The title of most files in a folder, or the show whose episodes are missing. Only shows have to be the same for
     * most files instead of all, as other folders can contain several titles.
     */
    private suspend fun findTitles(groups: List<TitleHints>): List<ProblemGroupTitle?> {
        val folderIds = groups.mapNotNull { it.groupId?.value }
        val counts = if (folderIds.isEmpty()) {
            emptyMap()
        } else {
            db
                .resultQuery(titlesQuery(folderIds.size), *folderIds.toTypedArray())
                .coerce(GROUP_ID, TITLE_ID, FILES)
                .fetchAsync()
                .await()
                .groupBy({ it.get(GROUP_ID)!! }, { it.get(TITLE_ID)!! to (it.get(FILES) ?: 0) })
        }
        val ids = groups.map { group ->
            val titles = counts[group.groupId].orEmpty()
            val (mostFrequent, files) = titles.maxByOrNull { it.second } ?: (group.titleId to 1)
            val shows = group.messages.mapNotNull { MISSING_EPISODE.find(it)?.groupValues?.get(1) }.distinct()
            when {
                group.isShow && mostFrequent == null -> shows.singleOrNull()
                group.isShow -> mostFrequent?.value.takeIf { titles.isEmpty() || files * 2 > titles.sumOf { it.second } }
                else -> mostFrequent?.value.takeIf { titles.size <= 1 }
            }
        }
        val known = ids.filterNotNull().distinct().ifEmpty { return ids.map { null } }
        val titles = db
            .selectFrom(METADATA)
            .where(METADATA.ID.`in`(known.map(::MetadataId)).or(METADATA.REMOTE_ID.`in`(known)))
            .awaitInto<Metadata>()
        return ids.map { id ->
            titles.firstOrNull { it.id.value == id || (id != null && it.remoteId == id) }?.let {
                ProblemGroupTitle(
                    metadataId = it.id,
                    title = it.title.orEmpty(),
                    year = it.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.year,
                    remoteId = it.remoteId,
                )
            }
        }
    }

    private companion object {
        const val TITLE_BATCH_SIZE = 500
        val MEDIA_FILES = Descriptor.entries.filter { it.isMediaFileLink() }.joinToString(prefix = "(", postfix = ")") { "${it.ordinal}" }
        val ATTENTION_CODES = ProblemCode.entries.filter { it.needsAttention }

        // The types of these can't be read from the database.
        val GROUP_ID: Field<DirectoryId?> = field(name("group_id"), DIRECTORY.ID.dataType)
        val FOLDER_ID: Field<DirectoryId?> = field(name("folder_id"), DIRECTORY.ID.dataType)
        val LIBRARY_ID: Field<LibraryId?> = field(name("library_id"), DIRECTORY.LIBRARY_ID.dataType)
        val FILE_ID: Field<MediaLinkId?> = field(name("file_id"), MEDIA_LINK.ID.dataType)
        val TITLE_ID: Field<MetadataId?> = field(name("title_id"), METADATA.ID.dataType)
        val PATH: Field<String?> = field(name("path"), SQLDataType.CLOB)
        val FILES: Field<Int?> = field(name("files"), SQLDataType.INTEGER)
        val PROCESSING: Field<Int?> = field(name("processing"), SQLDataType.INTEGER)
        val SEASON_IDS: Field<String?> = field(name("season_ids"), SQLDataType.CLOB)
        val FIRST_MESSAGE: Field<String?> = field(name("first_message"), SQLDataType.CLOB)
        val LAST_MESSAGE: Field<String?> = field(name("last_message"), SQLDataType.CLOB)
        val RETRY_AT: Field<Long?> = field(name("retry_at"), SQLDataType.BIGINT)
        val TOTAL: Field<Int?> = field(name("total"), SQLDataType.INTEGER)
        val TOTAL_FILES: Field<Int?> = field(name("total_files"), SQLDataType.INTEGER)
        val CODE: Field<String?> = field(name("code"), SQLDataType.CLOB)
        val STAGE: Field<String?> = field(name("stage"), SQLDataType.CLOB)
        val MESSAGE: Field<String?> = field(name("message"), SQLDataType.CLOB)

        /** What [listQuery] returns before the number of files with each problem. */
        val LIST_FIELDS: List<Field<*>> = listOf(
            GROUP_ID,
            LIBRARY_ID,
            FILE_ID,
            PATH,
            FILES,
            PROCESSING,
            SEASON_IDS,
            TITLE_ID,
            FIRST_MESSAGE,
            LAST_MESSAGE,
            RETRY_AT,
            TOTAL,
            TOTAL_FILES,
        )

        fun separatorOf(path: String): Char = if ('\\' in path && '/' !in path) '\\' else '/'

        fun List<ProblemCode>.toSql() = joinToString(prefix = "(", postfix = ")") { "'${it.name}'" }

        /**
         * Whether a job of the file runs or can start, others wait for their next attempt or for that of another job. When
         * only the information or images of the title are missing, that is a job of the title.
         */
        const val IS_PROCESSING = """
            EXISTS (
                SELECT 1 FROM job LEFT JOIN job AS parent ON parent.id = job.parent_job_id
                WHERE (
                        (job.target_kind = 'MEDIA_LINK' AND job.target_id = file.id) OR (
                            job.target_kind = 'METADATA' AND job.target_id = coalesce(file.root_metadata_id, file.metadata_id)
                            AND problem.stage IN ('REFRESH_METADATA', 'FETCH_IMAGE')
                        )
                    ) AND (
                        job.state = 'RUNNING' OR (
                            job.state = 'PENDING' AND job.next_attempt_at <= ?
                            AND NOT coalesce(parent.state = 'PENDING' AND parent.next_attempt_at > ?, 0)
                        )
                    )
            )
        """

        /**
         * Starts from the files with a problem and goes up to the folder of the library, so that no other files and
         * folders have to be read. Files without a folder below it are a group on their own.
         */
        fun listQuery(
            codes: List<ProblemCode>,
            conditions: String,
        ) = """
            WITH RECURSIVE affected AS (
                SELECT file.id, file.directory_id, file.file_path, problem.code, problem.message, problem.retry_at,
                    coalesce(file.root_metadata_id, file.metadata_id) AS title_id, $IS_PROCESSING AS is_processing
                FROM media_link_problem AS problem
                JOIN media_link AS file ON file.id = problem.media_link_id
                WHERE problem.code IN ${codes.toSql()} AND file.missing_since IS NULL
            ),
            folder (start_id, id, parent_id, library_id, group_id, season_id) AS (
                SELECT id, id, parent_id, library_id, NULL, NULL
                FROM directory
                WHERE id IN (SELECT directory_id FROM affected)
                UNION ALL
                SELECT folder.start_id, above.id, above.parent_id, above.library_id, folder.id, folder.group_id
                FROM folder JOIN directory AS above ON above.id = folder.parent_id
            )
            SELECT folder.group_id, folder.library_id, min(affected.id) AS file_id,
                coalesce(shown.file_path, affected.file_path) AS path,
                count(DISTINCT affected.id) AS files,
                count(DISTINCT CASE WHEN affected.is_processing THEN affected.id END) AS processing,
                group_concat(DISTINCT folder.season_id) AS season_ids,
                min(affected.title_id) AS title_id,
                min(CASE WHEN affected.code = 'NEEDS_EPISODE' THEN affected.message END) AS first_message,
                max(CASE WHEN affected.code = 'NEEDS_EPISODE' THEN affected.message END) AS last_message,
                min(CASE WHEN affected.retry_at > ? THEN affected.retry_at END) AS retry_at,
                count(*) OVER () AS total,
                sum(count(DISTINCT affected.id)) OVER () AS total_files,
                ${codes.joinToString { "count(DISTINCT CASE WHEN affected.code = '${it.name}' THEN affected.id END) AS files_${it.name}" }}
            FROM affected
            JOIN folder ON folder.start_id = affected.directory_id AND folder.parent_id IS NULL
            LEFT JOIN directory AS shown ON shown.id = folder.group_id
            WHERE 1 = 1 $conditions
            GROUP BY coalesce(folder.group_id, affected.id)
            ORDER BY files DESC, path, file_id
            LIMIT ? OFFSET ?
        """

        /** All files, or only those with this [problem]. */
        fun filesQuery(problem: ProblemCode?) =
            """
            SELECT file.id AS file_id, file.directory_id AS folder_id, file.file_path AS path,
                coalesce(file.root_metadata_id, file.metadata_id) AS title_id,
                problem.code, problem.stage, problem.message, problem.retry_at,
                problem.id IS NOT NULL AND $IS_PROCESSING AS processing
            FROM media_link AS file
            LEFT JOIN media_link_problem AS problem
                ON problem.media_link_id = file.id AND problem.code IN ${(problem?.let(::listOf) ?: ATTENTION_CODES).toSql()}
            WHERE file.file_path > ? AND file.file_path < ? AND file.missing_since IS NULL
                AND (
                    problem.id IS NOT NULL OR (
                        ${if (problem == null) 1 else 0} AND file.extra_type IS NULL
                        AND file.descriptor IN $MEDIA_FILES
                    )
                )
            ORDER BY file.file_path, problem.last_at DESC
        """

        /** The end of each range is the character after the separator, see [separatorOf]. */
        fun titlesQuery(folders: Int) =
            """
            SELECT folder.id AS group_id, coalesce(file.root_metadata_id, file.metadata_id) AS title_id, count(*) AS files
            FROM (
                SELECT id, file_path, instr(file_path, '\') > 0 AND instr(file_path, '/') = 0 AS has_backslashes FROM directory
            ) AS folder
            JOIN media_link AS file
                ON file.file_path > folder.file_path || CASE WHEN folder.has_backslashes THEN '\' ELSE '/' END
                AND file.file_path < folder.file_path || CASE WHEN folder.has_backslashes THEN ']' ELSE '0' END
            WHERE folder.id IN (${List(folders) { "?" }.joinToString()})
                AND coalesce(file.root_metadata_id, file.metadata_id) IS NOT NULL AND file.missing_since IS NULL
            GROUP BY 1, 2
        """
    }
}

/** See [anystream.db.missingEpisodeSuffix]. */
internal val MISSING_EPISODE = Regex(""" not present in (\S+) metadata$""")
