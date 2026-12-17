#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
guard="${script_dir}/diff-coverage.sh"
fixtures="${script_dir}/fixtures"
kover_fixture="${fixtures}/diff-coverage-kover.xml"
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
scoring_package="package com.cwfgw.scoring"
scoreboard="ui/src/features/scoreboard"
root_report="build/reports/kover/report.xml"
detekt_rules_report="detekt-rules/${root_report}"
rules_report="libs/rules/${root_report}"
worker_report="libs/worker/${root_report}"

numbered() {
    mkdir -p "$(dirname "${repo}/$1")"
    seq -f 'line %g' 1 "$2" > "${repo}/$1"
}

kotlin_source() {
    numbered "$1" "$2"
    sed -i "1s/.*/$3/" "${repo}/$1"
}

install_report() {
    mkdir -p "$(dirname "${repo}/$1")"
    cp "$2" "${repo}/$1"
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
echo "build/" > "${repo}/.gitignore"
kotlin_source "${scoring}/Standings.kt" 14 "${scoring_package}"
numbered "${scoreboard}/leaderboard.ts" 8
numbered "${scoreboard}/cutLine.ts" 5
land base
install_report "${root_report}" "${kover_fixture}"
install_report "${detekt_rules_report}" "${kover_detekt_rules}"
install_report "${rules_report}" "${kover_detekt_rules}"
sed 's/ ci="[0-9]*"/ ci="0"/' "${kover_fixture}" > "${work}/kover-nothing-ran.xml"
install_report "${worker_report}" "${work}/kover-nothing-ran.xml"
kover="${root_report}"

sed 's|^SF:src/|SF:/home/runner/work/cwfgw4k/cwfgw4k/ui/src/|' "${lcov}" > "${work}/lcov-absolute.info"
sed 's|^SF:src/|SF:./src/|' "${lcov}" > "${work}/lcov-dot.info"
sed 's|^SF:src/|SF:ui/src/|' "${lcov}" > "${work}/lcov-ui.info"
sed 's/$/\r/' "${lcov}" > "${work}/lcov-crlf.info"
head -n 25 "${lcov}" > "${work}/lcov-cut-mid-record.info"
tr -d '\n' < "${kover_fixture}" > "${work}/kover-one-line.xml"
install_report "build/kover-one-line.xml" "${work}/kover-one-line.xml"
ln -s "${repo}" "${work}/repo-link"
mkdir -p "$(dirname "${work}/elsewhere/${root_report}")"
cp "${kover_fixture}" "${work}/elsewhere/${root_report}"
install_report "libs/cut/${root_report}" <(head -c 2700 "${kover_fixture}")
install_report "libs/empty/${root_report}" <(printf '<?xml version="1.0"?>\n<report name="empty">\n</report>\n')
: > "${work}/empty.info"

on_branch untouched
expect 0 "no changed lines"                    "no coverable changed lines" main "${lcov}" "${kover}"

on_branch all-covered
kotlin_source "${scoring}/Standings.kt" 20 "${scoring_package}"
numbered "${scoreboard}/leaderboard.ts" 10
land all-covered
expect 0 "every listed changed line covered, two unlisted ones counting for nothing" \
    "6/6 changed lines covered" main "${lcov}" "${kover}"
expect 0 "the same, from an absolute report path" "6/6 changed lines covered" main "${lcov}" "${repo}/${kover}"
expect 0 "the same, through a symlink to the repository" "6/6 changed lines covered" \
    main "${lcov}" "${work}/repo-link/${kover}"
expect 1 "a Kover report not at <module>/build/reports/kover/report.xml" "its module is unknown" \
    main "${lcov}" "build/kover-one-line.xml"
expect 1 "a Kover report at that layout outside the repository" "its module is unknown" \
    main "${lcov}" "${work}/elsewhere/${root_report}"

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
kotlin_source "${scoring}/Skins.kt" 8 "${scoring_package}"
land new-kotlin-file
expect 1 "a new Kotlin file wholly uncovered"  "0/4 changed lines covered"  main "${lcov}" "${kover}"
GIT_CONFIG_COUNT=2 GIT_CONFIG_KEY_0=color.diff GIT_CONFIG_VALUE_0=always \
GIT_CONFIG_KEY_1=diff.external GIT_CONFIG_VALUE_1=true \
expect 1 "the same, under color.diff=always and a diff.external" "0/4 changed lines covered" \
    main "${lcov}" "${kover}"
install_report "${kover}" "${work}/kover-one-line.xml"
expect 1 "the same, from a one-line Kover XML" "0/4 changed lines covered"  main "${lcov}" "${kover}"
install_report "${kover}" "${kover_fixture}"

on_branch package-line-forms
kotlin_source "${scoring}/Skins.kt" 8 '@file:JvmName("Skins")'
sed -i "2s|.*|  package com.cwfgw.\`scoring\`; // skins|; 8s|.*|package not.this|" "${repo}/${scoring}/Skins.kt"
land package-line-forms
expect 1 "the first package line after @file, indented, backticked, with ';' and a comment" \
    "0/4 changed lines covered" main "${lcov}" "${kover}"

on_branch crlf-kotlin
kotlin_source "${scoring}/Skins.kt" 8 "${scoring_package}"
sed -i 's/$/\r/' "${repo}/${scoring}/Skins.kt"
land crlf-kotlin
expect 1 "a CRLF Kotlin file" "0/4 changed lines covered" main "${lcov}" "${kover}"

on_branch path-not-package
kotlin_source "src/main/kotlin/payouts/com/cwfgw/scoring/Skins.kt" 8 "${scoring_package}"
land path-not-package
expect 1 "a Kotlin file under a directory that only ends in its package" \
    "::error file=src/main/kotlin/payouts/com/cwfgw/scoring/Skins.kt,line=3" main "${lcov}" "${kover}"

on_branch java-root
kotlin_source "src/main/java/com/cwfgw/scoring/Skins.kt" 8 "${scoring_package}"
land java-root
expect 1 "a Kotlin file under src/main/java" \
    "::error file=src/main/java/com/cwfgw/scoring/Skins.kt,line=3" main "${lcov}" "${kover}"

on_branch no-package-line
numbered "${scoring}/Tiebreak.kt" 5
land no-package-line
expect 1 "a Kotlin file with no package line, under a package's directory" "0/2 changed lines covered" \
    main "${lcov}" "${kover}"

on_branch default-package
numbered "src/main/kotlin/Tiebreak.kt" 5
land default-package
expect 1 "a Kotlin file in the default package" "0/2 changed lines covered" main "${lcov}" "${kover}"

on_branch escaped-name
kotlin_source "${scoring}/Purse&Split<Skins>'s.kt" 5 "${scoring_package}"
land escaped-name
expect 1 "a Kotlin file whose name Kover escapes" \
    "::error file=${scoring}/Purse&Split<Skins>'s.kt,line=4" main "${lcov}" "${kover}"

on_branch moved
mkdir -p "${repo}/${scoring}/rank"
git -C "${repo}" mv "${scoring}/Standings.kt" "${scoring}/rank/Standings.kt"
sed -i '3s/.*/line three/' "${repo}/${scoring}/rank/Standings.kt"
land moved
GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=diff.renames GIT_CONFIG_VALUE_0=false \
expect 0 "a moved Kotlin file with one line edited, under diff.renames=false" "1/1 changed lines covered" \
    main "${lcov}" "${kover}"

on_branch not-diffed
kotlin_source "${scoring}/Skins.kt" 8 "${scoring_package}"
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

on_branch quoted-path
numbered "${scoreboard}/pay\"out.ts" 3
land quoted-path
with_lcov_record "src/features/scoreboard/pay\"out.ts"
expect 1 "a TS file whose path git quotes" "git quoted the path \"${scoreboard}/pay\\\"out.ts\"" \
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
kotlin_source "${scoring}/Payouts.kt" 14 "${scoring_package}"
land one-in-ten
expect 1 "one uncovered line in ten, default floor" \
    "::error file=${scoring}/Payouts.kt,line=8::not covered by any test" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=90 \
expect 0 "one uncovered line in ten, floor 90" \
    "::warning file=${scoring}/Payouts.kt,line=8::not covered by any test" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=91 \
expect 1 "one uncovered line in ten, floor 91" "::error::diff coverage: 9/10" main "${lcov}" "${kover}"

on_branch detekt-rules
kotlin_source "detekt-rules/src/main/kotlin/com/cwfgw/detekt/HandicapNaming.kt" 8 "package com.cwfgw.detekt"
land detekt-rules
expect 1 "a detekt-rules file half covered"    "1/2 changed lines covered" \
    main "${lcov}" "${kover}" "${detekt_rules_report}"

on_branch nested-module
kotlin_source "libs/rules/src/main/kotlin/com/cwfgw/detekt/HandicapNaming.kt" 8 "package com.cwfgw.detekt"
sed -i '2s/.*/line two/' "${repo}/${scoring}/Standings.kt"
land nested-module
expect 1 "a module nested two directories deep" \
    "::error file=libs/rules/src/main/kotlin/com/cwfgw/detekt/HandicapNaming.kt,line=5" \
    main "${lcov}" "${kover}" "${rules_report}"
expect 1 "a percentage truncated, not rounded" "2/3 changed lines covered (66.6%)" \
    main "${lcov}" "${kover}" "${rules_report}"

on_branch same-package-two-modules
kotlin_source "libs/worker/src/main/kotlin/com/cwfgw/scoring/Payouts.kt" 14 "${scoring_package}"
land same-package-two-modules
expect 1 "a file another module also has, uncovered in its own module's report" "0/10 changed lines covered" \
    main "${lcov}" "${kover}" "${detekt_rules_report}" "${worker_report}"
expect 1 "the same, with no report from its module" \
    "::error file=libs/worker/src/main/kotlin/com/cwfgw/scoring/Payouts.kt::no ${worker_report} was passed" \
    main "${lcov}" "${kover}" "${detekt_rules_report}"

on_branch only-tests
numbered "${scoreboard}/cutLine.test.ts" 7
numbered "ui/src/shared/test/renderScoreboard.tsx" 4
kotlin_source "src/test/kotlin/com/cwfgw/scoring/Skins.kt" 8 "${scoring_package}"
kotlin_source "src/test/resources/app/src/main/kotlin/com/cwfgw/scoring/Payouts.kt" 14 "${scoring_package}"
land only-tests
expect 0 "test files and a fixture laid out as a main source, sharing main files' package and name" \
    "no coverable changed lines" main "${lcov}" "${kover}"

git -C "${repo}" tag pr-base main
on_branch behind-main
numbered "${scoreboard}/leaderboard.ts" 10
land behind-main
git -C "${repo}" checkout -q main
kotlin_source "${scoring}/Skins.kt" 8 "${scoring_package}"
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
expect 1 "an lcov report cut mid-record"       "is cut short"               main "${work}/lcov-cut-mid-record.info" "${kover}"
expect 1 "one Kover report of two never written" "missing or empty" \
    main "${lcov}" "${kover}" "${work}/absent.xml"
expect 1 "a Kover report cut short"            "cut short or lists no source line" \
    main "${lcov}" "libs/cut/${root_report}"
expect 1 "a Kover report with no source line"  "cut short or lists no source line" \
    main "${lcov}" "${kover}" "libs/empty/${root_report}"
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
