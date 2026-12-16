package com.cwfgw

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import java.io.File

private val MIXED_CASE_DUMP =
    """
    CREATE TABLE cwfgw.sessions (
        user_id uuid NOT NULL,
        createdAt uuid NOT NULL,
        "userId" uuid NOT NULL
    );
    """.trimIndent()

class ColumnCaseSpec :
    FunSpec({
        test("every column in db/schema.sql is snake_case") {
            val columns = schemaColumns(File("db/schema.sql").readText())
            columns.shouldNotBeEmpty()
            columns.shouldContain(SchemaColumn("cwfgw4k", "fantasy_scores", "position", "integer"))
            columns.shouldContain(SchemaColumn("cwfgw4k", "cache", "expires_at", "timestamp with time zone"))
            columns.shouldContain(SchemaColumn("cwfgw4k", "fantasy_scores", "points", "numeric(12,4)"))
            withClue("Rename the column in the migration. pg_dump quotes a camelCase name and leaves snake_case bare") {
                columnCaseViolations(columns).shouldBeEmpty()
            }
        }

        test("a camelCase column fails and a snake_case column does not") {
            val columns = schemaColumns(MIXED_CASE_DUMP)
            columns.map { column -> column.name } shouldContainExactly listOf("user_id", "createdAt", "userId")
            columnCaseViolations(columns) shouldContainExactly
                listOf("cwfgw.sessions.createdAt", "cwfgw.sessions.userId")
        }
    })

private fun columnCaseViolations(columns: List<SchemaColumn>): List<String> =
    columns
        .filterNot { column -> isSnakeCase(column.name) }
        .map { column -> "${column.schema}.${column.table}.${column.name}" }
