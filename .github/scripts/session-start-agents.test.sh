#!/usr/bin/env bash
#
# SessionStart has to keep printing AGENTS.md, stay under the hook output
# cap, survive a missing file, and keep the earlier hooks in front of the
# new one. The cases below drive the command settings.json actually runs.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
settings="${repo}/.claude/settings.json"
agents="${repo}/AGENTS.md"
workflow="${repo}/.github/workflows/session-start-agents.yml"
hook_cap=10000

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

fail() {
    echo "::error::$1"
    failures=$((failures + 1))
}

ok() {
    echo "ok    $1"
}

cases=$((cases + 1))
if [ ! -f "${settings}" ]; then
    fail "settings.json is missing"
elif ! jq -e . "${settings}" >/dev/null; then
    fail "settings.json is not valid JSON"
else
    ok "settings.json is valid JSON"
fi

mapfile -t session_commands < <(jq -r '.hooks.SessionStart[].hooks[].command' "${settings}")

cases=$((cases + 1))
if [ "${#session_commands[@]}" -ne 3 ]; then
    fail "SessionStart should keep two earlier hooks and append one, got ${#session_commands[@]}"
else
    ok "SessionStart has three hooks"
fi

cases=$((cases + 1))
if [[ "${session_commands[0]:-}" == *'code-review-graph status'* ]]; then
    ok "the graph status hook is still first"
else
    fail "the graph status hook is no longer first"
fi

cases=$((cases + 1))
if [[ "${session_commands[1]:-}" == *'memory-sweep-due.sh'* ]]; then
    ok "the memory-sweep hook is still second"
else
    fail "the memory-sweep hook is no longer second"
fi

cases=$((cases + 1))
if [[ "${session_commands[2]:-}" == *'session-start-agents.sh'* ]]; then
    ok "the AGENTS.md hook is last"
else
    fail "the AGENTS.md hook is not last"
fi

hook_command="${session_commands[2]:-}"

run_hook() {
    local project_dir="$1"
    CLAUDE_PROJECT_DIR="${project_dir}" sh -c "${hook_command}" </dev/null
}

cases=$((cases + 1))
if [ ! -f "${agents}" ]; then
    fail "AGENTS.md is missing"
else
    agents_chars="$(wc -c < "${agents}" | tr -d ' ')"
    if [ "${agents_chars}" -ge "${hook_cap}" ]; then
        fail "AGENTS.md is ${agents_chars} characters, at or over the ${hook_cap} cap"
    else
        ok "AGENTS.md is ${agents_chars} characters, under the ${hook_cap} cap"
    fi
fi

for heading in Why "What changed" Scope "Blast Radius" Verification Review; do
    cases=$((cases + 1))
    if grep -Fqx "## ${heading}" "${agents}"; then
        ok "AGENTS.md names heading ${heading}"
    else
        fail "AGENTS.md is missing heading ${heading}"
    fi
done

cases=$((cases + 1))
if grep -Fq "run blast-radius and then the Opening a PR" "${agents}"; then
    ok "AGENTS.md orders blast-radius before the Opening a PR playbook"
else
    fail "AGENTS.md does not order blast-radius before the Opening a PR playbook"
fi

cases=$((cases + 1))
if grep -Fq '(.claude/poteto-mode.md)' "${agents}"; then
    ok "AGENTS.md points at .claude/poteto-mode.md"
else
    fail "AGENTS.md does not point at .claude/poteto-mode.md"
fi

present="${work}/present"
mkdir -p "${present}/.claude/hooks"
cp "${repo}/.claude/hooks/session-start-agents.sh" "${present}/.claude/hooks/"
cp "${agents}" "${present}/AGENTS.md"

cases=$((cases + 1))
if run_hook "${present}" > "${work}/present.out" 2> "${work}/present.err"; then
    if cmp -s "${present}/AGENTS.md" "${work}/present.out"; then
        ok "the hook prints AGENTS.md"
    else
        fail "the hook output does not match AGENTS.md"
        diff "${present}/AGENTS.md" "${work}/present.out" | sed 's/^/          /' || true
    fi
else
    fail "the hook failed with AGENTS.md present"
    sed 's/^/          /' "${work}/present.err"
fi

cases=$((cases + 1))
present_chars="$(wc -c < "${work}/present.out" | tr -d ' ')"
if [ "${present_chars}" -ge "${hook_cap}" ]; then
    fail "hook output is ${present_chars} characters, at or over the ${hook_cap} cap"
else
    ok "hook output is ${present_chars} characters, under the ${hook_cap} cap"
fi

absent="${work}/absent"
mkdir -p "${absent}/.claude/hooks"
cp "${repo}/.claude/hooks/session-start-agents.sh" "${absent}/.claude/hooks/"

cases=$((cases + 1))
if run_hook "${absent}" > "${work}/absent.out" 2> "${work}/absent.err"; then
    if [ ! -s "${work}/absent.out" ]; then
        ok "a missing AGENTS.md exits 0 and prints nothing"
    else
        fail "a missing AGENTS.md printed output"
        sed 's/^/          /' "${work}/absent.out"
    fi
else
    fail "a missing AGENTS.md failed session start"
    sed 's/^/          /' "${work}/absent.err"
fi

workflow_is_locked() {
    local workflow_file="$1"
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow_file}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow_file}" || return 1
    grep -Eq '^[[:space:]]*run: \.github/scripts/session-start-agents\.test\.sh[[:space:]]*$' "${workflow_file}" || return 1
    if grep -Eq '^[[:space:]]*[A-Za-z-]+: write[[:space:]]*$' "${workflow_file}"; then
        echo "workflow grants a write permission"
        return 1
    fi
    if grep -Eq '^[[:space:]]*(if|paths|paths-ignore):' "${workflow_file}"; then
        echo "workflow skips a pull request this check should judge"
        return 1
    fi
}

cases=$((cases + 1))
if [ -f "${workflow}" ] && workflow_is_locked "${workflow}" > "${work}/workflow.out" 2>&1; then
    ok "the workflow pins its action and runs the test on every pull request"
else
    fail "the workflow no longer pins its action or runs the test on every pull request"
    sed 's/^/          /' "${work}/workflow.out" 2>/dev/null || true
fi

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the session-start AGENTS.md hook failed"
    exit 1
fi

echo "session-start-agents holds on all ${cases} cases"
