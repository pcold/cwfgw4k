#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "${script_dir}/../.." && pwd)"
guard="${script_dir}/ticket-unique-guard.sh"
workflow="${repo_root}/.github/workflows/ticket-unique-guard.yml"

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

expect_out() {
    local wanted="$1" name="$2" pattern="$3"
    shift 3
    local actual
    cases=$((cases + 1))
    "${guard}" "$@" > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ] && grep -F -q -- "${pattern}" "${work}/output"; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted} and output containing: ${pattern}"
        echo "          got exit ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

prs() {
    printf '%s\n' "$2" > "${work}/$1.json"
    echo "${work}/$1.json"
}

branch="ada/cwf-2061-ci-guards"
own='{"number": 50, "headRefName": "ada/cwf-2061-ci-guards", "state": "OPEN"}'
bot='{"number": 7, "headRefName": "dependabot/npm_and_yarn/vite-7.0.1", "state": "MERGED"}'
closed_try='{"number": 40, "headRefName": "ada/cwf-2061-try", "state": "CLOSED"}'
merged='{"number": 40, "headRefName": "ada/cwf-2061-a", "state": "MERGED"}'
padded='{"number": 41, "headRefName": "ada/CWF-02061-b", "state": "OPEN"}'
other_open='{"number": 41, "headRefName": "ada/cwf-2061-b", "state": "OPEN"}'

expect 0 "only its own PR"                    "${branch}" 50 "$(prs alone "[${own}]")"
expect 0 "a closed-unmerged earlier PR"       "${branch}" 50 "$(prs closed "[${own}, ${closed_try}]")"
expect 0 "a longer number sharing the prefix" "ada/cwf-206-x" 51 "$(prs longer "[${own}]")"
expect 0 "branches with no ticket number"     "${branch}" 50 "$(prs bot "[${own}, ${bot}]")"
expect 1 "a merged PR on the same ticket"     "${branch}" 50 "$(prs merged "[${own}, ${merged}]")"
expect 1 "an open PR, uppercase, zero-padded" "${branch}" 50 "$(prs open "[${own}, ${padded}]")"
expect 1 "a branch with no ticket number"     "feature/no-ticket" 50 "$(prs nobranch "[${own}]")"
expect_out 0 "a dependabot/ branch skips the ticket check" "Skipping a dependabot/ branch." \
    "dependabot/npm_and_yarn/vite-7.0.1" 50 "$(prs skipbot "[${own}]")"
expect 1 "a list that is not JSON"            "${branch}" 50 "$(prs broken 'not json')"
expect 1 "a list that was never written"      "${branch}" 50 "${work}/absent.json"
expect 2 "a PR number that is not a number"   "${branch}" abc "$(prs usage "[${own}]")"

"${guard}" "${branch}" 50 "$(prs both "[${own}, ${merged}, ${other_open}]")" > "${work}/both" 2>&1
cases=$((cases + 1))
if grep -q '#40 ' "${work}/both" && grep -q '#41 ' "${work}/both"; then
    echo "ok    every conflicting PR named"
else
    echo "::error::every conflicting PR named: wanted #40 and #41"
    sed 's/^/          /' "${work}/both"
    failures=$((failures + 1))
fi

workflow_is_locked() {
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow}" || return 1
    grep -Fq "startsWith(github.head_ref, 'dependabot/')" "${workflow}" || return 1
    grep -Fq "github.event.pull_request.user.login != 'dependabot[bot]'" "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/ticket-unique-guard.test.sh' "${workflow}" || return 1
    grep -Fq 'ticket-unique-guard.test.sh' "${repo_root}/.github/workflows/check.yml" || return 1
    grep -Fq '.github/scripts/ticket-unique-guard.sh "$GITHUB_HEAD_REF" "$PR_NUMBER" "$RUNNER_TEMP/prs.json"' "${workflow}" || return 1
    grep -Fq 'pull-requests: read' "${workflow}" || return 1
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
    echo "::error::${failures} case(s) of the ticket uniqueness guard's own behaviour failed"
    exit 1
fi

echo "ticket-unique-guard.sh holds on all ${cases} cases"
