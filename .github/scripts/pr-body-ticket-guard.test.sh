#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "${script_dir}/../.." && pwd)"
guard="${script_dir}/pr-body-ticket-guard.sh"
workflow="${repo_root}/.github/workflows/pr-body-ticket-guard.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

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
    local wanted="$1" name="$2"
    shift 2
    local actual
    cases=$((cases + 1))
    "${guard}" "$@" > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

body() {
    printf '%s\n' "$2" > "${work}/$1.md"
    echo "${work}/$1.md"
}

branch="ada/cwf-2061-ci-guards"

expect 0 "an empty body"                         "${branch}" "$(body empty '')"
expect 0 "a body that names no ticket"           "${branch}" "$(body none 'Fixes the thing.')"
expect 0 "only its own ticket"                   "${branch}" "$(body own 'See CWF-2061 above.')"
expect 0 "its own ticket with leading zeros"     "${branch}" "$(body zeros 'CWF-02061.')"
expect 0 "its own ticket, with no Closes line"   "${branch}" "$(body noclose 'Fixes the thing for CWF-2061.')"
expect 0 "its own ticket named twice"            "${branch}" "$(body twice 'CWF-2061. CWF-2061 again.')"
expect 1 "another ticket"                        "${branch}" "$(body other 'See CWF-12.')"
expect 0 "a lowercase branch segment"            "${branch}" "$(body lower 'CWF-2061. Stacked on ada/cwf-2050-foo.')"
expect 0 "a name with no digits"                 "${branch}" "$(body skill 'CWF-2061. Ran cwf-review.')"
expect 0 "a letter before the token"             "${branch}" "$(body prefixed 'CWF-2061. XCWF-12 is not a ticket.')"
expect 0 "letters after the digits"              "${branch}" "$(body suffixed 'CWF-2061. CWF-12abc is not a ticket.')"
expect 1 "a parent ticket"                       "${branch}" "$(body parent 'Part of CWF-2039.')"
expect 1 "a URL for another ticket"              "${branch}" "$(body url 'https://linear.app/example/issue/CWF-2039/plan')"
expect 1 "a longer number sharing the prefix"    "ada/cwf-206-x" "$(body longer 'CWF-2061.')"
expect 1 "a number past bash's integer range"    "ada/cwf-12-x" "$(body huge 'See CWF-99999999999999999999.')"
expect 1 "a second ticket beside its own"        "${branch}" "$(body both 'CWF-2061 CWF-12')"
expect 1 "a branch with no ticket number"        "feature/no-ticket" "$(body plain 'Bump vite.')"
expect 0 "a dependabot/ branch skips the ticket check" \
    "dependabot/npm_and_yarn/vite-7.0.1" "$(body bot 'Bump vite. See CWF-12.')"
expect 1 "a body file that was never written"    "${branch}" "${work}/absent.md"
expect 2 "no body argument"                      "${branch}"

command_stays_literal() {
    local marker="${work}/pwned" actual
    rm -f "${marker}"
    "${guard}" "${branch}" "$(body injected "CWF-2061. \$(touch ${marker})")" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 0 ] && [ ! -e "${marker}" ]
}
expect_cmd 0 "a command substitution in the body stays literal" command_stays_literal

"${guard}" "${branch}" "$(body several 'CWF-2061. CWF-1, CWF-2 and CWF-1 again.')" > "${work}/several" 2>&1
cases=$((cases + 1))
if [ "$(grep -c '^::error::' "${work}/several")" -eq 2 ] && grep -q 'CWF-1,' "${work}/several" \
    && grep -q 'CWF-2,' "${work}/several"; then
    echo "ok    every offending id named once"
else
    echo "::error::every offending id named once: wanted CWF-1 and CWF-2 each named once"
    sed 's/^/          /' "${work}/several"
    failures=$((failures + 1))
fi

workflow_is_locked() {
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow}" || return 1
    grep -Fq "startsWith(github.head_ref, 'dependabot/')" "${workflow}" || return 1
    grep -Fq "github.event.pull_request.user.login != 'dependabot[bot]'" "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/pr-body-ticket-guard.test.sh' "${workflow}" || return 1
    grep -Fq 'pr-body-ticket-guard.test.sh' "${repo_root}/.github/workflows/check.yml" || return 1
    grep -Fq '.github/scripts/pr-body-ticket-guard.sh "$GITHUB_HEAD_REF" "$RUNNER_TEMP/pr-body.md"' "${workflow}" || return 1
    grep -Fq 'PR_BODY: ${{ github.event.pull_request.body }}' "${workflow}" || return 1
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
    echo "::error::${failures} case(s) of the body ticket guard's own behaviour failed"
    exit 1
fi

echo "pr-body-ticket-guard.sh holds on all ${cases} cases"
