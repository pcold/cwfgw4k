#!/usr/bin/env bash
#
# A reader that takes an unread job for a skipped one passes the gate without the
# bare-task assertion. A stub `curl` serves the answers each case writes.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
reader="${script_dir}/read-gradle-job.sh"
asserter="${script_dir}/assert-gate-tasks-ran-bare.sh"
fixtures="${script_dir}/fixtures"
api="https://api.example.test"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

mkdir "${work}/bin"
cat > "${work}/bin/curl" <<'STUB'
#!/usr/bin/env bash
while [ $# -gt 0 ]; do
    case "$1" in
        --output) out="$2"; shift ;;
        -H) [ "$2" = "Authorization: Bearer token" ] && authorized=1; shift ;;
        http*) url="$1" ;;
    esac
    shift
done
case "${url#"${GITHUB_API_URL}"/repos/o/r/actions/}" in
    'runs/1001/attempts/2/jobs?per_page=100') answer=jobs.json ;;
    jobs/3003/logs) answer=log.txt ;;
esac
if [ -z "${authorized:-}" ] || ! cp "${STUB_ANSWERS}/${answer:-none}" "${out}" 2>/dev/null; then
    echo "curl: (22) The requested URL returned error: 404" >&2
    exit 22
fi
STUB
chmod +x "${work}/bin/curl"

failures=0
cases=0

# seed <case> <job-name> <gradle-step-name> <gradle-step-conclusion>
seed() {
    mkdir -p "${work}/$1"
    jq -n --arg job "$2" --arg step "$3" --arg conclusion "$4" \
        '{jobs: [{id: 3001, name: "Gate script self-tests", steps: []},
                 {id: 3003, name: $job, steps: [{name: "Decide", conclusion: "success"},
                                                {name: $step, conclusion: $conclusion}]}]}' \
        > "${work}/$1/jobs.json"
}

with_log() {
    printf '\xef\xbb\xbf2026-12-17T08:00:00.0000000Z Current runner version\n' > "${work}/$1/log.txt"
    sed 's/^/2026-12-17T08:00:01.1234567Z /' "${fixtures}/gate-ran-bare.txt" >> "${work}/$1/log.txt"
}

read_job() {
    local state="${work}/$1"
    : > "${state}/outputs"
    STUB_ANSWERS="${state}" PATH="${work}/bin:${PATH}" GITHUB_API_URL="${api}" GITHUB_REPOSITORY=o/r \
        GH_TOKEN=token GITHUB_OUTPUT="${state}/outputs" RUN_ID=1001 RUN_ATTEMPT=2 \
        "${reader}" "${state}/gradle-check.log" > "${state}/output" 2>&1
    echo "$?" > "${state}/status"
}

check() {
    local name="$1" case_name="$2"
    shift 2
    cases=$((cases + 1))
    if "$@"; then
        echo "ok    ${name}"
        return
    fi
    echo "::error::${name}"
    sed 's/^/          /' "${work}/${case_name}/output"
    failures=$((failures + 1))
}

exits() { [ "$(cat "${work}/$1/status")" -eq "$2" ]; }
outputs_are() { [ "$(cat "${work}/$1/outputs")" = "$2" ]; }
says() { grep -qF -- "$2" "${work}/$1/output"; }
passes_the_bare_assertion() {
    "${asserter}" "${fixtures}/settings.gradle.kts" "${work}/$1/gradle-check.log" > /dev/null
}

seed ran "gradle / gradle check" "Run Gradle" success
with_log ran
read_job ran
check "a job that ran Gradle exits 0" ran exits ran 0
check "a job that ran Gradle says so" ran outputs_are ran "ran=true"
check "its log reads as Gradle wrote it" ran passes_the_bare_assertion ran

seed red "gradle / gradle check" "Run Gradle" failure
with_log red
read_job red
check "a red Gradle job still yields its log" red outputs_are red "ran=true"

seed prose "gradle / gradle check" "Run Gradle" skipped
read_job prose
check "a job that skipped Gradle exits 0 without a log" prose exits prose 0
check "a job that skipped Gradle says so" prose outputs_are prose "ran=false"

seed renamed "gradle / gradle check" "Run the build" skipped
with_log renamed
read_job renamed
check "a skipped step under another name is not taken for a skip" renamed outputs_are renamed "ran=true"

seed no-log "gradle / gradle check" "Run Gradle" success
read_job no-log
check "a log that cannot be read fails" no-log exits no-log 1
check "a log that cannot be read is named" no-log says no-log "could not read the log of job 3003"
check "a log that cannot be read claims nothing ran" no-log outputs_are no-log ""

seed no-job "gradle check" "Run Gradle" skipped
read_job no-job
check "a run without the shared workflow's job fails" no-job exits no-job 1

mkdir "${work}/no-listing"
read_job no-listing
check "a job listing that cannot be read fails" no-listing exits no-listing 1

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the Gradle job reader's own behaviour failed"
    exit 1
fi

echo "read-gradle-job.sh holds on all ${cases} cases"
