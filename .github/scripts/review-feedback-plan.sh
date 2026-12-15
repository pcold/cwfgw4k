#!/usr/bin/env bash
#
# Which review feedback to hand back to the pull request author. One JSON object
# on stdin, one JSON object per line on stdout, no network. A login or a key
# that is not safe to place in a comment is rejected rather than escaped.
#
# `date -d` accepts relative expressions, so a timestamp has to be an absolute
# UTC stamp before it is parsed. The window is the gap between the review and
# the privileged job that runs after it; an older review was its own run.

set -euo pipefail

login_pattern='^[A-Za-z0-9]([A-Za-z0-9-]{0,37}[A-Za-z0-9])?(\[bot\])?$'
number_pattern='^[1-9][0-9]*$'
dedup_pattern='^(review|comment):[1-9][0-9]*$'
stamp_pattern='^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]+)?Z$'

# The privileged job starts after the review event. Two hours covers a queued
# run; fifteen minutes covers a stamp that lands slightly after the run.
window_seconds=7200
skew_seconds=900

fail() {
    echo "::error::$*" >&2
    exit 2
}

input=$(cat)
printf '%s' "$input" | jq -e . >/dev/null 2>&1 || fail "planner input is not JSON"

number=$(jq -r '.number // empty' <<<"$input")
author=$(jq -r '.author // empty' <<<"$input")
actor=$(jq -r '.actor // empty' <<<"$input")
run_created_at=$(jq -r '.runCreatedAt // empty' <<<"$input")
[[ "$number" =~ $number_pattern ]] || fail "pull request number is not safe"
[[ "$author" =~ $login_pattern ]] || fail "author login is not safe to mention"
[[ "$actor" =~ $login_pattern ]] || fail "actor login is not safe to compare"
[[ "$run_created_at" =~ $stamp_pattern ]] || fail "run time is not an absolute UTC stamp"
jq -e '.reviews | type == "array"' <<<"$input" >/dev/null || fail "reviews is not an array"
jq -e '.comments | type == "array"' <<<"$input" >/dev/null || fail "comments is not an array"

run_epoch=$(date -u -d "$run_created_at" +%s 2>/dev/null) || fail "run time did not parse"
lower_bound=$((run_epoch - window_seconds))
upper_bound=$((run_epoch + skew_seconds))

lower() {
    printf '%s' "$1" | tr '[:upper:]' '[:lower:]'
}

author_l=$(lower "$author")
actor_l=$(lower "$actor")
if [ "$author_l" = "$actor_l" ]; then
    exit 0
fi

in_window() {
    local stamp="$1" epoch
    [[ "$stamp" =~ $stamp_pattern ]] || return 1
    epoch=$(date -u -d "$stamp" +%s 2>/dev/null) || return 1
    [ "$epoch" -ge "$lower_bound" ] && [ "$epoch" -le "$upper_bound" ]
}

keys=()
declare -A must_not_merge=()

add_key() {
    local key="$1" merge="$2"
    [[ "$key" =~ $dedup_pattern ]] || fail "dedup key is not safe"
    if [ -z "${must_not_merge[$key]+x}" ]; then
        keys+=("$key")
        must_not_merge["$key"]=$merge
    elif [ "$merge" = true ]; then
        must_not_merge["$key"]=true
    fi
}

while IFS= read -r review; do
    [ -n "$review" ] || continue
    user=$(jq -r '.user // empty' <<<"$review")
    [ "$(lower "$user")" = "$actor_l" ] || continue
    id=$(jq -r '.id // empty' <<<"$review")
    [[ "$id" =~ $number_pattern ]] || continue
    submitted=$(jq -r '.submittedAt // empty' <<<"$review")
    in_window "$submitted" || continue
    state=$(jq -r '.state // empty' <<<"$review" | tr '[:upper:]' '[:lower:]')
    case "$state" in
        changes_requested) add_key "review:${id}" true ;;
        commented) add_key "review:${id}" false ;;
        approved)
            if jq -e '.bodyPresent == true' <<<"$review" >/dev/null; then
                add_key "review:${id}" false
            fi
            ;;
        *) ;;
    esac
done < <(jq -c '.reviews[]?' <<<"$input")

while IFS= read -r comment; do
    [ -n "$comment" ] || continue
    user=$(jq -r '.user // empty' <<<"$comment")
    [ "$(lower "$user")" = "$actor_l" ] || continue
    id=$(jq -r '.id // empty' <<<"$comment")
    [[ "$id" =~ $number_pattern ]] || continue
    created=$(jq -r '.createdAt // empty' <<<"$comment")
    in_window "$created" || continue
    reply_to=$(jq -r '.inReplyTo // empty' <<<"$comment")
    if [[ "$reply_to" =~ $number_pattern ]]; then
        add_key "comment:${id}" false
        continue
    fi
    review_id=$(jq -r '.reviewId // empty' <<<"$comment")
    [[ "$review_id" =~ $number_pattern ]] || continue
    if [ -z "${must_not_merge[review:${review_id}]+x}" ]; then
        add_key "review:${review_id}" false
    fi
done < <(jq -c '.comments[]?' <<<"$input")

if [ "${#keys[@]}" -eq 0 ]; then
    exit 0
fi

for key in "${keys[@]}"; do
    jq -nc \
        --argjson number "$number" \
        --arg author "$author" \
        --arg dedupKey "$key" \
        --argjson mustNotMerge "${must_not_merge[$key]}" \
        '{number:$number, author:$author, dedupKey:$dedupKey, mustNotMerge:$mustNotMerge}'
done
