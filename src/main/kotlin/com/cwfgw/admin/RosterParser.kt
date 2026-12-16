package com.cwfgw.admin

import com.cwfgw.result.Result

/**
 * Parses a tab-separated roster file into [ParsedTeam] entries — admin
 * tooling for bulk-importing the league's draft results from a copy-paste
 * out of a spreadsheet. Pure: no IO, no DB. The result feeds
 * [AdminService.previewRoster] which matches names to existing golfers.
 *
 * Required format — TSV or CSV with the header row exactly as below.
 * Format is auto-detected from the header line: if it contains a tab the
 * whole file is parsed as TSV, otherwise as CSV. Mixed-separator files
 * fail validation on the first non-conforming row.
 * ```
 * team_number\tteam_name\tround\tplayer_name\townership_pct
 * 1\tBROWN\t1\tScottie Scheffler\t75
 * 1\tBROWN\t2\tJustin Rose\t
 * 1\tBROWN\t3\tShane Lowry\t100
 * 2\tWOMBLE\t1\tScottie Scheffler\t25
 * ```
 * or
 * ```
 * team_number,team_name,round,player_name,ownership_pct
 * 1,BROWN,1,Scottie Scheffler,75
 * 1,BROWN,2,Justin Rose,
 * 1,BROWN,3,Shane Lowry,100
 * 2,WOMBLE,1,Scottie Scheffler,25
 * ```
 *
 *  - Header is required and validated exactly. Wrong column order or names
 *    fail with a clear message rather than silently misaligning data.
 *  - One row per pick. Multiple rows with the same `team_number` aggregate
 *    into one [ParsedTeam].
 *  - `team_name` matches case-insensitively across rows for the same number;
 *    the parser normalizes to UPPER so downstream lookups can compare
 *    case-insensitively.
 *  - `player_name` is the full name as it appears in the golfers table
 *    ("Scottie Scheffler", "Cameron Young"). The parser normalizes to init
 *    cap so "scottie SCHEFFLER" and "SCOTTIE SCHEFFLER" land identically;
 *    capitalization resets after spaces, dots, hyphens, and apostrophes so
 *    "K.H. Lee" and "Jean-Paul" survive intact. Empty player names fail; the
 *    parser doesn't validate that the format looks like a name — that's
 *    AdminService's job.
 *  - `ownership_pct` is `1`–`100`. Empty cell *or* missing trailing column
 *    → 100 (the common case). Spreadsheet exports often drop the trailing
 *    empty column entirely, so a row with only four cells is accepted.
 *  - Blank lines are skipped to be forgiving about copy-paste artifacts.
 */
data class ParsedTeam(
    val teamNumber: Int,
    val teamName: String,
    val picks: List<ParsedPick>,
)

data class ParsedPick(
    val round: Int,
    val playerName: String,
    val ownershipPct: Int,
)

sealed interface RosterParseError {
    /** Header missing, malformed, or columns out of order. Stops the whole parse — there's nothing salvageable. */
    data class InvalidHeader(val message: String) : RosterParseError

    /** All bad data rows collected; operators see every problem at once. */
    data class InvalidRows(val errors: List<RowError>) : RosterParseError

    data class RowError(val rowNumber: Int, val message: String)
}

object RosterParser {
    fun parse(text: String): Result<List<ParsedTeam>, RosterParseError> {
        val numberedLines =
            text.lineSequence()
                .mapIndexed { idx, line -> idx + 1 to line }
                .filter { (_, line) -> line.isNotBlank() }
                .toList()
        val (_, headerLine) =
            numberedLines.firstOrNull() ?: return Result.Err(RosterParseError.InvalidHeader("Empty input"))
        val separator = detectSeparator(headerLine)
        validateHeader(headerLine, separator)?.let { return Result.Err(it) }

        val rows = mutableListOf<ParsedRow>()
        val errors = mutableListOf<RosterParseError.RowError>()
        for ((rowNumber, line) in numberedLines.drop(1)) {
            when (val r = parseRow(line, separator)) {
                is RowResult.Ok -> rows += r.row
                is RowResult.Err -> errors += RosterParseError.RowError(rowNumber, r.message)
            }
        }
        if (errors.isNotEmpty()) return Result.Err(RosterParseError.InvalidRows(errors))

        return aggregateByTeam(rows)
    }

    /** Tab in the header → TSV; otherwise CSV. Pasted snippets often lose tabs in transit. */
    private fun detectSeparator(headerLine: String): Char = if ('\t' in headerLine) '\t' else ','

    private fun validateHeader(
        line: String,
        separator: Char,
    ): RosterParseError.InvalidHeader? {
        val cells = line.split(separator).map(String::trim)
        if (cells != EXPECTED_HEADER) {
            val expected = EXPECTED_HEADER.joinToString(separator.toString())
            val got = cells.joinToString(separator.toString())
            return RosterParseError.InvalidHeader("Header row must be exactly: $expected (got: $got)")
        }
        return null
    }

    private fun parseRow(
        line: String,
        separator: Char,
    ): RowResult {
        val cells = line.split(separator)
        // Accept the trailing ownership_pct column being either present (5
        // cells, possibly empty) or omitted entirely (4 cells); both forms
        // map to the 100 default. Spreadsheet exports frequently strip the
        // last empty column.
        val expectedSizes = "${EXPECTED_HEADER.size - 1} or ${EXPECTED_HEADER.size}"
        val sepLabel = if (separator == '\t') "tab-separated" else "comma-separated"
        if (cells.size != EXPECTED_HEADER.size && cells.size != EXPECTED_HEADER.size - 1) {
            return RowResult.Err("expected $expectedSizes $sepLabel cells, got ${cells.size}")
        }
        val rawTeamNumber = cells.getOrNull(0) ?: error("team_number cell missing after the size check")
        val rawTeamName = cells.getOrNull(1) ?: error("team_name cell missing after the size check")
        val rawRound = cells.getOrNull(2) ?: error("round cell missing after the size check")
        val rawPlayerNameCell = cells.getOrNull(3) ?: error("player_name cell missing after the size check")
        val teamNumber =
            rawTeamNumber.trim().toIntOrNull()
                ?: return RowResult.Err("invalid team_number: '$rawTeamNumber'")
        val teamName = rawTeamName.trim().uppercase()
        if (teamName.isEmpty()) return RowResult.Err("team_name is empty")
        val round =
            rawRound.trim().toIntOrNull()
                ?: return RowResult.Err("invalid round: '$rawRound'")
        val rawPlayerName = rawPlayerNameCell.trim()
        if (rawPlayerName.isEmpty()) return RowResult.Err("player_name is empty")
        val playerName = rawPlayerName.toInitCap()
        val ownership =
            when (val raw = cells.getOrNull(4)?.trim().orEmpty()) {
                "" -> OWNERSHIP_PCTS.last
                else ->
                    raw.toIntOrNull()?.takeIf { it in OWNERSHIP_PCTS }
                        ?: return RowResult.Err(
                            "ownership_pct must be ${OWNERSHIP_PCTS.first}–${OWNERSHIP_PCTS.last} or empty " +
                                "(got: '$raw')",
                        )
            }
        return RowResult.Ok(
            ParsedRow(
                teamNumber = teamNumber,
                teamName = teamName,
                pick = ParsedPick(round = round, playerName = playerName, ownershipPct = ownership),
            ),
        )
    }

    /**
     * Group rows by team_number while keeping insertion order. The first row
     * for a given team sets the canonical name; later rows must agree
     * (case-insensitively, since [parseRow] already uppercased).
     */
    private fun aggregateByTeam(rows: List<ParsedRow>): Result<List<ParsedTeam>, RosterParseError> {
        val byTeam = linkedMapOf<Int, ParsedTeam>()
        val errors = mutableListOf<RosterParseError.RowError>()
        for ((rowIndex, row) in rows.withIndex()) {
            val existing = byTeam[row.teamNumber]
            if (existing != null && existing.teamName != row.teamName) {
                // +1 for the header row, +1 because rowIndex is 0-based.
                val rowNumber = rowIndex + 2
                errors +=
                    RosterParseError.RowError(
                        rowNumber = rowNumber,
                        message =
                            "team ${row.teamNumber} name conflict: " +
                                "'${row.teamName}' but earlier rows used '${existing.teamName}'",
                    )
                continue
            }
            byTeam[row.teamNumber] =
                ParsedTeam(
                    teamNumber = row.teamNumber,
                    teamName = row.teamName,
                    picks = existing?.picks.orEmpty() + row.pick,
                )
        }
        return if (errors.isEmpty()) {
            Result.Ok(byTeam.values.toList())
        } else {
            Result.Err(RosterParseError.InvalidRows(errors))
        }
    }

    /** Header columns, in required order. Exposed so test fixtures can build matching rows. */
    val EXPECTED_HEADER: List<String> = listOf("team_number", "team_name", "round", "player_name", "ownership_pct")
}

/**
 * Normalize a free-text name to init cap. Capitalizes the first letter of
 * each token; tokens are split on space, dot, hyphen, and apostrophe so
 * dotted initials ("K.H. Lee") and hyphenated/apostrophed surnames
 * ("Jean-Paul", "O'Connor") capitalize correctly. Lowercases everything
 * else, so "JUSTIN ROSE" and "justin rose" both land as "Justin Rose".
 */
private fun String.toInitCap(): String {
    val name = this
    return buildString(name.length) {
        name.forEachIndexed { index, ch ->
            val previous = name.getOrNull(index - 1)
            append(
                when {
                    ch.isNameTokenBoundary() -> ch
                    previous == null || previous.isNameTokenBoundary() -> ch.uppercaseChar()
                    else -> ch.lowercaseChar()
                },
            )
        }
    }
}

private fun Char.isNameTokenBoundary(): Boolean = isWhitespace() || this in NAME_PUNCTUATION_BOUNDARIES

private val NAME_PUNCTUATION_BOUNDARIES = setOf('.', '-', '\'')

private data class ParsedRow(
    val teamNumber: Int,
    val teamName: String,
    val pick: ParsedPick,
)

private sealed interface RowResult {
    data class Ok(val row: ParsedRow) : RowResult

    data class Err(val message: String) : RowResult
}
