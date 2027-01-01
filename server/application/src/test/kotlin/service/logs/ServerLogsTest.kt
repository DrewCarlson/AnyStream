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
package anystream.service.logs

import anystream.config.AnyStreamConfig
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.LoggingEvent
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

private val TOKEN = "0123456789abcdef".repeat(4).take(56)

class ServerLogsTest :
    FunSpec({
        val redactor = LogRedactor(
            AnyStreamConfig(
                qbittorrent = AnyStreamConfig.QbittorrentCredentials("http://localhost", "admin", "torrent pass+word"),
                oidc = AnyStreamConfig.Oidc(enable = true, AnyStreamConfig.Oidc.Provider("name", "", "client", "oidc\$ecret")),
            ),
        )

        test("secrets are removed") {
            mapOf(
                "Login with torrent pass+word failed" to "Login with *** failed",
                "client oidc\$ecret refused" to "client *** refused",
                "GET /api/image/x.jpg?as-user-session=$TOKEN&size=2" to "GET /api/image/x.jpg?as-user-session=***&size=2",
                "as-user-session: abc" to "as-user-session: ***",
                "Authorization: Bearer abc.def-ghi" to "Authorization: ***",
                "Cookie: SID=abc; other=def\nnext" to "Cookie: ***\nnext",
                """{"username":"user","password":"a \"b\"","x":1}""" to """{"username":"user","password":***,"x":1}""",
                """{"password":"a\\","x":"b"}""" to """{"password":***,"x":"b"}""",
                """{"password":"a\", b","x":1}""" to """{"password":***,"x":1}""",
                """token='a\'b' x""" to "token=*** x",
                "{\"password\":\"a b\\\nnext" to "{\"password\":***\nnext",
                "password=\"\"&x=1" to "password=***&x=1",
                """{"access_token": "abc", "expires": 3}""" to """{"access_token": ***, "expires": 3}""",
                "client_secret=abc&grant=x" to "client_secret=***&grant=x",
                "/callback?code=abc&state=def HTTP/1.1" to "/callback?code=***&state=*** HTTP/1.1",
                "https://user:pass@example.com/path" to "https://***@example.com/path",
                "Segment $TOKEN-video-1.ts" to "Segment ***-video-1.ts",
                "Session $TOKEN" to "Session ***",
            ).forEach { (text, expected) -> redactor.redact(text) shouldBe expected }
        }

        test("secrets from the settings are removed as soon as they are known") {
            val settings = LogRedactor(AnyStreamConfig())
            settings.hide("pass")
            settings.hide("pass word+1")
            settings.hide("ab")
            settings.redact("Login with pass word+1 failed for ab") shouldBe "Login with *** failed for ab"
            settings.redact("Asked http://localhost/?p=pass%20word%2B1") shouldBe "Asked http://localhost/?p=***"
            settings.redact("Login with pass failed") shouldBe "Login with *** failed"
        }

        test("everything else stays") {
            listOf(
                "Scanned /media/Movies/The Secret Life (2013)/file.mkv in 3s",
                "Identified 65f1a2b3c4d5e6f708091a2b as The Password Game",
                "ffmpeg ended with exit code 1: Invalid data found",
                "http://localhost:8888/api/media/65f1a2b3c4d5e6f708091a2b",
            ).forEach { redactor.redact(it) shouldBe it }
        }

        test("the newest messages are remembered, problems for longer") {
            val context = LoggerContext()
            val memory = LogMemory(redactor, maxEntries = 3, maxProblems = 2).apply {
                this.context = context
                start()
            }

            fun log(
                level: Level,
                message: String,
                logger: String = "anystream.Test",
                error: Throwable? = null,
            ) = memory.doAppend(LoggingEvent("test", context.getLogger(logger), level, message, error, null))

            log(Level.ERROR, "failed", error = IllegalStateException("password=hunter2"))
            repeat(5) { log(Level.INFO, "info $it") }
            log(Level.DEBUG, "debug")
            log(Level.INFO, "transport", logger = "io.ktor.server.Application")
            log(Level.WARN, "transport problem", logger = "io.ktor.server.Application")

            val all = memory.find(after = 0, onlyProblems = false)
            all.map { it.message } shouldBe listOf("failed", "info 2", "info 3", "info 4", "transport problem")
            all.first().run {
                logger shouldBe "Test"
                stackTrace.orEmpty() shouldContain "IllegalStateException"
                stackTrace.orEmpty() shouldNotContain "hunter2"
            }
            memory.find(after = 0, onlyProblems = true).map { it.message } shouldBe listOf("failed", "transport problem")
            memory.find(after = all[3].id, onlyProblems = false).map { it.message } shouldBe listOf("transport problem")

            // The cut must not leave the beginning of a token.
            log(Level.ERROR, "x".repeat(3_980) + " " + TOKEN)
            memory.find(after = all.last().id, onlyProblems = false).single().message shouldNotContain TOKEN.take(8)
            memory.stop()
            context.stop()
        }
    })
