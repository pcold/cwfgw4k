#!/usr/bin/env bash
set -uo pipefail

base="${1:-}"
head="${2:-}"

if [ -z "${base}" ] || [ -z "${head}" ]; then
    echo "usage: $(basename "$0") <base> <head>" >&2
    exit 2
fi

if ! commits="$(git log --format='%h %s' "${base}..${head}")"; then
    echo "::error::git could not list ${base}..${head}, so nothing was asserted"
    exit 1
fi

placeholder='^(CWF-[0-9]+: )?((TEMP|WIP)([^[:alnum:]_]|$)|fixup!|squash!)|to be folded'

status=0
while IFS= read -r commit; do
    [ -z "${commit}" ] && continue
    if [[ "${commit#* }" =~ ${placeholder} ]]; then
        echo "::error::${commit%% *} has a placeholder subject: ${commit#* }"
        status=1
    fi
done <<< "${commits}"

if [ "${status}" -eq 0 ]; then
    echo "No placeholder subject in ${base}..${head}"
fi

exit "${status}"
