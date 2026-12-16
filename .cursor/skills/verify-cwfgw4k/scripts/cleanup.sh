#!/usr/bin/env bash
# Stop the instance this skill started. Leave /tmp/cwfgw4k-verify/evidence in place.
set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "$script_dir/../../../.." && pwd)"
state_dir="/tmp/cwfgw4k-verify"

kill_tree() {
    local pid="$1"
    if [ -z "$pid" ] || ! kill -0 "$pid" 2>/dev/null; then
        return 0
    fi
    local child
    for child in $(pgrep -P "$pid" || true); do
        kill_tree "$child"
    done
    kill "$pid" 2>/dev/null || true
}

if [ -f "$state_dir/chrome.pid" ]; then
    kill_tree "$(cat "$state_dir/chrome.pid")"
    rm -f "$state_dir/chrome.pid"
fi

if [ -f "$state_dir/app.pid" ]; then
    kill_tree "$(cat "$state_dir/app.pid")"
    rm -f "$state_dir/app.pid"
fi

if [ -f "$state_dir/started-compose" ]; then
    (cd "$repo_root" && docker compose down)
    rm -f "$state_dir/started-compose"
fi

if [ -f "$state_dir/created-dev-properties" ]; then
    rm -f "$repo_root/dev.properties"
    rm -f "$state_dir/created-dev-properties"
fi

rm -f "$state_dir/run.log"
echo "Cleanup finished. Evidence remains at $state_dir/evidence"
