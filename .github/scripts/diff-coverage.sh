#!/usr/bin/env bash
#
# A changed line the reports never mention (a blank, a declaration, a test, a file vitest
# or Kover excludes) counts for nothing either way, so a missing or empty report would
# pass every diff, and fails here instead.
#
# Kover keys a line by package and file name, never by path, so a Kotlin file is
# matched on what follows `src/main/kotlin/` in any module. That holds only while
# each file sits in its package's directory, as every one does today.
#
# Generated files are skipped by the rule pr-size-annotation.sh counts them by, with
# linguist-generated read from the base so a pull request cannot exempt its own.

set -uo pipefail

# Under the lowest whole-repo floor, vitest's 80: a diff's denominator is small, so one
# defensive line weighs more.
DEFAULT_FLOOR_PERCENT=75

base_ref="${1:-}"
lcov_file="${2:-}"

if [ -z "${base_ref}" ] || [ -z "${lcov_file}" ] || [ -z "${3:-}" ]; then
    echo "usage: $(basename "$0") <base-ref> <lcov-file> <kover-xml> [<kover-xml>...]" >&2
    exit 2
fi
shift 2
kover_reports=("$@")

floor="${DIFF_COVERAGE_FLOOR:-${DEFAULT_FLOOR_PERCENT}}"
if ! [[ "${floor}" =~ ^[0-9]+$ ]] || [ "${floor}" -gt 100 ]; then
    echo "DIFF_COVERAGE_FLOOR must be a whole percentage from 0 to 100, got '${floor}'" >&2
    exit 2
fi

for report in "${lcov_file}" "${kover_reports[@]}"; do
    if [ ! -s "${report}" ]; then
        echo "::error::${report} is missing or empty, so no changed line could be measured"
        exit 1
    fi
done

if ! merge_base="$(git merge-base "${base_ref}" HEAD 2>&1)"; then
    echo "::error::no merge base between ${base_ref} and HEAD: ${merge_base}"
    exit 1
fi
top="$(git rev-parse --show-toplevel)"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

unmeasured() {
    echo "::error::${1} failed, so the diff was not measured"
    exit 1
}

# Pinned flags, because a user's diff.noprefix or diff.external would change the
# lines parsed here.
git -C "${top}" diff -U0 --no-color --no-ext-diff --no-prefix --find-renames "${merge_base}" -- |
    awk '
        /^diff --git / { header = 1; next }
        # Only in the header: an added line whose text starts "++ " reads the same.
        header && /^\+\+\+ / {
            path = substr($0, 5)
            sub(/\t$/, "", path)
            key = path
            if (path ~ /^([^\/]+\/)?src\/main\/kotlin\/.+\.kt$/) {
                sub(/^.*src\/main\/kotlin\//, "", key)
                key = "kt:" key
            }
            next
        }
        /^@@ / {
            header = 0
            # @@ -a[,b] +c[,d] @@ : a missing d means one line, and d of 0 a pure deletion.
            split($3, added, ",")
            start = substr(added[1], 2) + 0
            count = (2 in added) ? added[2] + 0 : 1
            for (i = 0; i < count; i++) printf "%s\t%s\t%d\n", key, path, start + i
        }
    ' > "${work}/changed" || unmeasured "reading the diff from ${merge_base}"

cut -f2 "${work}/changed" | sort -u |
    git -C "${top}" check-attr --source "${merge_base}" --stdin linguist-generated |
    awk '{
        path = $0
        sub(/: linguist-generated: [^:]*$/, "", path)
        if ($0 ~ /: linguist-generated: (true|set)$/ || path ~ /\.generated\.[^\/]+$/) print path
    }' > "${work}/generated" || unmeasured "reading linguist-generated"

# Kover may write a whole report on one line, so each element is put on its own first.
for report in "${kover_reports[@]}"; do
    tr '<' '\n' < "${report}"
done | awk '
    function attribute(name) {
        if (match($0, name "=\"[^\"]*\"")) return substr($0, RSTART + length(name) + 2, RLENGTH - length(name) - 3)
        return ""
    }
    /^package / { package_dir = attribute("name") }
    /^sourcefile / { source = "kt:" (package_dir == "" ? "" : package_dir "/") attribute("name") }
    /^\/sourcefile>/ { source = "" }
    /^line / && source != "" { printf "%s\t%s\t%s\n", source, attribute("nr"), attribute("ci") }
' > "${work}/measured" || unmeasured "parsing the Kover XML"

# SF is relative to ui/ as vitest writes it, or absolute from some other root.
tr -d '\r' < "${lcov_file}" | awk '
    /^SF:/ {
        source = substr($0, 4)
        if (source ~ /^\//) {
            at = index(source, "/ui/src/")
            source = at ? substr(source, at + 1) : ""
        } else {
            source = "ui/" source
        }
    }
    /^DA:/ && source != "" {
        split(substr($0, 4), record, ",")
        printf "%s\t%s\t%s\n", source, record[1], record[2]
    }
    /^end_of_record/ { source = "" }
' >> "${work}/measured" || unmeasured "parsing ${lcov_file}"

awk -F '\t' '
    FILENAME == ARGV[1] { generated[$0] = 1; next }
    FILENAME == ARGV[2] { line_key = $1 SUBSEP $2; hit[line_key] = hit[line_key] || $3 > 0; next }
    ($2 in generated) { next }
    (($1 SUBSEP $3) in hit) {
        coverable++
        if (hit[$1 SUBSEP $3]) covered++
        else printf "uncovered\t%s\t%s\n", $2, $3
    }
    END { printf "total\t%d\t%d\n", covered, coverable }
' "${work}/generated" "${work}/measured" "${work}/changed" > "${work}/verdict" || unmeasured "joining the diff to the reports"

read -r _ covered coverable < <(grep '^total' "${work}/verdict")

if [ "${coverable}" -eq 0 ]; then
    echo "diff coverage: no coverable changed lines"
    exit 0
fi

status=0
level="warning"
if [ $((covered * 100)) -lt $((floor * coverable)) ]; then
    status=1
    level="error"
fi

while IFS=$'\t' read -r _ path line; do
    echo "::${level} file=${path},line=${line}::not covered by any test"
done < <(grep '^uncovered' "${work}/verdict")

percent="$(awk -v c="${covered}" -v t="${coverable}" 'BEGIN { printf "%.1f", 100 * c / t }')"
summary="diff coverage: ${covered}/${coverable} changed lines covered (${percent}%), floor ${floor}%"
if [ "${status}" -eq 0 ]; then
    echo "${summary}"
else
    echo "::error::${summary}"
fi

exit "${status}"
