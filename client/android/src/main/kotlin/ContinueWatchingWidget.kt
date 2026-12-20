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
package anystream.android

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.net.toUri
import anystream.models.MetadataId
import anystream.ui.launcher.WatchNextEntry
import anystream.ui.launcher.WatchNextPublisher
import anystream.ui.launcher.createResumeLink

private const val TITLE_HEIGHT = 56
private const val ROW_HEIGHT = 72
private const val MAX_ROWS = 5
private const val DEFAULT_ROWS = 2

/** What the user can continue, on the home screen of the device. */
class ContinueWatchingWidget : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        manager: AppWidgetManager,
        ids: IntArray,
    ) = ContinueWatchingWorker.refresh(context)

    override fun onAppWidgetOptionsChanged(
        context: Context,
        manager: AppWidgetManager,
        id: Int,
        options: Bundle,
    ) = ContinueWatchingWorker.refresh(context)

    companion object {
        fun findIds(context: Context): IntArray =
            // Null on devices without widgets.
            AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, ContinueWatchingWidget::class.java))
                ?: intArrayOf()

        /** For the highest of all widgets. */
        fun findRowCount(context: Context): Int = findIds(context).maxOfOrNull { rowCountOf(context, it) } ?: 0

        private fun rowCountOf(
            context: Context,
            id: Int,
        ): Int {
            val options = AppWidgetManager.getInstance(context).getAppWidgetOptions(id)
            return rowCount(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT))
        }

        fun show(
            context: Context,
            entries: List<WatchNextEntry>,
            pictures: Map<MetadataId, ByteArray>,
            serverUrl: String?,
        ) {
            val bitmaps = pictures.mapNotNull { (id, picture) -> decode(picture)?.let { id to it } }.toMap()
            findIds(context).forEach { id ->
                val views = RemoteViews(context.packageName, R.layout.widget_continue_watching)
                views.setOnClickPendingIntent(R.id.widget_title, createIntent(context, Intent(context, MainActivity::class.java)))
                views.setOnClickPendingIntent(R.id.widget_empty, createIntent(context, Intent(context, MainActivity::class.java)))
                views.setViewVisibility(R.id.widget_empty, if (entries.isEmpty()) View.VISIBLE else View.GONE)
                views.removeAllViews(R.id.widget_rows)
                entries.take(rowCountOf(context, id)).forEach { entry ->
                    views.addView(R.id.widget_rows, createRow(context, entry, bitmaps[entry.artworkId], serverUrl))
                }
                AppWidgetManager.getInstance(context).updateAppWidget(id, views)
            }
        }

        /** Half of the memory, as all of them are sent to the launcher at once. */
        private fun decode(picture: ByteArray): Bitmap? =
            BitmapFactory.decodeByteArray(
                picture,
                0,
                picture.size,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 },
            )

        private fun createRow(
            context: Context,
            entry: WatchNextEntry,
            picture: Bitmap?,
            serverUrl: String?,
        ): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_continue_watching_row)
            val facts = entry.facts
            views.setTextViewText(R.id.row_title, entry.title)
            views.setTextViewText(R.id.row_facts, facts)
            views.setViewVisibility(R.id.row_facts, if (facts.isEmpty()) View.GONE else View.VISIBLE)
            views.setImageViewBitmap(R.id.row_picture, picture)
            val percent = entry.percent
            views.setViewVisibility(R.id.row_progress, if (percent == null) View.GONE else View.VISIBLE)
            views.setProgressBar(R.id.row_progress, 100, percent ?: 0, false)
            val link = createResumeLink(entry.id, serverUrl).toUrl().toUri()
            val intent = Intent(WatchNextPublisher.ACTION_RESUME, link, context, MainActivity::class.java)
            views.setOnClickPendingIntent(R.id.row, createIntent(context, intent))
            return views
        }

        private fun createIntent(
            context: Context,
            intent: Intent,
        ): PendingIntent = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}

/** @param height in dp, 0 when the launcher doesn't tell it. */
private fun rowCount(height: Int): Int = if (height <= 0) DEFAULT_ROWS else ((height - TITLE_HEIGHT) / ROW_HEIGHT).coerceIn(1, MAX_ROWS)
