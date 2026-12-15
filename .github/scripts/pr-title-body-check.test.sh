#!/usr/bin/env bash
#
# pr-title-body-check.yml only ever sees the one pull request that triggered
# it. The cases below are the titles and bodies that run has to accept and
# reject, including an unfilled copy of the real template.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
check="${script_dir}/pr-title-body-check.sh"
template="${script_dir}/../pull_request_template.md"
workflow="${repo}/.github/workflows/pr-title-body-check.yml"
gate="${repo}/.github/workflows/check.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

expect() {
    local wanted="$1" name="$2"
    local actual
    shift 2
    cases=$((cases + 1))
    "$@" > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

expect_out() {
    local wanted="$1" name="$2" pattern="$3"
    local actual
    shift 3
    cases=$((cases + 1))
    "$@" > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ] && grep -F -q -- "${pattern}" "${work}/output"; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted} and output containing: ${pattern}"
        echo "          got exit ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

run_check() {
    PR_TITLE="$1" \
        PR_BODY="$2" \
        PR_AUTHOR="${3:-}" \
        PR_AUTHOR_TYPE="${4:-User}" \
        "${check}"
}

template_body="$(cat "${template}")"

accept_title() {
    expect_out 0 "title: $1" "Pull request title and body OK." \
        run_check "$1" "Added the check and ran the script tests."
}

reject_title() {
    expect_out 1 "title: $1" "must match CWF-<n>: <summary>." \
        run_check "$1" "Added the check and ran the script tests."
}

reject_body() {
    expect_out 1 "body: $1" "An unchanged template does not count" \
        run_check "CWF-1: Describe the change" "$2"
}

accept_title "CWF-1: Describe the change"
accept_title "CWF-0: Something with no issue"
accept_title "CWF-007: Keep a leading zero"
accept_title "CWF-356: Add a pull request template and title check"
accept_title "CWF-12: Hello: world"
accept_title "CWF-8: café"
accept_title "  CWF-1: Trimmed  "

reject_title "cwf-1: Describe the change"
reject_title "CWF-1:Describe the change"
reject_title "CWF-1:  Describe the change"
reject_title "CWF-1 : Describe the change"
reject_title "CWF-: Describe the change"
reject_title "CWF-x: Describe the change"
reject_title "prefix CWF-1: Describe the change"
reject_title ""
reject_title "CWF-1:"
reject_title "CWF-1: "

reject_body "the template file itself" "${template_body}"
reject_body "the template with CRLF" "${template_body//$'\n'/$'\r\n'}"
reject_body "the template with trailing spaces" "$(printf '%s\n' "${template_body}" | sed 's/$/   /')"
reject_body "the template with every box ticked" "${template_body//\[ \]/[x]}"
reject_body "the template with a placeholder rewritten" \
    "${template_body/What changed, and why./Wrote the summary here.}"
reject_body "the template with a blank line doubled" \
    "${template_body//$'\n\n'/$'\n\n\n'}"
reject_body "whitespace" $'  \n\t\n'
reject_body "only an html comment" $'<!-- forgot the summary -->\n'
reject_body "an empty string" ""

# `#` starts a pattern in ${var/pattern/repl}, so the heading is rewritten here.
filled="$(
    printf '%s\n' "${template_body}" | awk '
        BEGIN { inserted = 0 }
        {
            print
            if (!inserted && $0 == "## Summary") {
                print ""
                print "Added a title check so an empty description fails."
                inserted = 1
            }
        }
    '
)"
expect_out 0 "a sentence after the summary heading" "Pull request title and body OK." \
    run_check "CWF-1: Describe the change" "${filled}"
expect_out 0 "prose with no template around it" "Pull request title and body OK." \
    run_check "CWF-1: Describe the change" "Added the check and ran the script tests."

expect_out 0 "an app account skips the check" "Skipping the title and body check for bot author" \
    run_check "Bump foo from 1 to 2" "" "dependabot[bot]" "Bot"
expect_out 0 "any other app account skips the check" "Skipping the title and body check for bot author" \
    run_check "nope" "" "some-app[bot]" "Bot"
expect_out 1 "a user login is checked even when it looks like an app" "must match CWF-<n>: <summary>." \
    run_check "Bump foo" "Added the check." "dependabot[bot]" "User"
expect_out 1 "author type bot is not Bot" "must match CWF-<n>: <summary>." \
    run_check "Bump foo" "Added the check." "someone" "bot"

unset_body() {
    unset PR_BODY
    PR_TITLE="CWF-1: Describe the change" PR_AUTHOR_TYPE=User "${check}"
}
expect_out 1 "an unset body is empty" "Pull request body is empty." unset_body

newline_title_is_rejected() {
    local actual title
    title="$(printf '::error::injected\nCWF-1: Describe the change')"
    PR_TITLE="${title}" PR_BODY="Added the check." PR_AUTHOR_TYPE=User \
        "${check}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 1 ] || return 1
    if grep -q '^::error::injected' "${work}/case.out"; then
        echo "injected workflow command was its own line"
        return 1
    fi
    grep -F -q 'The title was: ::error::injected' "${work}/case.out"
}
expect 0 "a newline in the title is rejected and cannot forge a command" newline_title_is_rejected

injection_stays_literal() {
    local marker="${work}/pwned" actual
    rm -f "${marker}"
    PR_TITLE="CWF-1: \$(touch ${marker})" \
        PR_BODY="Added the check, with a \`touch ${marker}\` in the notes." \
        PR_AUTHOR_TYPE=User \
        "${check}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 0 ] && [ ! -e "${marker}" ]
}
expect 0 "a command substitution in the title stays literal" injection_stays_literal

bad_title_stays_literal() {
    local marker="${work}/pwned" actual
    rm -f "${marker}"
    PR_TITLE="\$(touch ${marker})" \
        PR_BODY="Added the check." \
        PR_AUTHOR_TYPE=User \
        "${check}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 1 ] || return 1
    [ ! -e "${marker}" ] || return 1
    if grep -q '^\$(' "${work}/case.out"; then
        echo "title was expanded as a command line"
        return 1
    fi
}
expect 0 "a command substitution in a bad title is not executed" bad_title_stays_literal

body_is_not_logged() {
    local actual
    PR_TITLE="CWF-1: Describe the change" \
        PR_BODY="$(printf '<!-- marker-from-the-body -->\n')" \
        PR_AUTHOR_TYPE=User \
        "${check}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 1 ] || return 1
    if grep -F -q 'marker-from-the-body' "${work}/case.out"; then
        echo "body was written to the log"
        return 1
    fi
}
expect 0 "a rejected body is not written to the log" body_is_not_logged

bot_author_is_one_line() {
    local actual
    PR_TITLE="Bump foo" PR_BODY="" \
        PR_AUTHOR="$(printf 'app\n::error::injected')" \
        PR_AUTHOR_TYPE="Bot" \
        "${check}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 0 ] || return 1
    if grep -q '^::error::injected' "${work}/case.out"; then
        echo "author was its own workflow command"
        return 1
    fi
    grep -F -q 'Skipping the title and body check for bot author app::error::injected' "${work}/case.out"
}
expect 0 "a newline in a bot author cannot forge a command" bot_author_is_one_line

missing_template() {
    local actual dir
    dir="${work}/no-template/scripts"
    mkdir -p "${dir}"
    ln -s "${check}" "${dir}/pr-title-body-check.sh"
    PR_TITLE="CWF-1: Describe the change" PR_BODY="Added the check." PR_AUTHOR_TYPE=User \
        "${dir}/pr-title-body-check.sh" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 1 ] && grep -F -q 'Missing pull request template' "${work}/case.out"
}
expect 0 "a missing template fails closed" missing_template

script_does_not_eval() {
    if grep -E -n 'eval |bash -c|sh -c' "${check}"; then
        echo "script expands a shell string"
        return 1
    fi
}
expect 0 "the script never evals a string" script_does_not_eval

workflow_is_locked() {
    [ -s "${template}" ] || {
        echo "template is empty"
        return 1
    }
    grep -Fq 'types: [opened, edited, synchronize, reopened]' "${workflow}" || return 1
    grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v' "${workflow}" || return 1
    grep -Fq 'PR_TITLE: ${{ github.event.pull_request.title }}' "${workflow}" || return 1
    grep -Fq 'PR_BODY: ${{ github.event.pull_request.body }}' "${workflow}" || return 1
    grep -Fq 'PR_AUTHOR: ${{ github.event.pull_request.user.login }}' "${workflow}" || return 1
    grep -Fq 'PR_AUTHOR_TYPE: ${{ github.event.pull_request.user.type }}' "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/pr-title-body-check.sh' "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/pr-title-body-check.test.sh' "${workflow}" || return 1
    grep -Fq 'pr-title-body-check.test.sh' "${gate}" || return 1
    if grep -E '^[[:space:]]*run:.*\$\{\{' "${workflow}"; then
        echo "a run step interpolates an expression"
        return 1
    fi
    if grep -q 'pull_request_target' "${workflow}"; then
        echo "pull_request_target checks out untrusted code with a privileged token"
        return 1
    fi
    if grep -Eq '^[[:space:]]*[A-Za-z-]+: write[[:space:]]*$' "${workflow}"; then
        echo "workflow grants a write permission"
        return 1
    fi
    grep -Eq '^[[:space:]]*contents: read[[:space:]]*$' "${workflow}"
}
expect 0 "the workflow pins its action, passes the text via env, and gates the test" workflow_is_locked

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the pull request title and body checks failed"
    exit 1
fi

echo "the pull request title and body check holds on all ${cases} cases"
