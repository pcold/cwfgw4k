#!/usr/bin/env bash
#
# A lookup that finds a proof it should not skips the gate on main, and nothing
# downstream would notice. So its refusals get driven here against canned API
# answers rather than discovered in main's history.
#
# A stub `gh` on PATH serves each case's answers from a directory the case
# writes, and fails any endpoint the case did not write, as an HTTP error would.
# Every case is the passing one with one thing changed, so a case that fails
# names the property that broke.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
lookup="${script_dir}/tree-already-proven.sh"
tree="4b825dc642cb6eb9a060e54bf8d69288fbee4904"
other_tree="1111111111111111111111111111111111111111"
head="2222222222222222222222222222222222222222"
base="3333333333333333333333333333333333333333"
merge="4444444444444444444444444444444444444444"
stranger="5555555555555555555555555555555555555555"
listing_endpoint="repos/o/r/actions/artifacts?name=gate-passed-${tree}&per_page=100"

# Without a zip builder the cases that accept a pull request behind its base
# cannot be built, and dropping them would pass a lookup that refuses them all.
if ! command -v zip >/dev/null && ! command -v python3 >/dev/null; then
    echo "::error::building the proof zips needs zip or python3"
    exit 1
fi

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

mkdir "${work}/bin"
cat > "${work}/bin/gh" <<'STUB'
#!/usr/bin/env bash
answer="${STUB_ANSWERS}/$(printf '%s' "$2" | tr -c 'A-Za-z0-9' '_')"
if [ "$1" = "api" ] && [ -f "${answer}" ]; then
    cat "${answer}"
else
    echo "gh: Not Found (HTTP 404)" >&2
    exit 1
fi
STUB
chmod +x "${work}/bin/gh"

failures=0
cases=0

# answer_file <case> <endpoint>, where the stub looks for that endpoint's answer.
answer_file() {
    printf '%s/%s/%s' "${work}" "$1" "$(printf '%s' "$2" | tr -c 'A-Za-z0-9' '_')"
}

# answers <case> <endpoint> <body>
answers() {
    mkdir -p "${work}/$1"
    printf '%s' "$3" > "$(answer_file "$1" "$2")"
}

# The artifact's id is its run's: the stub keys them by endpoint, so they cannot clash.
artifact() {
    printf '{"id":%s,"name":"gate-passed-%s","expired":%s,"workflow_run":{"id":%s}}' "$1" "${tree}" "$2" "$1"
}

# run <id> <path> <conclusion> [event] [head-tree]
run() {
    jq -nc --argjson id "$1" --arg path "$2" --argjson conclusion "$3" --arg event "${4-push}" \
        --arg head_tree "${5-${tree}}" --arg head "${head}" \
        '{id: $id, path: $path, event: $event, status: "completed", conclusion: $conclusion,
          head_sha: $head, head_commit: {id: $head, tree_id: $head_tree},
          html_url: "https://github.com/o/r/actions/runs/\($id)"}'
}

# A pull request run whose head is behind its base, so its head holds another tree.
behind() {
    run "$1" "${check_yml}" '"success"' pull_request "${other_tree}"
}

# commit <case> <sha> <tree> <parent>...
commit() {
    local case_name="$1" sha="$2" commit_tree="$3"
    shift 3
    answers "${case_name}" "repos/o/r/git/commits/${sha}" "$(jq -nc --arg sha "${sha}" --arg tree "${commit_tree}" \
        '{sha: $sha, tree: {sha: $tree}, parents: [$ARGS.positional[] | {sha: .}]}' --args "$@")"
}

# proof <case> <artifact-id> <gate-passed.txt>, served as the real zip the API sends.
proof() {
    local staging="${work}/staging"
    rm -rf "${staging}" && mkdir -p "${staging}" "${work}/$1"
    printf '%s' "$3" > "${staging}/gate-passed.txt"
    local zip_file
    zip_file="$(answer_file "$1" "repos/o/r/actions/artifacts/$2/zip")"
    rm -f "${zip_file}"
    if command -v zip >/dev/null; then
        (cd "${staging}" && zip -q "${zip_file}" gate-passed.txt)
    else
        python3 -I -c 'import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w") as z: z.write(sys.argv[2], "gate-passed.txt")' "${zip_file}" "${staging}/gate-passed.txt"
    fi
}

# expect <wanted-exit> <name> <case> [tree]
expect() {
    local wanted="$1" name="$2" case_dir="${work}/$3" tree_arg="${4-${tree}}"
    local actual
    cases=$((cases + 1))
    mkdir -p "${case_dir}"
    STUB_ANSWERS="${case_dir}" PATH="${work}/bin:${PATH}" GITHUB_REPOSITORY="o/r" \
        "${lookup}" "${tree_arg}" > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

check_yml=".github/workflows/check.yml"

answers passed "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers passed "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"')"

answers unrecorded "${listing_endpoint}" '{"total_count":0,"artifacts":[]}'

answers expired "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 true)]}"
answers expired "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"')"

answers failed "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers failed "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"failure"')"

# A re-run still going reports no conclusion at all.
answers unfinished "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers unfinished "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" null)"

answers elsewhere "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers elsewhere "repos/o/r/actions/runs/101" "$(run 101 ".github/workflows/other.yml" '"success"')"

answers second-candidate "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false),$(artifact 102 false)]}"
answers second-candidate "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"failure"')"
answers second-candidate "repos/o/r/actions/runs/102" "$(run 102 "${check_yml}" '"success"')"

answers run-refused "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"

answers unknown-shape "${listing_endpoint}" '{"message":"Bad credentials"}'

answers not-json "${listing_endpoint}" '<html>502 Bad Gateway</html>'

answers head-elsewhere "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers head-elsewhere "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"' push "${other_tree}")"

answers no-head-commit "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers no-head-commit "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"' | jq -c 'del(.head_commit)')"

answers no-artifact-id "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false | jq -c 'del(.id)')]}"
answers no-artifact-id "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"')"

answers dispatched "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers dispatched "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"' workflow_dispatch)"

answers no-event "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers no-event "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"' | jq -c 'del(.event)')"

# Up to date with its base, a pull request's head holds the merge's tree and no
# proof is downloaded: none is served here.
answers synced "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
answers synced "repos/o/r/actions/runs/101" "$(run 101 "${check_yml}" '"success"' pull_request)"

# The rest are a pull request behind its base, whose run checked out GitHub's
# merge of base and head and recorded that commit. Every case but `merged` forges
# or loses one link of that.
for case_name in merged forged forged-as-head forged-other-head octopus no-head-sha push-with-merge \
    proof-refused proof-not-zip proof-not-a-sha proof-two-shas recorded-refused recorded-unknown-shape; do
    answers "${case_name}" "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false)]}"
    answers "${case_name}" "repos/o/r/actions/runs/101" "$(behind 101)"
    proof "${case_name}" 101 "${merge}"$'\n'
    commit "${case_name}" "${merge}" "${tree}" "${base}" "${head}"
done

commit forged "${merge}" "${other_tree}" "${base}" "${head}"

proof forged-as-head 101 "${head}"$'\n'
commit forged-as-head "${head}" "${other_tree}" "${base}"

commit forged-other-head "${merge}" "${tree}" "${base}" "${stranger}"

commit octopus "${merge}" "${tree}" "${base}" "${head}" "${stranger}"

answers no-head-sha "repos/o/r/actions/runs/101" "$(behind 101 | jq -c 'del(.head_sha)')"

answers push-with-merge "repos/o/r/actions/runs/101" "$(behind 101 | jq -c '.event = "push"')"

rm "$(answer_file proof-refused "repos/o/r/actions/artifacts/101/zip")"

answers proof-not-zip "repos/o/r/actions/artifacts/101/zip" '<html>502 Bad Gateway</html>'

# Each malformed proof names an endpoint that would answer as the honest merge
# does, so only refusing the name itself rejects it.
proof proof-not-a-sha 101 "../${merge}"$'\n'
commit proof-not-a-sha "../${merge}" "${tree}" "${base}" "${head}"

proof proof-two-shas 101 "${merge}"$'\n'"${stranger}"$'\n'
commit proof-two-shas "${merge}"$'\n'"${stranger}" "${tree}" "${base}" "${head}"

rm "$(answer_file recorded-refused "repos/o/r/git/commits/${merge}")"

answers recorded-unknown-shape "repos/o/r/git/commits/${merge}" '{"message":"Bad credentials"}'

answers forged-then-honest "${listing_endpoint}" "{\"artifacts\":[$(artifact 101 false),$(artifact 102 false)]}"
answers forged-then-honest "repos/o/r/actions/runs/101" "$(behind 101)"
proof forged-then-honest 101 "${merge}"$'\n'
commit forged-then-honest "${merge}" "${other_tree}" "${base}" "${head}"
answers forged-then-honest "repos/o/r/actions/runs/102" "$(run 102 "${check_yml}" '"success"')"

expect 0 "a tree a passing check.yml push recorded"  passed
expect 0 "a failed run's proof beside a passing one" second-candidate
expect 0 "a pull request in step with its base"      synced
expect 0 "a pull request's merge behind its base"    merged
expect 0 "a forged proof beside an honest one"       forged-then-honest
expect 1 "a tree no run recorded"                    unrecorded
expect 1 "a proof past its retention"                expired
expect 1 "a proof from a run that failed"            failed
expect 1 "a proof from a run not yet finished"       unfinished
expect 1 "a proof from another workflow"             elsewhere
expect 1 "a listing the API refused"                 listing-refused
expect 1 "a run the API refused"                     run-refused
expect 1 "a listing in a shape this does not know"   unknown-shape
expect 1 "a listing that is not JSON"                not-json
expect 1 "a push whose head holds another tree"      head-elsewhere
expect 1 "a push with no head commit"                no-head-commit
expect 1 "a run another trigger started"             dispatched
expect 1 "a run with no event"                       no-event
expect 1 "a proof whose merge holds another tree"    forged
expect 1 "a proof naming the head as the merge"      forged-as-head
expect 1 "a merge whose second parent is not head"   forged-other-head
expect 1 "a merge with a third parent"               octopus
expect 1 "a pull request run with no head sha"       no-head-sha
expect 1 "a push vouched for by a merge"             push-with-merge
expect 1 "a proof with no artifact id"               no-artifact-id
expect 1 "a proof the API refused to download"       proof-refused
expect 1 "a proof download that is not a zip"        proof-not-zip
expect 1 "a proof that does not hold a sha"          proof-not-a-sha
expect 1 "a proof holding two shas"                  proof-two-shas
expect 1 "a recorded commit the API refused"         recorded-refused
expect 1 "a recorded commit in an unknown shape"     recorded-unknown-shape
expect 2 "a tree that is not a sha"                  passed "HEAD"
expect 2 "no tree at all"                            passed ""

# The summary line is how main's history says which run vouched for a skip.
expect 0 "the summary names the run that passed"     passed
if ! grep -qF "https://github.com/o/r/actions/runs/101" "${work}/output"; then
    echo "::error::the summary names the run that passed: it did not"
    sed 's/^/          /' "${work}/output"
    failures=$((failures + 1))
fi

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the proof lookup's own behaviour failed"
    exit 1
fi

echo "tree-already-proven.sh holds on all ${cases} cases"
