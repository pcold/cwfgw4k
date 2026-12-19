package com.cwfgw

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.isRegularFile

/**
 * Constraints a comment used to claim, now a build failure. Each check has a twin that feeds the bad example to the
 * same predicate, so putting that example back fails the check.
 */
class ClaimedConstraintSpec : FunSpec({
    test("the detekt baseline admits no new finding") {
        val current = baselineIds(read("detekt-baseline.xml"))

        current.size shouldBe BASELINE_ID_COUNT
        sha256(current) shouldBe BASELINE_ID_SHA256
    }

    test("an id the pinned baseline does not have is a new finding, and dropping one is not") {
        admitsNewFinding(pinned = setOf("kept"), current = setOf("kept", "new")) shouldBe true
        admitsNewFinding(pinned = setOf("kept", "gone"), current = setOf("kept")) shouldBe false
    }

    test("docker compose database defaults match application.yaml") {
        val compose = composeDefaults(read("docker-compose.yml"))
        val yaml = yamlDefaults(read("src/main/resources/application.yaml"))

        compose shouldBe yaml
    }

    test("a password default that is not the compose password does not match") {
        val compose = "POSTGRES_DB: cwfgw4k\nPOSTGRES_USER: cwfgw4k\nPOSTGRES_PASSWORD: cwfgw4k\n"
        val yaml =
            """
            db:
              jdbcUrl: ${'$'}{DB_JDBC_URL:-jdbc:postgresql://localhost:5432/cwfgw4k}
              user: ${'$'}{DB_USER:-cwfgw4k}
              password: ${'$'}{DB_PASSWORD:-other}

            auth:
            """.trimIndent()

        composeDefaults(compose) shouldBe DbDefaults("cwfgw4k", "cwfgw4k", "cwfgw4k")
        (yamlDefaults(yaml) == composeDefaults(compose)) shouldBe false
    }

    test("NAME_PADDING is the seasons_name_not_blank character class") {
        val literal = paddingLiteral(read("src/main/kotlin/com/cwfgw/seasons/CreateSeasonViolation.kt"))
        val sqlClass = blankClass(read("src/main/resources/db/migration/V018__seasons_name_not_blank.sql"))

        paddingMatches(literal, sqlClass) shouldBe true
    }

    test("a padding literal that drops a newline is not the SQL class") {
        val sqlClass = " \\t\\n\\r\\v\\f"

        paddingMatches(" \\t\\n\\r\\u000B\\u000C", sqlClass) shouldBe true
        paddingMatches(" \\t\\r\\u000B\\u000C", sqlClass) shouldBe false
    }

    test("draft rounds, ownership percents, and rounds per report sit in the roster CHECKs") {
        val admin = read("src/main/kotlin/com/cwfgw/admin/AdminService.kt")
        val report = read("src/main/kotlin/com/cwfgw/reports/WeeklyReportService.kt")
        val sql = read("src/main/resources/db/migration/V026__roster_and_status_values_in_range.sql")

        rosterRangesAgree(admin, report, sql) shouldBe true
    }

    test("a report round count that is not the last draft round does not agree") {
        val admin = "val DRAFT_ROUNDS: IntRange = 1..8\nval OWNERSHIP_PCTS: IntRange = 1..100\n"
        val sql = "draft_round BETWEEN 1 AND 8\nownership_pct > 0 AND ownership_pct <= 100\n"

        rosterRangesAgree(admin, "const val ROUNDS_PER_REPORT = 8", sql) shouldBe true
        rosterRangesAgree(admin, "const val ROUNDS_PER_REPORT = 7", sql) shouldBe false
    }

    test("the UI names the draft-round axis once, and it is DRAFT_ROUNDS") {
        val rounds = intRange(read("src/main/kotlin/com/cwfgw/admin/AdminService.kt"), "DRAFT_ROUNDS").toList()
        val copies = draftRoundAxisFiles(productionUiSources())

        uiDraftRounds(read("ui/src/shared/util/draftRounds.ts")) shouldBe rounds
        copies shouldBe listOf("ui/src/shared/util/draftRounds.ts")
    }

    test("a short axis is not DRAFT_ROUNDS, and a second file that spells the axis is a copy") {
        val axis = "export const DRAFT_ROUNDS = [1, 2, 3, 4, 5, 6, 7, 8] as const\n"
        val short = "export const DRAFT_ROUNDS = [1, 2, 3, 4, 5, 6, 7] as const\n"
        val files =
            listOf(
                "ui/src/shared/util/draftRounds.ts" to axis,
                "ui/src/features/rosters/RostersView.tsx" to "const ROUNDS = [1, 2, 3, 4, 5, 6, 7, 8] as const\n",
            )

        uiDraftRounds(axis) shouldBe (1..8).toList()
        uiDraftRounds(short) shouldBe (1..7).toList()
        draftRoundAxisFiles(files) shouldBe
            listOf(
                "ui/src/features/rosters/RostersView.tsx",
                "ui/src/shared/util/draftRounds.ts",
            )
    }

    test("ESPN production code does not name appJson") {
        val leaks =
            kotlinSources("src/main/kotlin/com/cwfgw/espn").filter { path -> namesAppJson(Files.readString(path)) }

        withClue(leaks.map { path -> repoRoot.relativize(path).toString() }) {
            leaks.shouldBeEmpty()
        }
    }

    test("an ESPN file that names appJson is a leak") {
        namesAppJson("val json = appJson") shouldBe true
        namesAppJson("private val espnJson = Json { }") shouldBe false
    }

    test("SAFE_SCALAR_TYPES does not name BigDecimal") {
        val block = safeScalarBlock(read("detekt-rules/src/main/kotlin/com/cwfgw/detekt/UnsafeMessageInterpolation.kt"))

        namesBigDecimal(block) shouldBe false
    }

    test("adding BigDecimal to the safe scalar set is a leak") {
        namesBigDecimal("\"kotlin.Int\",\n") shouldBe false
        namesBigDecimal("\"java.math.BigDecimal\",\n") shouldBe true
    }

    test("ScoringService does not take another service") {
        val source = read("src/main/kotlin/com/cwfgw/scoring/ScoringService.kt")
        val constructor = primaryConstructor(source, "ScoringService")

        dependsOnAnotherService(constructor) shouldBe false
    }

    test("a ScoringService constructor that takes LiveOverlayService depends on another service") {
        val bad = "class ScoringService(\n    private val live: LiveOverlayService,\n)"

        dependsOnAnotherService(primaryConstructor(bad, "ScoringService")) shouldBe true
    }

    test("Application.module does not read the process environment") {
        readsProcessEnvironment(read("src/main/kotlin/com/cwfgw/App.kt")) shouldBe false
    }

    test("System.getenv inside Application.module reads the process environment") {
        val getenv = "fun Application.module(services: AppServices) { System.getenv(\"DB_PASSWORD\") }"
        val property = "fun Application.module(services: AppServices) { System.getProperty(\"user.dir\") }"

        readsProcessEnvironment(getenv) shouldBe true
        readsProcessEnvironment(property) shouldBe false
    }

    test("the pool metric line keeps active, idle, waiting, and total") {
        poolMetricFields(read("src/main/kotlin/com/cwfgw/App.kt")) shouldBe POOL_FIELDS
        read("ops/alerts/cwfgw4k-5xx-rate.yaml").contains("cwfgw4k.db.pool") shouldBe true
    }

    test("a pool line that drops waiting is not the metric") {
        poolMetricFields("cwfgw4k.db.pool active=1 idle=1 total=2") shouldBe setOf("active=", "idle=", "total=")
    }

    test("slow transaction kinds stay get, read, and update") {
        val source = read("src/main/kotlin/com/cwfgw/db/Transactor.kt")

        slowTxKinds(source) shouldBe SLOW_TX_KINDS
        slowTxPrefix(source) shouldBe true
        read("ops/alerts/cwfgw4k-5xx-rate.yaml").contains("cwfgw4k.db.slow_tx") shouldBe true
    }

    test("a renamed slow transaction kind is not the set ops searches for") {
        val bad = "override val kind: String = \"get\"\noverride val kind: String = \"slow-read\"\n"

        slowTxKinds(bad) shouldBe setOf("get", "slow-read")
        (slowTxKinds(bad) == SLOW_TX_KINDS) shouldBe false
    }

    test("cache event tokens extract to the metric's documented labels") {
        val yaml = read("ops/metrics/cwfgw4k_cache.yaml")
        val tokens = cacheEventTokens()

        tokens.all { token -> eventTokenFits(token, extractorBody(yaml), documentedCacheEvents(yaml)) } shouldBe true
    }

    test("a hyphenated cache event whose label is not documented does not fit") {
        eventTokenFits("fetch-enter", "[a-z]+", setOf("fetch")) shouldBe true
        eventTokenFits("user-body", "[a-z]+", setOf("fetch")) shouldBe false
        eventTokenFits("fetch_enter", "[a-z]+", setOf("fetch")) shouldBe false
    }

    test("cachedRespond is only called from the report routes") {
        val leaks = kotlinSources("src/main/kotlin").filter { path -> cachedRespondLeak(path) }

        withClue(leaks.map { path -> repoRoot.relativize(path).toString() }) {
            leaks.shouldBeEmpty()
        }
    }

    test("cachedRespond in a user route is a leak, and the report routes are not") {
        val call = "cachedRespond(cache) { report() }"

        cachedRespondLeak("admin/UserRoutes.kt", call) shouldBe true
        cachedRespondLeak("reports/ReportRoutes.kt", call) shouldBe false
        cachedRespondLeak("other/ReportRoutes.kt", call) shouldBe true
    }

    test("a cache key is built only in RequestCache") {
        val leaks = kotlinSources("src/main/kotlin").filter { path -> buildsCacheKey(path) }

        withClue(leaks.map { path -> repoRoot.relativize(path).toString() }) {
            leaks.shouldBeEmpty()
        }
    }

    test("repository.get on a CacheRepository outside RequestCache builds a key") {
        val bad = "class Other(private val repository: CacheRepository) { fun read() = repository.get(key) }"

        buildsCacheKey("admin/Other.kt", bad) shouldBe true
        buildsCacheKey("cache/RequestCache.kt", bad) shouldBe false
        buildsCacheKey("reports/RequestCache.kt", bad) shouldBe true
    }
})

private const val BASELINE_ID_COUNT = 78

private const val BASELINE_ID_SHA256 = "6c516c7152c64f76874e84f6b01cd7c06f496aa828f7100f6ec5f33149986623"

private val POOL_FIELDS = setOf("active=", "idle=", "waiting=", "total=")

private val SLOW_TX_KINDS = setOf("get", "read", "update")

private val repoRoot: Path =
    Path.of(System.getProperty("user.dir")).also { root ->
        check(root.resolve("settings.gradle.kts").isRegularFile()) {
            "user.dir ($root) is not the repo root, so the file scan would miss ui/"
        }
    }

private data class DbDefaults(
    val database: String,
    val user: String,
    val password: String,
)

private fun read(relative: String): String = Files.readString(repoRoot.resolve(relative))

private fun kotlinSources(relative: String): List<Path> =
    Files.walk(repoRoot.resolve(relative)).use { paths ->
        paths.filter { path -> path.isRegularFile() && path.fileName.toString().endsWith(".kt") }.toList()
    }

private fun baselineIds(xml: String): Set<String> =
    Regex("""<ID>(.*?)</ID>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).map { match -> match.captured(1) }.toSet()

private fun admitsNewFinding(
    pinned: Set<String>,
    current: Set<String>,
): Boolean = (current - pinned).isNotEmpty()

private fun sha256(ids: Set<String>): String =
    HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(ids.sorted().joinToString("\n").toByteArray()),
    )

private fun composeDefaults(compose: String): DbDefaults =
    DbDefaults(
        database = setting(compose, "POSTGRES_DB"),
        user = setting(compose, "POSTGRES_USER"),
        password = setting(compose, "POSTGRES_PASSWORD"),
    )

private fun yamlDefaults(yaml: String): DbDefaults {
    val block = yaml.substringAfter("db:\n").substringBefore("\n\n")
    return DbDefaults(
        database = hoisted(line(block, "jdbcUrl")).substringAfterLast('/'),
        user = hoisted(line(block, "user")),
        password = hoisted(line(block, "password")),
    )
}

private fun setting(
    text: String,
    key: String,
): String = Regex("""$key:\s*(\S+)""").find(text)?.groupValues?.get(1) ?: error("no $key")

private fun line(
    block: String,
    key: String,
): String = block.lineSequence().first { candidate -> candidate.trimStart().startsWith("$key:") }

private fun hoisted(line: String): String = Regex(""":-([^}]+)}""").find(line)?.groupValues?.get(1) ?: error(line)

private fun paddingLiteral(source: String): String =
    Regex("""const val NAME_PADDING = "([^"]*)"""").find(source)?.groupValues?.get(1) ?: error("no NAME_PADDING")

private fun blankClass(sql: String): String {
    val line = sql.lineSequence().first { candidate -> "seasons_name_not_blank" in candidate }
    return Regex("""\[\^([^]]+)]""").find(line)?.groupValues?.get(1) ?: error(line)
}

private fun paddingMatches(
    literal: String,
    classBody: String,
): Boolean = unescapeKotlin(literal).toSet() == unescapeSql(classBody).toSet()

private fun unescapeKotlin(literal: String): String = unescape(literal, unicode = true)

private fun unescapeSql(classBody: String): String = unescape(classBody, unicode = false)

private fun unescape(
    text: String,
    unicode: Boolean,
): String {
    val out = StringBuilder()
    var index = 0
    while (index < text.length) {
        val char = text[index]
        if (char != '\\' || index + 1 >= text.length) {
            out.append(char)
            index += 1
        } else {
            index += appendEscape(out, text, index, unicode = unicode)
        }
    }
    return out.toString()
}

private fun appendEscape(
    out: StringBuilder,
    text: String,
    index: Int,
    unicode: Boolean,
): Int =
    when (text[index + 1]) {
        't' -> {
            out.append('\t')
            2
        }
        'n' -> {
            out.append('\n')
            2
        }
        'r' -> {
            out.append('\r')
            2
        }
        'v' -> {
            out.append('\u000B')
            2
        }
        'f' -> {
            out.append('\u000C')
            2
        }
        'u' -> {
            check(unicode) { "SQL class has a unicode escape" }
            out.append(text.substring(index + 2, index + 6).toInt(16).toChar())
            6
        }
        else -> {
            out.append(text[index + 1])
            2
        }
    }

private val DRAFT_ROUND_AXIS = Regex("""\[\s*1\s*,\s*2\s*,\s*3\s*,\s*4\s*,\s*5\s*,\s*6\s*,\s*7\s*,\s*8\s*]""")

private fun uiDraftRounds(source: String): List<Int> {
    val match = Regex("""export const DRAFT_ROUNDS = \[([^\]]+)]""").find(source) ?: error("no DRAFT_ROUNDS")
    return match.captured(1).split(",").map { part -> part.trim().toInt() }
}

private fun draftRoundAxisFiles(files: List<Pair<String, String>>): List<String> =
    files.filter { (_, text) -> DRAFT_ROUND_AXIS.containsMatchIn(text) }.map { (path, _) -> path }.sorted()

private fun productionUiSources(): List<Pair<String, String>> =
    Files.walk(repoRoot.resolve("ui/src")).use { paths ->
        paths
            .filter { path ->
                path.isRegularFile() &&
                    (path.fileName.toString().endsWith(".ts") || path.fileName.toString().endsWith(".tsx")) &&
                    ".test." !in path.fileName.toString()
            }.map { path ->
                repoRoot.relativize(path).toString().replace('\\', '/') to Files.readString(path)
            }.toList()
    }

private fun rosterRangesAgree(
    admin: String,
    report: String,
    sql: String,
): Boolean {
    val draft = intRange(admin, "DRAFT_ROUNDS")
    val ownership = intRange(admin, "OWNERSHIP_PCTS")
    val rounds =
        Regex("""const val ROUNDS_PER_REPORT = (\d+)""").find(report)?.groupValues?.get(1)?.toInt() ?: return false
    val between = Regex("""draft_round BETWEEN (\d+) AND (\d+)""").find(sql) ?: return false
    val sqlDraft = between.captured(1).toInt()..between.captured(2).toInt()
    val bounds = Regex("""ownership_pct > (\d+) AND ownership_pct <= (\d+)""").find(sql) ?: return false
    return draft == sqlDraft &&
        rounds == draft.last &&
        ownership.first == bounds.captured(1).toInt() + 1 &&
        ownership.last == bounds.captured(2).toInt()
}

private fun intRange(
    source: String,
    name: String,
): IntRange {
    val match = Regex("""val $name: IntRange = (\d+)\.\.(\d+)""").find(source) ?: error("no $name")
    return match.captured(1).toInt()..match.captured(2).toInt()
}

private fun namesAppJson(text: String): Boolean = Regex("""\bappJson\b""").containsMatchIn(text)

private fun safeScalarBlock(source: String): String {
    val start = source.indexOf("private val SAFE_SCALAR_TYPES")
    val end = source.indexOf("private val SAFE_CONTAINER_TYPES")
    check(start >= 0 && end > start) { "SAFE_SCALAR_TYPES block moved" }
    return source.substring(start, end)
}

private fun namesBigDecimal(block: String): Boolean = Regex("""\bBigDecimal\b""").containsMatchIn(block)

private fun primaryConstructor(
    source: String,
    className: String,
): String {
    val start = source.indexOf("class $className(")
    check(start >= 0) { "no $className" }
    return balanced(source, source.indexOf('(', start), '(', ')')
}

private fun dependsOnAnotherService(constructor: String): Boolean =
    Regex(""":\s*([A-Za-z0-9.]+)""").findAll(constructor).any { match ->
        match.captured(1).substringAfterLast('.').endsWith("Service")
    }

private fun readsProcessEnvironment(source: String): Boolean {
    val body = balanced(source, source.indexOf('{', source.indexOf("fun Application.module(")), '{', '}')
    return Regex("""\bgetenv\b""").containsMatchIn(body)
}

private fun poolMetricFields(source: String): Set<String> {
    val window = source.substringAfter("cwfgw4k.db.pool").take(180)
    return POOL_FIELDS.filter { field -> field in window }.toSet()
}

private fun slowTxKinds(source: String): Set<String> =
    Regex("""override val kind: String = "([^"]+)"""").findAll(source).map { match -> match.captured(1) }.toSet()

private fun slowTxPrefix(source: String): Boolean = "cwfgw4k.db.slow_tx kind=" in source && "duration_ms=" in source

private fun cacheEventTokens(): Set<String> =
    listOf(
        "src/main/kotlin/com/cwfgw/cache/RequestCache.kt",
        "src/main/kotlin/com/cwfgw/cache/ResponseCacheInvalidation.kt",
    ).flatMap { relative -> eventTokens(read(relative)) }.toSet()

private fun MatchResult.captured(index: Int): String =
    groupValues.getOrNull(index) ?: error("pattern group $index is present on a successful match")

private fun eventTokens(source: String): Set<String> =
    Regex("""event=([A-Za-z0-9_-]+)""").findAll(source).map { match -> match.captured(1) }.toSet()

private fun extractorBody(yaml: String): String {
    val line = yaml.lineSequence().first { candidate -> "REGEXP_EXTRACT" in candidate && "event=" in candidate }
    return Regex("""event=\(([^)]+)\)""").find(line)?.groupValues?.get(1) ?: error(line)
}

private fun documentedCacheEvents(yaml: String): Set<String> =
    yaml
        .lineSequence()
        .first { line -> "hit | miss |" in line }
        .substringAfter("description:")
        .split('|')
        .map { event -> event.trim() }
        .filter { event -> event.isNotEmpty() }
        .toSet()

private fun eventTokenFits(
    token: String,
    body: String,
    documented: Set<String>,
): Boolean {
    val label = Regex(body).find(token)?.takeIf { match -> match.range.first == 0 }?.value ?: return false
    val rest = token.removePrefix(label)
    return label in documented && (rest.isEmpty() || Regex("""(?:-[a-z]+)+""").matches(rest))
}

private val CACHED_RESPOND_CALLERS = setOf("reports/ReportRoutes.kt", "cache/RequestCache.kt")

private val CACHE_KEY_BUILDERS = setOf("cache/RequestCache.kt", "cache/CacheRepository.kt")

private fun cachedRespondLeak(path: Path): Boolean = cachedRespondLeak(relative(path), Files.readString(path))

private fun cachedRespondLeak(
    fileName: String,
    text: String,
): Boolean = tail(fileName) !in CACHED_RESPOND_CALLERS && Regex("""\bcachedRespond\s*\(""").containsMatchIn(text)

private fun buildsCacheKey(path: Path): Boolean = buildsCacheKey(relative(path), Files.readString(path))

private fun buildsCacheKey(
    fileName: String,
    text: String,
): Boolean =
    tail(fileName) !in CACHE_KEY_BUILDERS &&
        "CacheRepository" in text &&
        Regex("""\.(?:get|put)\(""").containsMatchIn(text)

private fun relative(path: Path): String = repoRoot.relativize(path).toString().replace('\\', '/')

private fun tail(path: String): String =
    path.split('/', '\\').filter { part -> part.isNotEmpty() }.takeLast(2).joinToString("/")

private fun balanced(
    source: String,
    open: Int,
    opener: Char,
    closer: Char,
): String {
    var depth = 0
    for (index in open until source.length) {
        when (source[index]) {
            opener -> depth++
            closer -> {
                depth--
                if (depth == 0) return source.substring(open, index + 1)
            }
        }
    }
    error("unbalanced $opener")
}
