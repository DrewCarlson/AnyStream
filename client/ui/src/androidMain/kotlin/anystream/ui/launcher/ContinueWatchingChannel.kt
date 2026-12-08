/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import androidx.tvprovider.media.tv.BasePreviewProgram
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import kotlin.time.Instant

private const val CHANNEL_ID = "continue_watching"
private const val LOGO_SIZE = 320

/** A row of the app itself with the same titles. Launchers show the first channel of an app without being asked to. */
internal class ContinueWatchingChannel(
    private val context: Context,
    private val client: AnyStreamClient,
) {
    fun publish(entries: List<WatchNextEntry>) {
        val helper = PreviewChannelHelper(context)
        val channelId = helper.allChannels.firstOrNull { it.internalProviderId == CHANNEL_ID }?.id
            // An empty one would only be in the way.
            ?: if (entries.isEmpty()) return else helper.publishDefaultChannel(createChannel() ?: return)
        val changes = findWatchNextChanges(findRows(channelId), entries)
        val weights = entries.reversed().withIndex().associate { (index, entry) -> entry.id to index }

        fun createProgram(entry: WatchNextEntry): PreviewProgram {
            val builder = PreviewProgram.Builder().setChannelId(channelId).setWeight(weights.getValue(entry.id))
            builder.describe(entry, context, client.core.serverUrl)
            entry.watchedAt?.let { builder.setInternalProviderFlag1(it.toEpochMilliseconds()) }
            return builder.build()
        }
        changes.removed.forEach(helper::deletePreviewProgram)
        changes.updated.forEach { (rowId, entry) -> helper.updatePreviewProgram(rowId, createProgram(entry)) }
        changes.added.forEach { helper.publishPreviewProgram(createProgram(it)) }
    }

    /** Null without an activity for TVs. */
    private fun createChannel(): PreviewChannel? {
        val packages = context.packageManager
        val launcher = packages.getLeanbackLaunchIntentForPackage(context.packageName) ?: return null
        return PreviewChannel
            .Builder()
            .setDisplayName("Continue watching")
            .setInternalProviderId(CHANNEL_ID)
            .setAppLinkIntent(launcher)
            .setLogo(packages.getApplicationIcon(context.packageName).toBitmap(LOGO_SIZE, LOGO_SIZE))
            .build()
    }

    private fun findRows(channelId: Long): List<WatchNextRow> {
        val rows = mutableListOf<WatchNextRow>()
        val uri = TvContractCompat.buildPreviewProgramsUriForChannel(channelId)
        context.contentResolver.query(uri, PreviewProgram.PROJECTION, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val program = PreviewProgram.fromCursor(cursor)
                rows += WatchNextRow(
                    rowId = program.id,
                    id = program.internalProviderId,
                    isVisible = program.isBrowsable,
                    engagedAt = Instant.fromEpochMilliseconds(program.internalProviderFlag1 ?: 0),
                )
            }
        }
        return rows
    }
}

/** What the row and the channel have in common. */
@SuppressLint("RestrictedApi")
internal fun BasePreviewProgram.Builder<*>.describe(
    entry: WatchNextEntry,
    context: Context,
    serverUrl: String?,
) {
    val position = entry.position
    setType(if (entry.episode == null) PreviewPrograms.TYPE_MOVIE else PreviewPrograms.TYPE_TV_EPISODE)
    setInternalProviderId(entry.id.value)
    setTitle(entry.title)
    setDescription(entry.overview)
    setLastPlaybackPositionMillis(position?.position?.inWholeMilliseconds?.toInt() ?: 0)
    setDurationMillis(position?.runtime?.inWholeMilliseconds?.toInt() ?: 0)
    setPosterArtAspectRatio(PreviewPrograms.ASPECT_RATIO_16_9)
    WatchNextArtwork.find(context, entry.artworkId)?.let { setPosterArtUri(it) }
    entry.episode?.let {
        setSeasonNumber(it.seasonNumber)
        setEpisodeNumber(it.number)
        setEpisodeTitle(it.name)
    }
    setIntent(createIntent(entry.id, context, serverUrl))
}

/** Names the activity, so links in web pages can't have the same action. */
private fun createIntent(
    id: MetadataId,
    context: Context,
    serverUrl: String?,
): Intent {
    val launcher = context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)
    return Intent(WatchNextPublisher.ACTION_RESUME, createResumeLink(id, serverUrl).toUrl().toUri()).setComponent(launcher?.component)
}
