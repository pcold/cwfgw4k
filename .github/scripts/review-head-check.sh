#!/usr/bin/env bash
#
# Usage: review-head-check.sh <pr-number> <head-sha>
#
# Fails when the pull request touches a high-risk path and no CI review has
# succeeded on its head commit. Needs GH_TOKEN and GH_REPO.

set -euo pipefail

# The path-matchable half of Tier 2 in .claude/review-contract.md, "Scale the
# gate to the change". Change one list, change the other.
high_risk_paths='^src/main/resources/db/migration/
^src/main/kotlin/com/cwfgw/scoring/
^src/main/kotlin/com/cwfgw/reports/ReportHelpers\.kt$
^src/main/kotlin/com/cwfgw/db/Transactor\.kt$
^src/main/kotlin/com/cwfgw/users/(Auth|Session|Admin|Login)[A-Za-z]*\.kt$
^src/main/kotlin/com/cwfgw/golfers/(GolferMatching|GolferNameIndex|PgaPlayerIdClaim)\.kt$
^src/main/kotlin/com/cwfgw/espn/EspnService\.kt$
^src/main/kotlin/com/cwfgw/admin/RosterNameIndex\.kt$'

# The review job's id in claude-review.yml, then the name the shared workflow gives
# its job. The check is green only when its review finished.
review_check_name='review / Claude review'

pr="${1:?pull request number}"
head_sha="${2:?head commit sha}"
[[ "${pr}" =~ ^[0-9]+$ ]] || { echo "::error::not a pull request number: ${pr}" >&2; exit 2; }
[[ "${head_sha}" =~ ^[0-9a-f]{40}$ ]] || { echo "::error::not a commit sha: ${head_sha}" >&2; exit 2; }

changed_files=$(gh api --paginate "repos/${GH_REPO}/pulls/${pr}/files?per_page=100" | jq -r '.[] | .filename, (.previous_filename // empty)')
high_risk_files=$(grep -E -f <(printf '%s\n' "${high_risk_paths}") <<<"${changed_files}" || true)

if [ -z "${high_risk_files}" ]; then
    echo "Not a high-risk pull request; a review of an older commit is enough."
    exit 0
fi

check_name=$(jq -rn --arg name "${review_check_name}" '$name | @uri')
# filter=all: a later skipped run on the same commit must not hide a success.
green_reviews=$(
    gh api --paginate "repos/${GH_REPO}/commits/${head_sha}/check-runs?check_name=${check_name}&filter=all&per_page=100" |
        jq -rs '.[].check_runs[] | select(.conclusion == "success") | .id'
)

if [ -n "${green_reviews}" ]; then
    echo "High-risk pull request; head ${head_sha} has a review."
    exit 0
fi

echo "High-risk paths changed:"
echo "${high_risk_files}"
echo "::error::High-risk pull request, and head ${head_sha} has no review. Add the re-review label to review it; a pull request from a fork is never reviewed, so its check stays red."
exit 1
