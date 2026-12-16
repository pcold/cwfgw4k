#!/usr/bin/env bash
#
# The allowlist only shrinks. An entry that matches nothing fails like a new
# literal does, or it would sit there pre-approving the next one.
#
# Entries carry no line numbers, which churn on every unrelated edit. A literal
# that appears twice in one file needs its entry twice: `comm` pairs duplicates
# one to one.

set -uo pipefail

base_ref="${1:-}"

if [ -z "${base_ref}" ]; then
    echo "usage: $(basename "$0") <base-ref>" >&2
    exit 2
fi

export LC_ALL=C

allowlist=".github/scripts/version-literal-allowlist.txt"
literal='version\.set\("[^"]*"\)|"[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+:[0-9$][^"]*"|[A-Za-z_]+\("[^"]*"\)[[:space:]]+version[[:space:]]+"[^"]*"|[A-Za-z_]+\("[^"]*"\)\.version\("[^"]*"\)'

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

entries() {
    grep -vE '^[[:space:]]*(#|$)' | sort
}

git ls-files -- '*.gradle.kts' ':!:.github/scripts/fixtures/' | while IFS= read -r path; do
    [ -f "${path}" ] && grep -oE "${literal}" "${path}" | sed "s|^|${path}:|"
done | sort > "${work}/found"

touch "${work}/allowed"
[ -f "${allowlist}" ] && entries < "${allowlist}" > "${work}/allowed"

status=0

while IFS= read -r entry; do
    echo "::error::${entry} is a version literal in a build script; move the version into gradle/libs.versions.toml"
    status=1
done < <(comm -23 "${work}/found" "${work}/allowed")

while IFS= read -r entry; do
    echo "::error::${allowlist} lists '${entry}', which no build script holds any more; delete the entry"
    status=1
done < <(comm -13 "${work}/found" "${work}/allowed")

if git cat-file -e "${base_ref}:${allowlist}" 2>/dev/null; then
    while IFS= read -r entry; do
        echo "::error::${allowlist} gained '${entry}' over ${base_ref}; delete the new entry, the list may only shrink"
        status=1
    done < <(comm -13 <(git show "${base_ref}:${allowlist}" | entries) "${work}/allowed")
fi

if [ "${status}" -eq 0 ]; then
    echo "every version literal in a build script is on ${allowlist}, which did not grow"
fi

exit "${status}"
