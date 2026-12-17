#!/usr/bin/env bash
#
# Usage: prior-review-threads.sh <pr-number> <out-file>
#
# Every string in the output is untrusted participant text. JSON encoding is
# what keeps a body from breaking out of its own field. Needs GH_TOKEN and
# GH_REPO.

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
          comments(first: 100) { nodes { author { login } createdAt body } }
        }
      }
    }
  }
}'

mkdir -p "$(dirname "${out}")"
gh api graphql --paginate \
    -f query="${query}" \
    -f owner="${GH_REPO%%/*}" \
    -f name="${GH_REPO#*/}" \
    -F number="${pr}" |
    jq -s '[
        .[].data.repository.pullRequest.reviewThreads.nodes[]
        | {
            path,
            line,
            resolved: .isResolved,
            outdated: .isOutdated,
            comments: [.comments.nodes[] | {author: (.author.login // "ghost"), at: .createdAt, body}]
        }
    ]' >"${out}"
