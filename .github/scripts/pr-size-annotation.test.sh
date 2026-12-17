#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "${script_dir}/../.." && pwd)"
annotate="${script_dir}/pr-size-annotation.sh"
workflow="${repo_root}/.github/workflows/pr-size.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

repo="${work}/repo"
git init -q -b main "${repo}"
git -C "${repo}" config commit.gpgsign false
lines() {
    mkdir -p "$(dirname "${repo}/$2")"
    seq "$1" > "${repo}/$2"
}
commit() {
    git -C "${repo}" add -A
    git -C "${repo}" -c user.name=t -c user.email=t@t -c commit.gpgsign=false commit -q -m "$1"
    git -C "${repo}" tag "$1"
}

lines 400 src/main/Moved.kt
commit base

lines 1000 src/api/contract.ts
commit ungenerated

git -C "${repo}" checkout -q -b pr base
mkdir -p "${repo}/src/other"
git -C "${repo}" mv src/main/Moved.kt src/other/Moved.kt || exit 1
lines 300 src/main/App.kt
lines 500 src/test/kotlin/AppSpec.kt
lines 100 ui/src/App.test.tsx
lines 100 .github/scripts/fixtures/case.txt
lines 70 ui/src/App.spec.ts
lines 80 src/main/kotlin/ArchitectureSpec.kt
lines 90 src/main/kotlin/HelperTest.kt
lines 1000 src/api/contract.ts
printf 'src/api/contract.ts linguist-generated=true\n' > "${repo}/.gitattributes"
printf '\0\1\2' > "${repo}/logo.png"
# shellcheck disable=SC2016 # the `$(...)` is the file name, unexpanded on purpose
lines 1 'src/main/odd$(touch pwned).kt'
commit small

lines 98 src/main/More.kt
commit at-limit

lines 99 src/main/More.kt
commit over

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
    local wanted_exit="$1" name="$2" wanted_count="$3" wanted_annotation="$4" checkout="$5" labels="$6"
    shift 6
    local actual annotation
    cases=$((cases + 1))
    git -C "${repo}" checkout -q "${checkout}"
    if [ "${labels}" = "unset" ]; then
        (cd "${repo}" && env -u PR_LABELS "${annotate}" "$@") > "${work}/output" 2>&1
    else
        (cd "${repo}" && PR_LABELS="${labels}" "${annotate}" "$@") > "${work}/output" 2>&1
    fi
    actual=$?
    annotation=none
    grep -q '^::warning::' "${work}/output" && annotation=warning
    grep -q '^::error::' "${work}/output" && annotation=error
    if [ "${actual}" -eq "${wanted_exit}" ] && [ "${annotation}" = "${wanted_annotation}" ] \
        && { [ -z "${wanted_count}" ] || grep -q "^${wanted_count} non-test lines changed" "${work}/output"; }; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted_exit}, count ${wanted_count:-none}, annotation ${wanted_annotation}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

near_misses='["Size-Exception", "size-exceptions", "size exception", "no-size-exception", " size-exception"]'

expect 0 "tests, specs, fixtures, generated files and binaries do not count" \
                                               302  none    small       '[]'                        base small
expect 0 "exactly the limit passes"            400  none    at-limit    '[]'                        base at-limit
expect 1 "one past the limit fails"            401  error   over        '[]'                        base over
expect 1 "no labels at all is no exception"    401  error   over        unset                       base over
expect 0 "the exception label passes with a warning" \
                                               401  warning over        '["bug", "size-exception"]' base over
expect 1 "only the exact label is the exception" \
                                               401  error   over        "${near_misses}"            base over
expect 1 "a bare label name instead of a JSON list fails" \
                                               ""   error   small       'size-exception'            base small
expect 0 "the label under the limit changes nothing" \
                                               302  none    small       '["size-exception"]'        base small
expect 1 "the same file unmarked counts"       1000 error   ungenerated '[]'                        base ungenerated
expect 0 "an empty range"                      0    none    small       '[]'                        small small
expect 1 "a ref git cannot resolve"            ""   error   small       '[]'                        base no-such-ref
expect 2 "no head argument"                    ""   none    small       '[]'                        base

cases=$((cases + 1))
if [ -e "${repo}/pwned" ]; then
    echo "::error::a path in the diff ran as a command"
    failures=$((failures + 1))
else
    echo "ok    no path in the diff runs as a command"
fi

# shellcheck disable=SC2016 # the workflow text is matched as written, unexpanded
workflow_is_locked() {
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow}" || return 1
    grep -Fq 'fetch-depth: 0' "${workflow}" || return 1
    grep -Eq '^[[:space:]]*types: \[([a-z_]+, )*labeled(, [a-z_]+)*\]' "${workflow}" || return 1
    grep -Eq '^[[:space:]]*types: \[([a-z_]+, )*unlabeled(, [a-z_]+)*\]' "${workflow}" || return 1
    grep -Fq 'PR_LABELS: ${{ toJSON(github.event.pull_request.labels.*.name) }}' "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/pr-size-annotation.test.sh' "${workflow}" || return 1
    grep -Fq 'pr-size-annotation.test.sh' "${repo_root}/.github/workflows/check.yml" || return 1
    grep -Fq 'run: .github/scripts/pr-size-annotation.sh "$BASE_SHA" "$HEAD_SHA"' "${workflow}" || return 1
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
        echo "workflow skips a pull request this check should count"
        return 1
    fi
    if grep -q 'continue-on-error' "${workflow}"; then
        echo "workflow turns an oversized pull request back into a pass"
        return 1
    fi
}
expect_cmd 0 "the workflow pins its action, reads labels from env, and reruns on every label change" workflow_is_locked

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the size check's own behaviour failed"
    exit 1
fi

echo "pr-size-annotation.sh holds on all ${cases} cases"
