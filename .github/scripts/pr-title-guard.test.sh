#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "${script_dir}/../.." && pwd)"
guard="${script_dir}/pr-title-guard.sh"
workflow="${repo_root}/.github/workflows/pr-title-guard.yml"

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

expect 0 "the branch's own ticket"              "ada/cwf-2061-ci-guards"   "CWF-2061: Add CI guards"
expect 0 "an uppercase ticket in the branch"    "ada/CWF-2061-ci-guards"   "CWF-2061: Add CI guards"
expect 1 "another ticket's number"              "ada/cwf-2061-ci-guards"   "CWF-2060: Add CI guards"
expect 1 "a longer number sharing the prefix"   "ada/cwf-206-ci-guards"    "CWF-2061: Add CI guards"
expect 1 "a shorter number sharing the prefix"  "ada/cwf-2061-ci-guards"   "CWF-206: Add CI guards"
expect 1 "a number past bash's integer range"   "ada/cwf-12-ci-guards"     "CWF-99999999999999999999: Add CI guards"
expect 1 "a branch number past the range"       "ada/cwf-99999999999999999999-x" "CWF-12: Add CI guards"
expect 0 "a zero-padded title number"           "ada/cwf-2061-ci-guards"   "CWF-02061: Add CI guards"
expect 1 "no ticket prefix"                     "ada/cwf-2061-ci-guards"   "Add CI guards"
expect 1 "a lowercase prefix"                   "ada/cwf-2061-ci-guards"   "cwf-2061: Add CI guards"
expect 1 "no space after the colon"             "ada/cwf-2061-ci-guards"   "CWF-2061:Add CI guards"
expect 1 "the ticket mid-title"                 "ada/cwf-2061-ci-guards"   "Add CI guards (CWF-2061: )"
expect 1 "a branch with no ticket number"       "feature/no-ticket"        "CWF-2061: Bump vite"
expect 0 "a dependabot/ branch skips the ticket check" \
    "dependabot/npm_and_yarn/vite-7.0.1" "CWF-2061: Bump vite"
expect 2 "no title argument"                    "ada/cwf-2061-ci-guards"

command_stays_literal() {
    local marker="${work}/pwned" actual
    rm -f "${marker}"
    "${guard}" "ada/cwf-2061-ci-guards" "CWF-2061: \$(touch ${marker})" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 0 ] && [ ! -e "${marker}" ]
}
expect_cmd 0 "a command substitution in the title stays literal" command_stays_literal

newline_title_is_one_line() {
    local actual title
    title="$(printf '::error::injected\nnot a title')"
    "${guard}" "ada/cwf-2061-ci-guards" "${title}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 1 ] || return 1
    if grep -q '^::error::injected' "${work}/case.out"; then
        echo "injected workflow command was its own line"
        return 1
    fi
    grep -F -q "Title '::error::injectednot a title'" "${work}/case.out"
}
expect_cmd 0 "a newline in the title cannot forge a workflow command" newline_title_is_one_line

workflow_is_locked() {
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow}" || return 1
    grep -Fq "startsWith(github.head_ref, 'dependabot/')" "${workflow}" || return 1
    grep -Fq "github.event.pull_request.user.login != 'dependabot[bot]'" "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/pr-title-guard.test.sh' "${workflow}" || return 1
    grep -Fq 'pr-title-guard.test.sh' "${repo_root}/.github/workflows/check.yml" || return 1
    grep -Fq 'run: .github/scripts/pr-title-guard.sh "$GITHUB_HEAD_REF" "$PR_TITLE"' "${workflow}" || return 1
    grep -Fq 'PR_TITLE: ${{ github.event.pull_request.title }}' "${workflow}" || return 1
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
    echo "::error::${failures} case(s) of the title guard's own behaviour failed"
    exit 1
fi

echo "pr-title-guard.sh holds on all ${cases} cases"
