#!/usr/bin/env bash
#
# Kover keys lines by package and file name, not path; detekt's InvalidPackageDeclaration
# keeps that equal to the path under src/main/kotlin/.

set -uo pipefail

# Lines no report lists (blanks, declarations, excluded files) count for nothing, so at 100
# only a changed line a report saw never run fails the gate.
DEFAULT_FLOOR_PERCENT=100

base_ref="${1:-}"
lcov_file="${2:-}"

if [ -z "${base_ref}" ] || [ -z "${lcov_file}" ] || [ -z "${3:-}" ]; then
    echo "usage: $(basename "$0") <base-ref> <lcov-file> <kover-xml> [<kover-xml>...]" >&2
    exit 2
fi
shift 2
kover_reports=("$@")

floor="${DIFF_COVERAGE_FLOOR:-${DEFAULT_FLOOR_PERCENT}}"
if ! [[ "${floor}" =~ ^(100|[1-9]?[0-9])$ ]]; then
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

# Pinned flags, because a user's diff.noprefix, diff.external, diff.interHunkContext or
# core.quotePath would change the lines parsed here, and --text because a .gitattributes
# the pull request adds could mark its own files -diff.
git -c core.quotePath=false -C "${top}" diff -U0 --inter-hunk-context=0 --text --no-color \
    --no-ext-diff --no-prefix --find-renames "${merge_base}" -- |
    awk '
        /^diff --git / { header = 1; next }
        header && /^\+\+\+ / {
            path = substr($0, 5)
            sub(/\t$/, "", path)
            key = path
            if (("/" path) ~ /\/src\/main\/kotlin\/.+\.kt$/) {
                sub(/^.*src\/main\/kotlin\//, "", key)
                key = "kt:" key
            }
            next
        }
        /^@@ / {
            header = 0
            # Hunk header @@ -a[,b] +c[,d] @@; an omitted d means 1.
            split($3, added, ",")
            start = substr(added[1], 2) + 0
            count = (2 in added) ? added[2] + 0 : 1
            for (i = 0; i < count; i++) printf "%s\t%s\t%d\n", key, path, start + i
        }
    ' > "${work}/changed" || unmeasured "reading the diff from ${merge_base}"

: > "${work}/measured"
for report in "${kover_reports[@]}"; do
    tr '<' '\n' < "${report}" | awk '
        function attribute(name) {
            if (match($0, name "=\"[^\"]*\"")) return substr($0, RSTART + length(name) + 2, RLENGTH - length(name) - 3)
            return ""
        }
        /^package / { package_dir = attribute("name") }
        /^sourcefile / { source = "kt:" (package_dir == "" ? "" : package_dir "/") attribute("name") }
        /^\/sourcefile>/ { source = "" }
        /^line / && source != "" { printf "%s\t%s\t%s\n", source, attribute("nr"), attribute("ci") }
    ' > "${work}/kover" || unmeasured "parsing ${report}"
    if [[ "$(tail -c 256 "${report}" | tr -d '[:space:]')" != *"</report>" ]] || [ ! -s "${work}/kover" ]; then
        echo "::error::${report} is cut short or lists no source line, so no changed line could be measured"
        exit 1
    fi
    cat "${work}/kover" >> "${work}/measured"
done

tr -d '\r' < "${lcov_file}" | awk '
    /^SF:/ {
        source = substr($0, 4)
        if (source ~ /^\//) {
            at = index(source, "/ui/src/")
            source = at ? substr(source, at + 1) : ""
        } else {
            sub(/^\.\//, "", source)
            source = "ui/" source
        }
    }
    /^DA:/ && source != "" {
        split(substr($0, 4), record, ",")
        printf "%s\t%s\t%s\n", source, record[1], record[2]
    }
    /^end_of_record/ { source = "" }
' > "${work}/lcov" || unmeasured "parsing ${lcov_file}"

measures_a_file_in_tree() {
    local source
    while read -r source; do
        [ -f "${top}/${source}" ] && return 0
    done < <(cut -f1 "${work}/lcov" | sort -u)
    return 1
}

if ! measures_a_file_in_tree; then
    echo "::error::${lcov_file} measures no file in this tree, so no changed line could be measured"
    exit 1
fi
cat "${work}/lcov" >> "${work}/measured"

awk -F '\t' '
    FILENAME == ARGV[1] { line_key = $1 SUBSEP $2; hit[line_key] = hit[line_key] || $3 > 0; next }
    (($1 SUBSEP $3) in hit) {
        coverable++
        if (hit[$1 SUBSEP $3]) covered++
        else printf "uncovered\t%s\t%s\n", $2, $3
    }
    END { printf "total\t%d\t%d\n", covered, coverable }
' "${work}/measured" "${work}/changed" > "${work}/verdict" || unmeasured "joining the diff to the reports"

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

percent="$(awk -v c="${covered}" -v t="${coverable}" 'BEGIN { printf "%.1f", int(1000 * c / t) / 10 }')"
summary="diff coverage: ${covered}/${coverable} changed lines covered (${percent}%), floor ${floor}%"
if [ "${status}" -eq 0 ]; then
    echo "${summary}"
else
    echo "::error::${summary}"
fi

while IFS=$'\t' read -r _ path line; do
    echo "::${level} file=${path},line=${line}::not covered by any test"
done < <(grep '^uncovered' "${work}/verdict")

exit "${status}"
