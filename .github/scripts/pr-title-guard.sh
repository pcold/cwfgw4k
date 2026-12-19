#!/usr/bin/env bash
set -uo pipefail

branch="${1:-}"
title="${2-}"

if [ -z "${branch}" ] || [ "$#" -ne 2 ]; then
    echo "usage: $(basename "$0") <branch> <title>" >&2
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

# Compared as strings: past bash's integer range `-ne` errors, and the test passes.
without_leading_zeros() {
    local digits="${1#"${1%%[!0]*}"}"
    echo "${digits:-0}"
}

shopt -s nocasematch
if ! [[ "${branch}" =~ /cwf-([0-9]+)- ]]; then
    echo "::error::Branch '$(one_line "${branch}")' carries no ticket number, so the title cannot be checked against it"
    exit 1
fi
ticket="$(without_leading_zeros "${BASH_REMATCH[1]}")"
shopt -u nocasematch

if ! [[ "${title}" =~ ^CWF-([0-9]+):\  ]] || [ "$(without_leading_zeros "${BASH_REMATCH[1]}")" != "${ticket}" ]; then
    echo "::error::Title '$(one_line "${title}")' must start with 'CWF-${ticket}: ', the ticket of branch '$(one_line "${branch}")'"
    exit 1
fi

echo "Title names the branch's ticket: CWF-${ticket}"
