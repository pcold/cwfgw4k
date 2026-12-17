#!/usr/bin/env bash
#
# Keeps one gate digest comment per pull request: a red run posts it, every later
# run rewrites it in place, and a green run with nothing to resolve stays silent.
#
# Only github-actions[bot]'s comments that open with the marker count, so a
# person pasting or quoting the marker cannot hijack the comment this rewrites.
#
# Any API trouble is a warning and exit 0: a fork's read-only token refuses the
# write, and the digest must never change the gate's own verdict.

set -uo pipefail

digest="${1:-}"

if [ ! -f "${digest}" ] || [ -z "${GITHUB_REPOSITORY:-}" ] || [ -z "${GH_TOKEN:-}" ] \
    || ! [[ "${GATE_RESULT:-}" =~ ^(success|failure)$ ]]; then
    echo "usage: GITHUB_REPOSITORY=o/r GH_TOKEN=... GATE_RESULT=success|failure [PR_NUMBER=n]" \
        "$(basename "$0") <digest.md>" >&2
    exit 2
fi

if [ -z "${PR_NUMBER:-}" ]; then
    echo "No pull request to comment on; the digest stays in the step summary."
    exit 0
fi

not_posted() {
    echo "::warning title=Gate digest not posted::$*"
    exit 0
}

[[ "${PR_NUMBER}" =~ ^[1-9][0-9]*$ ]] || not_posted "PR_NUMBER '${PR_NUMBER}' is not a pull request number"

script_dir="$(cd "$(dirname "$0")" && pwd)"
marker="$(tr -d '\n' < "${script_dir}/gate-digest-marker")"
repo_url="${GITHUB_API_URL:-https://api.github.com}/repos/${GITHUB_REPOSITORY}"
scratch="$(mktemp -d)"
trap 'rm -rf "${scratch}"' EXIT
response="${scratch}/response.json"

# api <method> <url> [digest-to-send]; the answer lands in ${response}. Not a
# command substitution, so not_posted exits this script and not a subshell.
api() {
    local request=(-X "$1" -H "Authorization: Bearer ${GH_TOKEN}" -H "Accept: application/vnd.github+json"
        -o "${response}" "$2")
    if [ -n "${3:-}" ]; then
        jq -n --rawfile body "$3" '{body: $body}' > "${scratch}/payload.json"
        request+=(--data-binary "@${scratch}/payload.json")
    fi
    curl --silent --show-error --fail "${request[@]}" 2> "${scratch}/error" \
        || not_posted "$1 $2 failed: $(tail -n1 "${scratch}/error")"
}

comment_id=""
for ((page = 1; ; page++)); do
    api GET "${repo_url}/issues/${PR_NUMBER}/comments?per_page=100&page=${page}"
    jq -e 'type == "array"' "${response}" > /dev/null 2>&1 \
        || not_posted "page ${page} of the comments was not a list of comments"
    comment_id="$(jq -r --arg marker "${marker}" 'first(.[] | objects
        | select(.user.login? == "github-actions[bot]" and (.body? | strings | startswith($marker)))
        | .id | numbers)' "${response}")"
    if [ -n "${comment_id}" ] || [ "$(jq length "${response}")" -lt 100 ]; then
        break
    fi
done

if [ -n "${comment_id}" ]; then
    api PATCH "${repo_url}/issues/comments/${comment_id}" "${digest}"
    echo "Updated the gate digest in comment ${comment_id}."
elif [ "${GATE_RESULT}" = failure ]; then
    api POST "${repo_url}/issues/${PR_NUMBER}/comments" "${digest}"
    echo "Posted the gate digest on pull request ${PR_NUMBER}."
else
    echo "The gate passed and no digest was posted earlier, so there is nothing to resolve."
fi
