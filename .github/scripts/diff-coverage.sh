#!/usr/bin/env bash

set -uo pipefail

# Lines no report lists count for nothing, so 100 fails only a line a report saw never run.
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

# git's default core.quotePath, and a user's diff.noprefix, diff.external, diff.renames, color.diff
# or diff.interHunkContext, would change the lines parsed here; --text because a .gitattributes the
# pull request adds could mark its own files -diff.
git -c core.quotePath=false -C "${top}" diff -U0 --inter-hunk-context=0 --text --no-color \
    --no-ext-diff --no-prefix --find-renames "${merge_base}" -- |
    awk -v top="${top}" -v quoted="${work}/quoted" '
        function declared_package(file,    text, name) {
            name = ""
            while ((getline text < file) > 0) {
                if (text !~ /^[ \t]*package[ \t]/) continue
                sub(/^[ \t]*package[ \t]+/, "", text)
                sub(/\/[\/*].*/, "", text)
                gsub(/[ \t\r;`]/, "", text)
                gsub(/\./, "/", text)
                name = text "/"
                break
            }
            close(file)
            return name
        }
        /^diff --git / { header = 1; next }
        header && /^\+\+\+ "/ { print substr($0, 5) > quoted; next }
        header && /^\+\+\+ / {
            path = substr($0, 5)
            sub(/\t$/, "", path)
            key = path
            # Kover lists a file under the package it declares, which its path need not match.
            if (match("/" path, /\/src\//) && substr(path, RSTART + 4) ~ /^main\/(kotlin|java)\/.+\.kt$/) {
                file_name = path
                sub(/^.*\//, "", file_name)
                key = "kt:" substr(path, 1, RSTART - 2) "//" declared_package(top "/" path) file_name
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

if [ -s "${work}/quoted" ]; then
    echo "::error::git quoted the path $(head -n 1 "${work}/quoted"), which cannot be measured; rename it"
    exit 1
fi

: > "${work}/measured"
: > "${work}/modules"
for report in "${kover_reports[@]}"; do
    absolute="$(cd "$(dirname "${report}")" && pwd -P)/$(basename "${report}")"
    relative="${absolute#"${top}/"}"
    if [[ "${relative}" == /* || "/${relative}" != */build/reports/kover/report.xml ]]; then
        echo "::error::${report} is not <module>/build/reports/kover/report.xml in ${top}, so its module is unknown"
        exit 1
    fi
    module="${relative%build/reports/kover/report.xml}"
    module="${module%/}"
    printf '%s\n' "${module}" >> "${work}/modules"
    tr '<' '\n' < "${report}" | awk -v module="${module}" '
        function attribute(name,    value) {
            if (!match($0, name "=\"[^\"]*\"")) return ""
            value = substr($0, RSTART + length(name) + 2, RLENGTH - length(name) - 3)
            gsub(/&lt;/, "<", value)
            gsub(/&gt;/, ">", value)
            gsub(/&apos;/, "\047", value)
            gsub(/&amp;/, "\\&", value)
            return value
        }
        /^package / { package_dir = attribute("name") }
        /^sourcefile / { source = "kt:" module "//" (package_dir == "" ? "" : package_dir "/") attribute("name") }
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

if [ "$(tr -d '\r' < "${lcov_file}" | awk 'NF { last = $0 } END { print last }')" != "end_of_record" ]; then
    echo "::error::${lcov_file} is cut short, so no changed line could be measured"
    exit 1
fi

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
    FILENAME == ARGV[1] { reported[$0]; next }
    FILENAME == ARGV[2] { line_key = $1 SUBSEP $2; hit[line_key] = hit[line_key] || $3 > 0; next }
    /^kt:/ {
        module = substr($1, 4, index($1, "//") - 4)
        if (!(module in reported)) {
            if (!($2 in unreported)) printf "unreported\t%s\t%s\n", $2, module
            unreported[$2]
            next
        }
    }
    (($1 SUBSEP $3) in hit) {
        coverable++
        if (hit[$1 SUBSEP $3]) covered++
        else printf "uncovered\t%s\t%s\n", $2, $3
    }
    END { printf "total\t%d\t%d\n", covered, coverable }
' "${work}/modules" "${work}/measured" "${work}/changed" > "${work}/verdict" ||
    unmeasured "joining the diff to the reports"

if grep -q '^unreported' "${work}/verdict"; then
    while IFS=$'\t' read -r _ path module; do
        echo "::error file=${path}::no ${module:+${module}/}build/reports/kover/report.xml was passed, so it was not measured"
    done < <(grep '^unreported' "${work}/verdict")
    exit 1
fi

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
