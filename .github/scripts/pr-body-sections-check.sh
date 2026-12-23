#!/usr/bin/env bash
#
# The body is untrusted text. It is read from the environment and never
# expanded into a command. A required heading followed only by whitespace,
# HTML comments, or the template placeholder is empty.

set -euo pipefail
export LC_ALL=C

script_dir="$(cd "$(dirname "$0")" && pwd)"
template_path="${script_dir}/../pull_request_template.md"
required_headings=("Why" "What changed" "Scope" "Blast Radius" "Verification" "Review")

# Headings inside comments, fences, or type-1 HTML blocks are sample text.
markdown_awk='
function indent_rest(text,    n) {
    n = 0
    while (n < 3 && substr(text, n + 1, 1) == " ") n++
    return substr(text, n + 1)
}
function leading_spaces(text,    n) {
    n = 0
    while (substr(text, n + 1, 1) == " ") n++
    return n
}
function list_content_start(text,    i, digits, ch) {
    i = 0
    while (substr(text, i + 1, 1) == " ") i++
    ch = substr(text, i + 1, 1)
    if (ch == "-" || ch == "*" || ch == "+") {
        i++
    } else {
        digits = 0
        while (substr(text, i + 1, 1) ~ /^[0-9]$/) { i++; digits++ }
        if (digits < 1 || digits > 9) return 0
        ch = substr(text, i + 1, 1)
        if (ch != "." && ch != ")") return 0
        i++
    }
    if (substr(text, i + 1, 1) != " ") return 0
    while (substr(text, i + 1, 1) == " ") i++
    return i
}
function fence_run(text,    rest, ch, n) {
    rest = indent_rest(text); ch = substr(rest, 1, 1)
    if (ch != "`" && ch != "~") return 0
    n = 0
    while (substr(rest, n + 1, 1) == ch) n++
    if (n < 3) return 0
    fence_char = ch; fence_info = substr(rest, n + 1)
    if (ch == "`" && index(fence_info, "`") > 0) return 0
    return n
}
function fence_closes(text,    n, rest) {
    n = fence_run(text)
    if (n < open_len || fence_char != open_char) return 0
    rest = fence_info
    sub(/^[[:space:]]+/, "", rest); sub(/[[:space:]]+$/, "", rest)
    return rest == ""
}
function open_fence(text,    n) {
    n = fence_run(text)
    if (n < 3) return 0
    in_fence = 1; open_char = fence_char; open_len = n
    return 1
}
function html_tag(text,    rest, tag) {
    rest = tolower(indent_rest(text))
    if (substr(rest, 1, 1) != "<") return ""
    rest = substr(rest, substr(rest, 2, 1) == "/" ? 3 : 2)
    tag = rest; sub(/[^a-z0-9].*$/, "", tag)
    return tag
}
function html_mode_for(text,    tag) {
    tag = html_tag(text)
    if (tag == "") return ""
    if (tag == "pre" || tag == "script" || tag == "style" || tag == "textarea") return "close"
    if (tag ~ /^(address|article|aside|blockquote|body|caption|center|col|colgroup|dd|details|dialog|dir|div|dl|dt|fieldset|figcaption|figure|footer|form|h[1-6]|head|header|hr|html|iframe|legend|li|link|main|menu|nav|ol|optgroup|option|p|param|section|summary|table|tbody|td|tfoot|th|thead|title|tr|track|ul)$/) return "blank"
    return ""
}
function atx_title(text,    rest, level) {
    rest = indent_rest(text)
    if (rest !~ /^#+/) return ""
    level = 0
    while (substr(rest, level + 1, 1) == "#") level++
    if (level < 1 || level > 6) return ""
    rest = substr(rest, level + 1)
    if (rest != "" && rest !~ /^[ \t]/) return ""
    sub(/^[ \t]+/, "", rest)
    sub(/[ \t]+#+[ \t]*$/, "", rest)
    atx_level = level
    return rest
}
function setext_level(text,    rest) {
    rest = indent_rest(text)
    if (rest ~ /^=+[ \t]*$/) return 1
    if (rest ~ /^-+[ \t]*$/) return 2
    return 0
}
function skip_block(line) {
    if (html_mode == "close") {
        if (index(tolower(line), "</" html_tag_name) > 0) html_mode = ""
        return 1
    }
    if (html_mode == "blank") {
        if (line ~ /^[[:space:]]*$/) { html_mode = ""; return 0 }
        return 1
    }
    if (in_fence) {
        # A list-item fence ends when a non-blank line leaves the item, even
        # with no closer, so a later heading is still a heading.
        if (list_content_indent > 0 && line !~ /^[[:space:]]*$/ && leading_spaces(line) < list_content_indent) {
            in_fence = 0
            list_content_indent = 0
        } else {
            if (list_content_indent > 0) {
                if (leading_spaces(line) >= list_content_indent && fence_closes(substr(line, list_content_indent + 1))) {
                    in_fence = 0
                    list_content_indent = 0
                }
            } else if (fence_closes(line)) {
                in_fence = 0
            }
            return 1
        }
    }
    list_marker = list_content_start(line)
    if (list_marker > 0 && open_fence(substr(line, list_marker + 1))) {
        list_content_indent = list_marker
        return 1
    }
    if (open_fence(line)) {
        list_content_indent = 0
        return 1
    }
    html_mode = html_mode_for(line)
    if (html_mode != "") {
        html_tag_name = html_tag(line)
        if (html_mode == "close" && index(tolower(line), "</" html_tag_name) > 0) html_mode = ""
        return 1
    }
    return 0
}
'

one_line() { printf '%s' "$1" | tr -d '\n\r'; }

strip_html_comments() {
    awk "${markdown_awk}"'
        BEGIN { in_comment = 0; in_fence = 0; html_mode = ""; list_content_indent = 0 }
        {
            trimmed = $0; sub(/[[:space:]]+$/, "", trimmed)
            if (skip_block(trimmed)) { print; next }
            # GitHub leaves an inline <!-- as text.
            if (!in_comment && indent_rest(trimmed) !~ /^<!--/) { print; next }
            rest = $0; out = ""
            while (length(rest) > 0) {
                if (in_comment) {
                    end = index(rest, "-->")
                    if (end == 0) rest = ""
                    else { rest = substr(rest, end + 3); in_comment = 0 }
                } else {
                    start = index(rest, "<!--")
                    if (start == 0) { out = out rest; rest = "" }
                    else { out = out substr(rest, 1, start - 1); rest = substr(rest, start + 4); in_comment = 1 }
                }
            }
            if (in_comment && length(out) == 0) next
            print out
        }
    '
}

# GitHub renders these as a blank paragraph. LC_ALL=C leaves them outside
# [[:space:]], so a section that holds only one of them would otherwise pass.
strip_blank_marks() {
    sed -e $'s/\xc2\xa0//g' \
        -e $'s/\xe1\x9a\x80//g' \
        -e $'s/\xe2\x80\x80//g' \
        -e $'s/\xe2\x80\x81//g' \
        -e $'s/\xe2\x80\x82//g' \
        -e $'s/\xe2\x80\x83//g' \
        -e $'s/\xe2\x80\x84//g' \
        -e $'s/\xe2\x80\x85//g' \
        -e $'s/\xe2\x80\x86//g' \
        -e $'s/\xe2\x80\x87//g' \
        -e $'s/\xe2\x80\x88//g' \
        -e $'s/\xe2\x80\x89//g' \
        -e $'s/\xe2\x80\x8a//g' \
        -e $'s/\xe2\x80\x8b//g' \
        -e $'s/\xe2\x80\xaf//g' \
        -e $'s/\xe2\x81\x9f//g' \
        -e $'s/\xe3\x80\x80//g' \
        -e $'s/\xef\xbb\xbf//g' \
        -e 's/&nbsp;//g' \
        -e 's/&#0*160;//g' \
        -e 's/&#[Xx]0*[Aa]0;//g'
}

canonicalize() {
    printf '%s\n' "$1" | tr -d '\r' | strip_html_comments \
        | sed -E 's/^[[:space:]]+//; s/[[:space:]]+$//' \
        | strip_blank_marks \
        | awk '/^[[:space:]]*$/ { blanks++; next }
            /^\[\/\/\]: #/ { next }
            /^\[[^]]+\]:/ { next }
            /^\[\^[^]]+\]:/ { next }
            {
                text = $0
                gsub(/<[^>]*>/, "", text)
                if (text ~ /^[[:space:]]*$/) next
                if (started && blanks > 0) print ""
                print
                started = 1
                blanks = 0
            }'
}

normalize_markdown() { printf '%s\n' "$1" | tr -d '\r' | strip_html_comments; }

extract_section() {
    normalize_markdown "$1" | awk -v heading="$2" "${markdown_awk}"'
        BEGIN { grab = 0; done = 0; in_fence = 0; html_mode = ""; list_content_indent = 0; prev = ""; prev_para = 0 }
        {
            if (done) next
            line = $0; sub(/[[:space:]]+$/, "", line)
            if (skip_block(line)) { if (grab && prev != "") print prev; prev = ""; prev_para = 0; if (grab) print; next }
            title = atx_title(line)
            if (title != "" && atx_level <= 2) {
                if (grab) { if (prev != "") print prev; done = 1; next }
                if (atx_level == 2 && title == heading) grab = 1
                prev = ""; prev_para = 0
                next
            }
            if (setext_level(line) > 0 && prev_para) {
                if (grab) { if (prev != "") print prev; done = 1; next }
                if (setext_level(line) == 2 && indent_rest(prev) == heading) grab = 1
                prev = ""; prev_para = 0
                next
            }
            if (grab && prev != "") print prev
            prev = line
            prev_para = (line !~ /^[[:space:]]*$/ && title == "")
        }
        END { if (grab && !done && prev != "") print prev }
    '
}

heading_index() {
    normalize_markdown "$1" | awk -v heading="$2" "${markdown_awk}"'
        BEGIN { found = 0; in_fence = 0; html_mode = ""; list_content_indent = 0; prev = ""; prev_para = 0 }
        {
            if (found) next
            line = $0; sub(/[[:space:]]+$/, "", line)
            if (skip_block(line)) { prev = ""; prev_para = 0; next }
            title = atx_title(line)
            if (title != "" && atx_level == 2 && title == heading) { print NR; found = 1; next }
            if (setext_level(line) == 2 && prev_para && indent_rest(prev) == heading) { print NR - 1; found = 1; next }
            prev = line
            prev_para = (line !~ /^[[:space:]]*$/ && title == "")
        }
    '
}

fail_section() {
    echo "::error::Pull request body section '$(one_line "$1")' is $2."
    echo "::error::Fill every section of .github/pull_request_template.md."
    exit 1
}

if [ "${PR_AUTHOR_TYPE:-}" = "Bot" ]; then
    printf 'Skipping the body section check for bot author %s.\n' "$(one_line "${PR_AUTHOR:-unknown}")"
    exit 0
fi
if [ "${PR_AUTHOR:-}" = "dependabot[bot]" ]; then
    echo "Skipping the body section check for dependabot[bot]."
    exit 0
fi
case "${GITHUB_HEAD_REF:-}" in
    dependabot/*) echo "Skipping the body section check for a dependabot/ branch."; exit 0 ;;
esac

if [ ! -f "${template_path}" ]; then
    echo "::error::Missing pull request template at ${template_path}."
    echo "::error::Cannot tell an unfilled section from a real one without it."
    exit 1
fi

body="${PR_BODY-}"
body="${body#$'\xef\xbb\xbf'}"
template="$(cat "${template_path}")"
previous_index=0
for heading in "${required_headings[@]}"; do
    index="$(heading_index "${body}" "${heading}")"
    if [ -z "${index}" ]; then fail_section "${heading}" "missing"; fi
    if [ "${index}" -le "${previous_index}" ]; then fail_section "${heading}" "out of order"; fi
    previous_index="${index}"
    section="$(canonicalize "$(extract_section "${body}" "${heading}")")"
    placeholder="$(canonicalize "$(extract_section "${template}" "${heading}")")"
    if [ -z "${section}" ] || [ "${section}" = "${placeholder}" ]; then
        fail_section "${heading}" "empty"
    fi
done
echo "Pull request body sections OK."
