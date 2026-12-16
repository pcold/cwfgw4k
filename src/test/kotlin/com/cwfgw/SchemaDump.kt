// The parser owns this file. SchemaColumn is the row it returns, not a reason to rename the file.
@file:Suppress("ktlint:standard:filename", "MatchingDeclarationName")

package com.cwfgw

import kotlin.text.MatchResult

/**
 * One column from a `pg_dump` `CREATE TABLE`. [type] is the SQL type as written, cut before
 * `DEFAULT`, `NOT`, `NULL`, or `CONSTRAINT`, so `double precision` and `numeric(12,4)` stay intact.
 */
internal data class SchemaColumn(
    val schema: String,
    val table: String,
    val name: String,
    val type: String,
)

private val CREATE_TABLE =
    Regex("""CREATE\s+(?:UNLOGGED\s+)?TABLE\s+(\w+)\.(\w+)\s*\(""")

private val COLUMN =
    Regex("""^(?:"([^"]+)"|([A-Za-z_][A-Za-z0-9_]*))\s+(.+)$""")

private val TYPE_CUT = Regex("""\b(?:DEFAULT|NOT|NULL|CONSTRAINT)\b""")

internal fun schemaColumns(dump: String): List<SchemaColumn> =
    CREATE_TABLE.findAll(dump).flatMap { header ->
        val schema = header.group(1)
        val table = header.group(2)
        tableBody(dump, header.range.last + 1).lineSequence().mapNotNull { line ->
            columnOf(schema, table, line)
        }
    }.toList()

private fun tableBody(
    dump: String,
    start: Int,
): String {
    val end = dump.indexOf("\n);", start)
    check(end >= 0) { "CREATE TABLE starting at $start has no closing );" }
    return dump.substring(start, end)
}

private fun columnOf(
    schema: String,
    table: String,
    line: String,
): SchemaColumn? {
    val trimmed = line.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("CONSTRAINT")) return null
    val match = COLUMN.matchEntire(trimmed) ?: return null
    val quoted = match.group(1)
    val name = quoted.ifEmpty { match.group(2) }
    val type = sqlType(match.group(3))
    if (name.isEmpty() || type.isEmpty()) return null
    return SchemaColumn(schema = schema, table = table, name = name, type = type)
}

private fun MatchResult.group(index: Int): String =
    groupValues.getOrNull(index) ?: error("pattern group $index is present on a successful match")

private fun sqlType(rest: String): String {
    val cut = TYPE_CUT.find(rest)?.range?.first ?: rest.length
    return rest.substring(0, cut).trim().trimEnd(',').trim()
}
