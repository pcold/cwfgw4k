#!/usr/bin/env bash
#
# Each case compares the whole output and not just the exit status, because
# every rule exits 1 and a broken one would pass on another rule's violation.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_root="$(cd "${script_dir}/../.." && pwd)"
check="${script_dir}/check-claude-settings.sh"
repo_settings="${repo_root}/.claude/settings.json"
workflow="${repo_root}/.github/workflows/claude-settings.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

# Written out and never read from the script: a reworded or narrowed rule has to
# be repeated here by hand.
whole_tool="bare-verb wildcard on git, gh, cd, a shell or a program runner, so grant its subcommands instead"
covered="never applies, because deny covers all of it"
pinned="pinned to a line range of one file, which belongs in settings.local.json"
machine_path="machine-specific path, which belongs in settings.local.json"

clean="${work}/clean.json"
cat > "${clean}" <<'JSON'
{
  "permissions": {
    "deny": ["Bash(docker volume rm*)", "Read(secrets.env)"],
    "allow": ["Bash(ls *)", "Bash(npm run *)", "mcp__linear__get_issue"]
  },
  "hooks": {
    "SessionStart": [
      {"hooks": [{"type": "command", "command": "sh \"$CLAUDE_PROJECT_DIR/.claude/hooks/graph-status.sh\""}]}
    ]
  }
}
JSON
planted="${work}/planted.json"

failures=0
cases=0

expect() {
    local wanted="$1" name="$2" settings_arg="$3"
    local actual
    shift 3
    cases=$((cases + 1))
    : > "${work}/wanted"
    [ $# -eq 0 ] || printf '::error::%s\n' "$@" > "${work}/wanted"
    "${check}" "${settings_arg}" > "${work}/output" 2> "${work}/stderr"
    actual=$?
    if [ "${actual}" -eq "${wanted}" ] && cmp -s "${work}/wanted" "${work}/output"; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}, with wanted (<) and actual (>) output"
        diff "${work}/wanted" "${work}/output" | sed 's/^/          /'
        sed 's/^/          /' "${work}/stderr"
        failures=$((failures + 1))
    fi
}

plant() {
    local edit="$1"
    shift
    jq "$@" "${edit}" "${clean}" > "${planted}"
}

# The `+` form below because bash 3.2 calls an empty array unbound
# under `set -u`.
#
# allows <entry> [<rule>...]
allows() {
    local entry="$1" wanted=0 rule
    local violations=()
    shift
    for rule in "$@"; do
        violations+=("${entry}: ${rule}")
        wanted=1
    done
    plant '.permissions.allow += [$entry]' --arg entry "${entry}"
    expect "${wanted}" "allow ${entry}" "${planted}" ${violations[@]+"${violations[@]}"}
}

# overlaps <allow entry> <deny entry> [<deny entry the violation lists>]
overlaps() {
    plant '.permissions.allow += [$allow] | .permissions.deny += [$deny]' --arg allow "$1" --arg deny "$2"
    if [ $# -eq 3 ]; then
        expect 1 "allow $1, deny $2" "${planted}" "$1: ${covered}: $3"
    else
        expect 0 "allow $1, deny $2" "${planted}"
    fi
}

expect 0 "the clean settings every case edits" "${clean}"

for verb in git gh cd sh bash; do
    allows "Bash(${verb} *)" "${whole_tool}"
    allows "Bash(${verb}*)"  "${whole_tool}"
    allows "Bash(${verb}:*)" "${whole_tool}"
done
allows "Bash"    "${whole_tool}"
allows "Bash(*)" "${whole_tool}"
allows "Bash(git status)"
allows "Bash(git status*)"
allows "Bash(git log:*)"
for every_command in "git -C *" "git -c *" "bash -c *" "sh -c *" "bash -n *" "/usr/bin/git *" \
    "env *" "xargs *" "eval *" "sudo *"; do
    allows "Bash(${every_command})" "${whole_tool}"
done
for runner_first in "timeout 60 *" "env FOO=1 *" "nice -n 10 *" "sudo -u root *" "command git *" \
    "bash -c '*'" 'bash -c "*"' "FOO=1 /usr/bin/timeout 5 *" "command -v *"; do
    allows "Bash(${runner_first})" "${whole_tool}"
done
allows "Read(env/*)"
allows "Bash(npx timeout *)"
allows "Bash(timeout 60 ./gradlew check)"
allows "Bash(rtk discover*)"
allows "Bash(git push *)"
allows "Bash(gh pr *)"
allows "Bash(git -C * status)"
allows "Bash(/usr/bin/sed -n *)"
allows "Bash(rtk gain*)"
allows "Bash(.github/scripts/*)"
allows "Bash(GIT_DIR=.git git *)" "${whole_tool}"
# The residuals the lint's header declares: these pass until a rule catches them.
allows "Bash(git -C . *)"
allows "Bash(gi* *)"
allows "Bash(rtk git *)"

# Read from the hook, so a program it learns to judge or run through cannot be missed here.
if ! hook_programs="$(python3 -I - "${repo_root}/.claude/hooks/block-destructive-git.py" <<'PY'
import runpy
import sys

hook = runpy.run_path(sys.argv[1], run_name="hook")
print(*sorted({*hook["JUDGES"], *hook["PREFIXES"]} - {hook["SUBSTITUTED"]}))
PY
)" || [ -z "${hook_programs}" ]; then
    echo "::error::could not read the programs the destructive-git hook judges"
    failures=$((failures + 1))
fi
read -r -a hook_programs <<< "${hook_programs}"
for program in "${hook_programs[@]}"; do
    [ "$(type -t -- "${program}")" = keyword ] && continue
    allows "Bash(${program} *)" "${whole_tool}"
done

# Deny wins, so a deny that matches only part of an allow is a carve-out.
overlaps "Bash(git push *)"                  "Bash(git push --force*)"
overlaps "Bash(git push:*)"                  "Bash(git push --force:*)"
overlaps "Bash(npm --prefix *)"              "Bash(npm --prefix * i *)"
overlaps "Bash(gh api *)"                    "Bash(gh api *pulls/*/merge*)"
overlaps "Bash(git push * --tags)"           "Bash(git push --tags)"
overlaps "Bash(git * push *)"                "Bash(git -C * push *)"
overlaps "Bash(npm ci*)"                     "Bash(npm i *)"
overlaps "Bash(npm i*)"                      "Bash(npm i *)"
overlaps "Bash(npmxcmd install)"             "Bash(npm.cmd install)"
overlaps "Edit(src/fixture.png)"             "Read(src/*)"

overlaps "Bash(npm install *)"               "Bash(npm install*)"         "Bash(npm install*)"
overlaps "Bash(gh pr merge)"                 "Bash(gh pr merge *)"        "Bash(gh pr merge *)"
overlaps "Bash(git push --force-with-lease *)" "Bash(git push --force*)"  "Bash(git push --force*)"
overlaps "Bash(git push --force:*)"          "Bash(git push:*)"           "Bash(git push:*)"
overlaps "Bash(git -C * push *)"             "Bash(git * push *)"         "Bash(git * push *)"
overlaps "Read(src/fixture.png)"             "Read(src/*)"                "Read(src/*)"
overlaps "Read(src/fixture.png)"             "Read"                       "Read"

plant '.permissions.allow += ["Bash(gh pr merge *)"] | .permissions.deny += ["Bash(gh pr merge*)", "Bash(gh pr *)"]'
expect 1 "one line for an allow entry two deny entries cover" "${planted}" \
    "Bash(gh pr merge *): ${covered}: Bash(gh pr merge*), Bash(gh pr *)"
for every_command in "Bash" "Bash(*)"; do
    plant '.permissions.deny += [$entry]' --arg entry "${every_command}"
    expect 1 "deny ${every_command}" "${planted}" \
        "Bash(ls *): ${covered}: ${every_command}" "Bash(npm run *): ${covered}: ${every_command}"
done

allows "Bash(sed -n '10,20p' src/Foo.kt)"           "${pinned}"
allows "Bash(git log -L10,20:src/Foo.kt)"           "${pinned}"
allows "Read(src/Foo.kt:10-20)"                     "${pinned}"
allows "Read(src/Foo.kt#L10-L20)"                   "${pinned}"
allows "Bash(awk 'NR>=10 && NR<=20' src/Foo.kt)"    "${pinned}"
allows "Bash(sed -n *)"
allows "Bash(sed -n '10,20p' *)"
allows "Bash(sed -n p src/Foo.kt)"
allows "Bash(lsof -ti:8080)"

allows "Read(/Users/someone/code/**)"   "${machine_path}"
allows "Read(//Users/someone/code/**)"  "${machine_path}"
allows "Read(/home/someone/code/**)"    "${machine_path}"
allows "Read(//home/someone/code/**)"   "${machine_path}"
allows "Read(~/.zshrc)"                 "${machine_path}"
allows "Bash(git show HEAD~/x)"
allows "Read(src/home/x)"
allows 'Bash(sh $CLAUDE_PROJECT_DIR/home/x)'
allows 'Bash(sh ${CLAUDE_PROJECT_DIR}/home/x)'

plant '.permissions.deny += ["Read(~/.ssh/**)"]'
expect 1 "a home path in deny" "${planted}" "Read(~/.ssh/**): ${machine_path}"
plant '.hooks.SessionStart[0].hooks[0].command = "sh /Users/someone/status.sh"'
expect 1 "a home path in a hook command" "${planted}" "sh /Users/someone/status.sh: ${machine_path}"
plant '.hooks.SessionStart[0].hooks[0].command = "cd src\nsh file:///home/someone/status.sh"'
expect 1 "a home path in a two-line command, on one line" "${planted}" \
    "cd src%0Ash file:///home/someone/status.sh: ${machine_path}"
plant '.enabledPlugins = {"/home/someone/plugin": true}'
expect 1 "a home path as a key" "${planted}" "/home/someone/plugin: ${machine_path}"

allows "Bash(sed -n '10,20p' ~/Foo.kt)" "${pinned}" "${machine_path}"
plant '.permissions.allow += ["Read(~/a)", "Bash(docker volume rm x)", "Bash(sh *)"]'
expect 1 "rule order before file order" "${planted}" \
    "Bash(sh *): ${whole_tool}" "Bash(docker volume rm x): ${covered}: Bash(docker volume rm*)" \
    "Read(~/a): ${machine_path}"

not_settings="is not one JSON object with lists of permission entries, so nothing was checked"
expect 1 "a missing file" "${work}/absent.json" "${work}/absent.json does not exist, so nothing was checked"
: > "${planted}"
expect 1 "an empty file" "${planted}" "${planted} ${not_settings}"
echo '{"permissions": ' > "${planted}"
expect 1 "malformed JSON" "${planted}" "${planted} ${not_settings}"
echo '["Bash(git *)"]' > "${planted}"
expect 1 "JSON that is not an object" "${planted}" "${planted} ${not_settings}"
plant '.permissions.allow = "Bash(git *)"'
expect 1 "an allow list that is not a list" "${planted}" "${planted} ${not_settings}"

cases=$((cases + 1))
"${check}" "${clean}" "${clean}" > "${work}/output" 2>&1
actual=$?
if [ "${actual}" -eq 2 ]; then
    echo "ok    two settings files"
else
    echo "::error::two settings files: wanted exit 2, got ${actual}"
    failures=$((failures + 1))
fi

expect 0 "the repo's own settings" "${repo_settings}"

workflow_is_locked() {
    local workflow_file="$1"
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow_file}" || return 1
    grep -Fq 'persist-credentials: false' "${workflow_file}" || return 1
    grep -Eq '^[[:space:]]*run: \.github/scripts/check-claude-settings\.test\.sh[[:space:]]*$' "${workflow_file}" || return 1
    grep -Eq '^[[:space:]]*run: \.github/scripts/check-claude-settings\.sh[[:space:]]*$' "${workflow_file}" || return 1
    if grep -Eq '^[[:space:]]*[A-Za-z-]+: write[[:space:]]*$' "${workflow_file}"; then
        echo "workflow grants a write permission"
        return 1
    fi
    if grep -Eq '^[[:space:]]*(if|paths|paths-ignore):' "${workflow_file}"; then
        echo "workflow skips a pull request this lint should judge"
        return 1
    fi
}
cases=$((cases + 1))
if workflow_is_locked "${workflow}" > "${work}/output" 2>&1; then
    echo "ok    the workflow pins its action and runs the lint on every pull request"
else
    echo "::error::the workflow no longer pins its action or runs the lint on every pull request"
    sed 's/^/          /' "${work}/output"
    failures=$((failures + 1))
fi

cases=$((cases + 1))
awk '{ print } /^  pull_request:/ { print "    paths: [\".claude/**\"]" }' "${workflow}" > "${work}/filtered.yml"
if ! workflow_is_locked "${work}/filtered.yml" > "${work}/output" 2>&1 \
    && grep -Fqx "workflow skips a pull request this lint should judge" "${work}/output"; then
    echo "ok    a paths filter unlocks the workflow"
else
    echo "::error::a paths filter on the workflow's pull_request trigger still reads as locked"
    failures=$((failures + 1))
fi

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the settings check's own behaviour failed"
    exit 1
fi

echo "check-claude-settings.sh holds on all ${cases} cases"
