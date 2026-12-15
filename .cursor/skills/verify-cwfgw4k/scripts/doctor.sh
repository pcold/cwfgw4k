#!/usr/bin/env bash
# Read-only check that the verification instance is the one worth driving.
set -euo pipefail

state_dir="/tmp/cwfgw4k-verify"

if [ ! -f "$state_dir/app.pid" ]; then
    echo "No verification app pid at $state_dir/app.pid. Run launch.sh."
    exit 1
fi

pid="$(cat "$state_dir/app.pid")"
if ! kill -0 "$pid" 2>/dev/null; then
    echo "Verification app pid $pid is not running."
    exit 1
fi

body="$(curl -fsS --max-time 5 http://127.0.0.1:8080/api/v1/health)"
printf '%s\n' "$body" | grep -q '"status":"ok"'
printf '%s\n' "$body" | grep -q '"service":"cwfgw"'
printf '%s\n' "$body" | grep -q '"database":"connected"'

echo "doctor ok"
echo "pid $pid"
echo "$body"
