package com.cwfgw

import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe

class PersistenceArchitectureSpec :
    FunSpec({
        test("only the Transactor mints a transaction context") { transactorAloneMintsAContext() }
        test("nothing outside the db package implements a transaction context") {
            nothingOutsideDbImplementsAContext()
        }
        test("services import nothing from jOOQ but org.jooq.exception") { servicesImportOnlyJooqExceptions() }
        test("no repository takes a DSLContext as a constructor or function parameter") {
            repositoriesTakeNoDslContext()
        }
        test("every repository interface function declares a transaction context") {
            repositoryFunctionsDeclareAContext()
        }
        test("every Jooq repository class is private, so no spec can construct one") {
            jooqRepositoryClassesArePrivate()
        }
    })

private const val TRANSACTOR = "src/main/kotlin/com/cwfgw/db/Transactor.kt"
private const val DB_PACKAGE = "com.cwfgw.db"

private val CONTEXT_TYPES = setOf("TransactionContext", "WriteTransactionContext")

private val CONTEXT_TYPE_PATTERN = CONTEXT_TYPES.sorted().joinToString("|")

private val CONTEXT_PARAMETER = Regex("""context\([^)]*\b($CONTEXT_TYPE_PATTERN)\b""")

private val LEADING_KDOC = Regex("""^/\*\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)

private fun requireContextTypes() {
    val found =
        appSources
            .interfaces(includeNested = true)
            .filter { it.packagee?.name == DB_PACKAGE && it.name in CONTEXT_TYPES }
            .map { it.name }
            .toSet()
    withClue("com.cwfgw.db declares TransactionContext and WriteTransactionContext") {
        found shouldBe CONTEXT_TYPES
    }
}

private fun KoFileDeclaration.contextNames(): Set<String> =
    CONTEXT_TYPES +
        importAliases
            .filter { alias -> alias.importDirective.name.removePrefix("$DB_PACKAGE.") in CONTEXT_TYPES }
            .map { it.name }

private fun KoFileDeclaration.contextFactoryCalls(): List<String> {
    val names = contextNames().sorted().joinToString("|")
    val declaration = Regex("""\bfun\s+(?:$names)\s*\(""")
    val calls = declaration.replace(code) { " ".repeat(it.value.length) }
    return Regex("""\b(?:$names)\(|::(?:$names)\b""").findAll(calls).map { it.value }.toList()
}

private fun KoFileDeclaration.contextImplementations(): List<String> {
    val names = contextNames()
    // Konsist does not see an anonymous `object :` as a class, so the supertype list is read from the text.
    val pattern = names.sorted().joinToString("|")
    val anonymous = Regex("""\bobject\s*:[^{]*\b($pattern)\b""").findAll(code).map { it.value }
    val declared =
        classesAndInterfacesAndObjects(includeNested = true, includeLocal = true)
            .filter { declaration -> declaration.parents().any { it.name in names } }
            .map { it.name }
    return (anonymous + declared).distinct().toList()
}

private fun KoFileDeclaration.importsJooqBeyondExceptions(): Boolean =
    imports.any { import ->
        val name = import.name
        (name.startsWith("com.cwfgw.jooq.") || name.startsWith("org.jooq.")) &&
            !name.startsWith("org.jooq.exception.")
    }

private fun transactorAloneMintsAContext() {
    requireContextTypes()
    val files = appSources.files
    files.map { it.repoPath }.shouldContain(TRANSACTOR)
    val minted =
        files
            .filter { it.repoPath != TRANSACTOR }
            .flatMap { file -> file.contextFactoryCalls().map { call -> "${file.repoPath} → $call" } }
    withClue("Open the transaction through Transactor.get, read, or update instead of building a context") {
        minted shouldBe emptyList()
    }
}

private fun nothingOutsideDbImplementsAContext() {
    requireContextTypes()
    val outside = appSources.files.filter { it.packagee?.name != DB_PACKAGE }
    outside.shouldNotBeEmpty()
    val implemented =
        outside.flatMap { file -> file.contextImplementations().map { "${file.repoPath} → $it" } }
    withClue("Open the transaction through Transactor.get, read, or update instead of implementing one") {
        implemented shouldBe emptyList()
    }
}

private fun servicesImportOnlyJooqExceptions() {
    val services = appSources.files.filter { it.repoPath.endsWith("Service.kt") }
    services.shouldNotBeEmpty()
    val leaks = services.filter { it.importsJooqBeyondExceptions() }.map { it.repoPath }
    withClue("A service takes and returns domain types. Move the query into its repository") {
        leaks shouldBe emptyList()
    }
}

private fun repositoriesTakeNoDslContext() {
    val repositories = appSources.files.filter { it.repoPath.endsWith("Repository.kt") }
    repositories.shouldNotBeEmpty()
    val parameters =
        repositories.flatMap { file ->
            file.functions(includeNested = true, includeLocal = true).flatMap { it.parameters } +
                file.classes(includeNested = true).flatMap { klass ->
                    listOfNotNull(klass.primaryConstructor) + klass.secondaryConstructors
                }.flatMap { it.parameters }
        }
    parameters.shouldNotBeEmpty()
    val leaks =
        parameters
            .filter { parameter -> parameter.type.text.removeSuffix("?").substringAfterLast('.') == "DSLContext" }
            .map { parameter -> "${parameter.repoPath} → ${parameter.name}" }
    withClue("Declare context(ctx: TransactionContext) and read the DSL through ctx.dsl") {
        leaks shouldBe emptyList()
    }
}

private fun repositoryFunctionsDeclareAContext() {
    // Konsist does not model context parameters, so the declaration's own text is read, past a leading KDoc.
    val functions =
        appSources
            .interfaces(includeNested = true)
            .filter { it.name.endsWith("Repository") }
            .flatMap { repository -> repository.functions(includeNested = false, includeLocal = false) }
    functions.shouldNotBeEmpty()
    val bare =
        functions
            .filterNot { function ->
                CONTEXT_PARAMETER.containsMatchIn(function.text.replaceFirst(LEADING_KDOC, ""))
            }.map { function -> "${function.repoPath} → ${function.name}" }
    withClue("Add context(ctx: TransactionContext), or WriteTransactionContext when the function writes") {
        bare shouldBe emptyList()
    }
}

private fun jooqRepositoryClassesArePrivate() {
    val jooqRepositories =
        appSources.classes(includeNested = true).filter { klass ->
            klass.name.startsWith("Jooq") && klass.name.endsWith("Repository")
        }
    jooqRepositories.shouldNotBeEmpty()
    val exposed =
        jooqRepositories.filterNot { it.hasPrivateModifier }.map { klass -> "${klass.repoPath} → ${klass.name}" }
    withClue("Make it private and expose the no-arg `fun XRepository(): XRepository` factory") {
        exposed shouldBe emptyList()
    }
}
