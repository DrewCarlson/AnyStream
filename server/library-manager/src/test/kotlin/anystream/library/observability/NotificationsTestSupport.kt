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
package anystream.library.observability

/**
 * Construct a fresh [NotificationBus] + [MediaChangeNotifier] pair for tests.
 * The bus is unobserved so emits are no-ops; the notifier is wired through
 * for any test that wants to verify it doesn't throw.
 */
fun testNotificationBus(): NotificationBus = NotificationBus()

fun testMediaChangeNotifier(bus: NotificationBus = testNotificationBus()): MediaChangeNotifier = MediaChangeNotifier(bus)
