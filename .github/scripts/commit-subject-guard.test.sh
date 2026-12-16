#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "${script_dir}/../.." && pwd)"
guard="${script_dir}/commit-subject-guard.sh"
workflow="${repo_root}/.github/workflows/commit-subject-guard.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

repo="${work}/repo"
git init -q "${repo}"
commit() {
    git -C "${repo}" -c user.name=t -c user.email=t@t -c commit.gpgsign=false commit -q --allow-empty -m "$1"
}
commit "CWF-1: Base"
git -C "${repo}" tag base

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
    (cd "${repo}" && "${guard}" "$@") > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

expect_subject() {
    local wanted="$1" subject="$2"
    git -C "${repo}" reset -q --soft base
    commit "${subject}"
    expect "${wanted}" "${subject}" base HEAD
}

expect_subject 0 "CWF-2061: Add CI guards"
expect_subject 0 "CWF-2061: Add a TEMPLATE for guards"
expect_subject 0 "WIPE the stale fixtures"
expect_subject 0 "CWF-2061: Name the TEMP directory's owner"
expect_subject 0 "Bump motion from 14.14.0 to 15.0.3 in /ui"
expect_subject 1 "TEMP review fixes"
expect_subject 1 "TEMP"
expect_subject 1 "WIP: guards"
expect_subject 1 "CWF-2061: WIP guards"
expect_subject 1 "fixup! CWF-2061: Add CI guards"
expect_subject 1 "squash! CWF-2061: Add CI guards"
expect_subject 1 "CWF-2061: Review fixes (to be folded)"

git -C "${repo}" reset -q --soft base
commit "CWF-2061: Add CI guards"
commit "TEMP one"
commit "CWF-2061: Real"
commit "WIP two"
(cd "${repo}" && "${guard}" base HEAD) > "${work}/several" 2>&1
cases=$((cases + 1))
if [ "$(grep -c '^::error::' "${work}/several")" -eq 2 ] && grep -q ': TEMP one$' "${work}/several" \
    && grep -q ': WIP two$' "${work}/several"; then
    echo "ok    every placeholder commit listed"
else
    echo "::error::every placeholder commit listed: wanted 'TEMP one' and 'WIP two'"
    sed 's/^/          /' "${work}/several"
    failures=$((failures + 1))
fi

expect 1 "a range git cannot resolve" base no-such-ref
expect 2 "no head argument" base

workflow_is_locked() {
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow}" || return 1
    grep -Fq 'fetch-depth: 0' "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/commit-subject-guard.test.sh' "${workflow}" || return 1
    grep -Fq 'commit-subject-guard.test.sh' "${repo_root}/.github/workflows/check.yml" || return 1
    grep -Fq 'run: .github/scripts/commit-subject-guard.sh "$BASE_SHA" "$HEAD_SHA"' "${workflow}" || return 1
    grep -Fq 'BASE_SHA: ${{ github.event.pull_request.base.sha }}' "${workflow}" || return 1
    grep -Fq 'HEAD_SHA: ${{ github.event.pull_request.head.sha }}' "${workflow}" || return 1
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
    if grep -Eq '^[[:space:]]*if:' "${workflow}"; then
        echo "workflow skips a pull request this guard should judge"
        return 1
    fi
}
expect_cmd 0 "the workflow pins its action and still runs on every pull request" workflow_is_locked

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the commit subject guard's own behaviour failed"
    exit 1
fi

echo "commit-subject-guard.sh holds on all ${cases} cases"
