#!/usr/bin/env bash
#
# Judged against the merge base, not the base tip, so main raising a floor after
# this branch forked does not fail a branch that never touched it.
#
# A block this cannot find on disk fails rather than passes: a rename or a reshape
# of the config would otherwise retire the floors without lowering one.

set -uo pipefail

base_ref="${1:-}"

if [ -z "${base_ref}" ]; then
    echo "usage: $(basename "$0") <base-ref>" >&2
    exit 2
fi

config="ui/vite.config.ts"

if ! merge_base="$(git merge-base "${base_ref}" HEAD)"; then
    echo "::error::no merge base between ${base_ref} and HEAD, so nothing was asserted"
    exit 1
fi

thresholds() {
    awk '
        {
            out = ""; quote = ""
            for (i = 1; i <= length($0); i++) {
                c = substr($0, i, 1); d = substr($0, i, 2)
                if (in_block) {
                    if (d == "*" "/") { in_block = 0; i++ }
                } else if (quote != "") {
                    out = out c
                    if (c == "\\") { out = out substr($0, i + 1, 1); i++ }
                    else if (c == quote) quote = ""
                } else if (c == "\047" || c == "\042" || c == "\140") {
                    quote = c; out = out c
                } else if (d == "/" "/") {
                    break
                } else if (d == "/" "*") {
                    in_block = 1; out = out " "; i++
                } else {
                    out = out c
                }
            }
            print out
        }' |
    awk '
        /(^|[^A-Za-z0-9_])thresholds[[:space:]]*:[[:space:]]*\{/ { inside = 1; $0 = substr($0, index($0, "{") + 1) }
        inside {
            closed = index($0, "}")
            text = text " " (closed ? substr($0, 1, closed - 1) : $0)
            if (closed) { found = 1; exit }
        }
        END {
            if (!found) exit 1
            count = split(text, pairs, ",")
            for (i = 1; i <= count; i++) {
                if (match(pairs[i], /[A-Za-z]+[[:space:]]*:[[:space:]]*[0-9]+(\.[0-9]+)?/)) {
                    pair = substr(pairs[i], RSTART, RLENGTH)
                    sub(/[[:space:]]*:[[:space:]]*/, " ", pair)
                    print pair
                }
            }
        }'
}

if ! base_floors="$(git show "${merge_base}:${config}" 2>/dev/null | thresholds)"; then
    echo "${config} has no thresholds block at ${merge_base:0:12}, so there is no floor to hold"
    exit 0
fi

if ! disk_floors="$([ -f "${config}" ] && thresholds < "${config}")"; then
    echo "::error::${config} has no thresholds block; restore the thresholds block"
    exit 1
fi

awk -v config="${config}" '
    FNR == NR { base[$1] = $2; next }
    { disk[$1] = $2 }
    END {
        status = 0
        for (key in base) {
            if (!(key in disk)) {
                print "::error::" config " dropped the " key " coverage threshold (was " base[key] "); put it back"
                status = 1
            } else if (disk[key] + 0 < base[key] + 0) {
                print "::error::" config " lowered the " key " coverage threshold from " base[key] " to " disk[key] "; add tests instead"
                status = 1
            }
        }
        if (status == 0) print config " coverage thresholds held or rose"
        exit status
    }' <(printf '%s\n' "${base_floors}") <(printf '%s\n' "${disk_floors}")
