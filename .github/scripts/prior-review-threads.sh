#!/usr/bin/env bash
#
# Usage: prior-review-threads.sh <pr-number> <out-file>
#
# Every string in the output is untrusted participant text. JSON encoding is
# what keeps a body from breaking out of its own field. Needs GH_TOKEN and
# GH_REPO. ALLOWED_BOTS is comma-separated bot logins, matched exactly; unlike
# the action's input, it takes no wildcard.

set -euo pipefail

pr="${1:?pull request number}"
out="${2:?output file}"
[[ "${pr}" =~ ^[0-9]+$ ]] || { echo "::error::not a pull request number: ${pr}" >&2; exit 2; }

# shellcheck disable=SC2016 # GraphQL variables, not shell ones
query='query($owner: String!, $name: String!, $number: Int!, $endCursor: String) {
  repository(owner: $owner, name: $name) {
    pullRequest(number: $number) {
      reviewThreads(first: 50, after: $endCursor) {
        pageInfo { hasNextPage endCursor }
        nodes {
          path
          line
          isResolved
          isOutdated
          comments(first: 100) { pageInfo { hasNextPage } nodes { author { __typename login } authorAssociation isMinimized createdAt body originalCommit { oid } } }
        }
      }
    }
  }
}'

mkdir -p "$(dirname "${out}")"
response=$(gh api graphql --paginate \
    -f query="${query}" \
    -f owner="${GH_REPO%%/*}" \
    -f name="${GH_REPO#*/}" \
    -F number="${pr}")
# Comments are not paged, and a dropped reply may be the one that declines.
if jq -se 'any(.[].data.repository.pullRequest.reviewThreads.nodes[]; .comments.pageInfo.hasNextPage)' <<<"${response}" >/dev/null; then
    echo "::error::a review thread has more than 100 comments; the later ones would be dropped" >&2
    exit 1
fi
# Anyone can reply in a thread on a public repository, so only a maintainer or
# an allowed bot can decline a finding. The PR's author gets no clause of its
# own: a fork is never reviewed, so a reviewed PR's human author is a maintainer.
jq -s --arg bots "${ALLOWED_BOTS:-}" '
    ($bots | split(",") | map(gsub("^\\s+|\\s+$"; "") | rtrimstr("[bot]"))) as $allowed_bots
    | [
        .[].data.repository.pullRequest.reviewThreads.nodes[]
        | {
            path,
            line,
            resolved: .isResolved,
            outdated: .isOutdated,
            raised_on: .comments.nodes[0].originalCommit.oid,
            comments: [
                .comments.nodes[]
                | select(.isMinimized | not)
                | {
                    author: (.author.login // "ghost"),
                    at: .createdAt,
                    body,
                    can_decline: ((.authorAssociation | IN("OWNER", "MEMBER", "COLLABORATOR"))
                        or (.author.__typename == "Bot" and (.author.login | IN($allowed_bots[]))))
                }
            ]
        }
    ]' <<<"${response}" >"${out}"
