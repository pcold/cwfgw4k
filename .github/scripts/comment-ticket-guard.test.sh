#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
guard="${script_dir}/comment-ticket-guard.py"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

run_guard() {
    python3 "${guard}" "$1" > "${work}/out" 2> "${work}/err"
}

show_miss() {
    echo "::error::$1"
    sed 's/^/          /' "${work}/err" "${work}/out"
    failures=$((failures + 1))
}

expect_hit() {
    local name="$1" root="$2" needle="$3"
    local actual
    cases=$((cases + 1))
    run_guard "${root}"
    actual=$?
    if [ "${actual}" -eq 1 ] && grep -qF "${needle}" "${work}/err"; then
        echo "ok    ${name}"
    else
        show_miss "${name}: wanted exit 1 and ${needle}, got ${actual}"
    fi
}

expect_clean() {
    local name="$1" root="$2"
    local actual
    cases=$((cases + 1))
    run_guard "${root}"
    actual=$?
    if [ "${actual}" -eq 0 ] && [ "$(wc -l < "${work}/out" | tr -d ' ')" -eq 1 ] && [ ! -s "${work}/err" ]; then
        echo "ok    ${name}"
    else
        show_miss "${name}: wanted a clean run, got ${actual}"
    fi
}

expect_usage() {
    local name="$1"
    shift
    local actual
    cases=$((cases + 1))
    python3 "${guard}" "$@" > "${work}/out" 2> "${work}/err"
    actual=$?
    if [ "${actual}" -eq 2 ]; then
        echo "ok    ${name}"
    else
        show_miss "${name}: wanted exit 2, got ${actual}"
    fi
}

root_of() {
    mkdir -p "${work}/$1"
    echo "${work}/$1"
}

ts_comment="$(root_of ts-comment)"
mkdir -p "${ts_comment}/src"
printf '%s\n' '// CWF-12' > "${ts_comment}/src/note.ts"

ts_string="$(root_of ts-string)"
mkdir -p "${ts_string}/src"
printf '%s\n' 'const label = "CWF-12"' > "${ts_string}/src/note.ts"

ts_string_slashes="$(root_of ts-string-slashes)"
mkdir -p "${ts_string_slashes}/src"
printf '%s\n' 'const label = "// CWF-12"' > "${ts_string_slashes}/src/note.ts"

ts_template="$(root_of ts-template)"
mkdir -p "${ts_template}/src"
printf '%s\n' 'const label = `CWF-12`' > "${ts_template}/src/note.ts"

shell_comment="$(root_of shell-comment)"
printf '%s\n' '# CWF-12' > "${shell_comment}/note.sh"

shell_quoted="$(root_of shell-quoted)"
printf '%s\n' 'echo "CWF-12"' > "${shell_quoted}/note.sh"

shell_quoted_hash="$(root_of shell-quoted-hash)"
printf '%s\n' 'echo "# CWF-12"' > "${shell_quoted_hash}/note.sh"

shell_heredoc="$(root_of shell-heredoc)"
printf '%s\n' "cat <<'EOF'" '# CWF-12' 'EOF' > "${shell_heredoc}/note.sh"

sql_comment="$(root_of sql-comment)"
printf '%s\n' '-- CWF-12' > "${sql_comment}/note.sql"

sql_string="$(root_of sql-string)"
printf '%s\n' "'-- CWF-12'" > "${sql_string}/note.sql"

kts_comment="$(root_of kts-comment)"
printf '%s\n' '// CWF-12' > "${kts_comment}/note.kts"

kts_string="$(root_of kts-string)"
printf '%s\n' 'val label = "// CWF-12"' > "${kts_string}/note.kts"

waived="$(root_of waived)"
printf '%s\n' '// CWF-12 decision record' > "${waived}/note.ts"

waived_block="$(root_of waived-block)"
printf '%s\n' '/* CWF-12' '   decision record' '*/' > "${waived_block}/note.ts"

kt_comment="$(root_of kt-comment)"
printf '%s\n' '// CWF-12' > "${kt_comment}/note.kt"

planted="$(root_of planted)"
printf '%s\n' '// CWF-1' > "${planted}/note.kt"

not_ids="$(root_of not-ids)"
printf '%s\n' '// XCWF-12' '// CWF-12abc' > "${not_ids}/note.ts"

other_id="$(root_of other-id)"
printf '%s\n' '// ABC-3' > "${other_id}/note.ts"

generated="$(root_of generated)"
printf '%s\n' '// CWF-12' > "${generated}/note.generated.ts"

skipped_build="$(root_of skipped-build)"
mkdir -p "${skipped_build}/build"
printf '%s\n' '// CWF-12' > "${skipped_build}/build/note.ts"

js_number="$(root_of js-number)"
mkdir -p "${js_number}/src"
printf '%s' 'const a = 1' > "${js_number}/src/note.ts"

js_hex="$(root_of js-hex)"
mkdir -p "${js_hex}/src"
printf '%s' 'const a = 0x1' > "${js_hex}/src/note.ts"

js_space="$(root_of js-space)"
mkdir -p "${js_space}/src"
printf '%s' 'const a = 1 ' > "${js_space}/src/note.ts"

js_paren="$(root_of js-paren)"
mkdir -p "${js_paren}/src"
printf '%s' 'const a = (1)' > "${js_paren}/src/note.ts"

shell_spaces="$(root_of shell-spaces)"
printf '%s' '  echo' > "${shell_spaces}/note.sh"

shell_word="$(root_of shell-word)"
printf '%s' 'echo' > "${shell_word}/note.sh"

heredoc_spaces="$(root_of heredoc-spaces)"
printf '%s' 'cat <<   ' > "${heredoc_spaces}/note.sh"

heredoc_delim="$(root_of heredoc-delim)"
printf '%s' 'cat <<EOF' > "${heredoc_delim}/note.sh"

sql_dash_eof="$(root_of sql-dash-eof)"
printf '%s' '-- kept' > "${sql_dash_eof}/note.sql"

expect_hit "a slash comment in typescript fails" "${ts_comment}" "::error::src/note.ts:1:"
expect_clean "the same id inside a string passes" "${ts_string}"
expect_clean "an id inside a string that looks like a comment passes" "${ts_string_slashes}"
expect_clean "an id inside a template literal passes" "${ts_template}"
expect_hit "a shell hash comment fails" "${shell_comment}" "::error::note.sh:1:"
expect_clean "a double-quoted id passes" "${shell_quoted}"
expect_clean "a hash inside double quotes passes" "${shell_quoted_hash}"
expect_clean "an id inside a heredoc passes" "${shell_heredoc}"
expect_hit "a sql dash comment fails" "${sql_comment}" "::error::note.sql:1:"
expect_clean "a sql string that looks like a comment passes" "${sql_string}"
expect_hit "a slash comment in a gradle script fails" "${kts_comment}" "::error::note.kts:1:"
expect_clean "the same id inside a gradle string passes" "${kts_string}"
expect_hit "a decision record phrase does not waive" "${waived}" "::error::note.ts:1:"
expect_hit "a block comment with a decision record phrase does not waive" "${waived_block}" "::error::note.ts:1:"
expect_hit "a slash comment in kotlin fails" "${kt_comment}" "::error::note.kt:1:"
expect_hit "a planted CWF-1 line comment fails" "${planted}" "::error::note.kt:1:"
expect_clean "a letter before or after the digits passes" "${not_ids}"
expect_clean "another prefix passes" "${other_id}"
expect_clean "a generated typescript file passes" "${generated}"
expect_clean "a file under a build directory passes" "${skipped_build}"
expect_clean "a numeric literal with no trailing newline passes" "${js_number}"
expect_clean "a hex literal with no trailing newline passes" "${js_hex}"
expect_clean "trailing spaces after a number pass" "${js_space}"
expect_clean "a parenthesized number with no trailing newline passes" "${js_paren}"
expect_clean "leading shell spaces with no trailing newline pass" "${shell_spaces}"
expect_clean "a shell word with no trailing newline passes" "${shell_word}"
expect_clean "heredoc spaces with no trailing newline pass" "${heredoc_spaces}"
expect_clean "a heredoc delimiter with no trailing newline passes" "${heredoc_delim}"
expect_clean "a sql comment with no trailing newline passes" "${sql_dash_eof}"
expect_usage "no arguments is a usage error"
expect_usage "a missing root is a usage error" "${work}/no-such-root"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the comment ticket guard's own behaviour failed"
    exit 1
fi

echo "comment-ticket-guard.py holds on all ${cases} cases"
