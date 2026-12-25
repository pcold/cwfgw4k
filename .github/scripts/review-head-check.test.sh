#!/usr/bin/env bash
#
# The head-review check is advisory, so a weakened one stays green and nobody
# looks. A missed high-risk path, a review of an older commit read as current,
# or a skipped run read as a review would each go green on a head no review saw.
# The cases below drive the check against a stub gh.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
check="${script_dir}/review-head-check.sh"
workflow="${repo}/.github/workflows/claude-review.yml"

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

# Serves the changed files a hundred to a page, the check runs recorded for whichever commit the
# request names (a commit with none recorded has no runs), and each run's job.
mock_bin="${work}/bin"
mkdir -p "${mock_bin}"
cat >"${mock_bin}/gh" <<'EOF'
#!/usr/bin/env bash
url="${*: -1}"
case "${url}" in
    */pulls/*/files*)
        jq -R 'split("=>") | if length == 2 then {previous_filename: .[0], filename: .[1]} else {filename: .[0]} end' \
            "${MOCK_DIR}/files" | jq -sc '[range(0; length; 100) as $i | .[$i:$i + 100]] | .[]' |
            if [[ " $* " == *" --paginate "* ]]; then cat; else head -n 1; fi
        ;;
    */commits/*/check-runs*)
        [ "${MOCK_RUNS_FAIL:-0}" = 1 ] && exit 3
        [ "${url}" = "${url/check_name=Automated%20PR%20review&filter=all/}" ] && exit 3
        sha="${url#*/commits/}"
        sha="${sha%%/*}"
        jq -n --slurpfile runs <(cat "${MOCK_DIR}/runs-${sha}.json" 2>/dev/null || echo '[]') \
            '{total_count: ($runs[0] | length), check_runs: $runs[0]}'
        ;;
    */actions/jobs/*)
        [ "${MOCK_JOBS_FAIL:-0}" = 1 ] && exit 3
        cat "${MOCK_DIR}/job-${url##*/}.json" || exit 3
        ;;
    *)
        exit 3
        ;;
esac
EOF
chmod +x "${mock_bin}/gh"

export MOCK_DIR="${work}/mock"
export GH_REPO="example-owner/example-repo"
export PATH="${mock_bin}:${PATH}"

head=1111111111111111111111111111111111111111
older=2222222222222222222222222222222222222222

# changed <path>...: a path written old=>new is a rename.
changed() {
    rm -rf "${MOCK_DIR}"
    mkdir -p "${MOCK_DIR}"
    printf '%s\n' "$@" >"${MOCK_DIR}/files"
}

reviewed_step=$(sed -n "s/^reviewed_step_name='\(.*\)'$/\1/p" "${check}")

# runs_on <sha> <outcome>...: "reviewed" is a green job in which Claude ran;
# "skipped-by-action" is a green job in which the action skipped Claude, as it
# does on an edit to the workflow; "failed-after-review" is a red job in which
# Claude ran; anything else is the job's own conclusion.
runs_on() {
    local sha="$1" outcome conclusion step job_id runs='[]' n=0
    shift
    for outcome in "$@"; do
        n=$((n + 1))
        job_id="9${n}${sha:0:6}"
        case "${outcome}" in
            reviewed) conclusion=success step=success ;;
            skipped-by-action) conclusion=success step=skipped ;;
            failed-after-review) conclusion=failure step=success ;;
            *) conclusion="${outcome}" step=skipped ;;
        esac
        jq -n --arg name "${reviewed_step}" --arg step "${step}" \
            '{steps: [{name: "Run the review", conclusion: "success"}, {name: $name, conclusion: $step}]}' \
            >"${MOCK_DIR}/job-${job_id}.json"
        runs=$(jq -c --argjson id "${job_id}" --arg conclusion "${conclusion}" \
            '. + [{id: $id, name: "Automated PR review", conclusion: $conclusion}]' <<<"${runs}")
    done
    printf '%s\n' "${runs}" >"${MOCK_DIR}/runs-${sha}.json"
}

run_check() {
    "${check}" 42 "${head}" 2>&1 | tee "${work}/check-log"
}

migration=src/main/resources/db/migration/V42__add_flight.sql

changed "${migration}" README.md
runs_on "${head}" reviewed
expect 0 "a high-risk head that was reviewed passes" run_check

changed "${migration}"
runs_on "${older}" reviewed
expect 1 "a high-risk head whose last review is of an older commit fails" run_check
expect 0 "the failure says how to get a review" grep -q 're-review label' "${work}/check-log"
expect 0 "the failure says a fork's pull request can't get one" grep -q 'from a fork is never reviewed' "${work}/check-log"
expect 0 "the failure names the high-risk path" grep -qx "${migration}" "${work}/check-log"

changed "${migration}"
expect 1 "a high-risk pull request never reviewed fails" run_check

changed "${migration}"
runs_on "${head}" skipped cancelled failure
expect 1 "a skipped, cancelled or failed review is not a review" run_check

changed "${migration}"
runs_on "${head}" reviewed skipped
expect 0 "a later skipped run does not hide a review of the head" run_check

changed "${migration}"
runs_on "${head}" skipped-by-action
expect 1 "a green run in which the action skipped Claude is not a review" run_check

changed "${migration}"
runs_on "${head}" failed-after-review
expect 1 "a review job that failed after Claude ran is not a review" run_check

changed "${migration}"
runs_on "${head}" skipped-by-action reviewed
expect 0 "a review counts after a green run that skipped Claude" run_check

changed "${migration}=>docs/retired/V42__add_flight.sql"
expect 1 "a rename out of a high-risk path is high-risk" run_check

mapfile -t first_page < <(printf 'docs/page-one/%03d.md\n' $(seq 100))
changed "${first_page[@]}" "${migration}"
expect 1 "a high-risk path after the first hundred changed files is found" run_check

changed src/main/kotlin/com/cwfgw/leagues/LeagueService.kt ui/src/App.tsx docs/review.md
expect 0 "a pull request that is not high-risk passes without a review" run_check

for path in \
    src/main/resources/db/migration/V7__seasons.sql \
    src/main/kotlin/com/cwfgw/scoring/PayoutTable.kt \
    src/main/kotlin/com/cwfgw/reports/ReportHelpers.kt \
    src/main/kotlin/com/cwfgw/db/Transactor.kt \
    src/main/kotlin/com/cwfgw/users/SessionAuth.kt \
    src/main/kotlin/com/cwfgw/users/AdminGate.kt \
    src/main/kotlin/com/cwfgw/users/AuthService.kt \
    src/main/kotlin/com/cwfgw/users/LoginThrottle.kt \
    src/main/kotlin/com/cwfgw/golfers/GolferMatching.kt \
    src/main/kotlin/com/cwfgw/golfers/GolferNameIndex.kt \
    src/main/kotlin/com/cwfgw/golfers/PgaPlayerIdClaim.kt \
    src/main/kotlin/com/cwfgw/espn/EspnService.kt \
    src/main/kotlin/com/cwfgw/admin/RosterNameIndex.kt; do
    changed "${path}"
    expect 1 "${path} is high-risk" run_check
done

for path in \
    src/test/kotlin/com/cwfgw/scoring/ScoringServiceSpec.kt \
    src/main/kotlin/com/cwfgw/reports/ReportRoutes.kt \
    src/main/kotlin/com/cwfgw/users/UserModels.kt \
    src/main/kotlin/com/cwfgw/espn/EspnClient.kt \
    src/main/kotlin/com/cwfgw/admin/RosterParser.kt \
    docs/src/main/resources/db/migration/notes.md; do
    changed "${path}"
    expect 0 "${path} is not high-risk" run_check
done

changed "${migration}"
expect 3 "a failed API call is not read as a pass" env MOCK_RUNS_FAIL=1 "${check}" 42 "${head}"
runs_on "${head}" reviewed
expect 3 "a failed job lookup is not read as a pass" env MOCK_JOBS_FAIL=1 "${check}" 42 "${head}"
expect 2 "a head that is not a commit sha is refused" "${check}" 42 'HEAD;id'

review_job_name() {
    awk '/^  pr-review:/{found=1} found && /^    name: /{print substr($0, 11); exit}' "${workflow}"
}
check_name_in_script() {
    sed -n "s/^review_check_name='\(.*\)'$/\1/p" "${check}"
}
expect 0 "the check looks for the review job by its name in the workflow" \
    test "$(review_job_name)" = "$(check_name_in_script)"
expect 0 "the review contract calls the check advisory" \
    grep -qF "advisory \`Review of head commit\` check" "${repo}/.claude/review-contract.md"

echo
echo "${cases} cases, ${failures} failed"
[ "${failures}" -eq 0 ]
