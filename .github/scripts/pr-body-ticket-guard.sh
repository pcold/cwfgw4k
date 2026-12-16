#!/usr/bin/env bash
set -uo pipefail

branch="${1:-}"
body_file="${2:-}"

if [ -z "${branch}" ] || [ -z "${body_file}" ]; then
    echo "usage: $(basename "$0") <branch> <body-file>" >&2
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

if [ ! -f "${body_file}" ]; then
    echo "::error::${body_file} does not exist, so nothing was asserted"
    exit 1
fi

# Compared as strings: past bash's integer range `-ne` errors, and the test passes.
without_leading_zeros() {
    local digits="${1#"${1%%[!0]*}"}"
    echo "${digits:-0}"
}

shopt -s nocasematch
if ! [[ "${branch}" =~ /cwf-([0-9]+)- ]]; then
    echo "::error::Branch '$(one_line "${branch}")' carries no ticket number, so the body cannot be checked against it"
    exit 1
fi
ticket="$(without_leading_zeros "${BASH_REMATCH[1]}")"
shopt -u nocasematch

status=0
while IFS= read -r named; do
    [ -z "${named}" ] && continue
    if [ "$(without_leading_zeros "${named#CWF-}")" != "${ticket}" ]; then
        echo "::error::The body names ${named}, which is not this branch's ticket CWF-${ticket}"
        status=1
    fi
done < <(grep -oP '\bCWF-[0-9]+\b' "${body_file}" | sort -u)

if [ "${status}" -eq 0 ]; then
    echo "The body names no ticket other than CWF-${ticket}"
fi

exit "${status}"
