#!/usr/bin/env bash
#
# The log step is the only place a fallback model is named in the job
# output. A skip must stay green; a session whose init model or Sonnet
# usage is not the expected model must fail. Haiku in modelUsage is
# background work and stays green.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
logger="${script_dir}/log-review-model.sh"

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

run_logger() {
    EXECUTION_FILE="${1:-}" "${logger}"
    local status=$?
    cp "${work}/output" "${work}/log"
    return "${status}"
}

cat >"${work}/served.json" <<'EOF'
[
  {"type": "system", "subtype": "init", "model": "claude-sonnet-5-6"},
  {"type": "result", "subtype": "success", "modelUsage": {"claude-haiku-5-5": {}, "claude-sonnet-5-6": {}}}
]
EOF

cat >"${work}/fallback.json" <<'EOF'
[
  {"type": "system", "subtype": "init", "model": "claude-sonnet-5-5"},
  {"type": "result", "subtype": "success", "modelUsage": {"claude-sonnet-5-5": {}}}
]
EOF

cat >"${work}/no-init.json" <<'EOF'
[
  {"type": "result", "subtype": "success", "modelUsage": {"claude-sonnet-5-6": {}}}
]
EOF

cat >"${work}/usage-fallback.json" <<'EOF'
[
  {"type": "system", "subtype": "init", "model": "claude-sonnet-5-6"},
  {"type": "result", "subtype": "success", "modelUsage": {"claude-sonnet-5-5": {}}}
]
EOF

cat >"${work}/usage-both-sonnets.json" <<'EOF'
[
  {"type": "system", "subtype": "init", "model": "claude-sonnet-5-6"},
  {"type": "result", "subtype": "success", "modelUsage": {"claude-sonnet-5-6": {}, "claude-sonnet-5-5": {}}}
]
EOF

expect 0 "a skip with no execution file stays green" run_logger ""
expect 0 "the skip names no serving model" grep -qx 'Serving model: none (no Claude session ran)' "${work}/log"

expect 0 "a missing execution file stays green" run_logger "${work}/missing.json"

expect 0 "a session served by the expected model passes" run_logger "${work}/served.json"
expect 0 "the job output names the serving model" grep -qx 'Serving model: claude-sonnet-5-6' "${work}/log"
expect 0 "the job output names every model that ran" \
    grep -qx 'Model usage: claude-haiku-5-5 claude-sonnet-5-6' "${work}/log"

expect 1 "a fallback to another model fails" run_logger "${work}/fallback.json"
expect 0 "the fallback still names the model that served" grep -qx 'Serving model: claude-sonnet-5-5' "${work}/log"

expect 1 "a session with no init model fails" run_logger "${work}/no-init.json"

expect 1 "usage that names another Sonnet fails even when init matches" \
    run_logger "${work}/usage-fallback.json"

expect 1 "usage that names the expected Sonnet and another Sonnet fails" \
    run_logger "${work}/usage-both-sonnets.json"

echo
echo "${cases} cases, ${failures} failed"
[ "${failures}" -eq 0 ]
