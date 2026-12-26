package com.cwfgw.cache

import com.cwfgw.testing.migrateSchemaTo
import com.cwfgw.testing.postgresHarness
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import org.jooq.DSLContext

private const val SCHEMA = "response_cache_text"

private fun DSLContext.insertBody(
    key: String,
    body: String,
) {
    execute("INSERT INTO $SCHEMA.cache (key, value, expires_at) VALUES ('$key', '$body', now() + interval '1 hour')")
}

class ResponseCacheTextMigrationSpec : FunSpec({

    val postgres = postgresHarness()

    test("V030 drops a live body JSONB had respaced, and keeps one stored after it as written") {
        postgres.migrateSchemaTo(SCHEMA, "29")
        postgres.dsl.insertBody("rev-a /api/v1/seasons", """[{"seasonYear":2026}]""")

        postgres.migrateSchemaTo(SCHEMA, "30")
        postgres.dsl.insertBody("rev-b /api/v1/seasons", """[{"seasonYear":2026}]""")

        postgres.dsl.fetch("SELECT value FROM $SCHEMA.cache").getValues(0, String::class.java) shouldContainExactly
            listOf("""[{"seasonYear":2026}]""")
    }
})
