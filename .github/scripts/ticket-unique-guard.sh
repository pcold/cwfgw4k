#!/usr/bin/env bash
set -uo pipefail

branch="${1:-}"
pr_number="${2:-}"
prs_file="${3:-}"

if [ -z "${branch}" ] || ! [[ "${pr_number}" =~ ^[0-9]+$ ]] || [ -z "${prs_file}" ]; then
    echo "usage: $(basename "$0") <branch> <pr-number> <prs.json>" >&2
    exit 2
fi

case "${branch}" in
    dependabot/*)
        echo "Skipping a dependabot/ branch."
        exit 0
        ;;
esac

one_line() {
    printf '%s' "$1" | tr -d '\n\r'
}

if [ ! -f "${prs_file}" ]; then
    echo "::error::${prs_file} does not exist, so nothing was asserted"
    exit 1
fi

shopt -s nocasematch
if ! [[ "${branch}" =~ /cwf-([0-9]+)- ]]; then
    echo "::error::Branch '$(one_line "${branch}")' carries no ticket number, so there is nothing to keep unique"
    exit 1
fi
ticket=$((10#${BASH_REMATCH[1]}))
shopt -u nocasematch

if ! conflicts="$(jq -r --argjson own "${pr_number}" --argjson ticket "${ticket}" '
    .[]
    | select(.number != $own and (.state == "OPEN" or .state == "MERGED"))
    | select((.headRefName | capture("/cwf-(?<n>[0-9]+)-"; "i").n | tonumber) == $ticket)
    | "#\(.number) (\(.state), \(.headRefName))"' "${prs_file}")"; then
    echo "::error::${prs_file} is not a PR list jq can read, so nothing was asserted"
    exit 1
fi

if [ -n "${conflicts}" ]; then
    while IFS= read -r conflict; do
        echo "::error::CWF-${ticket} already has PR ${conflict}; split the work into a sub-issue instead"
    done <<< "${conflicts}"
    exit 1
fi

echo "No other open or merged PR carries CWF-${ticket}"
