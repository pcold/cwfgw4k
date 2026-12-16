package com.cwfgw

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.File

private val ARCHITECTURE_MAJOR =
    Regex("""JVM\s+(\d+)|JRE\s+(\d+)|java-version:\s*"(\d+)"|(\d+)\s+JRE\b""")

private val DEV_MAJOR = Regex("""JDK\s+(\d+)""")

private val README_MAJOR = Regex("""(?m)^[ \t]*-[ \t]*JDK\s+(\d+)\s*$""")

private val SKILL_MAJOR = Regex("""JDK\s+(\d+)|languageVersion=(\d+)""")

private val WORKFLOW_MAJOR = Regex("""JDK\s+(\d+)|java-version:\s*"(\d+)"""")

private val IMAGE_MAJOR = Regex("""(?m)^FROM\s+\S*?(?:temurin|openjdk|java):(\d+)""")

private val TOOLCHAIN_MAJOR = Regex("""JavaLanguageVersion\.of\((\d+)\)""")

private fun capturedMajors(
    text: String,
    pattern: Regex,
): List<Int> =
    pattern.findAll(text).map { match ->
        match.groupValues.drop(1).first { group -> group.isNotEmpty() }.toInt()
    }.toList()

private fun toolchainMajor(root: File): Int {
    val majors =
        trackedPaths(root) { path -> path.endsWith(".gradle.kts") }.flatMap { path ->
            capturedMajors(File(root, path).readText(), TOOLCHAIN_MAJOR)
        }
    check(majors.isNotEmpty()) { "tracked *.gradle.kts set no JavaLanguageVersion" }
    check(majors.distinct().size == 1) { "tracked *.gradle.kts name more than one Java major: $majors" }
    return majors.first()
}

private fun javaMajorMismatches(
    toolchain: Int,
    claims: List<Pair<String, Int>>,
): List<String> =
    claims
        .filter { (_, major) -> major != toolchain }
        .map { (where, major) -> "$where states $major, toolchain is $toolchain" }

private fun claimsIn(
    path: String,
    text: String,
    pattern: Regex,
): List<Pair<String, Int>> = capturedMajors(text, pattern).map { major -> path to major }

private fun repoClaims(root: File): List<Pair<String, Int>> {
    val images =
        trackedPaths(root) { path -> path.substringAfterLast('/') == "Dockerfile" }.flatMap { path ->
            claimsIn(path, File(root, path).readText(), IMAGE_MAJOR)
        }
    val workflows =
        trackedPaths(root) { path ->
            path.startsWith(".github/workflows/") && path.endsWith(".yml")
        }.flatMap { path ->
            claimsIn(path, File(root, path).readText(), WORKFLOW_MAJOR)
        }
    return images +
        workflows +
        claimsIn("docs/ARCHITECTURE.md", File(root, "docs/ARCHITECTURE.md").readText(), ARCHITECTURE_MAJOR) +
        claimsIn("docs/DEV.md", File(root, "docs/DEV.md").readText(), DEV_MAJOR) +
        claimsIn("README.md", File(root, "README.md").readText(), README_MAJOR) +
        claimsIn(
            ".cursor/skills/verify-cwfgw4k/SKILL.md",
            File(root, ".cursor/skills/verify-cwfgw4k/SKILL.md").readText(),
            SKILL_MAJOR,
        )
}

class JavaMajorSpec :
    FunSpec({
        test("the image and the stated runtime majors match the toolchain") {
            val root = File("").absoluteFile
            val toolchain = toolchainMajor(root)
            val mismatches = javaMajorMismatches(toolchain, repoClaims(root))
            withClue(mismatches.joinToString("\n")) {
                mismatches shouldBe emptyList()
            }
        }

        test("an image or a stack row on another major is reported") {
            val claims =
                claimsIn("Dockerfile", "FROM eclipse-temurin:21-jre-alpine\n", IMAGE_MAJOR) +
                    claimsIn("docs/ARCHITECTURE.md", "| Backend language | Kotlin (JVM 21) |", ARCHITECTURE_MAJOR)
            javaMajorMismatches(25, claims) shouldBe
                listOf(
                    "Dockerfile states 21, toolchain is 25",
                    "docs/ARCHITECTURE.md states 21, toolchain is 25",
                )
        }
    })
