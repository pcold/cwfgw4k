#!/usr/bin/env bash
#
# Flyway checksums every applied migration, so an edit to a landed one, a comment
# included, fails boot on every database that already ran it. No spec sees that:
# PostgresHarness migrates an empty database.
#
# Flyway scans the folder recursively, so both checks do too.
#
# Edits are judged against the merge base, and duplicates against the base tip:
# the race is main landing a version after this branch forked and wrote its own.

set -uo pipefail

base_ref="${1:-}"

if [ -z "${base_ref}" ]; then
    echo "usage: $(basename "$0") <base-ref>" >&2
    exit 2
fi

migrations="src/main/resources/db/migration"

if ! merge_base="$(git merge-base "${base_ref}" HEAD)"; then
    echo "::error::no merge base between ${base_ref} and HEAD, so nothing was asserted"
    exit 1
fi

status=0

# --no-renames turns a rename into a delete of the landed file. Lowercase `a`
# excludes additions, leaving every kind of change to a file the base holds.
# Content-identical M is a mode change. Flyway ignores the bit, so the fix is
# restoring it. A delete is the same repair: put the landed file back. A
# content edit is a new migration.
while IFS=$'\t' read -r change path; do
    if [ "${change}" = "M" ] && [ -f "${path}" ] && cmp -s <(git show "${merge_base}:${path}") "${path}"; then
        echo "::error::${path} landed before this branch and its mode changed; restore the original mode"
    elif [ "${change}" = "D" ]; then
        echo "::error::${path} landed before this branch and was deleted; restore it instead of removing it"
    else
        echo "::error::${path} landed before this branch and is changed (${change}); write a new migration instead"
    fi
    status=1
done < <(git diff --name-status --no-renames --diff-filter=a "${merge_base}" -- ":(glob)${migrations}/**/V*.sql")

on_disk() {
    [ -d "${migrations}" ] && find "${migrations}" -type f -name 'V*.sql' | sed "s|^${migrations}/||"
}

all_names="$( { git ls-tree -r --name-only "${base_ref}:${migrations}" 2>/dev/null | grep -E '(^|/)V[^/]*\.sql$'; on_disk; } | sort -u)"

unreadable="$(grep -vE '(^|/)V[0-9]+__[^/]+\.sql$' <<< "${all_names}" | grep -v '^$')"
if [ -n "${unreadable}" ]; then
    while IFS= read -r name; do
        echo "::error::${name} has no integer version before '__'; rename it to V<digits>__<description>.sql"
    done <<< "${unreadable}"
    status=1
fi

duplicates="$(grep -E '(^|/)V[0-9]+__[^/]+$' <<< "${all_names}" | awk '
    {
        name = $0
        sub(/.*\//, "", name)
        version = substr(name, 2, index(name, "__") - 2) + 0
        names[version] = names[version] " " $0
        count[version]++
    }
    END { for (version in count) if (count[version] > 1) print version ":" names[version] }')"
if [ -n "${duplicates}" ]; then
    while IFS=: read -r version names; do
        echo "::error::version ${version} is taken by more than one migration on ${base_ref} and this branch:${names};" \
            "renumber one of them to a free version"
    done <<< "${duplicates}"
    status=1
fi

if [ "${status}" -eq 0 ]; then
    echo "migrations landed by ${merge_base:0:12} are untouched and $(printf '%s\n' "${all_names}" | grep -c .) versions are unique"
fi

exit "${status}"
