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
import anystream.acquisition.importing.TitleLocks
import anystream.acquisition.provider.ReleaseCategory
import anystream.acquisition.provider.ReleaseProviderAbilities
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.provider.StoredReleaseProviders
import anystream.acquisition.search.NextRelease
import anystream.acquisition.search.ReleaseStarter
import anystream.acquisition.search.ShowCheck
import anystream.acquisition.search.ShowOrders
import anystream.acquisition.tracking.ReversedSecrets
import anystream.acquisition.tracking.TrackerFixture
import anystream.acquisition.wanted.RequestFixture
import anystream.acquisition.wanted.SeasonGroups
import anystream.acquisition.wanted.WantedItems
import anystream.commands.WorkerOutcome
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkReleaseDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.SeasonGroupDao
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.library.observability.NotificationBus
import anystream.metadata.core.api.ProviderOrders
import anystream.models.RemoteId
import org.jooq.DSLContext

internal fun AutomationFixture.createProviders(): ReleaseProviders =
    StoredReleaseProviders(providerDao, sites, ReversedSecrets, KnownSecrets { }, clock)

internal fun AutomationFixture.createItems(): WantedItems = createWantedItems(db, tracking, requests)

internal fun createWantedItems(
    db: DSLContext,
    tracking: TrackerFixture,
    requests: RequestFixture,
): WantedItems =
    WantedItems(
        wantedDao = tracking.wantedDao,
        itemDao = tracking.itemDao,
        dateDao = TitleReleaseDateDao(db),
        searchDao = TitleSearchDao(db),
        metadataDao = MetadataDao(db),
        profileDao = QualityProfileDao(db),
        releaseDao = MediaLinkReleaseDao(db),
        mediaLinkDao = MediaLinkDao(db),
        libraryDao = LibraryDao(db),
        requestDao = requests.dao,
        deletedTitles = requests.deletedTitles,
        seasonGroups = SeasonGroups(SeasonGroupDao(db), tracking.wantedDao),
        library = tracking.files,
        states = tracking.states,
        bus = NotificationBus(),
        titleLocks = TitleLocks(),
        fs = tracking.fs,
        clock = tracking.clock,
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
        requestCheck = requests.check,
        secrets = ReversedSecrets,
    )

/** Only knows the orders of shows that a test has given it. */
internal class FakeShowOrders : ShowOrders {
    val orders = mutableMapOf<RemoteId, ProviderOrders>()
    val requests = mutableListOf<RemoteId>()

    /** Whether the metadata service answers. */
    var isAvailable = true

    override suspend fun find(showId: RemoteId): WorkerOutcome<ProviderOrders?> {
        requests += showId
        return if (isAvailable) WorkerOutcome.Success(orders[showId]) else WorkerOutcome.Failure.ProviderFailure("test")
    }
}

internal fun AutomationFixture.createShowCheck(): ShowCheck =
    ShowCheck(
        orders = orders,
        search = search,
        judges = tracking.judges,
        orderDao = orderDao,
        wantedDao = tracking.wantedDao,
        metadataDao = MetadataDao(db),
        clock = clock,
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
        requestCheck = requests.check,
        places = places,
        wantedDao = tracking.wantedDao,
        itemDao = itemDao,
        secrets = ReversedSecrets,
        clock = clock,
    )

internal fun ReleaseProviderAbilities.enableLatest() {
    latestCategories = setOf(ReleaseCategory.MOVIES, ReleaseCategory.SHOWS, ReleaseCategory.ANIME)
    hasLatestPages = true
}
