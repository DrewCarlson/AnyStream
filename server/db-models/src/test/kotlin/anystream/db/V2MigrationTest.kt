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
package anystream.db

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotBeEmpty
import org.jooq.DSLContext
import org.jooq.impl.DSL.field
import org.jooq.impl.DSL.name
import org.jooq.impl.DSL.table

class V2MigrationTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()

        fun tablesNamed(): Set<String> =
            db
                .fetch("SELECT name FROM sqlite_master WHERE type IN ('table','view') ORDER BY name")
                .map { it.get(0, String::class.java) }
                .toSet()

        fun columnsOf(tableName: String): Set<String> =
            db
                .fetch("PRAGMA table_info($tableName)")
                .map { it.get("name", String::class.java) }
                .toSet()

        fun indexesOf(tableName: String): Set<String> =
            db
                .fetch("PRAGMA index_list($tableName)")
                .map { it.get("name", String::class.java) }
                .toSet()

        test("new tables are created") {
            val names = tablesNamed()
            names shouldContainAll setOf(
                "setting",
                "job",
                "command_policy",
                "metadata_image",
                "metadata_field_source",
            )
        }

        test("completed task logs are removed") {
            tablesNamed() shouldNotContain "job_log"
        }

        test("person profiles have a source URL and lookup indexes") {
            columnsOf("tag") shouldContainAll setOf("profile_image_url")
            indexesOf("tag") shouldContainAll setOf("idx_tag_identity")
            indexesOf("metadata_credit") shouldContainAll setOf("idx_metadata_credit_metadata")
        }

        test("new views are created") {
            val names = tablesNamed()
            names shouldContainAll setOf(
                "library_root_summary",
                "tv_episode_availability",
                "recent_additions",
            )
        }

        test("media_link gains lifecycle columns") {
            val cols = columnsOf("media_link")
            cols shouldContainAll setOf(
                "lifecycle_state",
                "lifecycle_updated_at",
            )
            cols shouldNotContain "lifecycle_error"
        }

        test("metadata gains refresh tracking columns") {
            val cols = columnsOf("metadata")
            cols shouldContainAll setOf(
                "metadata_revision",
                "last_refreshed_at",
                "next_refresh_at",
                "provider_id",
            )
        }

        test("directory gains rollup + denormalised columns") {
            val cols = columnsOf("directory")
            cols shouldContainAll setOf(
                "descendant_count",
                "descendant_size_bytes",
                "last_scanned_at",
                "created_at",
            )
        }

        test("setting table is seeded with both basic and advanced tier rows") {
            val basicCount = db.fetchCount(table(name("setting")), field(name("tier")).eq("basic"))
            val advancedCount = db.fetchCount(table(name("setting")), field(name("tier")).eq("advanced"))
            basicCount shouldBeGreaterThanOrEqual 5
            advancedCount shouldBeGreaterThanOrEqual 10
        }

        test("setting table contains the documented merge_policy default") {
            val value = db
                .fetchOne(
                    "SELECT value FROM setting WHERE key = 'metadata.merge_policy'",
                )?.get(0, String::class.java)
            value.shouldNotBeEmpty()
            // The plan §2.6 specifies LocalOverridesRemote as the default. Stored as a JSON string.
            (value == "LocalOverridesRemote" || value == "\"LocalOverridesRemote\"") shouldBe true
        }

        test("setting table contains worker pool defaults") {
            val keys = db
                .fetch("SELECT key FROM setting WHERE category = 'performance' OR key LIKE 'workers.%'")
                .map { it.get(0, String::class.java) }
                .toSet()
            keys shouldContainAll setOf(
                "workers.discover",
                "workers.identify",
                "workers.analyze",
                "workers.images",
            )
        }

        test("command_policy is seeded") {
            val count = db.fetchCount(table(name("command_policy")))
            count shouldBeGreaterThanOrEqual 5
        }

        test("job pickup partial index exists") {
            // Index name not enforced; confirm a pickup-shaped index is present on job(state, next_attempt_at).
            val idx = indexesOf("job")
            (idx.any { it.contains("pickup") || it.contains("state") }) shouldBe true
        }

        test("metadata next_refresh partial index exists") {
            val idx = indexesOf("metadata")
            (idx.any { it.contains("next_refresh") || it.contains("refresh") }) shouldBe true
        }

        test("FTS5 virtual tables are present") {
            val names = tablesNamed()
            names shouldContainAll setOf("metadata_fts", "media_link_fts")
        }

        test("inserting a setting row with unknown tier is rejected by CHECK constraint") {
            val ex = runCatching {
                db.execute(
                    "INSERT INTO setting (key,value,type,tier,category,title,description,default_value,updated_at) " +
                        "VALUES ('test.bogus','x','string','huh','test','t','d','x',0)",
                )
            }
            ex.isFailure shouldBe true
        }
    })
