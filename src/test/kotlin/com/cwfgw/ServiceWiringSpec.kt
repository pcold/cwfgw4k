package com.cwfgw

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.KoBaseDeclaration
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration
import com.lemonappdev.konsist.api.declaration.combined.KoClassAndInterfaceAndObjectDeclaration
import com.lemonappdev.konsist.api.provider.KoContainingDeclarationProvider
import com.lemonappdev.konsist.api.provider.KoNameProvider
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe

class ServiceWiringSpec :
    FunSpec({
        test("each domain has exactly one Support.from builder") { eachDomainHasOneBuilder() }
        test("Support.from is called only inside AppServices.from") { supportFromIsCalledOnlyInsideAppServicesFrom() }
        test("a domain with two builders or none is reported, and one builder is not") {
            val domains = setOf("billing", "empty", "ok")
            val builders =
                listOf(
                    Builder(domain = "billing", owner = "InvoiceSupport"),
                    Builder(domain = "billing", owner = "OtherSupport"),
                    Builder(domain = "ok", owner = "OkSupport"),
                )
            builderViolations(domains, builders) shouldContainExactly
                listOf(
                    "billing has 2 Support.from builders: InvoiceSupport.from, OtherSupport.from",
                    "empty has no Support.from",
                )
        }
        test("a Support.from call outside AppServices.from is reported, and one inside it is not") {
            val calls =
                listOf(
                    Call(path = "App.kt", line = 10, callee = "OkSupport"),
                    Call(path = "Seed.kt", line = 4, callee = "InvoiceSupport"),
                )
            val callers =
                listOf(
                    Span(path = "App.kt", startLine = 8, endLine = 20, caller = "App.kt → from"),
                    Span(path = "Seed.kt", startLine = 1, endLine = 6, caller = "Seed.kt → seedUser"),
                )
            val legal = listOf(Span(path = "App.kt", startLine = 8, endLine = 30, caller = "App.kt → from"))
            callViolations(calls, callers, legal) shouldContainExactly
                listOf("Seed.kt → seedUser calls InvoiceSupport.from")
        }
    })

private data class Builder(
    val domain: String,
    val owner: String,
)

private data class Span(
    val path: String,
    val startLine: Int,
    val endLine: Int,
    val caller: String,
)

private data class Call(
    val path: String,
    val line: Int,
    val callee: String,
)

private const val APP_PACKAGE = "com.cwfgw"

private const val ROOT = "(root)"

private const val COMPANION = "Companion"

private const val APP_SERVICES = "AppServices"

private val SUPPORT_FROM_CALL: Regex = Regex("\\b(\\w+Support)\\.from\\s*\\(")

private fun eachDomainHasOneBuilder() {
    val types = serviceAndSupportTypes()
    types.shouldNotBeEmpty()
    val domains = types.mapNotNull { type -> domainOf(type.packagee?.name) }.toSet()
    domains.shouldNotBeEmpty()
    withClue("Give the domain one Support.from and remove the others") {
        builderViolations(domains, supportFromBuilders()).sorted().joinToString("\n") shouldBe ""
    }
}

private fun supportFromIsCalledOnlyInsideAppServicesFrom() {
    val calls = supportFromCalls()
    calls.shouldNotBeEmpty()
    val callers = callerSpans()
    callers.shouldNotBeEmpty()
    withClue("Call it only from AppServices.from") {
        callViolations(calls, callers, appServicesFrom()).sorted().joinToString("\n") shouldBe ""
    }
}

private fun serviceAndSupportTypes(): List<KoClassAndInterfaceAndObjectDeclaration> =
    appSources.classesAndInterfacesAndObjects(includeNested = true, includeLocal = false).filter { type ->
        val name = type.name
        name != COMPANION &&
            name != APP_SERVICES &&
            (name.endsWith("Service") || name.endsWith("Support"))
    }

private fun supportFromBuilders(): List<Builder> =
    appSources
        .functions(includeNested = true, includeLocal = false)
        .mapNotNull { function -> function.builder() }

private fun KoFunctionDeclaration.builder(): Builder? {
    if (name != "from") return null
    val owner = supportOwner() ?: return null
    val domain = domainOf(packagee?.name) ?: return null
    return Builder(domain = domain, owner = owner)
}

private fun KoFunctionDeclaration.supportOwner(): String? {
    val receiver = receiverType?.name?.substringBefore('<')?.substringAfterLast('.')
    if (receiver != null && receiver.endsWith("Support")) return receiver
    return ownerTypeName()?.takeIf { name -> name.endsWith("Support") }
}

private fun builderViolations(domains: Set<String>, builders: List<Builder>): List<String> =
    domains.sorted().mapNotNull { domain ->
        val owners = builders.filter { builder -> builder.domain == domain }.map { builder -> builder.owner }.sorted()
        when (owners.size) {
            0 -> "$domain has no Support.from"
            1 -> null
            else -> {
                val listed = owners.joinToString(", ") { owner -> "$owner.from" }
                "$domain has ${owners.size} Support.from builders: $listed"
            }
        }
    }

private fun supportFromCalls(): List<Call> =
    scopes().flatMap { scope -> scope.files }.flatMap { file -> file.supportFromCalls() }

private fun KoFileDeclaration.supportFromCalls(): List<Call> =
    SUPPORT_FROM_CALL.findAll(code).map { match ->
        Call(
            path = repoPath,
            line = lineAt(text, match.range.first),
            callee = match.groupValues.getOrNull(1) ?: error("Support.from names its receiver"),
        )
    }.toList()

private fun lineAt(text: String, offset: Int): Int = text.take(offset).count { character -> character == '\n' } + 1

private fun callerSpans(): List<Span> =
    scopes().flatMap { scope ->
        scope.functions(includeNested = true, includeLocal = true).map { function -> function.toSpan() }
    }

private fun appServicesFrom(): List<Span> =
    appSources
        .functions(includeNested = true, includeLocal = false)
        .filter { function -> function.name == "from" && function.ownerTypeName() == APP_SERVICES }
        .map { function -> function.toSpan() }

private fun callViolations(calls: List<Call>, callers: List<Span>, legal: List<Span>): List<String> {
    val outside =
        calls.mapNotNull { call ->
            if (legal.any { span -> call.liesIn(span) }) {
                null
            } else {
                "${callerOf(call, callers)} calls ${call.callee}.from"
            }
        }
    val missing = if (legal.isEmpty()) listOf("AppServices.from is missing") else emptyList()
    return missing + outside
}

private fun Call.liesIn(span: Span): Boolean = path == span.path && line in span.startLine..span.endLine

private fun callerOf(call: Call, spans: List<Span>): String =
    spans
        .filter { span -> call.liesIn(span) }
        .minByOrNull { span -> span.endLine - span.startLine }
        ?.caller
        ?: "${call.path} → <file>"

private fun KoFunctionDeclaration.toSpan(): Span {
    val startLine = lineOf(location)
    val path = containingFile.repoPath
    return Span(
        path = path,
        startLine = startLine,
        endLine = startLine + text.lines().size - 1,
        caller = "$path → $name",
    )
}

private fun lineOf(location: String): Int = location.substringBeforeLast(':').substringAfterLast(':').toInt()

private fun KoFunctionDeclaration.ownerTypeName(): String? =
    generateSequence(containingDeclaration) { declaration -> declaration.enclosing() }
        .mapNotNull { declaration -> (declaration as? KoNameProvider)?.name }
        .firstOrNull { name -> name.isNotEmpty() && name != COMPANION }

private fun KoBaseDeclaration.enclosing(): KoBaseDeclaration? =
    when (this) {
        is KoFileDeclaration -> null
        else -> (this as? KoContainingDeclarationProvider)?.containingDeclaration
    }

private fun domainOf(packageName: String?): String? =
    when {
        packageName == null -> null
        packageName == APP_PACKAGE -> ROOT
        packageName.startsWith("$APP_PACKAGE.") -> packageName.removePrefix("$APP_PACKAGE.").substringBefore('.')
        else -> null
    }

private fun scopes(): List<KoScope> = listOf(appSources, Konsist.scopeFromTest())
