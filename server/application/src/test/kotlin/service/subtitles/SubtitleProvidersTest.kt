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
package anystream.service.subtitles

import anystream.models.api.OnlineSubtitle
import anystream.service.plugins.Plugins
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk

private class FakeProvider(
    override val id: String,
    private val problem: String? = null,
    private val failure: SubtitleProviderException? = null,
    private val matches: List<OnlineSubtitle> = emptyList(),
) : SubtitleProvider {
    override suspend fun findProblem(): String? = problem

    override suspend fun search(query: SubtitleQuery): List<OnlineSubtitle> {
        (failure ?: problem?.let { SubtitleProviderException(it) })?.let { throw it }
        return matches
    }

    override suspend fun download(fileId: String): ByteArray = "$id $fileId".encodeToByteArray()
}

private fun subtitle(
    provider: String,
    isExactMatch: Boolean = false,
) = OnlineSubtitle(provider = provider, fileId = "1", language = "eng", isExactMatch = isExactMatch)

class SubtitleProvidersTest :
    FunSpec({
        val query = SubtitleQuery("eng", "file.mkv", "Memento")

        fun create(
            builtIn: SubtitleProvider,
            vararg others: SubtitleProvider,
        ) = SubtitleProviders(builtIn, mockk<Plugins> { every { subtitleProviders } returns others.toList() })

        test("exact matches of all providers are first") {
            val providers = create(
                FakeProvider("own", matches = listOf(subtitle("own"))),
                FakeProvider("plugin", matches = listOf(subtitle("plugin"), subtitle("plugin", isExactMatch = true))),
            )
            providers.search(query).map { it.provider to it.isExactMatch } shouldBe
                listOf("plugin" to true, "own" to false, "plugin" to false)
            providers.download(subtitle("plugin")).decodeToString() shouldBe "plugin 1"
            shouldThrow<SubtitleProviderException> { providers.download(subtitle("gone")) }
        }

        test("a plugin is enough without a key for the server") {
            val missing = FakeProvider("own", problem = "Enter a key")
            create(missing).findProblem() shouldBe "Enter a key"
            shouldThrow<SubtitleProviderException> { create(missing).search(query) }.message shouldBe "Enter a key"
            val providers = create(missing, FakeProvider("plugin"))
            providers.findProblem().shouldBeNull()
            providers.search(query) shouldBe emptyList()
        }

        test("a failure is only told when nobody has found something") {
            val failing = FakeProvider("plugin", failure = SubtitleProviderException("Broken"))
            create(FakeProvider("own", matches = listOf(subtitle("own"))), failing).search(query) shouldBe listOf(subtitle("own"))
            shouldThrow<SubtitleProviderException> { create(FakeProvider("own"), failing).search(query) }.message shouldBe "Broken"
        }
    })
