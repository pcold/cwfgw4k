#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
guard="${script_dir}/version-literal-guard.sh"
allowlist=".github/scripts/version-literal-allowlist.txt"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

in_repo() {
    local repo="$1"
    shift
    git -C "${repo}" -c user.name=t -c user.email=t@t "$@"
}

template="${work}/template"
mkdir -p "${template}/.github/scripts" "${template}/sub"
in_repo "${template}" init -q -b main
cat > "${template}/build.gradle.kts" <<'EOF'
dependencies {
    implementation(libs.ktor.server.core)
    implementation("org.example:no-version")
}
ktlint {
    version.set("1.8.0")
}
EOF
printf 'plugins { kotlin("jvm") }\n' > "${template}/sub/build.gradle.kts"
printf 'version = "0.1.0"\njava { toolchain { languageVersion = JavaLanguageVersion.of(25) } }\n' \
    >> "${template}/sub/build.gradle.kts"
printf '# may only shrink\nbuild.gradle.kts:version.set("1.8.0")\n' > "${template}/${allowlist}"
in_repo "${template}" add -A
in_repo "${template}" commit -q -m base
in_repo "${template}" checkout -q -b pr

fresh() {
    cp -R "${template}" "${work}/$1"
    echo "${work}/$1"
}

expect() {
    local wanted="$1" name="$2" repo="$3"
    local actual
    cases=$((cases + 1))
    (cd "${repo}" && "${guard}" main) > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

untouched="$(fresh untouched)"

retired="$(fresh retired)"
sed -i.bak '/version.set/d' "${retired}/build.gradle.kts"
sed -i.bak '/^build.gradle.kts:/d' "${retired}/${allowlist}"

first_allowlist="$(fresh first-allowlist)"
in_repo "${first_allowlist}" checkout -q main
in_repo "${first_allowlist}" rm -q "${allowlist}"
in_repo "${first_allowlist}" commit -q -m "main predates the allowlist"
in_repo "${first_allowlist}" checkout -q pr

fixture="$(fresh fixture)"
mkdir -p "${fixture}/.github/scripts/fixtures"
printf 'version.set("9.9.9")\n' > "${fixture}/.github/scripts/fixtures/settings.gradle.kts"
in_repo "${fixture}" add -A

coordinate="$(fresh coordinate)"
printf 'dependencies { implementation("com.example:foo:1.0.0") }\n' >> "${coordinate}/build.gradle.kts"

plugin="$(fresh plugin)"
printf 'plugins { id("com.example.foo") version "1.2.3" }\n' >> "${plugin}/build.gradle.kts"

kotlin_plugin="$(fresh kotlin-plugin)"
printf 'plugins { kotlin("plugin.serialization") version "2.3.0" }\n' >> "${kotlin_plugin}/sub/build.gradle.kts"

fluent_plugin="$(fresh fluent-plugin)"
printf 'plugins { id("com.example.foo").version("1.2.3") }\n' >> "${fluent_plugin}/build.gradle.kts"

fluent_kotlin_plugin="$(fresh fluent-kotlin-plugin)"
printf 'plugins { kotlin("plugin.serialization").version("2.3.0") }\n' >> "${fluent_kotlin_plugin}/sub/build.gradle.kts"

interpolated="$(fresh interpolated)"
cat >> "${interpolated}/build.gradle.kts" <<'EOF'
dependencies { implementation("com.example:foo:$fooVersion") }
EOF

braced="$(fresh braced)"
cat >> "${braced}/build.gradle.kts" <<'EOF'
dependencies { implementation("com.example:foo:${fooVersion}") }
EOF

nested="$(fresh nested)"
printf 'node { version.set("22.0.0") }\n' >> "${nested}/sub/build.gradle.kts"

repeated="$(fresh repeated)"
printf 'other { version.set("1.8.0") }\n' >> "${repeated}/build.gradle.kts"

stale="$(fresh stale)"
sed -i.bak '/version.set/d' "${stale}/build.gradle.kts"

grown="$(fresh grown)"
printf 'dependencies { implementation("com.example:foo:1.0.0") }\n' >> "${grown}/build.gradle.kts"
printf 'build.gradle.kts:"com.example:foo:1.0.0"\n' >> "${grown}/${allowlist}"

expect 0 "every literal listed"                          "${untouched}"
expect 0 "a literal moved out and its entry deleted"     "${retired}"
expect 0 "a base with no allowlist yet"                  "${first_allowlist}"
expect 0 "a literal in a pinned test fixture"            "${fixture}"
expect 1 "a new group:artifact:version coordinate"       "${coordinate}"
expect 1 "a plugin id with an inline version"            "${plugin}"
expect 1 "a kotlin() plugin with an inline version"      "${kotlin_plugin}"
expect 1 "a fluent plugin id with an inline version"     "${fluent_plugin}"
expect 1 "a fluent kotlin() plugin with an inline version" "${fluent_kotlin_plugin}"
expect 1 "a coordinate interpolating \$v"                 "${interpolated}"
expect 1 "a coordinate interpolating \${v}"               "${braced}"
expect 1 "a new version.set in a nested build script"    "${nested}"
expect 1 "a listed literal written a second time"        "${repeated}"
expect 1 "an entry whose literal is gone"                "${stale}"
expect 1 "a new literal with an entry added to match"    "${grown}"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the version literal guard's own behaviour failed"
    exit 1
fi

echo "version-literal-guard.sh holds on all ${cases} cases"
