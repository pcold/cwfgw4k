#!/usr/bin/env bash

set -uo pipefail

check_log="${1:-}"
results_root="${2:-}"

if [ -z "${check_log}" ] || [ -z "${results_root}" ]; then
    echo "usage: $(basename "$0") <gradle-check.log> <results-root>" >&2
    exit 2
fi

script_dir="$(cd "$(dirname "$0")" && pwd)"
marker="$(tr -d '\n' < "${script_dir}/gate-digest-marker")"
shown=10
fence='```'

job_field() {
    [ -f "${GATE_JOB_JSON:-}" ] && jq -r "$1 // empty" "${GATE_JOB_JSON}" 2>/dev/null
}

job_name="$(job_field '.name')"
job_name="${job_name:-gradle check}"
at_commit="${SHA:+ at \`${SHA:0:12}\`}"

if [ "${GATE_RESULT:-failure}" = success ]; then
    printf '%s\n### %s passed\n\nResolved: the gate passed%s, so the failure reported here no longer reproduces.\n' \
        "${marker}" "${job_name}" "${at_commit}"
    exit 0
fi

job_url="$(job_field '.html_url')"
step_name="$(job_field 'first(.steps[]? | select(.conclusion == "failure")) | .name')"
step_number="$(job_field 'first(.steps[]? | select(.conclusion == "failure")) | .number')"

log="$(mktemp)"
trap 'rm -f "${log}"' EXIT
if [ -f "${check_log}" ]; then
    sed -e "s/$(printf '\033')\[[0-9;]*[A-Za-z]//g" -e 's/\r$//' -e 's|file://||g' \
        -e "s|${GITHUB_WORKSPACE:-${PWD}}/||g" "${check_log}" > "${log}"
fi

failed_tasks="$(sed -nE 's/^> Task (:[^ ]+) FAILED$/\1/p' "${log}")"

went_wrong="$(awk '/^\* What went wrong:/ { on = 1; next } /^\* [A-Z]|^BUILD / { on = 0 } on && NF' "${log}")"

failing_tests="$(find "${results_root}" \( -name node_modules -o -name .git \) -prune -o \
    -path '*/build/*test-results*/TEST-*.xml' -type f -exec awk '
    function attr(key) {
        if (!match($0, " " key "=\"[^\"]*\"")) return ""
        return substr($0, RSTART + length(key) + 3, RLENGTH - length(key) - 4)
    }
    function xml_text(s) {
        gsub(/&#1[03];/, " ", s); gsub(/&lt;/, "<", s); gsub(/&gt;/, ">", s)
        gsub(/&quot;/, "\"", s); gsub(/&apos;/, "'\''", s); gsub(/&amp;/, "\\&", s)
        return s
    }
    /<testcase / { test = xml_text(attr("classname")) " > " xml_text(attr("name")) }
    /<(failure|error) / { print test ": " xml_text(attr("message")) }
    ' {} + 2>/dev/null | sort)"

errors="$(awk '
    function kotlinc_error() {
        if ($0 !~ /^e: /) return 0
        print substr($0, 4)
        return 1
    }
    function ktlint_or_detekt() {
        if ($0 !~ /^[[:space:]]*[^[:space:]]+\.kts?:[0-9]+:[0-9]+:? /) return 0
        sub(/^[[:space:]]+/, "")
        print
        return 1
    }
    function tsc_error() {
        if ($0 !~ /^[^[:space:](]+\.[cm]?[jt]sx?\([0-9]+,[0-9]+\): error /) return 0
        sub(/\(/, ":")
        sub(/,/, ":")
        sub(/\): /, " ")
        print
        return 1
    }
    function eslint_path() {
        if ($0 !~ /^[^[:space:]]+\.[cm]?[jt]sx?$/) return 0
        eslint_file = $0
        return 1
    }
    function eslint_error() {
        if (eslint_file == "" || $0 !~ /^[[:space:]]+[0-9]+:[0-9]+[[:space:]]+error[[:space:]]/) return 0
        sub(/^[[:space:]]+/, "")
        location = $1
        sub(/^[^[:space:]]+[[:space:]]+error[[:space:]]+/, "")
        print eslint_file ":" location " " $0
        return 1
    }
    {
        if (kotlinc_error() || ktlint_or_detekt() || tsc_error() || eslint_path() || eslint_error()) next
        if (!NF) eslint_file = ""
    }
    ' "${log}")"

failing_ui_tests="$(sed -nE 's/^[[:space:]]*FAIL[[:space:]]+//p' "${log}")"

infra_label=""
infra_line=""
while IFS= read -r sign; do
    if infra_line="$(grep -m1 -E -- "${sign#* => }" "${log}")"; then
        infra_label="${sign%% => *}"
        break
    fi
done <<'SIGNS'
Gradle could not use its build cache => NoSuchFileException.*\.gradle/caches|Failed to store cache entry|Could not (store|load) .*cache
the host ran out of disk => No space left on device
the Gradle daemon died => Gradle build daemon disappeared
a JVM ran out of memory => OutOfMemoryError.*(Java heap space|GC overhead)
a dependency download failed => Could not resolve|Connection reset|Read timed out
Testcontainers could not reach Docker => Could not find a valid Docker environment
SIGNS

section() {
    local items total
    items="$(awk 'NF && !seen[$0]++' <<<"$2" | cut -c1-300)"
    [ -n "${items}" ] || return 0
    total="$(grep -c '' <<<"${items}")"
    printf '\n**%s** (%d)\n%stext\n%s\n%s\n' "$1" "${total}" "${fence}" \
        "$(head -n "${shown}" <<<"${items}" | sed "s/${fence}/\` \`\`/g")" "${fence}"
    if [ "${total}" -gt "${shown}" ]; then
        printf 'and %d more\n' $((total - shown))
    fi
}

printf '%s\n### %s failed%s\n\n' "${marker}" "${job_name}" "${at_commit}"

real="${failing_tests}${errors}${failing_ui_tests}"
if [ -n "${real}" ]; then
    echo "**Verdict: real failure.** The tests or checks below failed on this branch; a re-run will not fix them."
elif [ -n "${infra_label}" ]; then
    echo "**Verdict: host/Gradle trouble.** Likely a CI host or Gradle problem: ${infra_label}."
elif [ ! -s "${log}" ]; then
    echo "**Verdict: unclassified.** Gradle wrote no log, so the gate failed before or outside it."
else
    echo "**Verdict: unclassified.** Read the log."
fi

step="${step_name:-unknown}"
if [ -n "${job_url}" ] && [ -n "${step_number}" ]; then
    step="[${step_name}](${job_url}#step:${step_number}:1)"
fi
printf '\nFailed step: %s. Full log: %s.\n' "${step}" "${job_url:-the job page}"

section "Failed Gradle tasks" "${failed_tasks}"
section "Failing tests" "${failing_tests}"
section "Lint and compile errors" "${errors}"
section "Failing vitest tests" "${failing_ui_tests}"
section "What went wrong" "${went_wrong}"
[ -n "${real}" ] || section "Host trouble" "${infra_line}"
exit 0
