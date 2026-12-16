#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "${script_dir}/../.." && pwd)"
guard="${script_dir}/dependency-declaration-guard.sh"
workflow="${repo_root}/.github/workflows/dependency-guard.yml"
catalog="gradle/libs.versions.toml"
package="ui/package.json"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

in_repo() {
    local repo="$1"
    shift
    git -C "${repo}" -c user.name=t -c user.email=t@t -c commit.gpgsign=false "$@"
}

template="${work}/template"
mkdir -p "${template}/gradle" "${template}/ui"
in_repo "${template}" init -q -b main
cat > "${template}/${catalog}" <<'EOF'
[versions]
ktor = "3.0.0"

[libraries]
ktor-server-core = { module = "io.ktor:ktor-server-core", version.ref = "ktor" }

[bundles]
ktor = ["ktor-server-core"]

[plugins]
ktor = { id = "io.ktor.plugin", version.ref = "ktor" }
EOF
printf '{"name":"ui","dependencies":{"react":"^19.0.0"},"devDependencies":{"vite":"^7.0.0"}}\n' \
    > "${template}/${package}"
in_repo "${template}" add -A
in_repo "${template}" commit -q -m base
in_repo "${template}" checkout -q -b pr

fresh() {
    cp -R "${template}" "${work}/$1"
    echo "${work}/$1"
}

under() {
    awk -v header="$2" -v line="$3" '{ print } $0 == header { print line }' "$1/${catalog}" > "$1/${catalog}.new"
    mv "$1/${catalog}.new" "$1/${catalog}"
}

package_edit() {
    jq "$2" "$1/${package}" > "$1/${package}.new"
    mv "$1/${package}.new" "$1/${package}"
}

expect_cmd() {
    local wanted="$1" name="$2"
    shift 2
    local actual
    cases=$((cases + 1))
    "$@" > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

expect() {
    local wanted="$1" name="$2" repo="$3"
    local actual
    cases=$((cases + 1))
    printf '%s\n' "$4" > "${work}/body.md"
    (cd "${repo}" && "${guard}" main "${work}/body.md") > "${work}/output" 2>&1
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

bumped="$(fresh bumped)"
sed -i.bak 's/ktor = "3.0.0"/ktor = "3.1.0"/' "${bumped}/${catalog}"
package_edit "${bumped}" '.dependencies.react = "^19.1.0"'

versions_and_bundles="$(fresh versions-and-bundles)"
under "${versions_and_bundles}" "[versions]" 'kotest = "6.0.0"'
under "${versions_and_bundles}" "[bundles]" 'server = ["ktor-server-core"]'

moved="$(fresh moved)"
package_edit "${moved}" '.devDependencies.react = .dependencies.react | del(.dependencies.react)'

main_added="$(fresh main-added)"
in_repo "${main_added}" checkout -q main
under "${main_added}" "[libraries]" 'kotest-core = { module = "io.kotest:kotest-core", version = "6.0.0" }'
in_repo "${main_added}" commit -q -am "main adds a library"
in_repo "${main_added}" checkout -q pr

library="$(fresh library)"
under "${library}" "[libraries]" 'ktor-client = { module = "io.ktor:ktor-client", version.ref = "ktor" }'

plugin="$(fresh plugin)"
under "${plugin}" "[plugins]" '"kover" = { id = "org.jetbrains.kotlinx.kover", version = "0.9.0" }'

dev="$(fresh dev)"
package_edit "${dev}" '.devDependencies["@types/left-pad"] = "^1.0.0"'

optional="$(fresh optional)"
package_edit "${optional}" '.optionalDependencies = {"fsevents": "^2.0.0"}'

both="$(fresh both)"
under "${both}" "[libraries]" 'ktor-client = { module = "io.ktor:ktor-client", version.ref = "ktor" }'
package_edit "${both}" '.devDependencies["@types/left-pad"] = "^1.0.0"'

new_package="$(fresh new-package)"
in_repo "${new_package}" checkout -q main
in_repo "${new_package}" rm -q "${package}"
in_repo "${new_package}" commit -q -m "main has no ui yet"
in_repo "${new_package}" checkout -q -b ui-pr
mkdir -p "${new_package}/ui"
in_repo "${new_package}" show "pr:${package}" > "${new_package}/${package}"

broken="$(fresh broken)"
printf '{"dependencies": {\n' > "${broken}/${package}"

named_body='## Why
Needs an HTTP client.

## Dependencies
- ktor-client: the HTTP client this change needs
- @types/left-pad: types for the padding helper

## Verification
ran it'

expect 0 "nothing added, empty body"                        "${untouched}"           ""
expect 0 "versions bumped, empty body"                      "${bumped}"              ""
expect 0 "a [versions] and a [bundles] key added"           "${versions_and_bundles}" ""
expect 0 "a package moved to devDependencies"               "${moved}"               ""
expect 0 "main added a library after the fork"              "${main_added}"          ""
expect 0 "both additions named under ## Dependencies"       "${both}"                "${named_body}"
expect 0 "named inline after a plain Dependencies: line"    "${both}" \
    "Dependencies: adds ktor-client, and \`@types/left-pad\`."
expect 0 "a key ending a sentence"                        "${library}" \
    "$(printf '## Dependencies\nThis change needs ktor-client.')"
expect 0 "a #-led line that is not a heading"               "${library}" \
    "$(printf '## Dependencies\n#955 introduced the client.\n- ktor-client: the HTTP client')"
expect 0 "a Dependencies: line before the real section"     "${library}" \
    "$(printf '## Why\nDependencies: none of note.\n\n## Dependencies\n- ktor-client: the HTTP client')"
expect 1 "a library added, empty body"                      "${library}"             ""
expect 1 "a quoted plugin key added, empty body"            "${plugin}"              ""
expect 1 "a devDependency added, empty body"                "${dev}"                 ""
expect 1 "an optionalDependency added, empty body"          "${optional}"            ""
expect 1 "a package.json the base never had, unnamed"       "${new_package}"         ""
expect 1 "named only outside the Dependencies section"      "${library}" \
    "$(printf '## Why\nktor-client\n\n## Dependencies\n- none\n\n## Verification\nktor-client')"
expect 1 "only a longer key that contains it named"         "${library}" \
    "$(printf '## Dependencies\n- ktor-client-core')"
expect 1 "a package.json that is not JSON"                  "${broken}"              ""

workflow_is_locked() {
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow}" || return 1
    grep -Fq 'fetch-depth: 0' "${workflow}" || return 1
    grep -Fq "startsWith(github.head_ref, 'dependabot/')" "${workflow}" || return 1
    grep -Fq "github.event.pull_request.user.login != 'dependabot[bot]'" "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/dependency-declaration-guard.test.sh' "${workflow}" || return 1
    grep -Fq 'dependency-declaration-guard.test.sh' "${repo_root}/.github/workflows/check.yml" || return 1
    grep -Fq '.github/scripts/dependency-declaration-guard.sh "$BASE_SHA" "$RUNNER_TEMP/pr-body.md"' "${workflow}" || return 1
    if grep -E '^[[:space:]]*run:.*\$\{\{' "${workflow}"; then
        echo "a run step interpolates an expression"
        return 1
    fi
    if grep -q 'pull_request_target' "${workflow}"; then
        echo "pull_request_target checks out untrusted code with a privileged token"
        return 1
    fi
    if grep -Eq '^[[:space:]]*[A-Za-z-]+: write[[:space:]]*$' "${workflow}"; then
        echo "workflow grants a write permission"
        return 1
    fi
}
expect_cmd 0 "the workflow pins its action and skips a dependabot/ branch" workflow_is_locked

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the dependency declaration guard's own behaviour failed"
    exit 1
fi

echo "dependency-declaration-guard.sh holds on all ${cases} cases"
