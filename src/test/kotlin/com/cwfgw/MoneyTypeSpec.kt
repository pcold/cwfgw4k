package com.cwfgw

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import java.io.File

private val MONEY_TOKENS =
    setOf("amount", "payout", "earnings", "cash", "money", "pot", "bets")

private val FLOAT_SQL = setOf("double precision", "real", "float", "float4", "float8")

private val FLOAT_LITERAL =
    Regex(
        """[+-]?(?:\d[\d_]*\.\d[\d_]*(?:[eE][+-]?\d[\d_]*)?""" +
            """|\.\d[\d_]*(?:[eE][+-]?\d[\d_]*)?|\d[\d_]*[eE][+-]?\d[\d_]*)[fF]?""",
    )

private val STRING_LITERAL =
    Regex("""${'"'}""[\s\S]*?${'"'}""|"(?:\\.|[^"\\\n])*"""")

private val DECLARATION_KEYWORDS = listOf("fun", "val", "var", "class", "constructor")

private val PARAM_PREFIX =
    Regex(
        """^(?:@\w+(?:\([^)]*\))?\s+|val\s+|var\s+|private\s+|public\s+|internal\s+|protected\s+""" +
            """|override\s+|const\s+|lateinit\s+|crossinline\s+|noinline\s+|vararg\s+)+""",
    )

private val MONEY_DUMP =
    """
    CREATE TABLE cwfgw4k.fantasy_scores (
        payout numeric(10, 4) NOT NULL,
        latency_seconds double precision NOT NULL,
        earnings double precision NOT NULL,
        total_cash real NOT NULL
    );
    """.trimIndent()

class MoneyTypeSpec :
    FunSpec({
        test("money in the schema and in Kotlin is numeric or BigDecimal, never a binary float") {
            val columns = schemaColumns(File("db/schema.sql").readText())
            columns.shouldNotBeEmpty()
            withClue("A money column is NUMERIC. double precision and real are the float forms") {
                moneyColumnViolations(columns).shouldBeEmpty()
            }
            val sources = mainKotlinSources()
            sources.shouldNotBeEmpty()
            val violations = sources.flatMap { (path, source) -> moneyKotlinViolations(path, source) }
            withClue("Money is BigDecimal. A latency or a ratio may stay Double") {
                violations.shouldBeEmpty()
            }
        }

        test("a latency or a ratio Double is not money") {
            moneyKotlinViolations("Probe.kt", "val ratio: Double = 1.0").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "val latencySeconds: Double = 1.0").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "fun park(latencySeconds: Double): Int = 0").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "const val MILLIS_PER_SECOND: Double = 1000.0").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "const val NANOS_PER_MILLI: Double = 1.0").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "val value: Double? = null").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "val ownershipPct: Double = 1.0").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "val points: Double = 1.0").shouldBeEmpty()
        }

        test("a money Double, Float, or float column fails") {
            violationText("val payout: Double = 1.0") shouldContainExactly listOf("payout: Double")
            violationText("val earnings: Double = 1.0") shouldContainExactly listOf("earnings: Double")
            violationText("val basePayout: Double = 1.0") shouldContainExactly listOf("basePayout: Double")
            violationText("val totalCash: Double = 1.0") shouldContainExactly listOf("totalCash: Double")
            violationText("val topTenMoney: Double = 1.0") shouldContainExactly listOf("topTenMoney: Double")
            violationText("val totalPot: Double = 1.0") shouldContainExactly listOf("totalPot: Double")
            violationText("val sideBets: Double = 1.0") shouldContainExactly listOf("sideBets: Double")
            violationText("val amount: Float = 1.0f") shouldContainExactly listOf("amount: Float")
            violationText("val tieFloor = 1.0") shouldContainExactly listOf("tieFloor: 1.0")
            violationText("val tieFloor = 1_000.0") shouldContainExactly listOf("tieFloor: 1_000.0")
            violationText("internal fun quotedPayout(payout: Double): Double = payout") shouldContainExactly
                listOf("payout: Double", "quotedPayout: Double")
            moneyKotlinViolations("Probe.kt", "val amount: BigDecimal = BigDecimal.ZERO").shouldBeEmpty()
            moneyKotlinViolations("Probe.kt", "val payoutMultiplier: BigDecimal = BigDecimal.ONE").shouldBeEmpty()
            moneyColumnViolations(schemaColumns(MONEY_DUMP)) shouldContainExactly
                listOf(
                    "cwfgw4k.fantasy_scores.earnings double precision",
                    "cwfgw4k.fantasy_scores.total_cash real",
                )
        }
    })

private fun violationText(source: String): List<String> =
    moneyKotlinViolations("Probe.kt", source).map { violation -> violation.substringAfter(" ") }

private fun moneyColumnViolations(columns: List<SchemaColumn>): List<String> =
    columns
        .filter { column -> isMoneyName(column.name) && isFloatSql(column.type) }
        .map { column -> "${column.schema}.${column.table}.${column.name} ${column.type}" }
        .sorted()

private fun isFloatSql(type: String): Boolean = type.lowercase().replace(Regex("\\s+"), " ") in FLOAT_SQL

private fun isMoneyName(name: String): Boolean {
    val tokens = moneyTokens(name)
    if (tokens.any { token -> token in MONEY_TOKENS }) return true
    return tokens.zipWithNext().any { (left, right) -> left == "tie" && right == "floor" }
}

private fun moneyTokens(name: String): List<String> =
    name.split('_').flatMap { piece -> camelPieces(piece) }.filter { piece -> piece.isNotEmpty() }

private fun camelPieces(piece: String): List<String> {
    val parts = ArrayList<String>()
    val current = StringBuilder()
    piece.forEachIndexed { index, char ->
        if (index > 0 && splitsCamel(piece[index - 1], char, piece.getOrNull(index + 1)) && current.isNotEmpty()) {
            parts += current.toString()
            current.clear()
        }
        current.append(char)
    }
    if (current.isNotEmpty()) parts += current.toString()
    return parts.map { part -> part.lowercase() }
}

private fun splitsCamel(
    prev: Char,
    char: Char,
    next: Char?,
): Boolean =
    (prev.isLowerCase() && char.isUpperCase()) ||
        (prev.isUpperCase() && char.isUpperCase() && next?.isLowerCase() == true) ||
        (prev.isLetter() && char.isDigit()) ||
        (prev.isDigit() && char.isLetter())

private fun mainKotlinSources(): List<Pair<String, String>> =
    File("src/main/kotlin")
        .walkTopDown()
        .filter { file -> file.isFile && file.extension == "kt" }
        .map { file -> file.invariantSeparatorsPath to file.readText() }
        .toList()

private fun moneyKotlinViolations(
    path: String,
    source: String,
): List<String> {
    val text = declarationText(source)
    val hits = ArrayList<String>()
    var index = 0
    while (index < text.length) {
        val next = nextKeyword(text, index) ?: break
        hits +=
            when (next.keyword) {
                "fun" -> functionHits(text, next.at)
                "val", "var" -> listOfNotNull(propertyHit(text, next.at))
                "class" -> classParameterHits(text, next.at)
                else -> constructorParameterHits(text, next.at)
            }
        index = next.at + next.keyword.length
    }
    return hits.distinct().map { hit -> "$path $hit" }
}

private fun declarationText(source: String): String =
    STRING_LITERAL.replace(codeOf(source)) { match -> " ".repeat(match.value.length) }

private data class KeywordAt(
    val keyword: String,
    val at: Int,
)

private fun nextKeyword(
    text: String,
    from: Int,
): KeywordAt? =
    DECLARATION_KEYWORDS.mapNotNull { keyword ->
        findKeyword(text, keyword, from)?.let { at -> KeywordAt(keyword, at) }
    }.minByOrNull { found -> found.at }

private fun findKeyword(
    text: String,
    keyword: String,
    from: Int,
): Int? {
    var index = from
    while (index < text.length) {
        val at = text.indexOf(keyword, index)
        if (at < 0) return null
        val before = text.getOrNull(at - 1)
        val after = text.getOrNull(at + keyword.length)
        val leftOk = before == null || (!before.isLetterOrDigit() && before != '_')
        val rightOk = after == null || (!after.isLetterOrDigit() && after != '_')
        if (leftOk && rightOk) return at
        index = at + keyword.length
    }
    return null
}

private fun functionHits(
    text: String,
    funAt: Int,
): List<String> {
    var index = skipSpace(text, funAt + 3)
    if (text.getOrNull(index) == '<') {
        index = afterBalanced(text, index, '<', '>')
        index = skipSpace(text, index)
    }
    val name = readDottedName(text, index) ?: return emptyList()
    index = skipSpace(text, name.next)
    if (text.getOrNull(index) != '(') return emptyList()
    val close = balancedClose(text, index, '(', ')')
    if (close >= text.length) return emptyList()
    val hits = parameterHits(text.substring(index + 1, close)).toMutableList()
    index = skipSpace(text, close + 1)
    if (text.getOrNull(index) == ':') {
        moneyHit(name.value, readType(text, index + 1))?.let { hit -> hits += hit }
    }
    return hits
}

private fun propertyHit(
    text: String,
    keywordAt: Int,
): String? {
    var index = skipSpace(text, keywordAt + 3)
    val name = readIdent(text, index) ?: return null
    index = skipSpace(text, index + name.length)
    return when (text.getOrNull(index)) {
        ':' -> moneyHit(name, readType(text, index + 1))
        '=' -> moneyLiteral(name, readInitializer(text, index + 1))
        else -> null
    }
}

private fun classParameterHits(
    text: String,
    classAt: Int,
): List<String> {
    var index = skipSpace(text, classAt + "class".length)
    val name = readIdent(text, index) ?: return emptyList()
    index = skipSpace(text, index + name.length)
    if (text.getOrNull(index) == '<') {
        index = afterBalanced(text, index, '<', '>')
        index = skipSpace(text, index)
    }
    return parameterListHits(text, index)
}

private fun constructorParameterHits(
    text: String,
    at: Int,
): List<String> = parameterListHits(text, skipSpace(text, at + "constructor".length))

private fun parameterListHits(
    text: String,
    openAt: Int,
): List<String> {
    if (text.getOrNull(openAt) != '(') return emptyList()
    val close = balancedClose(text, openAt, '(', ')')
    if (close >= text.length) return emptyList()
    return parameterHits(text.substring(openAt + 1, close))
}

private fun parameterHits(list: String): List<String> =
    splitParams(list).mapNotNull { segment ->
        val cleaned = PARAM_PREFIX.replace(segment.trim(), "")
        val name = readIdent(cleaned, 0) ?: return@mapNotNull null
        val after = skipSpace(cleaned, name.length)
        if (cleaned.getOrNull(after) != ':') return@mapNotNull null
        moneyHit(name, readType(cleaned, after + 1))
    }

private fun moneyHit(
    name: String,
    shown: String,
): String? {
    val display = shown.trim().trimEnd(',')
    if (!isMoneyName(name)) return null
    if (isBinaryFloat(display)) return "$name: $display"
    return null
}

private fun moneyLiteral(
    name: String,
    shown: String,
): String? {
    val display = shown.trim().trimEnd(',')
    if (!isMoneyName(name) || !FLOAT_LITERAL.matches(display)) return null
    return "$name: $display"
}

private fun isBinaryFloat(type: String): Boolean {
    val simple = type.removeSuffix("?").trim().substringBefore('<').substringAfterLast('.').trim()
    return simple == "Double" || simple == "Float"
}

private fun readType(
    text: String,
    start: Int,
): String = readUntil(text, skipSpace(text, start), stopAtNewline = true)

private fun readInitializer(
    text: String,
    start: Int,
): String = readUntil(text, skipSpace(text, start), stopAtNewline = true)

private fun readUntil(
    text: String,
    start: Int,
    stopAtNewline: Boolean,
): String {
    var index = start
    var angle = 0
    var paren = 0
    while (index < text.length) {
        when (text[index]) {
            '<' -> angle += 1
            '>' -> angle -= 1
            '(' -> paren += 1
            ')' -> {
                if (depthClear(angle, paren)) return text.substring(start, index)
                paren -= 1
            }
            '=', ',', '{' -> if (depthClear(angle, paren)) return text.substring(start, index)
            '\n' -> if (stopAtNewline && depthClear(angle, paren)) return text.substring(start, index)
        }
        index += 1
    }
    return text.substring(start)
}

private fun depthClear(
    angle: Int,
    paren: Int,
): Boolean = angle == 0 && paren == 0

private fun splitParams(list: String): List<String> {
    val parts = ArrayList<String>()
    var start = 0
    var angle = 0
    var paren = 0
    list.forEachIndexed { index, char ->
        when (char) {
            '<' -> angle += 1
            '>' -> angle -= 1
            '(' -> paren += 1
            ')' -> paren -= 1
            ',' ->
                if (angle == 0 && paren == 0) {
                    parts += list.substring(start, index)
                    start = index + 1
                }
        }
    }
    parts += list.substring(start)
    return parts
}

private data class DottedName(
    val value: String,
    val next: Int,
)

private fun readDottedName(
    text: String,
    start: Int,
): DottedName? {
    var index = start
    var last = ""
    var ident = readIdent(text, index)
    while (ident != null) {
        last = ident
        index += ident.length
        if (text.getOrNull(index) == '.') {
            index += 1
            ident = readIdent(text, index)
        } else {
            ident = null
        }
    }
    if (last.isEmpty()) return null
    return DottedName(value = last, next = index)
}

private fun readIdent(
    text: String,
    start: Int,
): String? {
    val first = text.getOrNull(start) ?: return null
    if (!first.isLetter() && first != '_') return null
    var index = start + 1
    while (index < text.length) {
        val char = text[index]
        if (!char.isLetterOrDigit() && char != '_') break
        index += 1
    }
    return text.substring(start, index)
}

private fun skipSpace(
    text: String,
    start: Int,
): Int {
    var index = start
    while (index < text.length && text[index].isWhitespace()) index += 1
    return index
}

private fun balancedClose(
    text: String,
    openAt: Int,
    open: Char,
    close: Char,
): Int {
    var depth = 0
    var index = openAt
    while (index < text.length) {
        when (text[index]) {
            open -> depth += 1
            close -> {
                depth -= 1
                if (depth == 0) return index
            }
        }
        index += 1
    }
    return text.length
}

private fun afterBalanced(
    text: String,
    openAt: Int,
    open: Char,
    close: Char,
): Int {
    val closeAt = balancedClose(text, openAt, open, close)
    return if (closeAt >= text.length) text.length else closeAt + 1
}
