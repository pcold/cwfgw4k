#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
guard="${script_dir}/migration-guard.sh"
migrations="src/main/resources/db/migration"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

in_repo() {
    local repo="$1"
    shift
    git -C "${repo}" -c user.name=t -c user.email=t@t "$@"
}

template="${work}/template"
mkdir -p "${template}/${migrations}"
in_repo "${template}" init -q -b main
printf -- '-- the first table\ncreate table a (id int);\n' > "${template}/${migrations}/V1__a.sql"
printf 'create table b (id int);\n' > "${template}/${migrations}/V2__b.sql"
printf 'create table c (id int);\n' > "${template}/${migrations}/V10__c.sql"
mkdir -p "${template}/${migrations}/sub"
printf 'create table s (id int);\n' > "${template}/${migrations}/sub/V3__s.sql"
in_repo "${template}" add -A
in_repo "${template}" commit -q -m landed
in_repo "${template}" checkout -q -b pr

fresh() {
    cp -R "${template}" "${work}/$1"
    echo "${work}/$1"
}

land_on_main() {
    in_repo "$1" checkout -q main
    printf 'select 1;\n' > "$1/${migrations}/$2"
    in_repo "$1" add -A
    in_repo "$1" commit -q -m "main lands $2"
    in_repo "$1" checkout -q pr
}

expect() {
    local wanted="$1" name="$2" repo="$3"
    local actual
    cases=$((cases + 1))
    (cd "${repo}" && "${guard}" main) > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

expect_phrase() {
    local wanted="$1" phrase="$2" name="$3" repo="$4"
    local actual
    cases=$((cases + 1))
    (cd "${repo}" && "${guard}" main) > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ] && grep -F -q -- "${phrase}" "${work}/output"; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted} and '${phrase}', got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

untouched="$(fresh untouched)"

added="$(fresh added)"
printf 'create table d (id int);\n' > "${added}/${migrations}/V11__d.sql"

main_moved="$(fresh main-moved)"
land_on_main "${main_moved}" V11__main.sql

body_edited="$(fresh body-edited)"
printf 'create table b (id bigint);\n' > "${body_edited}/${migrations}/V2__b.sql"

comment_edited="$(fresh comment-edited)"
printf -- '-- the first table, reworded\ncreate table a (id int);\n' > "${comment_edited}/${migrations}/V1__a.sql"

committed_edit="$(fresh committed-edit)"
printf 'create table c (id bigint);\n' > "${committed_edit}/${migrations}/V10__c.sql"
in_repo "${committed_edit}" commit -q -am "edit a landed migration"

deleted="$(fresh deleted)"
rm "${deleted}/${migrations}/V2__b.sql"

renamed="$(fresh renamed)"
mv "${renamed}/${migrations}/V2__b.sql" "${renamed}/${migrations}/V12__b.sql"

races_main="$(fresh races-main)"
land_on_main "${races_main}" V11__main.sql
printf 'create table d (id int);\n' > "${races_main}/${migrations}/V11__mine.sql"

two_new="$(fresh two-new)"
printf 'create table d (id int);\n' > "${two_new}/${migrations}/V11__d.sql"
printf 'create table e (id int);\n' > "${two_new}/${migrations}/V11__e.sql"

zero_padded="$(fresh zero-padded)"
printf 'create table d (id int);\n' > "${zero_padded}/${migrations}/V010__d.sql"

mode_only="$(fresh mode-only)"
chmod +x "${mode_only}/${migrations}/V2__b.sql"
in_repo "${mode_only}" commit -q -am "make a landed migration executable"

nested_added="$(fresh nested-added)"
mkdir -p "${nested_added}/${migrations}/sub"
printf 'create table d (id int);\n' > "${nested_added}/${migrations}/sub/V11__d.sql"

nested_edited="$(fresh nested-edited)"
printf 'create table s (id bigint);\n' > "${nested_edited}/${migrations}/sub/V3__s.sql"

nested_duplicate="$(fresh nested-duplicate)"
printf 'create table d (id int);\n' > "${nested_duplicate}/${migrations}/sub/V2__dup.sql"

same_name="$(fresh same-name)"
mkdir -p "${same_name}/${migrations}/other"
cp "${same_name}/${migrations}/sub/V3__s.sql" "${same_name}/${migrations}/other/V3__s.sql"

unreadable="$(fresh unreadable)"
printf 'create table d (id int);\n' > "${unreadable}/${migrations}/V11.1__d.sql"

empty="${work}/empty"
mkdir -p "${empty}"
in_repo "${empty}" init -q -b main
printf 'none\n' > "${empty}/README"
in_repo "${empty}" add -A
in_repo "${empty}" commit -q -m empty
in_repo "${empty}" checkout -q -b pr

expect 1 "a landed migration's mode changed"           "${mode_only}"
expect 0 "a new migration in a subfolder"               "${nested_added}"
expect 1 "a landed migration in a subfolder edited"     "${nested_edited}"
expect 1 "a subfolder copy of a landed version"         "${nested_duplicate}"
expect 1 "one name in two subfolders"                   "${same_name}"
expect 0 "no migration touched"                         "${untouched}"
expect 0 "a new migration"                              "${added}"
expect 0 "main lands a migration after the fork"        "${main_moved}"
expect 1 "a landed migration's SQL edited"              "${body_edited}"
expect 1 "only a landed migration's comment edited"     "${comment_edited}"
expect 1 "a landed migration edited and committed"      "${committed_edit}"
expect 1 "a landed migration deleted"                   "${deleted}"
expect_phrase 1 "V2__b.sql landed before this branch and was deleted; restore it" \
    "a deleted migration says to restore the file" "${deleted}"
expect 1 "a landed migration renamed"                   "${renamed}"
expect_phrase 1 "V2__b.sql landed before this branch and was deleted; restore it" \
    "a renamed migration says to restore the landed file" "${renamed}"
expect 1 "a new version main took after the fork"       "${races_main}"
expect 1 "two new migrations on one version"            "${two_new}"
expect 1 "a zero-padded copy of a landed version"       "${zero_padded}"
expect 1 "a version that is not an integer"             "${unreadable}"
expect_phrase 0 "0 versions are unique" "no migrations count as zero versions" "${empty}"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the migration guard's own behaviour failed"
    exit 1
fi

echo "migration-guard.sh holds on all ${cases} cases"
