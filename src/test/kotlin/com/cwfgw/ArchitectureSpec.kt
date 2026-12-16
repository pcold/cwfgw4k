package com.cwfgw

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Layering and shape rules as build failures. A route is a `*Routes.kt` file and a repository a
 * `*Repository.kt` file, so the wiring that hands repositories to services is in neither.
 */
class ArchitectureSpec : FunSpec({
    val production = Konsist.scopeFromProduction(moduleName = "root", sourceSetName = "main")
    val routeFiles = production.files.filter { file -> file.name.endsWith("Routes") }
    val repositoryFiles = production.files.filter(KoFileDeclaration::isRepository)

    test("routes call services, never repositories") {
        val leaks = routeFiles.flatMap { file -> file.linesMatching(REPOSITORY_REFERENCE) }

        leaks shouldBe emptyList()
    }

    test("repositories never import Ktor") {
        val leaks = repositoryFiles.flatMap { file -> file.importsWhere { import -> import.startsWith("io.ktor.") } }

        leaks shouldBe emptyList()
    }

    test("a repository function that writes or takes a row lock declares a WriteTransactionContext") {
        // By the jOOQ call, not the name: findOrCreate, lockSeason and clear need the write context under
        // names no convention catches. A write reached through a helper is the helper's to declare; the
        // compiler holds its caller.
        val leaks =
            repositoryFiles
                .flatMap { file -> file.functions(includeNested = true, includeLocal = true) }
                .filter { function -> WRITE_CALL.containsMatchIn(function.text) && !function.declaresWriteContext() }
                .map { function -> "${function.containingFile.projectPath} → ${function.name}" }

        leaks shouldBe emptyList()
    }

    test("no DSLContext outside a repository or the db package") {
        val leaks =
            production.files
                .filterNot { file -> file.isRepository() || file.packagee?.name == "com.cwfgw.db" }
                .flatMap { file -> file.importsWhere { import -> import == "org.jooq.DSLContext" } }

        leaks shouldBe emptyList()
    }

    test("a domain package has no subpackage") {
        val leaks =
            production.files
                .mapNotNull { file -> file.packagee?.name }
                .filter { name -> name.split('.').size > 3 }
                .distinct()

        withClue("a domain stays one package (com.cwfgw.teams), not com.cwfgw.teams.routes") {
            leaks.shouldBeEmpty()
        }
    }

    test("a data class property is a val") {
        val leaks =
            production
                .classes()
                .filter { klass -> klass.hasDataModifier }
                .flatMap { klass -> klass.properties() }
                .filter { property -> property.isVar }
                .map { property -> "${property.containingFile.projectPath} → ${property.name}" }

        withClue("mutate a data class with copy(), not a var property") {
            leaks.shouldBeEmpty()
        }
    }

    test("a repository function is not suspend") {
        val leaks =
            repositoryFiles
                .flatMap { file -> file.functions(includeNested = true, includeLocal = true) }
                .filter { function -> function.hasSuspendModifier }
                .map { function -> "${function.containingFile.projectPath} → ${function.name}" }

        withClue(
            "do suspending work around tx.get/read/update; a suspend repository function holds a pooled connection",
        ) {
            leaks.shouldBeEmpty()
        }
    }

    test("String.toXId returns null on a bad id") {
        val leaks =
            production
                .functions()
                .filter { function ->
                    STRING_ID_PARSER.matches(function.name) && function.receiverType?.name == "String"
                }
                .filter { function -> function.returnType?.isNullable != true }
                .map { function -> "${function.containingFile.projectPath} → ${function.name}" }

        withClue("String.toXId returns the id or null; the route turns null into DomainError.Validation") {
            leaks.shouldBeEmpty()
        }
    }

    test("there is no catch-all utility file") {
        withClue("name the file for what it does (Money.kt), not Utils or Helpers") {
            catchAllFiles().shouldBeEmpty()
        }
    }

    test("ui/src has no top-level pages, components, or hooks bucket") {
        withClue("put a feature in ui/src/features/<name>, and a shared primitive in ui/src/shared") {
            uiTopLevelBuckets().shouldBeEmpty()
        }
    }

    test("CallLogging is named only in RequestLogging") {
        val leaks = production.files.flatMap { file -> file.linesWhere { line -> bareCallLogging(file.name, line) } }

        withClue("call installRequestLogging(); it is the only install(CallLogging)") {
            leaks.shouldBeEmpty()
        }
    }

    test("a CallLogging mention outside RequestLogging is a leak, and the wrapper is not") {
        bareCallLogging("Routes", "install(CallLogging) { }") shouldBe true
        bareCallLogging("RequestLogging", "install(CallLogging) { }") shouldBe false
        bareCallLogging("Routes", "installRequestLogging()") shouldBe false
    }

    test("the request log line keeps the Cloud Logging metric shape") {
        val source = Files.readString(repoRoot.resolve("src/main/kotlin/com/cwfgw/http/RequestLogging.kt"))

        withClue("ops/ matches this line; change the dashboard in the same change") {
            requestLogShape(source) shouldBe true
        }
    }

    test("a log line without method, route, status, and duration_ms is not that metric") {
        requestLogShape("cwfgw4k.request method=GET route=/health status=200 duration_ms=1") shouldBe true
        requestLogShape("install(CallLogging) { level = Level.INFO }") shouldBe false
    }

    test("String.toXId does not mention DomainError or the http package") {
        val leaks =
            production
                .functions()
                .filter { function ->
                    STRING_ID_PARSER.matches(function.name) && function.receiverType?.name == "String"
                }.filter { function -> idParserMentionsHttp(function.text) }
                .map { function -> "${function.containingFile.projectPath} → ${function.name}" }

        withClue("String.toXId returns null; the route throws DomainError.Validation") {
            leaks.shouldBeEmpty()
        }
    }

    test("an id parser that names DomainError is a leak") {
        idParserMentionsHttp("fun String.toTeamId(): TeamId? = null") shouldBe false
        idParserMentionsHttp("fun String.toTeamId(): TeamId? = throw DomainError.Validation(\"bad\")") shouldBe true
        idParserMentionsHttp("import com.cwfgw.http.DomainError") shouldBe true
    }

    test("JDBC is not wrapped in withContext inside a repository or service") {
        val leaks =
            production.files
                .filter { file -> repositoryOrService(file.name) }
                .flatMap { file -> file.linesWhere { line -> jdbcDispatcherHop(file.name, line) } }

        withClue("JDBC stays on Transactor's pool-sized dispatcher; withContext(Dispatchers.IO) there is unbounded") {
            leaks.shouldBeEmpty()
        }
    }

    test("withContext around JDBC is a leak, and BCrypt on Dispatchers.Default is not") {
        jdbcDispatcherHop("TeamRepository", "withContext(Dispatchers.IO) { query() }") shouldBe true
        jdbcDispatcherHop("TeamRepository", "withContext(hashing) { query() }") shouldBe true
        jdbcDispatcherHop("TeamService", "withContext(Dispatchers.IO) { query() }") shouldBe true
        jdbcDispatcherHop("AuthService", "withContext(hashing) { BCrypt.verifyer() }") shouldBe false
        jdbcDispatcherHop("DebugRoutes", "withContext(Dispatchers.IO) { dump() }") shouldBe false
    }

    test("a repository does not name DSLContext") {
        val leaks =
            production.files
                .filter { file -> file.isRepository() }
                .flatMap { file -> file.linesWhere { line -> dslContextInRepository(file.name, line) } }

        withClue("read ctx.dsl inside context(ctx: TransactionContext); do not take a DSLContext") {
            leaks.shouldBeEmpty()
        }
    }

    test("a DSLContext parameter on a repository is a leak") {
        dslContextInRepository("TeamRepository", "class Jooq(private val dsl: DSLContext)") shouldBe true
        dslContextInRepository("TeamRepository", "val rows = ctx.dsl.selectFrom(TEAMS)") shouldBe false
        dslContextInRepository("TeamService", "class Svc(private val dsl: DSLContext)") shouldBe false
    }

    test("production code does not name JsonObject or JsonElement") {
        val leaks = production.files.flatMap { file -> file.linesWhere { line -> jsonAstType(line) } }

        withClue("define a @Serializable schema; JsonObject and JsonElement are not a domain type") {
            leaks.shouldBeEmpty()
        }
    }

    test("JsonObject is a leak and encodeJsonElement is not") {
        jsonAstType("val body: JsonObject = JsonObject(emptyMap())") shouldBe true
        jsonAstType("fun read(): JsonElement = error(\"x\")") shouldBe true
        jsonAstType("encoder.encodeJsonElement(JsonUnquotedLiteral(text))") shouldBe false
        jsonAstType("decoder.decodeJsonElement().jsonPrimitive.content") shouldBe false
    }
})

private val STRING_ID_PARSER = Regex("""to[A-Z][A-Za-z0-9]*Id""")

private val REPOSITORY_REFERENCE = Regex("""\w*Repository\b""")

private val repoRoot: Path =
    Path.of(System.getProperty("user.dir")).also { root ->
        check(root.resolve("settings.gradle.kts").isRegularFile()) {
            "user.dir ($root) is not the repo root, so the file-name scan would miss ui/"
        }
    }

private val SKIP_DIRECTORIES = setOf("build", "node_modules", ".gradle", "dist", "coverage", ".git")

private val CATCH_ALL_FILE_NAMES =
    setOf("Utils.kt", "Helpers.kt", "utils.ts", "utils.tsx", "helpers.ts", "helpers.tsx")

private val UI_TOP_LEVEL_BUCKETS = listOf("pages", "components", "hooks")

private fun catchAllFiles(): List<String> {
    val found = mutableListOf<String>()
    Files.walkFileTree(
        repoRoot,
        object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(
                dir: Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult =
                if (dir != repoRoot && dir.fileName?.toString() in SKIP_DIRECTORIES) {
                    FileVisitResult.SKIP_SUBTREE
                } else {
                    FileVisitResult.CONTINUE
                }

            override fun visitFile(
                file: Path,
                attrs: BasicFileAttributes,
            ): FileVisitResult {
                if (file.fileName?.toString() in CATCH_ALL_FILE_NAMES) {
                    found += repoRoot.relativize(file).toString()
                }
                return FileVisitResult.CONTINUE
            }
        },
    )
    return found
}

private fun uiTopLevelBuckets(): List<String> =
    UI_TOP_LEVEL_BUCKETS.filter { name -> repoRoot.resolve("ui/src").resolve(name).isDirectory() }

private val WRITE_CALL =
    Regex("""\.(insertInto|update|deleteFrom|delete|mergeInto|forUpdate|forNoKeyUpdate|forShare|forKeyShare)\(""")

private val LEADING_KDOC = Regex("""^/\*\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)

private val FUN_KEYWORD = Regex("""\bfun\b""")

private val CONTEXT_CLAUSE = Regex("""\bcontext\([^()]*\)""")

private fun KoFileDeclaration.isRepository(): Boolean = name.endsWith("Repository")

private fun KoFileDeclaration.importsWhere(predicate: (String) -> Boolean): List<String> =
    imports.map { import -> import.name }.filter(predicate).map { import -> "$projectPath → $import" }

private fun KoFileDeclaration.linesMatching(pattern: Regex): List<String> =
    text.lines().mapIndexedNotNull { index, line ->
        pattern.find(line)?.let { match -> "$projectPath:${index + 1} → ${match.value}" }
    }

private val CALL_LOGGING = Regex("""\bCallLogging\b""")

private val WITH_CONTEXT = Regex("""\bwithContext\s*\(""")

private val DISPATCHERS_IO = Regex("""\bwithContext\s*\(\s*Dispatchers\.IO\b""")

private val DSL_CONTEXT = Regex("""\bDSLContext\b""")

private val JSON_AST_TYPE = Regex("""\bJson(?:Object|Element)\b""")

private val REQUEST_LOG_SHAPE =
    Regex("""cwfgw4k\.request method=\S+ route=\S+ status=\S+ duration_ms=\S+""")

private fun bareCallLogging(
    declarationName: String,
    line: String,
): Boolean = declarationName != "RequestLogging" && CALL_LOGGING.containsMatchIn(line)

private fun requestLogShape(source: String): Boolean = REQUEST_LOG_SHAPE.containsMatchIn(source)

private fun idParserMentionsHttp(text: String): Boolean = "DomainError" in text || "com.cwfgw.http" in text

private fun repositoryOrService(declarationName: String): Boolean =
    declarationName.endsWith("Repository") || declarationName.endsWith("Service")

private fun jdbcDispatcherHop(
    declarationName: String,
    line: String,
): Boolean =
    when {
        declarationName.endsWith("Repository") -> WITH_CONTEXT.containsMatchIn(line)
        declarationName.endsWith("Service") -> DISPATCHERS_IO.containsMatchIn(line)
        else -> false
    }

private fun dslContextInRepository(
    declarationName: String,
    line: String,
): Boolean = declarationName.endsWith("Repository") && DSL_CONTEXT.containsMatchIn(line)

private fun jsonAstType(line: String): Boolean = JSON_AST_TYPE.containsMatchIn(line)

private fun KoFileDeclaration.linesWhere(predicate: (String) -> Boolean): List<String> =
    text.lines().mapIndexedNotNull { index, line ->
        if (predicate(line)) "$projectPath:${index + 1}" else null
    }

/**
 * Konsist has no API for context parameters, so the clause is read from the declaration's text: past a KDoc that
 * may quote one, and before `fun`, where the stdlib's `context(...) { }` call in a body can't stand in for it.
 */
private fun KoFunctionDeclaration.declaresWriteContext(): Boolean {
    val declaration = text.replaceFirst(LEADING_KDOC, "")
    val header = FUN_KEYWORD.find(declaration)?.let { keyword -> declaration.substring(0, keyword.range.first) }
    val clause = header?.let { CONTEXT_CLAUSE.find(it)?.value }

    return clause?.contains("WriteTransactionContext") == true
}
