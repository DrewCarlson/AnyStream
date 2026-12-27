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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import anystream.client.AnyStreamClient
import anystream.models.api.QualityProfileInfo
import anystream.presentation.server.qualitiesText
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

private const val GONE = "This quality no longer exists."
private const val DEFAULT = "default"

/** The qualities that titles can be downloaded in. The server has them, only the one for new titles can be chosen. */
@ContributesIntoMap(AppScope::class)
@ThingKindKey(ThingKind.QUALITY)
@SingleIn(AppScope::class)
@Inject
class QualityProfilesPresenter(
    private val client: AnyStreamClient,
) : ThingsPresenter {
    @Composable
    override fun model(props: ThingsProps): ThingsModel {
        val state = rememberThings(props, GONE) { client.acquisitions.getQualityProfiles() }
        val profile = state.content?.find { it.id.value == props.openId }
        state.CloseWhenMissing(props, isKnown = profile != null, GONE)
        return state.toModel(
            props = props,
            items = state.content?.map { state.item(it) },
            emptyTitle = "No qualities",
            emptyText = "Nothing can be downloaded without one.",
            add = null,
            open = profile?.let { state.page(it) },
        )
    }

    private fun ThingsState<List<QualityProfileInfo>>.item(profile: QualityProfileInfo) =
        ThingItem(
            id = profile.id.value,
            title = profile.name,
            text = listOfNotNull("For new titles".takeIf { profile.isDefault }, profile.qualitiesText).joinToString(" · ").ifEmpty { null },
            icon = ThingKind.QUALITY.path,
            actions = listOfNotNull(use(profile)),
            words = profile.qualities.flatten(),
        )

    private fun ThingsState<List<QualityProfileInfo>>.page(profile: QualityProfileInfo): ThingPage {
        val use = use(profile)
        val qualities = profile.qualities.mapIndexed { index, equals ->
            ThingRow.Info(
                title = when (index) {
                    0 -> "Best"
                    else -> "Then"
                },
                text = equals.joinToString(),
            )
        }
        return ThingPage(
            id = profile.id.value,
            title = profile.name,
            text = "For new titles".takeIf { profile.isDefault },
            icon = ThingKind.QUALITY.path,
            groups = listOf(
                ThingGroup(title = null, help = null, rows = qualities + listOfNotNull(use?.let { ThingRow.Run(it) })),
            ),
        )
    }

    private fun ThingsState<List<QualityProfileInfo>>.use(profile: QualityProfileInfo): ThingAction? {
        if (profile.isDefault) return null
        return ThingAction(DEFAULT, "Use for new titles", icon = "check2", isBusy = isBusy(DEFAULT)) {
            runExplained(DEFAULT) { client.acquisitions.setDefaultQualityProfile(profile.id) }
        }
    }
}
