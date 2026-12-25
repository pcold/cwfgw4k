#!/usr/bin/env bash
#
# The guard is all that stops a stray API key from being billed for a review, so
# each refused combination must fail before the agent starts.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
guard="${script_dir}/review-auth-guard.sh"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

expect() {
    local wanted="$1" name="$2"
    local actual
    shift 2
    cases=$((cases + 1))
    "$@" >"${work}/output" 2>"${work}/err"
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/err"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

# run_guard <REVIEW_AUTH> <has API key> <has subscription token>
run_guard() {
    : >"${work}/github_output"
    REVIEW_AUTH="$1" HAS_API_KEY="$2" HAS_OAUTH_TOKEN="$3" GITHUB_OUTPUT="${work}/github_output" "${guard}"
    local status=$?
    cp "${work}/output" "${work}/log"
    return "${status}"
}

logged() {
    grep -qF -- "$1" "${work}/log"
}

passes_on() {
    grep -qxF -- "auth_path=$1" "${work}/github_output"
}

expect 0 "an unset REVIEW_AUTH accepts the subscription token alone" run_guard "" false true
expect 0 "the log names the subscription path" logged "Auth path: subscription"
expect 0 "later steps get the subscription path" passes_on subscription
expect 0 "sub accepts the subscription token alone" run_guard sub false true
expect 0 "api accepts the API key alone" run_guard api true false
expect 0 "the log names the API path" logged "Auth path: API"
expect 0 "later steps get the API path" passes_on API

expect 1 "an API key alone fails when REVIEW_AUTH is unset" run_guard "" true false
expect 0 "the error says which credential was expected" logged "::error::REVIEW_AUTH expects subscription auth"
expect 1 "a refused run passes no path on" passes_on API
expect 1 "an API key alone fails when sub is expected" run_guard sub true false
expect 1 "the subscription token alone fails when api is expected" run_guard api false true

for review_auth in "" sub api; do
    expect 1 "both credentials fail when REVIEW_AUTH is '${review_auth}'" run_guard "${review_auth}" true true
    expect 0 "the error names both credentials" logged "ANTHROPIC_API_KEY and CLAUDE_CODE_OAUTH_TOKEN are both set"
    expect 1 "no credential fails when REVIEW_AUTH is '${review_auth}'" run_guard "${review_auth}" false false
done

for review_auth in subscription SUB "sub " both; do
    expect 1 "REVIEW_AUTH '${review_auth}' is refused" run_guard "${review_auth}" false true
    expect 0 "the error lists the values it accepts" logged "must be sub or api"
done
expect 1 "a value pasted into REVIEW_AUTH by mistake fails" run_guard pasted-by-mistake false true
expect 1 "that value is not repeated in the public log" logged pasted-by-mistake

expect 1 "a credential flag that is neither true nor false fails" run_guard sub maybe true
expect 1 "a missing credential flag fails" run_guard sub "" true

echo
echo "${cases} cases, ${failures} failed"
[ "${failures}" -eq 0 ]
