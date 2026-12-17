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

git init -q -b main "${repo}"
git -C "${repo}" config user.name test
git -C "${repo}" config user.email test@example.com
git -C "${repo}" config commit.gpgsign false
numbered "${scoring}/Standings.kt" 14
numbered "${scoreboard}/leaderboard.ts" 8
numbered "${scoreboard}/cutLine.ts" 5
echo "ui/src/shared/api/purse.ts linguist-generated=true" > "${repo}/.gitattributes"
land base

sed 's|^SF:src/|SF:/home/runner/work/cwfgw4k/cwfgw4k/ui/src/|' "${lcov}" > "${work}/lcov-absolute.info"
tr -d '\n' < "${kover}" > "${work}/kover-one-line.xml"
: > "${work}/empty.info"

on_branch untouched
expect 0 "no changed lines"                    "no coverable changed lines" main "${lcov}" "${kover}"

# Line 2's text starts "++ ", which reads as a file header unless only headers are parsed as one.
on_branch all-covered
numbered "${scoring}/Standings.kt" 20
sed -i '2s/.*/++ standings/' "${repo}/${scoring}/Standings.kt"
numbered "${scoreboard}/leaderboard.ts" 10
land all-covered
expect 0 "every changed line covered"          "7/7 changed lines covered"  main "${lcov}" "${kover}"

on_branch new-kotlin-file
numbered "${scoring}/Skins.kt" 8
land new-kotlin-file
expect 1 "a new Kotlin file wholly uncovered"  "0/4 changed lines covered"  main "${lcov}" "${kover}"
expect 1 "the same, from a one-line Kover XML" "0/4 changed lines covered"  main "${lcov}" "${work}/kover-one-line.xml"

on_branch new-ts-line
numbered "${scoreboard}/cutLine.ts" 7
land new-ts-line
expect 1 "a new TS line uncovered in lcov" \
    "::error file=${scoreboard}/cutLine.ts,line=6::not covered by any test" main "${lcov}" "${kover}"
expect 1 "the same, from absolute SF paths"    "0/1 changed lines covered"  main "${work}/lcov-absolute.info" "${kover}"

on_branch one-in-ten
numbered "${scoring}/Payouts.kt" 14
land one-in-ten
expect 0 "one uncovered line in ten, default floor" \
    "::warning file=${scoring}/Payouts.kt,line=8::not covered by any test" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=90 \
expect 0 "one uncovered line in ten, floor 90" "9/10 changed lines covered" main "${lcov}" "${kover}"
DIFF_COVERAGE_FLOOR=91 \
expect 1 "one uncovered line in ten, floor 91" "::error::diff coverage: 9/10" main "${lcov}" "${kover}"

on_branch detekt-rules
numbered "detekt-rules/src/main/kotlin/com/cwfgw/detekt/HandicapNaming.kt" 8
land detekt-rules
expect 1 "a detekt-rules file half covered"    "1/2 changed lines covered" \
    main "${lcov}" "${kover}" "${kover_detekt_rules}"

# Skins.kt under src/test shares a package and name with an uncovered main file.
on_branch only-tests
numbered "${scoreboard}/cutLine.test.ts" 7
numbered "ui/src/shared/test/renderScoreboard.tsx" 4
numbered "src/test/kotlin/com/cwfgw/scoring/Skins.kt" 8
land only-tests
expect 0 "only test files changed"             "no coverable changed lines" main "${lcov}" "${kover}"

on_branch generated
numbered "ui/src/shared/api/wireContract.generated.ts" 6
numbered "ui/src/shared/api/purse.ts" 6
land generated
expect 0 "generated files changed, uncovered"  "no coverable changed lines" main "${lcov}" "${kover}"

on_branch self-exempting
numbered "${scoreboard}/cutLine.ts" 7
echo "${scoreboard}/cutLine.ts linguist-generated=true" >> "${repo}/.gitattributes"
land self-exempting
expect 1 "a file the PR itself marks generated" "0/1 changed lines covered" main "${lcov}" "${kover}"

# The gate's checkout: main moved past the PR's base, then the PR merged onto it.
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
expect 1 "one Kover report of two never written" "missing or empty" \
    main "${lcov}" "${kover}" "${work}/absent.xml"
expect 1 "a base ref that does not exist"     "no merge base"              no-such-ref "${lcov}" "${kover}"
expect 2 "no Kover report named"               "usage:"                     main "${lcov}"
DIFF_COVERAGE_FLOOR=high \
expect 2 "a floor that is not a percentage"    "DIFF_COVERAGE_FLOOR must be" main "${lcov}" "${kover}"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the diff-coverage guard's own behaviour failed"
    exit 1
fi

echo "diff-coverage.sh holds on all ${cases} cases"
