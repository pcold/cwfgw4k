#!/usr/bin/env bash
#
# pr-body-sections-check.yml only ever sees the one pull request that
# triggered it. The cases below are the bodies that run has to accept and
# reject, including each required section missing or empty.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
check="${script_dir}/pr-body-sections-check.sh"
template="${script_dir}/../pull_request_template.md"
workflow="${repo}/.github/workflows/pr-body-sections-check.yml"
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
    PR_BODY="$1" \
        PR_AUTHOR="${2:-}" \
        PR_AUTHOR_TYPE="${3:-User}" \
        GITHUB_HEAD_REF="${4:-}" \
        "${check}"
}

filled_body() {
    cat <<'EOF'
## Why

The old template left reviewers without scope or blast radius.

## What changed

The template now names six sections, and CI fails a body that leaves one blank.

## Scope

In: the template, the section check, and the kickoff text. Out: product code.

## Blast Radius

An unfilled section now fails CI. Dependabot stays exempt.

## Verification

Ran the section-check tests. Every filled body passed and every blank section failed.

## Review

Local review ran before the first push. No declined findings.

Owner: lou
EOF
}

replace_section() {
    local body="$1" heading="$2" replacement="$3"
    printf '%s\n' "${body}" | awk -v heading="## ${heading}" -v replacement="${replacement}" '
        BEGIN { grab = 0; printed = 0 }
        {
            line = $0
            sub(/[[:space:]]+$/, "", line)
            if (line == heading) {
                print
                print ""
                print replacement
                grab = 1
                printed = 1
                next
            }
            if (grab && line ~ /^## (Why|What changed|Scope|Blast Radius|Verification|Review)$/) {
                grab = 0
            }
            if (!grab) {
                print
            }
        }
        END {
            if (!printed) {
                exit 1
            }
        }
    '
}

drop_section() {
    local body="$1" heading="$2"
    printf '%s\n' "${body}" | awk -v heading="## ${heading}" '
        BEGIN { grab = 0 }
        {
            line = $0
            sub(/[[:space:]]+$/, "", line)
            if (line == heading) {
                grab = 1
                next
            }
            if (grab && line ~ /^## (Why|What changed|Scope|Blast Radius|Verification|Review)$/) {
                grab = 0
            }
            if (!grab) {
                print
            }
        }
    '
}

template_placeholder() {
    local heading="$1"
    awk -v heading="## ${heading}" '
        BEGIN { grab = 0; in_comment = 0 }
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
            line = out
            sub(/[[:space:]]+$/, "", line)
            if (line == heading) {
                grab = 1
                next
            }
            if (grab && line ~ /^## (Why|What changed|Scope|Blast Radius|Verification|Review)$/) {
                exit
            }
            if (grab && line !~ /^[[:space:]]*$/) {
                print line
                exit
            }
        }
    ' "${template}"
}

filled="$(filled_body)"
template_body="$(cat "${template}")"

expect_out 0 "a body with every section filled" "Pull request body sections OK." \
    run_check "${filled}"
expect_out 0 "a filled body that ends with an Owner line" "Pull request body sections OK." \
    run_check "${filled}"
expect_out 0 "the existing title and body check still accepts a filled template body" \
    "Pull request title and body OK." \
    env PR_TITLE="CWF-1: Describe the change" PR_BODY="${filled}" PR_AUTHOR_TYPE=User \
        "${script_dir}/pr-title-body-check.sh"

reject_template() {
    expect_out 1 "body: $1" "is empty." \
        run_check "$2"
}

reject_missing() {
    expect_out 1 "body: $1" "is missing." \
        run_check "$2"
}

reject_template "the template file itself" "${template_body}"
reject_template "the template with CRLF" "${template_body//$'\n'/$'\r\n'}"
reject_missing "whitespace" $'  \n\t\n'
reject_missing "only an html comment" $'<!-- forgot the summary -->\n'
reject_missing "an empty string" ""

headings=("Why" "What changed" "Scope" "Blast Radius" "Verification" "Review")
for heading in "${headings[@]}"; do
    expect_out 1 "missing section: ${heading}" "section '${heading}' is missing." \
        run_check "$(drop_section "${filled}" "${heading}")"
    expect_out 1 "whitespace-only section: ${heading}" "section '${heading}' is empty." \
        run_check "$(replace_section "${filled}" "${heading}" $'  \n\t')"
    expect_out 1 "comment-only section: ${heading}" "section '${heading}' is empty." \
        run_check "$(replace_section "${filled}" "${heading}" "<!-- still a placeholder -->")"
    placeholder="$(template_placeholder "${heading}")"
    expect_out 1 "unedited placeholder section: ${heading}" "section '${heading}' is empty." \
        run_check "$(replace_section "${filled}" "${heading}" "${placeholder}")"
done

commented_heading=$'<!--\n## Why\n\nLooks filled.\n-->\n\n## Why\n\n## What changed\n\nChanged the check.\n\n## Scope\n\nIn scope.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan tests.\n\n## Review\n\nLooked at the diff.\n'
expect_out 1 "a heading inside a comment does not fill Why" "section 'Why' is empty." \
    run_check "${commented_heading}"

fenced_heading=$'```\n## Why\n\nLooks filled.\n```\n\n## Why\n\n## What changed\n\nChanged the check.\n\n## Scope\n\nIn scope.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan tests.\n\n## Review\n\nLooked at the diff.\n'
expect_out 1 "a heading inside a fence does not fill Why" "section 'Why' is empty." \
    run_check "${fenced_heading}"

indented_placeholder="$(replace_section "${filled}" "Why" "  Why does this change exist?")"
expect_out 1 "an indented placeholder still counts as empty" "section 'Why' is empty." \
    run_check "${indented_placeholder}"

fenced_content="$(replace_section "${filled}" "Why" $'The parser skips fences.\n\n```\n## What changed\n```')"
expect_out 0 "a filled section may contain a fenced heading" "Pull request body sections OK." \
    run_check "${fenced_content}"

indented_fence=$'   ```\n## Why\n\nLooks filled.\n## What changed\n\nChanged.\n## Scope\n\nIn.\n## Blast Radius\n\nCI.\n## Verification\n\nRan.\n## Review\n\nLooked.\n   ```\n'
expect_out 1 "headings inside a three-space fence do not count" "is missing." \
    run_check "${indented_fence}"

indented_fence_hides_empty=$'## Why\n\nReason.\n\n   ```\n## What changed\n\nLooks filled.\n   ```\n\n## What changed\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 1 "an indented fence does not fill a later empty section" "section 'What changed' is empty." \
    run_check "${indented_fence_hides_empty}"

repeated_heading=$'## Why\n\n## Why\n\nReal reason.\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 1 "a repeated heading keeps the first empty section" "section 'Why' is empty." \
    run_check "${repeated_heading}"

fenced_unclosed_comment="$(replace_section "${filled}" "Verification" $'```\n<!-- unclosed\n```\n\nRan tests.')"
expect_out 0 "an unclosed comment inside a fence does not hide Review" "Pull request body sections OK." \
    run_check "${fenced_unclosed_comment}"

bullet_list_fence="$(replace_section "${filled}" "Verification" $'- ```bash\n  ./gradlew check --rerun-tasks\n  ```')"
expect_out 0 "a closed fence in a bulleted list item still finds Review" "Pull request body sections OK." \
    run_check "${bullet_list_fence}"

numbered_list_fence="$(replace_section "${filled}" "Verification" $'1. ```bash\n   ./gradlew check --rerun-tasks\n   ```')"
expect_out 0 "a closed fence in a numbered list item still finds Review" "Pull request body sections OK." \
    run_check "${numbered_list_fence}"

unclosed_list_fence="$(replace_section "${filled}" "Verification" $'- ```bash\n  ./gradlew check --rerun-tasks')"
expect_out 0 "an unclosed list-item fence still finds the following Review heading" "Pull request body sections OK." \
    run_check "${unclosed_list_fence}"

open_top_level_review=$'## Why\n\nReason.\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n```\n## Review\n\nLooked.\n'
expect_out 1 "Review inside an open top-level fence is still missing" "section 'Review' is missing." \
    run_check "${open_top_level_review}"

review_inside_list_fence=$'## Why\n\nReason.\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\n- ```\n  ## Review\n\n  Looked.\n  ```\n'
expect_out 1 "Review indented inside a list-item fence does not count" "section 'Review' is missing." \
    run_check "${review_inside_list_fence}"

star_list_fence="$(replace_section "${filled}" "Verification" $'* ```\n  cmd\n  ```')"
expect_out 0 "a closed fence in a star list item still finds Review" "Pull request body sections OK." \
    run_check "${star_list_fence}"

paren_numbered_fence="$(replace_section "${filled}" "Verification" $'1) ```bash\n   cmd\n   ```')"
expect_out 0 "a closed fence in a paren-numbered list item still finds Review" "Pull request body sections OK." \
    run_check "${paren_numbered_fence}"

indented_bullet_fence="$(replace_section "${filled}" "Verification" $'  - ```bash\n    cmd\n    ```')"
expect_out 0 "a closed fence in an indented bulleted list item still finds Review" "Pull request body sections OK." \
    run_check "${indented_bullet_fence}"

nested_list_fence="$(replace_section "${filled}" "Verification" $'- outer\n  - ```bash\n    cmd\n    ```')"
expect_out 0 "a closed fence in a nested list item still finds Review" "Pull request body sections OK." \
    run_check "${nested_list_fence}"

wide_numbered_fence="$(replace_section "${filled}" "Verification" $'10. ```bash\n    cmd\n    ```')"
expect_out 0 "a closed fence in a two-digit numbered list item still finds Review" "Pull request body sections OK." \
    run_check "${wide_numbered_fence}"

tilde_list_fence="$(replace_section "${filled}" "Verification" $'- ~~~\n  cmd\n  ~~~')"
expect_out 0 "a closed tilde fence in a list item still finds Review" "Pull request body sections OK." \
    run_check "${tilde_list_fence}"

unclosed_numbered_fence="$(replace_section "${filled}" "Verification" $'1. ```bash\n   ./gradlew check --rerun-tasks')"
expect_out 0 "an unclosed numbered list-item fence still finds Review" "Pull request body sections OK." \
    run_check "${unclosed_numbered_fence}"

tab_in_list_fence="$(replace_section "${filled}" "Verification" $'- ```bash\n\t./gradlew check --rerun-tasks\n  ```')"
expect_out 0 "a tab-indented line stays inside a list-item fence" "Pull request body sections OK." \
    run_check "${tab_in_list_fence}"

later_line_fence="$(replace_section "${filled}" "Verification" $'- Ran:\n\n  ```bash\n  ./gradlew check --rerun-tasks')"
expect_out 0 "a fence opened on a later line of a list item ends with the item" "Pull request body sections OK." \
    run_check "${later_line_fence}"

nested_later_line_fence="$(replace_section "${filled}" "Verification" $'- outer\n  - inner\n\n    ```bash\n    cmd\n  ```\n  cmd')"
expect_out 0 "a fence in a nested list item ends with that item" "Pull request body sections OK." \
    run_check "${nested_later_line_fence}"

for thematic_break in '* * *' '- - -'; do
    expect_out 1 "a thematic break does not fill Why: ${thematic_break}" "section 'Why' is empty." \
        run_check "$(replace_section "${filled}" "Why" "${thematic_break}")"
done

second_marker_in_paragraph="$(replace_section "${filled}" "Verification" $'Ran the tests in step\n2. ```\n   cmd\n   ```')"
expect_out 1 "an ordered marker other than 1. does not interrupt a paragraph" "section 'Review' is missing." \
    run_check "${second_marker_in_paragraph}"

first_marker_in_paragraph="$(replace_section "${filled}" "Verification" $'Ran the tests:\n1. ```\n   cmd\n   ```')"
expect_out 0 "an ordered marker of 1. interrupts a paragraph" "Pull request body sections OK." \
    run_check "${first_marker_in_paragraph}"

second_list_item_fence="$(replace_section "${filled}" "Verification" $'10. Ran the tests\n2. ```\n   cmd\n   ```')"
expect_out 0 "an ordered marker of 2. follows an item that holds a paragraph" "Pull request body sections OK." \
    run_check "${second_list_item_fence}"

setext_paragraph="$(replace_section "${filled}" "Verification" $'Ran tests.\n\nThe next line only looks like the\nReview\n---\n\nLooked.' | awk '/^## Review$/ { exit } { print }')"
expect_out 1 "the last line of a longer setext heading is not its name" "section 'Review' is missing." \
    run_check "${setext_paragraph}"

setext_after_empty=$'Why\n---\n\nWhat changed\n------------\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 1 "a setext heading does not fill the section before it" "section 'Why' is empty." \
    run_check "${setext_after_empty}"

list_item_div="$(replace_section "${filled}" "Verification" $'- Ran:\n  <div>\n  cmd')"
expect_out 0 "an HTML block in a list item ends with the item" "Pull request body sections OK." \
    run_check "${list_item_div}"

list_item_comment="$(replace_section "${filled}" "Verification" $'- Ran.\n  <!-- unclosed')"
expect_out 0 "a comment in a list item ends with the item" "Pull request body sections OK." \
    run_check "${list_item_comment}"

list_item_pre="$(replace_section "${filled}" "Review" $'- <pre>\n  ## Review\n\n  Looked.\n  </pre>' | awk '!/^## Review$/')"
expect_out 1 "a heading in a pre block on a list marker line does not count" "section 'Review' is missing." \
    run_check "${list_item_pre}"

list_item_heading="$(drop_section "${filled}" "Review")"$'\n\n- Ran.\n\n  ## Review\n\n  Looked.'
expect_out 1 "a heading inside a list item is not a section" "section 'Review' is missing." \
    run_check "${list_item_heading}"

tab_stop_after_marker="$(replace_section "${filled}" "Why" $'-\t ***')"
expect_out 1 "a tab after a list marker advances to the next multiple of 4" "section 'Why' is empty." \
    run_check "${tab_stop_after_marker}"

lazy_line_then_dashes="$(replace_section "${filled}" "Review" $'- item\nReview\n---\n\nLooked.' | awk '!/^## Review$/')"
expect_out 1 "dashes after a list item's unindented paragraph line do not make a heading" "section 'Review' is missing." \
    run_check "${lazy_line_then_dashes}"

quote_then_dashes="$(replace_section "${filled}" "Why" $'> The old checker lost headings.\n---')"
expect_out 0 "dashes after a quote do not turn it into a heading" "Pull request body sections OK." \
    run_check "${quote_then_dashes}"

empty_item_then_heading="$(drop_section "${filled}" "Review")"$'\n\n-\n\n  ## Review\n\nLooked.'
expect_out 0 "a blank line ends a list item that has no content" "Pull request body sections OK." \
    run_check "${empty_item_then_heading}"

short_comment="$(replace_section "${filled}" "Verification" $'Ran tests.\n\n<!-->')"
expect_out 0 "a <!--> comment closes on its own line" "Pull request body sections OK." \
    run_check "${short_comment}"

reopened_comment="$(replace_section "${filled}" "Why" $'<!-- a --> <!--\nReason.\n-->')"
expect_out 1 "a comment reopened on its closing line does not fill Why" "section 'Why' is empty." \
    run_check "${reopened_comment}"

reopened_comment_heading="$(replace_section "${filled}" "Verification" $'Ran tests.\n\n<!--\n--> <!--')"
expect_out 1 "a comment reopened on its closing line hides Review" "section 'Review' is missing." \
    run_check "${reopened_comment_heading}"

table_then_dashes="$(replace_section "${filled}" "Verification" $'| Check | Result |\n|---|---|\n| gradle check | passed |\n---')"
expect_out 0 "dashes after a table do not turn it into a heading" "Pull request body sections OK." \
    run_check "${table_then_dashes}"

table_then_item_fence="$(replace_section "${filled}" "Verification" $'| Check |\n|---|\n| gradle |\n2. ```\n   cmd\n   ```')"
expect_out 0 "a 2. marker after a table starts a list" "Pull request body sections OK." \
    run_check "${table_then_item_fence}"

mismatched_table="$(replace_section "${filled}" "Verification" $'Ran a \\\\| b\n--|--\n---')"
expect_out 1 "dashes under rows with unequal cell counts make a heading" "section 'Verification' is empty." \
    run_check "${mismatched_table}"

lone_tag_then_dashes="$(replace_section "${filled}" "Verification" $'<img src="run.png" alt=\'The run\'>\n---\n')"
expect_out 0 "dashes after a lone HTML tag do not turn it into a heading" "Pull request body sections OK." \
    run_check "${lone_tag_then_dashes}"

lone_tag_then_heading="$(replace_section "${filled}" "Review" $'</b>\n## Review\n\nLooked.' | awk '!/^## Review$/ || seen++')"
expect_out 1 "a heading directly under a lone HTML tag does not count" "section 'Review' is missing." \
    run_check "${lone_tag_then_heading}"

lone_tag_in_paragraph="$(replace_section "${filled}" "Verification" $'Ran tests.\n<br>\n---')"
expect_out 1 "a lone HTML tag does not interrupt a paragraph" "section 'Verification' is empty." \
    run_check "${lone_tag_in_paragraph}"

lone_tag_then_comment="$(replace_section "${filled}" "Why" $'<br>\n<!--\nReason.\n\nMore.\n-->\n')"
expect_out 1 "a comment under a lone HTML tag does not fill Why" "section 'Why' is empty." \
    run_check "${lone_tag_then_comment}"

info_closer=$'## Why\n\nReason.\n\n## What changed\n\nChanged.\n\n## Scope\n\n```\n```not-a-close\n## Blast Radius\n\nLooks filled.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n```\n\n## Blast Radius\n\n## Verification\n\n## Review\n'
expect_out 1 "an info-string fence closer does not fill later sections" "section 'Blast Radius' is empty." \
    run_check "${info_closer}"

html_pre=$'<pre>\n## Why\n\nReason.\n## What changed\n\nChanged.\n## Scope\n\nIn.\n## Blast Radius\n\nCI.\n## Verification\n\nRan.\n## Review\n\nLooked.\n</pre>\n'
expect_out 1 "headings inside a pre block do not count" "is missing." \
    run_check "${html_pre}"

indented_review=$'## Why\n\nReason.\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n ## Review\n\nLooked.\n'
expect_out 0 "a required heading indented by one space still counts" "Pull request body sections OK." \
    run_check "${indented_review}"

inline_comment=$'## Why\n\nThe parser looks for <!-- in the body.\n\n## What changed\n\nChanged the parser.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan tests.\n\n## Review\n\nLooked.\n'
expect_out 0 "an inline <!-- in prose does not hide later sections" "Pull request body sections OK." \
    run_check "${inline_comment}"

empty_then_notes=$'## Why\n\n## Notes\n\nsecret\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 1 "a later unrelated heading does not fill Why" "section 'Why' is empty." \
    run_check "${empty_then_notes}"

slash_comment=$'## Why\n\n[//]: # (hidden)\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 1 "a slash comment does not fill Why" "section 'Why' is empty." \
    run_check "${slash_comment}"

link_def=$'## Why\n\n[foo]: https://example.com\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 1 "a link definition does not fill Why" "section 'Why' is empty." \
    run_check "${link_def}"

closing_hashes=$'## Why ##\n\nReason.\n\n## What changed ##\n\nChanged.\n\n## Scope ##\n\nIn.\n\n## Blast Radius ##\n\nCI.\n\n## Verification ##\n\nRan.\n\n## Review ##\n\nLooked.\n'
expect_out 0 "closing hashes still name the section" "Pull request body sections OK." \
    run_check "${closing_hashes}"

two_spaces=$'##  Why\n\nReason.\n\n##  What changed\n\nChanged.\n\n##  Scope\n\nIn.\n\n##  Blast Radius\n\nCI.\n\n##  Verification\n\nRan.\n\n##  Review\n\nLooked.\n'
expect_out 0 "two spaces after the hashes still name the section" "Pull request body sections OK." \
    run_check "${two_spaces}"

setext=$'Why\n---\n\nReason.\n\nWhat changed\n------------\n\nChanged.\n\nScope\n-----\n\nIn.\n\nBlast Radius\n------------\n\nCI.\n\nVerification\n------------\n\nRan.\n\nReview\n------\n\nLooked.\n'
expect_out 0 "setext headings fill the template sections" "Pull request body sections OK." \
    run_check "${setext}"

div_block=$'<div>\n## Why\n\nReason.\n## What changed\n\nChanged.\n## Scope\n\nIn.\n## Blast Radius\n\nCI.\n## Verification\n\nRan.\n## Review\n\nLooked.\n</div>\n'
expect_out 1 "a heading inside a div is not a section" "section 'Why' is missing." \
    run_check "${div_block}"

autolink=$'## Why\n\nReason.\n<https://example.com>\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 0 "an autolink does not hide the next heading" "Pull request body sections OK." \
    run_check "${autolink}"

br_only=$'## Why\n\n<br>\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 1 "a section whose only content is a br tag is empty" "section 'Why' is empty." \
    run_check "${br_only}"

bom_body=$'\xef\xbb\xbf'"$(filled_body)"
expect_out 0 "a leading UTF-8 BOM does not hide Why" "Pull request body sections OK." \
    run_check "${bom_body}"

nbsp_only="$(replace_section "${filled}" "Why" $'\xc2\xa0')"
expect_out 1 "a Why section filled only with NBSP is empty" "section 'Why' is empty." \
    run_check "${nbsp_only}"

nbsp_entity="$(replace_section "${filled}" "Why" '&nbsp;')"
expect_out 1 "a Why section filled only with an nbsp entity is empty" "section 'Why' is empty." \
    run_check "${nbsp_entity}"

nbsp_decimal="$(replace_section "${filled}" "Why" '&#0160;')"
expect_out 1 "a Why section filled only with a decimal nbsp entity is empty" "section 'Why' is empty." \
    run_check "${nbsp_decimal}"

nbsp_upper="$(replace_section "${filled}" "Why" '&NBSP;')"
expect_out 0 "an unknown NBSP entity still fills Why" "Pull request body sections OK." \
    run_check "${nbsp_upper}"

zwsp_only="$(replace_section "${filled}" "Why" $'\xe2\x80\x8b')"
expect_out 1 "a Why section filled only with a zero-width space is empty" "section 'Why' is empty." \
    run_check "${zwsp_only}"

nbsp_in_prose="$(replace_section "${filled}" "Why" $'Need a briefing.\xc2\xa0')"
expect_out 0 "NBSP beside real prose still fills Why" "Pull request body sections OK." \
    run_check "${nbsp_in_prose}"

long_tail="$(filled_body)"$'\n'"$(printf 'padding line\n%.0s' {1..4000})"
expect_out 0 "a long filled body still passes" "Pull request body sections OK." \
    run_check "${long_tail}"

tight_headings=$'## Why\n\nReason.\n## What changed\n\nChanged.\n## Scope\n\nIn.\n## Blast Radius\n\nCI.\n## Verification\n\nRan.\n## Review\n\nLooked.\n'
expect_out 0 "a section keeps its last line when the next heading follows immediately" "Pull request body sections OK." \
    run_check "${tight_headings}"

backtick_info=$'```foo`bar\n## Why\n\nReason.\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 0 "a backtick in a fence info string is not a fence" "Pull request body sections OK." \
    run_check "${backtick_info}"

indented_setext=$'  Why\n---\n\nReason.\n\n## What changed\n\nChanged.\n\n## Scope\n\nIn.\n\n## Blast Radius\n\nCI.\n\n## Verification\n\nRan.\n\n## Review\n\nLooked.\n'
expect_out 0 "an indented setext heading still names Why" "Pull request body sections OK." \
    run_check "${indented_setext}"

expect_out 1 "sections out of order" "is out of order." \
    run_check "$(filled_body | awk '
        /^## Why$/ { print "## What changed"; next }
        /^## What changed$/ { print "## Why"; next }
        { print }
    ')"

expect_out 0 "an app account skips the check" "Skipping the body section check for bot author" \
    run_check "" "dependabot[bot]" "Bot"
expect_out 0 "any other app account skips the check" "Skipping the body section check for bot author" \
    run_check "" "some-app[bot]" "Bot"
expect_out 0 "a dependabot login skips the check" "Skipping the body section check for dependabot[bot]." \
    run_check "" "dependabot[bot]" "User"
expect_out 0 "a dependabot/ branch skips the check" "Skipping the body section check for a dependabot/ branch." \
    run_check "" "someone" "User" "dependabot/npm_and_yarn/vite-7.0.1"
expect_out 1 "a user login is checked even when it looks like an app" "is missing." \
    run_check "" "someone" "User"

unset_body() {
    unset PR_BODY
    PR_AUTHOR_TYPE=User "${check}"
}
expect_out 1 "an unset body is missing its sections" "is missing." unset_body

injection_stays_literal() {
    local marker="${work}/pwned" actual
    rm -f "${marker}"
    PR_BODY="$(filled_body)
\`touch ${marker}\`" \
        PR_AUTHOR_TYPE=User \
        "${check}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 0 ] && [ ! -e "${marker}" ]
}
expect 0 "a command substitution in the body stays literal" injection_stays_literal

body_is_not_logged() {
    local actual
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
    PR_BODY="" \
        PR_AUTHOR="$(printf 'app\n::error::injected')" \
        PR_AUTHOR_TYPE="Bot" \
        "${check}" > "${work}/case.out" 2>&1
    actual=$?
    [ "${actual}" -eq 0 ] || return 1
    if grep -q '^::error::injected' "${work}/case.out"; then
        echo "author was its own workflow command"
        return 1
    fi
    grep -F -q 'Skipping the body section check for bot author app::error::injected' "${work}/case.out"
}
expect 0 "a newline in a bot author cannot forge a command" bot_author_is_one_line

missing_template() {
    local actual dir
    dir="${work}/no-template/scripts"
    mkdir -p "${dir}"
    ln -s "${check}" "${dir}/pr-body-sections-check.sh"
    PR_BODY="$(filled_body)" PR_AUTHOR_TYPE=User \
        "${dir}/pr-body-sections-check.sh" > "${work}/case.out" 2>&1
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
    grep -Fq 'PR_BODY: ${{ github.event.pull_request.body }}' "${workflow}" || return 1
    grep -Fq 'PR_AUTHOR: ${{ github.event.pull_request.user.login }}' "${workflow}" || return 1
    grep -Fq 'PR_AUTHOR_TYPE: ${{ github.event.pull_request.user.type }}' "${workflow}" || return 1
    grep -Fq "startsWith(github.head_ref, 'dependabot/')" "${workflow}" || return 1
    grep -Fq "github.event.pull_request.user.login != 'dependabot[bot]'" "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/pr-body-sections-check.sh' "${workflow}" || return 1
    grep -Fq 'run: .github/scripts/pr-body-sections-check.test.sh' "${workflow}" || return 1
    grep -Fq 'pr-body-sections-check.test.sh' "${gate}" || return 1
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
expect 0 "the workflow pins its action, reruns on edited, skips Dependabot, and gates the test" \
    workflow_is_locked

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the pull request body section checks failed"
    exit 1
fi

echo "the pull request body section check holds on all ${cases} cases"
