#!/usr/bin/env bash
#
# A sandbox that starts but still shows the host's /proc looks healthy in the
# log, so the script must fail unless the canary is really hidden.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
isolate="${script_dir}/isolate-review-subprocesses.sh"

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

stub() {
    mkdir -p "${work}/$1"
    printf '#!/bin/bash\n%s\n' "$3" >"${work}/$1/$2"
    chmod +x "${work}/$1/$2"
}

# with_stubs <directory>: sudo is always a stub, so no case changes this machine.
with_stubs() {
    rm -f "${work}/sudo.log"
    PATH="${work}/$1:${work}/common:${PATH}" "${isolate}"
    local status=$?
    cp "${work}/output" "${work}/log"
    return "${status}"
}

stub common sudo "echo \"\$*\" >>'${work}/sudo.log'"
stub common socat 'exit 0'
# Drops every bubblewrap option and runs the command on the host.
# shellcheck disable=SC2016 # expanded by the stub
stub leaky bwrap 'while [ "$1" != bash ]; do shift; done; exec "$@"'
stub hiding bwrap 'echo hidden'
stub broken bwrap 'echo "bwrap: setting up uid map: Permission denied" >&2; exit 1'

expect 0 "a sandbox that hides other processes passes" with_stubs hiding
expect 1 "a sandbox that still shows the host's processes fails" with_stubs leaky
expect 0 "the error says the canary was visible" grep -q '::error::.*visible' "${work}/log"
expect 1 "a sandbox that cannot start fails" with_stubs broken
expect 0 "the error says bubblewrap failed" grep -q '::error::.*bubblewrap failed' "${work}/log"
expect 1 "the canary's value never reaches the log" grep -q 'isolation-canary' "${work}/log"

if bwrap --ro-bind / / --unshare-pid --proc /proc true 2>/dev/null; then
    expect 0 "real bubblewrap hides another process's /proc environ" with_stubs common
else
    echo "skip  real bubblewrap cannot run on this machine"
fi

echo
echo "${cases} cases, ${failures} failed"
[ "${failures}" -eq 0 ]
