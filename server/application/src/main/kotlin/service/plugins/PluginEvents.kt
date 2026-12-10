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
package anystream.service.plugins

import anystream.plugin.api.ServerEvent
import anystream.service.webhook.WebhookMessage

/** Plugins get the same as webhooks. */
internal fun WebhookMessage.toServerEvent(): ServerEvent {
    val message = this
    return ServerEvent(event, id, time).apply {
        user = message.user?.let { ServerEvent.User(it.id, it.name) }
        device = message.device?.let { ServerEvent.Device(it.name, it.client) }
        playback = message.playback?.let { ServerEvent.Playback(it.id, it.positionSeconds, it.runtimeSeconds) }
        title = message.title?.toEventTitle()
        titles = message.titles.orEmpty().map { it.toEventTitle() }
        jobs = message.jobs.orEmpty().map { job ->
            ServerEvent.Job(job.kind, job.name).apply {
                library = job.library
                problem = job.problem
            }
        }
        count = message.count ?: 0
    }
}

private fun WebhookMessage.Title.toEventTitle(): ServerEvent.Title {
    val title = this
    return ServerEvent.Title(id, type, name).apply {
        show = title.show
        season = title.season
        episode = title.episode
    }
}
