/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui

import android.content.Context
import android.view.accessibility.CaptioningManager
import anystream.client.AnyStreamClient
import anystream.client.downloads.Downloads
import anystream.presentation.settings.pages.SettingsPlatform
import anystream.ui.downloads.MediaTransfers
import anystream.ui.downloads.StoredDownloadFiles
import anystream.ui.music.MusicPlayer
import anystream.ui.util.ActivityProvider
import anystream.ui.util.AndroidMobileData
import anystream.ui.util.MobileData
import anystream.ui.util.findSupportedLeaveActions
import anystream.ui.util.findSupportedRefreshRateModes
import anystream.ui.util.isTelevision
import anystream.ui.video.CastDevices
import anystream.ui.video.CastPlayerHandle
import anystream.ui.video.GoogleCastDevices
import anystream.ui.video.Media3PlayerHandle
import anystream.ui.video.PlayerHandle
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn

@ContributesTo(AppScope::class)
@BindingContainer
object UiBindings {
    @Provides
    fun providePlayerHandle(
        context: Context,
        client: AnyStreamClient,
        downloads: Downloads?,
        transfers: MediaTransfers?,
        mobileData: MobileData?,
        castDevices: CastDevices?,
    ): PlayerHandle {
        if (castDevices is GoogleCastDevices && castDevices.status.value.isConnected) {
            return CastPlayerHandle(context, client, castDevices, mobileData)
        }
        return Media3PlayerHandle(
            context = context,
            client = client,
            downloads = downloads,
            transfers = transfers,
            mobileData = mobileData,
        )
    }

    @SingleIn(AppScope::class)
    @Provides
    fun provideMobileData(context: Context): MobileData? = if (context.packageManager.isTelevision) null else AndroidMobileData(context)

    @SingleIn(AppScope::class)
    @Provides
    fun provideSettingsPlatform(context: Context): SettingsPlatform {
        val isTelevision = context.packageManager.isTelevision
        return SettingsPlatform(
            isTelevision = isTelevision,
            hasMobileData = !isTelevision,
            leaveActions = context.findSupportedLeaveActions(),
            refreshRateModes = context.findSupportedRefreshRateModes(),
            hasSystemCaptions = context.getSystemService(CaptioningManager::class.java) != null,
        )
    }

    /** Televisions are what others cast to. */
    @SingleIn(AppScope::class)
    @Provides
    fun provideCastDevices(context: Context): CastDevices? = if (context.packageManager.isTelevision) null else GoogleCastDevices(context)

    /** Televisions are always connected and have little space. */
    @SingleIn(AppScope::class)
    @Provides
    fun provideMediaTransfers(
        context: Context,
        client: AnyStreamClient,
        activityProvider: ActivityProvider,
    ): MediaTransfers? {
        if (context.packageManager.isTelevision) return null
        return MediaTransfers(context, client, activityProvider, downloadDirectory(context).resolve("media"))
    }

    @SingleIn(AppScope::class)
    @Provides
    fun provideDownloads(
        context: Context,
        client: AnyStreamClient,
        transfers: MediaTransfers?,
    ): Downloads? = transfers?.let { Downloads(client, StoredDownloadFiles(downloadDirectory(context).resolve("users")), it) }

    private fun downloadDirectory(context: Context) = context.noBackupFilesDir.resolve("downloads")

    @SingleIn(AppScope::class)
    @Provides
    fun provideMusicPlayer(
        context: Context,
        client: AnyStreamClient,
        downloads: Downloads?,
        transfers: MediaTransfers?,
        mobileData: MobileData?,
    ): MusicPlayer =
        MusicPlayer(client, downloads = downloads) { isBook ->
            Media3PlayerHandle(context, client, downloads, transfers, isMusic = true, isBook = isBook, mobileData = mobileData)
        }
}
