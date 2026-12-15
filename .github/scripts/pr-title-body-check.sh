#!/usr/bin/env bash
#
# The title and the body are untrusted text. They are read from the environment
# and never expanded into a command.
#
# An unchanged template matches .github/pull_request_template.md once HTML
# comments, line endings, trailing space and checkbox state are discarded.
# Ticking the boxes does not fill it in. A body of only comments or whitespace
# is empty on its own, so a template made of nothing else still fails.

set -euo pipefail
export LC_ALL=C

script_dir="$(cd "$(dirname "$0")" && pwd)"
template_path="${script_dir}/../pull_request_template.md"

one_line() {
    printf '%s' "$1" | tr -d '\n\r'
}

# Comments span lines. An author who only rewrites a placeholder, or deletes
# it, has not filled the template in — stripping comments is what makes those
# bodies compare equal to the template, and what makes a comment-only body empty.
strip_html_comments() {
    awk '
        BEGIN { in_comment = 0 }
        {
            rest = $0
            out = ""
            while (length(rest) > 0) {
                if (in_comment) {
                    end = index(rest, "-->")
                    if (end == 0) {
                        rest = ""
                    } else {
                        rest = substr(rest, end + 3)
                        in_comment = 0
                    }
                } else {
                    start = index(rest, "<!--")
                    if (start == 0) {
                        out = out rest
                        rest = ""
                    } else {
                        out = out substr(rest, 1, start - 1)
                        rest = substr(rest, start + 4)
                        in_comment = 1
                    }
                }
            }
            if (in_comment && length(out) == 0) {
                next
            }
            print out
        }
    '
}

# Ticked boxes, trailing space and extra blank lines still compare equal to
# the template. Any other text the author adds does not.
canonicalize() {
    printf '%s\n' "$1" \
        | tr -d '\r' \
        | strip_html_comments \
        | sed -E 's/[[:space:]]+$//; s/\[[ xX]\]/[ ]/g' \
        | awk '
            /^[[:space:]]*$/ {
                blanks++
                next
            }
            {
                if (started && blanks > 0) {
                    print ""
                }
                print
                started = 1
                blanks = 0
            }
        '
}

trim_edges() {
    local value="$1"
    value="${value#"${value%%[![:space:]]*}"}"
    value="${value%"${value##*[![:space:]]}"}"
    printf '%s' "${value}"
}

fail_title() {
    echo "::error::Pull request title must match CWF-<n>: <summary>."
    echo "::error::One issue number, a colon, a single space, then a non-empty summary."
    echo "::error::Example: CWF-1: Describe the change."
    printf 'The title was: %s\n' "$(one_line "$1")"
    exit 1
}

fail_body() {
    echo "::error::Pull request body is empty."
    echo "::error::Write what changed and what you ran."
    echo "::error::An unchanged template does not count, including one whose only edit is ticked boxes."
    exit 1
}

# App accounts (user.type Bot) name their own pull requests. Dependabot's
# conforming title is applied by dependabot-linear.yml after open, and that
# edit does not start a new run, so the title seen here does not conform yet.
if [ "${PR_AUTHOR_TYPE:-}" = "Bot" ]; then
    printf 'Skipping the title and body check for bot author %s.\n' "$(one_line "${PR_AUTHOR:-unknown}")"
    exit 0
fi

title="$(trim_edges "${PR_TITLE-}")"
case "${title}" in
    *$'\n'* | *$'\r'*) fail_title "${title}" ;;
esac
if ! printf '%s\n' "${title}" | grep -Eq '^CWF-[0-9]+: [^[:space:]].*$'; then
    fail_title "${title}"
fi

if [ ! -f "${template_path}" ]; then
    echo "::error::Missing pull request template at ${template_path}."
    echo "::error::Cannot tell an unfilled template from a real body without it."
    exit 1
fi

body_text="$(canonicalize "${PR_BODY-}")"
template_text="$(canonicalize "$(cat "${template_path}")")"
if [ -z "${body_text}" ] || [ "${body_text}" = "${template_text}" ]; then
    fail_body
fi

echo "Pull request title and body OK."
