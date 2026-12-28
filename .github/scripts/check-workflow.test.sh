#!/usr/bin/env bash
#
# The `gradle-check` job of check.yml reports the one required check. GitHub counts a
# skipped required check as passed, so a lost `if: always()` or a verdict that lets a
# red job through would merge untested code without a red mark anywhere.

set -uo pipefail

workflow="$(cd "$(dirname "$0")" && pwd)/../workflows/check.yml"

failures=0
cases=0

check() {
    local name="$1"
    shift
    cases=$((cases + 1))
    if "$@"; then
        echo "ok    ${name}"
    else
        echo "::error::${name}"
        failures=$((failures + 1))
    fi
}

gate_job="$(awk '/^  gradle-check:$/ { on = 1; next } on && /^  [^ ]/ { exit } on' "${workflow}")"
has_line() { grep -Fqx -- "$1" <<<"${gate_job}"; }

check "only a pull request may skip Gradle for prose" grep -Fqx -- \
    "      docs-paths: \${{ github.event_name == 'pull_request' && '**/*.md' || '.git' }}" "${workflow}"
check "Gradle reruns every task, and a pull request's run checks diff coverage" grep -Fqx -- \
    "      task: check --rerun-tasks --stacktrace \${{ github.event_name == 'pull_request' && 'diffCoverage' || '' }}" \
    "${workflow}"
cancels_older_runs() {
    [ "$(sed -n '/^concurrency:$/,/^$/p' "${workflow}")" = \
        $'concurrency:\n  group: check-${{ github.ref }}\n  cancel-in-progress: true' ]
}
check "a newer push cancels the whole older run" cancels_older_runs
check "the job keeps the required check's name" \
    has_line "    name: \${{ needs.gradle.outputs.check-name || 'gradle check' }}"
check "the job runs whatever the others did" has_line '    if: always()'
check "the job waits for every other job" has_line '    needs: [proof, scripts, gradle]'

verdict="$(awk '/^      - name: Did every job of the gate pass\?$/ { on = 1; next }
    on && /^        run: \|$/ { body = 1; next }
    body && !/^          / { exit }
    body { print substr($0, 11) }' <<<"${gate_job}")"

# gate <scripts> <gradle> <proven>, under the shell that Actions gives a `run`.
gate() { SCRIPTS="$1" GRADLE="$2" PROVEN="$3" bash -e -c "${verdict:?no verdict step}" > /dev/null; }
refuses() { ! gate "$@"; }

check "green scripts and green Gradle pass" gate success success ""
check "a proven tree passes without Gradle" gate success skipped true
check "Gradle skipped without a proof fails" refuses success skipped ""
for result in failure cancelled; do
    check "Gradle ${result} fails" refuses success "${result}" ""
    check "Gradle ${result} fails even beside a proof" refuses success "${result}" true
done
for result in failure cancelled skipped; do
    check "self-tests ${result} fail" refuses "${result}" success ""
    check "self-tests ${result} fail on a proven tree" refuses "${result}" skipped true
done

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the required check's wiring failed"
    exit 1
fi

echo "check.yml's required check holds on all ${cases} cases"
