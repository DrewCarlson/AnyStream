package anystream.integration

import anystream.commands.CommandAcceptance
import anystream.models.Directory
import anystream.models.MediaKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode

private val MEMENTO_LAYOUT =
    """
    /media
    └── [Movies]/Memento (2000)/Memento (2000).mkv
    """.trimIndent()

/**
 * Verifies the Step C contract change: mutation endpoints on `/library`
 * return [CommandAcceptance] instead of plain `OK`.
 */
class LibraryScanAcceptanceTest :
    FunSpec({

        test("scan directory now responds with CommandAcceptance") {
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                waitForLibrary(MediaKind.MOVIE, session)

                val library = listLibraries(session).first { it.mediaKind == MediaKind.MOVIE }
                val directories = client.get(
                    "/api/library/${library.id.value}/directories",
                ) { withSession(session) }.body<List<Directory>>()
                check(directories.isNotEmpty()) { "expected at least one root directory" }

                val response = client.get(
                    "/api/library/directory/${directories.first().id.value}/scan",
                ) { withSession(session) }
                response.status shouldBe HttpStatusCode.OK
                val acceptance = response.body<CommandAcceptance>()
                check(
                    acceptance is CommandAcceptance.Accepted ||
                        acceptance is CommandAcceptance.Coalesced ||
                        acceptance is CommandAcceptance.Replaced ||
                        acceptance is CommandAcceptance.Rejected,
                )
            }
        }
    })
