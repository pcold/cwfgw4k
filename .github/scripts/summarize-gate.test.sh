#!/usr/bin/env bash

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
summarizer="${script_dir}/summarize-gate.sh"
fixtures="${script_dir}/fixtures"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

results() {
    local root="${work}/$1" suite
    shift
    mkdir -p "${root}/build/test-results/test"
    for suite in "$@"; do
        cp "${fixtures}/${suite}" "${root}/build/test-results/test/TEST-${suite%.xml}.xml"
    done
}

digest() {
    GATE_RESULT=failure GATE_JOB_JSON="${4:-}" GITHUB_WORKSPACE=/home/runner/work/cwfgw4k/cwfgw4k \
        "${summarizer}" "$2" "${work}/$3" > "${work}/$1.md" 2>&1
    echo "$?" > "${work}/$1.status"
}

has() { judge "$1" "$2" grep -qF -- "$3" "${work}/$2.md"; }
lacks() { judge "$1" "$2" not_in "$3" "${work}/$2.md"; }
not_in() { ! grep -qF -- "$1" "$2"; }

judge() {
    local name="$1" case_name="$2"
    shift 2
    cases=$((cases + 1))
    if [ "$(cat "${work}/${case_name}.status")" -ne 0 ]; then
        echo "::error::${name}: wanted exit 0, got $(cat "${work}/${case_name}.status")"
    elif ! "$@"; then
        echo "::error::${name}"
    else
        echo "ok    ${name}"
        return
    fi
    sed 's/^/          /' "${work}/${case_name}.md"
    failures=$((failures + 1))
}

results passing digest-passing-suite.xml
results failing digest-failing-suite.xml digest-passing-suite.xml
results none

real='Verdict: real failure'
infra='Verdict: host/Gradle trouble'

digest test-failure "${fixtures}/digest-test-failure.txt" failing "${fixtures}/digest-job.json"
has "a failing test is a real failure" test-failure "${real}"
has "it names the failing test" test-failure "com.cwfgw.health.HealthRoutesSpec > reports the database as down when the probe fails"
lacks "it does not name a test that passed" test-failure "SessionExpirySpec"
has "it names the failed Gradle task" test-failure ":test"
has "it quotes what went wrong" test-failure "> There were failing tests."
has "it links the failed step in the job log" test-failure \
    "[./gradlew check](https://github.com/pcold/cwfgw4k/actions/runs/1001/job/2002#step:14:1)"
check_first_line() { [ "$(head -n1 "${work}/test-failure.md")" = "<!-- cwf-gate-digest -->" ]; }
judge "the marker is the first line" test-failure check_first_line

digest ktlint "${fixtures}/digest-ktlint.txt" none
has "a ktlint violation is a real failure" ktlint "${real}"
has "it names the ktlint file:line" ktlint "src/main/kotlin/com/cwfgw/auth/AuthService.kt:88:1: Unexpected blank line(s)"
lacks "it strips the runner's checkout path" ktlint "/home/runner/work/cwfgw4k/cwfgw4k"

digest detekt "${fixtures}/digest-detekt.txt" none
has "it names the detekt file:line" detekt "src/main/kotlin/com/cwfgw/auth/SessionRepository.kt:142:5: The function sweep"
has "a detekt finding is a real failure" detekt "${real}"

digest compile "${fixtures}/digest-compile.txt" none
has "it names the compile error file:line" compile "src/main/kotlin/com/cwfgw/auth/AuthService.kt:57:21 Unresolved reference"
lacks "it does not list a compiler warning" compile "User.kt"

digest eslint "${fixtures}/digest-eslint.txt" none
has "it names the eslint file:line" eslint "ui/src/features/auth/LoginModal.tsx:41:7 Unexpected any."
has "it keeps each eslint row with its own file" eslint "ui/src/App.tsx:12:1 Import"

digest tsc "${fixtures}/digest-tsc.txt" none
has "it names the tsc file:line" tsc "src/features/auth/LoginModal.tsx:23:9 error TS2322"

digest vitest "${fixtures}/digest-vitest.txt" none
has "it names the failing vitest test" vitest "src/features/auth/LoginModal.test.tsx > LoginModal > rejects an empty password"
has "a failing vitest test is a real failure" vitest "${real}"

digest cache "${fixtures}/digest-cache-store.txt" passing "${fixtures}/digest-job.json"
has "a cache store failure with every test passing is host trouble" cache "${infra}"
lacks "it does not tell the reader to re-run every job" cache "Re-run all jobs"
has "it shows the line that made it infra" cache "NoSuchFileException: /home/runner/.gradle/caches/build-cache-1/"

cat "${fixtures}/digest-test-failure.txt" "${fixtures}/digest-cache-store.txt" > "${work}/noisy.txt"
digest noisy "${work}/noisy.txt" failing
has "a real failure beside host noise is still real" noisy "${real}"
lacks "it does not call host noise the verdict" noisy "${infra}"

grep -v -e 'FAILED' -e 'What went wrong' -e '^> ' "${fixtures}/digest-test-failure.txt" > "${work}/quiet.txt"
digest unknown "${work}/quiet.txt" passing
has "a log with nothing it knows says so" unknown "**Verdict: unclassified.** Read the log."

jq '.steps |= map(if .number == 4 then .conclusion = "failure" else . end | if .number == 14 then .conclusion = "skipped" else . end)' \
    "${fixtures}/digest-job.json" > "${work}/early-job.json"
digest no-log "${work}/absent.txt" none "${work}/early-job.json"
has "with no log it names the step that failed" no-log "[Does the bare-task assertion still catch a bad log?]"
has "with no log it says Gradle wrote none" no-log "Gradle wrote no log"

printf '\033[31m%s\033[0m\n' "$(cat "${fixtures}/digest-ktlint.txt")" > "${work}/coloured.txt"
digest coloured "${work}/coloured.txt" none
lacks "it strips ANSI colour" coloured "$(printf '\033')"
has "a coloured log still yields its errors" coloured "AuthService.kt:88:1"

printf '%s\n' 'src/main/kotlin/com/cwfgw/auth/AuthService.kt:1:1: keep ``` visible' > "${work}/fence.txt"
digest fence "${work}/fence.txt" none
has "a backtick fence inside an error stays text" fence "keep \` \`\` visible"

results huge
for i in {1..500}; do
    sed "s/reports the database as down when the probe fails/case ${i} of/" "${fixtures}/digest-failing-suite.xml" \
        > "${work}/huge/build/test-results/test/TEST-${i}.xml"
    echo "/home/runner/work/cwfgw4k/cwfgw4k/src/main/kotlin/F${i}.kt:${i}:1: $(printf 'x%.0s' {1..400}) (standard:max-line-length)"
done > "${work}/huge.txt"
digest huge "${work}/huge.txt" huge
has "a long list is cut to ten and counts the rest" huge "and 490 more"
under_limit() { [ "$(wc -c < "${work}/huge.md")" -lt 20000 ]; }
judge "500 failing tests and 500 errors stay under 20000 characters" huge under_limit

GATE_RESULT=success SHA=3e7082ab1234567890 "${summarizer}" "${work}/absent.txt" "${work}/none" > "${work}/green.md" 2>&1
echo "$?" > "${work}/green.status"
has "a green gate says the failure is resolved" green "Resolved: the gate passed at \`3e7082ab1234\`"
has "a green digest carries the marker too" green "<!-- cwf-gate-digest -->"
lacks "a green digest has no verdict" green "Verdict"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the gate digest's own behaviour failed"
    exit 1
fi

echo "summarize-gate.sh holds on all ${cases} cases"
