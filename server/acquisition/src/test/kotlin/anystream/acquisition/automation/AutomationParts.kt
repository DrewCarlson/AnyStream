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
package anystream.acquisition.automation

import anystream.acquisition.KnownSecrets
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProviderAbilities
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.acquisition.search.NextRelease
import anystream.acquisition.search.ReleaseStarter
import anystream.acquisition.tracking.ReversedSecrets
import anystream.acquisition.wanted.WantedItems
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.library.observability.NotificationBus

internal fun AutomationFixture.createProviders(): ReleaseProviders =
    StoredReleaseProviders(providerDao, sites, ReversedSecrets, KnownSecrets { }, clock)

internal fun AutomationFixture.createItems(): WantedItems =
    WantedItems(
        wantedDao = tracking.wantedDao,
        itemDao = itemDao,
        dateDao = TitleReleaseDateDao(db),
        searchDao = TitleSearchDao(db),
        metadataDao = MetadataDao(db),
        profileDao = QualityProfileDao(db),
        releaseDao = MediaLinkReleaseDao(db),
        mediaLinkDao = MediaLinkDao(db),
        libraryDao = LibraryDao(db),
        library = tracking.files,
        states = tracking.states,
        bus = NotificationBus(),
        fs = tracking.fs,
        clock = clock,
    )

internal fun AutomationFixture.createStarter(): ReleaseStarter =
    ReleaseStarter(
        providers = providers,
        judges = tracking.judges,
        targets = tracking.targets,
        queue = tracking.queue,
        searchDao = searchDao,
        storedDao = storedDao,
        itemDao = itemDao,
        gate = automation,
        secrets = ReversedSecrets,
    )

internal fun AutomationFixture.createNextRelease(): NextRelease =
    NextRelease(
        dao = searchDao,
        states = tracking.states,
        providers = providers,
        search = search,
        judges = tracking.judges,
        queue = tracking.queue,
        gate = automation,
        places = places,
        itemDao = itemDao,
        secrets = ReversedSecrets,
        clock = clock,
    )

internal fun ReleaseProviderAbilities.enableLatest() {
    latestCategories = setOf(ReleaseCategory.MOVIES)
    hasLatestPages = true
}
