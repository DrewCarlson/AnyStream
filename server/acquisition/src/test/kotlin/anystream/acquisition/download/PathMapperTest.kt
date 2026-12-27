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
package anystream.acquisition.download

import anystream.models.api.PathMapping
import com.google.common.jimfs.Configuration
import com.google.common.jimfs.Jimfs
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class PathMapperTest :
    FunSpec({
        val unix = Jimfs.newFileSystem(Configuration.unix())
        val windows = Jimfs.newFileSystem(Configuration.windows())
        afterSpec {
            unix.close()
            windows.close()
        }

        fun mapper(vararg mappings: Pair<String, String>) =
            PathMapper(mappings.map { (client, server) -> PathMapping(client, server) }, unix)

        test("the longest folder is used, and only whole names count") {
            val mapper = mapper("/downloads" to "/data", "/downloads/movies/" to "/films", "/" to "/client")
            mapper.toServer("/downloads/shows/a.mkv").toString() shouldBe "/data/shows/a.mkv"
            mapper.toServer("/downloads/movies/a.mkv").toString() shouldBe "/films/a.mkv"
            mapper.toServer("/downloads/movies").toString() shouldBe "/films"
            mapper.toServer("/downloads2/a.mkv").toString() shouldBe "/client/downloads2/a.mkv"
            mapper.toServer("/Downloads/a.mkv").toString() shouldBe "/client/Downloads/a.mkv"
        }

        test("without a mapping the path is the same for both") {
            mapper().toServer("/downloads/./a.mkv").toString() shouldBe "/downloads/a.mkv"
            mapper().toServer("downloads/a.mkv") shouldBe null
            mapper().toServer("") shouldBe null
            mapper().toServer("""C:\Downloads""") shouldBe null
        }

        test("a client on Windows") {
            val mapper = mapper("""C:\Downloads\""" to "/data", """\\nas\share""" to "/nas")
            mapper.toServer("""c:\downloads\Movie\a.mkv""").toString() shouldBe "/data/Movie/a.mkv"
            mapper.toServer("C:/Downloads/a.mkv").toString() shouldBe "/data/a.mkv"
            mapper.toServer("""\\?\C:\Downloads\a.mkv""").toString() shouldBe "/data/a.mkv"
            mapper.toServer("""D:\Downloads\a.mkv""") shouldBe null
            mapper.toServer("""\\NAS\share\a.mkv""").toString() shouldBe "/nas/a.mkv"
            mapper.toServer("//nas/share/a.mkv").toString() shouldBe "/nas/a.mkv"
            mapper.toServer("""\\?\UNC\nas\share\a.mkv""").toString() shouldBe "/nas/a.mkv"
        }

        test("a server on Windows") {
            val mapper = PathMapper(listOf(PathMapping("/downloads", """D:\data""")), windows)
            mapper.toServer("/downloads/Movie/a.mkv").toString() shouldBe """D:\data\Movie\a.mkv"""
            // One name for the client, and three for the server.
            mapper.toServer("""/downloads/a\..\b.mkv""") shouldBe null
        }

        test("nothing leads out of a folder") {
            val mapper = mapper("/downloads" to "/data", """C:\Downloads""" to "/data")
            mapper.toServer("/downloads/../etc/passwd") shouldBe null
            mapper.toServer("""C:\Downloads\..\a""") shouldBe null
            mapper().toServer("/downloads/../etc/passwd") shouldBe null
            mapper.toServer("/downloads", "../a.mkv") shouldBe null
            mapper.toServer("/downloads", "Movie/../../a.mkv") shouldBe null
            mapper.toServer("/downloads", "/etc/passwd") shouldBe null
            mapper.toServer("/downloads", "") shouldBe null
            mapper.toServer("""C:\Downloads""", """Movie\..\..\a.mkv""") shouldBe null
            mapper.toServer("/downloads", "a\u0000.mkv") shouldBe null
        }

        test("files of a download") {
            val mapper = mapper("/downloads" to "/data", """C:\Downloads""" to "/data")
            mapper.toServer("/downloads/anystream", "Movie/..a.mkv").toString() shouldBe "/data/anystream/Movie/..a.mkv"
            mapper.toServer("/downloads", """a\b.mkv""").toString() shouldBe """/data/a\b.mkv"""
            mapper.toServer("""C:\Downloads""", """Movie\a.mkv""").toString() shouldBe "/data/Movie/a.mkv"
        }

        test("mappings need complete paths") {
            PathMapper.isValid(PathMapping("/downloads", "/data"), unix) shouldBe true
            PathMapper.isValid(PathMapping("downloads", "/data"), unix) shouldBe false
            PathMapper.isValid(PathMapping("/downloads", "data"), unix) shouldBe false
            PathMapper.isValid(PathMapping("/downloads/../a", "/data"), unix) shouldBe false
        }
    })
