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
package anystream.acquisition.download

private const val ENCRYPTED = "ENCRYPTED"
private const val UNWANTED = "UNWANTED"
private const val MISSING_ARTICLES = "%s articles were missing"

/** Written when it pauses all downloads because of that. */
private val FULL_DISK = listOf("Disk full! Forcing Pause", "Too little diskspace forcing PAUSE")

/** What SABnzbd writes in English, and translates when it's set to another language. */
internal val SABNZBD_TEXTS = listOf(
    ENCRYPTED,
    UNWANTED,
    MISSING_ARTICLES,
    "Aborted, encryption detected",
    "Unpacking failed, archive requires a password",
    "Disk full",
    "Unpacking failed, disk full",
    "Unpacking failed, write error or disk is full?",
    "Unpacking failed, file too large for filesystem (FAT?)",
    "Aborted, unwanted extension detected",
    "Post-processing was aborted",
    "Aborted, cannot be completed",
    "Download failed - Not on your server(s)",
    "Download might fail, only %s of required %s available",
    "Repair failed, not enough repair blocks (%s short)",
    "Repairing failed, %s",
    "RAR files failed to verify",
    "Some files failed to verify against \"%s\"",
    "Unusable RAR file",
    "Corrupt RAR file",
    "File join of %s failed",
    "Unpacking failed, %s",
) + FULL_DISK

/** @param translations of [SABNZBD_TEXTS]. */
internal class SabnzbdTexts(
    translations: Map<String, String>,
) {
    companion object {
        val ENGLISH = SabnzbdTexts(emptyMap())
    }

    /** Their longest part without a value, as that is found in the texts of a job. */
    private val parts = translations
        .mapValues { (_, text) -> text.split("%s").maxBy(String::length).trim() }
        .filterValues(String::isNotEmpty)

    /** Adds the English ones, so that only these have to be known. */
    private fun toEnglish(text: String): String = (listOf(text) + parts.filterValues { it in text }.keys).joinToString("\n")

    /** Why SABnzbd has paused a job by itself. */
    fun findStopReason(labels: List<String>): ClientDownloadFailure? {
        val english = labels.map { label -> parts.entries.find { it.value == label }?.key ?: label }
        return when {
            ENCRYPTED in english -> ClientDownloadFailure.NEEDS_PASSWORD
            UNWANTED in english -> ClientDownloadFailure.DANGEROUS_FILE
            else -> null
        }
    }

    fun isAboutFullDisk(message: String): Boolean = FULL_DISK.any { message.contains(parts[it] ?: it, ignoreCase = true) }

    fun findFailure(
        message: String,
        stageLog: List<String> = emptyList(),
    ): ClientDownloadFailure {
        val failure = findSabnzbdFailure(toEnglish(message))
        // It also says that it was stopped when it failed to check archives with a missing part.
        val isIncomplete = failure == ClientDownloadFailure.ABORTED &&
            stageLog.any { MISSING_ARTICLES.substringAfter("%s") in toEnglish(it) }
        return if (isIncomplete) ClientDownloadFailure.INCOMPLETE else failure
    }
}

internal fun findSabnzbdFailure(message: String): ClientDownloadFailure {
    val text = message.lowercase()

    fun has(vararg parts: String) = parts.any { it in text }
    return when {
        has("password", "encrypt") -> ClientDownloadFailure.NEEDS_PASSWORD

        has("disk is full", "disk full", "not enough space", "no space", "too large for filesystem") -> ClientDownloadFailure.DISK_FULL

        has("permission", "access denied", "cannot create") -> ClientDownloadFailure.NO_ACCESS

        has("unwanted extension") -> ClientDownloadFailure.DANGEROUS_FILE

        has("post-processing was aborted") -> ClientDownloadFailure.ABORTED

        // The first is the end of a link, which is the same in all languages.
        has(
            "not-complete",
            "cannot be completed",
            "repair",
            "failed to verify",
            "might fail",
            "not on your server",
            "articles",
        ) -> ClientDownloadFailure.INCOMPLETE

        has("unpack", "unusable rar", "corrupt rar", "file join", "crc error") -> ClientDownloadFailure.UNPACKING_FAILED

        else -> ClientDownloadFailure.OTHER
    }
}
