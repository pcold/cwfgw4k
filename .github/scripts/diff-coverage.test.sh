#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
guard="${script_dir}/diff-coverage.sh"
fixtures="${script_dir}/fixtures"
kover="${fixtures}/diff-coverage-kover.xml"
kover_detekt_rules="${fixtures}/diff-coverage-kover-detekt-rules.xml"
lcov="${fixtures}/diff-coverage-lcov.info"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

expect() {
    local wanted="$1" name="$2" shown="$3"
    shift 3
    local actual
    cases=$((cases + 1))
    (cd "${repo}" && "${guard}" "$@") > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ] && grep -qF -- "${shown}" "${work}/output"; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted} showing '${shown}', got exit ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

repo="${work}/repo"
scoring="src/main/kotlin/com/cwfgw/scoring"
scoreboard="ui/src/features/scoreboard"

numbered() {
    mkdir -p "$(dirname "${repo}/$1")"
    seq -f 'line %g' 1 "$2" > "${repo}/$1"
}

on_branch() {
    git -C "${repo}" checkout -q -B "$1" main
}

land() {
    git -C "${repo}" add -A
    git -C "${repo}" commit -q --no-verify -m "$1"
}

with_lcov_record() {
    cp "${lcov}" "${work}/lcov-plus.info"
    printf 'SF:%s\nDA:1,1\nDA:2,0\nLF:2\nLH:1\nend_of_record\n' "$1" >> "${work}/lcov-plus.info"
}

git init -q -b main "${repo}"
git -C "${repo}" config user.name test
git -C "${repo}" config user.email test@example.com
git -C "${repo}" config commit.gpgsign false
numbered "${scoring}/Standings.kt" 14
numbered "${scoreboard}/leaderboard.ts" 8
numbered "${scoreboard}/cutLine.ts" 5
land base

sed 's|^SF:src/|SF:/home/runner/work/cwfgw4k/cwfgw4k/ui/src/|' "${lcov}" > "${work}/lcov-absolute.info"
sed 's|^SF:src/|SF:./src/|' "${lcov}" > "${work}/lcov-dot.info"
sed 's|^SF:src/|SF:ui/src/|' "${lcov}" > "${work}/lcov-ui.info"
sed 's/$/\r/' "${lcov}" > "${work}/lcov-crlf.info"
tr -d '\n' < "${kover}" > "${work}/kover-one-line.xml"
head -c 2700 "${kover}" > "${work}/kover-cut-short.xml"
printf '<?xml version="1.0"?>\n<report name="empty">\n</report>\n' > "${work}/kover-no-lines.xml"
: > "${work}/empty.info"

on_branch untouched
expect 0 "no changed lines"                    "no coverable changed lines" main "${lcov}" "${kover}"

on_branch all-covered
numbered "${scoring}/Standings.kt" 20
numbered "${scoreboard}/leaderboard.ts" 10
land all-covered
expect 0 "every changed line covered"          "6/6 changed lines covered"  main "${lcov}" "${kover}"

on_branch plus-plus
sed -i '2s/.*/++ standings/; 4s/.*/line four/' "${repo}/${scoring}/Standings.kt"
land plus-plus
expect 0 "an added line starting '++ ' is not a file header" "2/2 changed lines covered" \
    main "${lcov}" "${kover}"

on_branch deletion
sed -i 5d "${repo}/${scoring}/Standings.kt"
land deletion
expect 0 "a pure deletion"                     "no coverable changed lines" main "${lcov}" "${kover}"

on_branch two-hunks
sed -i '2s/.*/line two/; 4s/.*/line four/' "${repo}/${scoring}/Standings.kt"
land two-hunks
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=diff.interHunkContext GIT_CONFIG_VALUE_0=10 \
expect 0 "a line between two hunks, under diff.interHunkContext" "2/2 changed lines covered" \
    main "${lcov}" "${kover}"

on_branch new-kotlin-file
numbered "${scoring}/Skins.kt" 8
land new-kotlin-file
expect 1 "a new Kotlin file wholly uncovered"  "0/4 changed lines covered"  main "${lcov}" "${kover}"
expect 1 "the same, from a one-line Kover XML" "0/4 changed lines covered"  main "${lcov}" "${work}/kover-one-line.xml"

on_branch not-diffed
numbered "${scoring}/Skins.kt" 8
echo "* -diff" > "${repo}/.gitattributes"
land not-diffed
expect 1 "the same, beside a .gitattributes the PR adds with '* -diff'" "0/4 changed lines covered" \
    main "${lcov}" "${kover}"

on_branch new-ts-line
numbered "${scoreboard}/cutLine.ts" 7
land new-ts-line
expect 1 "a new TS line uncovered in lcov" \
    "::error file=${scoreboard}/cutLine.ts,line=6::not covered by any test" main "${lcov}" "${kover}"
expect 1 "the same, from absolute SF paths"    "0/1 changed lines covered"  main "${work}/lcov-absolute.info" "${kover}"
expect 1 "the same, from SF paths under ./"    "0/1 changed lines covered"  main "${work}/lcov-dot.info" "${kover}"
expect 1 "the same, from a CRLF lcov"          "0/1 changed lines covered"  main "${work}/lcov-crlf.info" "${kover}"

on_branch binary-ts
numbered "${scoreboard}/cutLine.ts" 7
echo "*.ts binary" > "${repo}/.gitattributes"
land binary-ts
expect 1 "the same, beside a .gitattributes the PR adds with '*.ts binary'" "0/1 changed lines covered" \
    main "${lcov}" "${kover}"

on_branch spaced-path
numbered "${scoreboard}/payout math.ts" 3
land spaced-path
with_lcov_record "src/features/scoreboard/payout math.ts"
expect 1 "a new TS file with a space in its path" \
    "::error file=${scoreboard}/payout math.ts,line=2::not covered by any test" \
    main "${work}/lcov-plus.info" "${kover}"

on_branch non-ascii-path
numbered "${scoreboard}/payoutMäth.ts" 3
land non-ascii-path
with_lcov_record "src/features/scoreboard/payoutMäth.ts"
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=core.quotePath GIT_CONFIG_VALUE_0=true \
expect 1 "a new TS file with a non-ASCII path, under core.quotePath" \
    "::error file=${scoreboard}/payoutMäth.ts,line=2::not covered by any test" \
    main "${work}/lcov-plus.info" "${kover}"

on_branch one-in-two-hundred
numbered "${scoreboard}/standingsTable.ts" 200
land one-in-two-hundred
{
    cat "${lcov}"
    echo "SF:src/features/scoreboard/standingsTable.ts"
    seq -f 'DA:%g,1' 1 199
    printf 'DA:200,0\nend_of_record\n'
} > "${work}/lcov-two-hundred.info"
expect 1 "one uncovered line in two hundred, default floor" "::error::diff coverage: 199/200" \
    main "${work}/lcov-two-hundred.info" "${kover}"

on_branch one-in-ten
numbered "${scoring}/Payouts.kt" 14
land one-in-ten
expect 1 "one uncovered line in ten, default floor" \
    "::error file=${scoring}/Payouts.kt,line=8::not covered by any test" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=90 \
expect 0 "one uncovered line in ten, floor 90" "9/10 changed lines covered" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=91 \
expect 1 "one uncovered line in ten, floor 91" "::error::diff coverage: 9/10" main "${lcov}" "${kover}"

on_branch detekt-rules
numbered "detekt-rules/src/main/kotlin/com/cwfgw/detekt/HandicapNaming.kt" 8
land detekt-rules
expect 1 "a detekt-rules file half covered"    "1/2 changed lines covered" \
    main "${lcov}" "${kover}" "${kover_detekt_rules}"

on_branch nested-module
numbered "libs/rules/src/main/kotlin/com/cwfgw/detekt/HandicapNaming.kt" 8
sed -i '2s/.*/line two/' "${repo}/${scoring}/Standings.kt"
land nested-module
expect 1 "a module nested two directories deep" \
    "::error file=libs/rules/src/main/kotlin/com/cwfgw/detekt/HandicapNaming.kt,line=5" \
    main "${lcov}" "${kover}" "${kover_detekt_rules}"
expect 1 "a percentage truncated, not rounded" "2/3 changed lines covered (66.6%)" \
    main "${lcov}" "${kover}" "${kover_detekt_rules}"

on_branch only-tests
numbered "${scoreboard}/cutLine.test.ts" 7
numbered "ui/src/shared/test/renderScoreboard.tsx" 4
numbered "src/test/kotlin/com/cwfgw/scoring/Skins.kt" 8
land only-tests
expect 0 "test files, one sharing an uncovered main file's package and name" \
    "no coverable changed lines" main "${lcov}" "${kover}"

git -C "${repo}" tag pr-base main
on_branch behind-main
numbered "${scoreboard}/leaderboard.ts" 10
land behind-main
git -C "${repo}" checkout -q main
numbered "${scoring}/Skins.kt" 8
land main-moved
git -C "${repo}" checkout -q --detach main
git -C "${repo}" merge -q --no-ff --no-edit behind-main
expect 0 "a PR behind main, from the merge's first parent" "2/2 changed lines covered" \
    HEAD^1 "${lcov}" "${kover}"
expect 1 "the same, from the PR's older base"   "2/6 changed lines covered"  pr-base "${lcov}" "${kover}"

expect 1 "an lcov report that was never written" "missing or empty" main "${work}/absent.info" "${kover}"
expect 1 "an lcov report that is empty"        "missing or empty"           main "${work}/empty.info" "${kover}"
expect 1 "an lcov report under ui/, so no SF is in the tree" "measures no file in this tree" \
    main "${work}/lcov-ui.info" "${kover}"
expect 1 "one Kover report of two never written" "missing or empty" \
    main "${lcov}" "${kover}" "${work}/absent.xml"
expect 1 "a Kover report cut short"            "cut short or lists no source line" \
    main "${lcov}" "${work}/kover-cut-short.xml"
expect 1 "a Kover report with no source line"  "cut short or lists no source line" \
    main "${lcov}" "${kover}" "${work}/kover-no-lines.xml"
expect 1 "a base ref that does not exist"     "no merge base"              no-such-ref "${lcov}" "${kover}"
expect 2 "no Kover report named"               "usage:"                     main "${lcov}"
DIFF_COVERAGE_FLOOR=high \
expect 2 "a floor that is not a percentage"    "DIFF_COVERAGE_FLOOR must be" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=08 \
expect 2 "a floor with a leading zero"         "DIFF_COVERAGE_FLOOR must be" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=101 \
expect 2 "a floor over 100"                    "DIFF_COVERAGE_FLOOR must be" main "${lcov}" "${kover}"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the diff-coverage guard's own behaviour failed"
    exit 1
fi

echo "diff-coverage.sh holds on all ${cases} cases"
