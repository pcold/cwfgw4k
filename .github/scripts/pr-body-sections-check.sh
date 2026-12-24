#!/usr/bin/env bash
#
# The body is untrusted text. It is read from the environment and never
# expanded into a command. A required heading followed only by whitespace,
# HTML comments, thematic breaks, or the template placeholder is empty.

set -euo pipefail
export LC_ALL=C

script_dir="$(cd "$(dirname "$0")" && pwd)"
template_path="${script_dir}/../pull_request_template.md"
required_headings=("Why" "What changed" "Scope" "Blast Radius" "Verification" "Review")

# On each output line, a leading 1 or 2 marks a heading of that level outside
# every list item, and a leading space marks content. The blocks inside a
# blockquote are not parsed.
outline_awk='
function expand_tabs(text,    at) {
    while ((at = index(text, "\t")) > 0)
        text = substr(text, 1, at - 1) substr("    ", 1, 4 - (at - 1) % 4) substr(text, at + 1)
    return text
}
function leading_spaces(text) {
    match(text, /^ */)
    return RLENGTH
}
function emit(text) { print " " text }
function flush_paragraph(    i) {
    for (i = 1; i <= paragraph_lines; i++) emit(paragraph[i])
    paragraph_lines = 0
}
function start_block(leaf) {
    flush_paragraph()
    depth = matched
    open_leaf = leaf
}
function heading(level, title, line) {
    if (depth == 0 && level <= 2) print level title
    else emit(line)
}
function atx_level(text) {
    if (text !~ /^#+( |$)/) return 0
    match(text, /^#+/)
    return RLENGTH <= 6 ? RLENGTH : 0
}
function atx_title(text) {
    sub(/^#+/, "", text); sub(/ +#+$/, "", text); sub(/^ +/, "", text)
    return text
}
function paragraph_title(    i, title) {
    for (i = 1; i <= paragraph_lines; i++) title = title " " substr(paragraph[i], leading_spaces(paragraph[i]) + 1)
    return substr(title, 2)
}
function opens_fence(text) {
    if (!match(text, /^(```+|~~~+)/)) return 0
    if (text ~ /^`/ && index(substr(text, RLENGTH + 1), "`") > 0) return 0
    fence = substr(text, 1, RLENGTH)
    return 1
}
function is_lone_tag(text) {
    return text ~ /^<([a-z][a-z0-9-]*( +[a-z_:][a-z0-9_.:-]*( *= *([^ "\047=<>`]+|\047[^\047]*\047|"[^"]*"))?)* *\/?|\/[a-z][a-z0-9-]* *)>$/
}
function html_leaf(text, in_paragraph) {
    text = tolower(text)
    if (text ~ /^<!--/) return "comment"
    if (text ~ /^<(pre|script|style|textarea)([ >]|$)/) return "raw"
    if (text ~ /^<\/?(address|article|aside|blockquote|body|caption|center|col|colgroup|dd|details|dialog|dir|div|dl|dt|fieldset|figcaption|figure|footer|form|h[1-6]|head|header|hr|html|iframe|legend|li|link|main|menu|nav|ol|optgroup|option|p|param|section|summary|table|tbody|td|tfoot|th|thead|title|tr|track|ul)([ >]|\/>|$)/) return "tag"
    return !in_paragraph && is_lone_tag(text) ? "tag" : ""
}
function outside_comments(text, in_comment,    out, at) {
    while (1) {
        at = index(text, in_comment ? "-->" : "<!--")
        if (!in_comment) out = out (at > 0 ? substr(text, 1, at - 1) : text)
        if (at == 0) { ends_in_comment = in_comment; return out }
        # Keeps the dashes of an opener, because <!--> is a whole comment.
        text = substr(text, at + (in_comment ? 3 : 2))
        in_comment = !in_comment
    }
}
function leaf_closes(text) {
    if (open_leaf == "fence") return leading_spaces(text) < 4 && text ~ /^ *(`+|~+)$/ && index(text, fence) == leading_spaces(text) + 1
    if (open_leaf == "raw") return tolower(text) ~ /<\/(pre|script|style|textarea)>/
    # A line can close one comment and open another, and GitHub hides both.
    if (open_leaf == "comment") return !ends_in_comment
    # GitHub hides a comment in a tag block even past a blank line.
    return text == "" && !ends_in_comment
}
function is_thematic_break(text) {
    gsub(/ /, "", text)
    return text ~ /^(\*\*\*+|---+|___+)$/
}
function cell_count(text) {
    gsub(/\\\|/, "", text); sub(/^ *\|/, "", text); sub(/\| *$/, "", text)
    return gsub(/\|/, "", text) + 1
}
function is_table_delimiter(text) {
    return text ~ /^\|? *:?-+:? *(\| *:?-+:? *)*\|?$/ && cell_count(text) == cell_count(last_text)
}
function content_offset(text, in_paragraph,    marker, spaces) {
    if (!match(text, /^([-+*]|[0-9]+[.)])/) || RLENGTH > 10) return 0
    marker = RLENGTH
    if (in_paragraph && text ~ /^[0-9]/ && text !~ /^0*1[.)]/) return 0
    text = substr(text, marker + 1)
    if (text !~ /^( |$)/) return 0
    if (in_paragraph && text == "") return 0
    spaces = leading_spaces(text)
    return marker + (spaces < 1 || spaces > 4 ? 1 : spaces)
}
function stays_in_item(line, item) {
    # A blank line ends an item that has no content yet, and no other item.
    if (line == "") return !(empty_item && item == depth)
    return leading_spaces(line) >= content_start[item]
}
function read_line(line,    in_paragraph, start, rest, level, leaf, offset, title) {
    matched = 0
    while (matched < depth && stays_in_item(line, matched + 1)) matched++
    empty_item = 0
    # Only a paragraph can continue on a line that is outside its item.
    if (matched < depth && open_leaf != "paragraph") start_block("")
    start = matched > 0 ? content_start[matched] : 0
    rest = substr(line, start + 1)

    if (open_leaf ~ /^(fence|raw|tag|comment)$/) {
        emit(open_leaf ~ /^(tag|comment)$/ ? outside_comments(rest, ends_in_comment) : line)
        if (leaf_closes(rest)) open_leaf = ""
        return
    }
    if (line == "") { start_block(""); emit(""); return }

    in_paragraph = open_leaf == "paragraph" && matched == depth
    while (leading_spaces(rest) < 4) {
        start += leading_spaces(rest)
        rest = substr(line, start + 1)
        if ((level = atx_level(rest)) > 0) { start_block(""); heading(level, atx_title(rest), line); return }
        if (rest ~ /^>/) { start_block(""); emit(line); return }
        if (opens_fence(rest)) { start_block("fence"); emit(line); return }
        if ((leaf = html_leaf(rest, in_paragraph)) != "") {
            start_block(leaf)
            emit(leaf == "raw" ? line : substr(line, 1, start) outside_comments(rest, 0))
            if (leaf_closes(rest)) open_leaf = ""
            return
        }
        if (in_paragraph && rest ~ /^(=+|-+)$/) {
            title = paragraph_title()
            if (depth == 0) paragraph_lines = 0
            start_block("")
            heading(rest ~ /^=/ ? 1 : 2, title, line)
            return
        }
        if (is_thematic_break(rest)) { start_block(""); emit(""); return }
        if ((offset = content_offset(rest, in_paragraph)) == 0) break
        start_block("")
        start += offset
        content_start[++depth] = start
        matched = depth
        in_paragraph = 0
        rest = substr(line, start + 1)
        if (rest == "") { empty_item = 1; emit(line); return }
    }
    if (in_paragraph && leading_spaces(rest) < 4 && is_table_delimiter(rest)) start_block("table")
    if (open_leaf == "table" && leading_spaces(rest) < 4) { emit(line); return }
    if (open_leaf != "paragraph") {
        start_block(leading_spaces(rest) < 4 ? "paragraph" : "")
        if (open_leaf == "") { emit(line); return }
    }
    paragraph[++paragraph_lines] = line
    last_text = rest
}
{
    line = expand_tabs($0); sub(/[[:space:]]+$/, "", line)
    read_line(line)
}
END { flush_paragraph() }
'

one_line() { printf '%s' "$1" | tr -d '\n\r'; }

outline() { printf '%s\n' "$1" | tr -d '\r' | awk "${outline_awk}"; }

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
    printf '%s\n' "$1" \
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

extract_section() {
    printf '%s\n' "$1" | awk -v heading="$2" '
        /^[12]/ { grab = !found && $0 == "2" heading; found = found || grab; next }
        grab { print substr($0, 2) }
    '
}

heading_index() {
    printf '%s\n' "$1" | awk -v heading="$2" '
        !found && $0 == "2" heading { print NR; found = 1 }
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
body_outline="$(outline "${body}")"
template_outline="$(outline "$(cat "${template_path}")")"
previous_index=0
for heading in "${required_headings[@]}"; do
    index="$(heading_index "${body_outline}" "${heading}")"
    if [ -z "${index}" ]; then fail_section "${heading}" "missing"; fi
    if [ "${index}" -le "${previous_index}" ]; then fail_section "${heading}" "out of order"; fi
    previous_index="${index}"
    section="$(canonicalize "$(extract_section "${body_outline}" "${heading}")")"
    placeholder="$(canonicalize "$(extract_section "${template_outline}" "${heading}")")"
    if [ -z "${section}" ] || [ "${section}" = "${placeholder}" ]; then
        fail_section "${heading}" "empty"
    fi
done
echo "Pull request body sections OK."
