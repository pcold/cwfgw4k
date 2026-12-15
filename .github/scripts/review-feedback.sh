#!/usr/bin/env bash
#
# The API half of routing review feedback to the pull request author. The
# decision is review-feedback-plan.sh. Review and comment bodies are reduced
# to a boolean here and never become a shell word.
#
# `login_pattern`, `number_pattern` and `dedup_pattern` are duplicated in
# review-feedback-plan.sh. review-feedback.test.sh asserts the copies match.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
planner="${script_dir}/review-feedback-plan.sh"

login_pattern='^[A-Za-z0-9]([A-Za-z0-9-]{0,37}[A-Za-z0-9])?(\[bot\])?$'
number_pattern='^[1-9][0-9]*$'
dedup_pattern='^(review|comment):[1-9][0-9]*$'
repo_pattern='^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$'
branch_pattern='^[A-Za-z0-9._+/-]{1,200}$'
stamp_pattern='^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]+)?Z$'

fail() {
    echo "::error::$*" >&2
    exit 2
}

require_repo() {
    [ -n "${GH_REPO:-}" ] || fail "GH_REPO is unset"
    [[ "$GH_REPO" =~ $repo_pattern ]] || fail "GH_REPO is not an owner/name"
    [[ "$GH_REPO" != *..* ]] || fail "GH_REPO is not an owner/name"
    [ -n "${GH_TOKEN:-}" ] || fail "GH_TOKEN is unset"
}

# One page is a JSON array. --slurp wraps every page in another array.
flatten_pages() {
    jq -c '[.[][]]'
}

reduce_reviews() {
    flatten_pages | jq -c 'map({
        id,
        user: .user.login,
        state,
        submittedAt: .submitted_at,
        bodyPresent: (.body != null and (.body | test("\\S")))
    })'
}

reduce_comments() {
    flatten_pages | jq -c 'map({
        id,
        user: .user.login,
        reviewId: .pull_request_review_id,
        inReplyTo: .in_reply_to_id,
        createdAt: .created_at
    })'
}

# A process substitution would swallow `exit`, and a refused branch would look
# like a head with no pull request. Callers have to use a command substitution.
numbers_from_head() {
    local event="$1" head_owner head_branch listed listed_rows number
    head_owner=$(jq -r '.workflow_run.head_repository.owner.login // empty' "$event")
    head_branch=$(jq -r '.workflow_run.head_branch // empty' "$event")
    [[ "$head_owner" =~ $login_pattern ]] || fail "head owner is not safe to query"
    [[ "$head_owner" != *'[bot]'* ]] || fail "head owner is not safe to query"
    [[ "$head_branch" =~ $branch_pattern ]] || fail "head branch is not safe to query"
    [[ "$head_branch" != *..* && "$head_branch" != *'@{'* && "$head_branch" != -* ]] \
        || fail "head branch is not safe to query"
    listed_rows=$(
        gh api --paginate --slurp --method GET "repos/${GH_REPO}/pulls" \
            -f state=open \
            -f "head=${head_owner}:${head_branch}" \
            -f per_page=20 \
            | flatten_pages \
            | jq -c '.[] | {number}'
    ) || fail "could not list pull requests for the head branch"
    while IFS= read -r listed; do
        [ -n "$listed" ] || continue
        number=$(jq -r '.number' <<<"$listed")
        [[ "$number" =~ $number_pattern ]] || fail "pull request number is not safe"
        printf '%s\n' "$number"
    done <<<"$listed_rows"
}

emit_pr() {
    local number="$1" author="$2" actor="$3" run_created_at="$4"
    local reviews comments
    reviews=$(
        gh api --paginate --slurp "repos/${GH_REPO}/pulls/${number}/reviews" | reduce_reviews
    )
    comments=$(
        gh api --paginate --slurp "repos/${GH_REPO}/pulls/${number}/comments" | reduce_comments
    )
    jq -nc \
        --argjson number "$number" \
        --arg author "$author" \
        --arg actor "$actor" \
        --arg runCreatedAt "$run_created_at" \
        --argjson reviews "$reviews" \
        --argjson comments "$comments" \
        '{number:$number, author:$author, actor:$actor, runCreatedAt:$runCreatedAt, reviews:$reviews, comments:$comments}'
}

collect() {
    local event="$1"
    [ -f "$event" ] || fail "event file is missing"
    require_repo

    local event_name conclusion actor run_created_at
    event_name=$(jq -r '.workflow_run.event // empty' "$event")
    conclusion=$(jq -r '.workflow_run.conclusion // empty' "$event")
    case "$event_name" in
        pull_request_review | pull_request_review_comment) ;;
        *) exit 0 ;;
    esac
    [ "$conclusion" = success ] || exit 0

    actor=$(jq -r '.workflow_run.actor.login // empty' "$event")
    run_created_at=$(jq -r '.workflow_run.created_at // empty' "$event")
    [[ "$actor" =~ $login_pattern ]] || fail "actor login is not safe to compare"
    [[ "$run_created_at" =~ $stamp_pattern ]] || fail "run time is not an absolute UTC stamp"

    local numbers=() number
    while IFS= read -r number; do
        [ -n "$number" ] || continue
        [[ "$number" =~ $number_pattern ]] || fail "pull request number is not safe"
        numbers+=("$number")
    done < <(jq -r '.workflow_run.pull_requests // [] | .[].number | numbers' "$event")

    if [ "${#numbers[@]}" -eq 0 ]; then
        local from_head
        from_head=$(numbers_from_head "$event") || exit $?
        while IFS= read -r number; do
            [ -n "$number" ] || continue
            numbers+=("$number")
        done <<<"$from_head"
    fi

    if [ "${#numbers[@]}" -eq 0 ]; then
        return 0
    fi

    local pr author state
    for number in "${numbers[@]}"; do
        pr=$(gh api "repos/${GH_REPO}/pulls/${number}") || fail "could not read pull request ${number}"
        state=$(jq -r '.state // empty' <<<"$pr")
        [ "$state" = open ] || continue
        author=$(jq -r '.user.login // empty' <<<"$pr")
        [[ "$author" =~ $login_pattern ]] || fail "author login is not safe to mention"
        emit_pr "$number" "$author" "$actor" "$run_created_at"
    done
}

mention_of() {
    local author="$1"
    if [[ "$author" == *'[bot]' ]]; then
        printf '%s' "${author%\[bot\]}"
    else
        printf '%s' "$author"
    fi
}

write_body() {
    local path="$1" mention="$2" dedup_key="$3" must_not_merge="$4"
    local closing marker
    if [ "$must_not_merge" = true ]; then
        closing='This review requests changes, so the pull request must not merge yet:'
        closing+=' mark it as a draft until the threads are resolved.'
    else
        closing='If the pull request must not merge yet, mark it as a draft.'
    fi
    marker="<!-- review-feedback:${dedup_key} -->"
    cat >"$path" <<EOF
@${mention} Review feedback on this pull request is waiting on you, the author.

Reply in each thread, then resolve the thread once the point is fixed. ${closing}

${marker}
EOF
}

already_routed() {
    local number="$1" token_login="$2" marker="$3" raw found
    raw=$(gh api --paginate --slurp "repos/${GH_REPO}/issues/${number}/comments") \
        || fail "could not list conversation comments"
    found=$(jq -r --arg login "$token_login" --arg marker "$marker" \
        '[.[][]] | any(.[]; .user.login == $login and ((.body // "") | index($marker)))' \
        <<<"$raw") || fail "conversation comments were not JSON"
    [ "$found" = true ]
}

apply_one() {
    local line="$1" token_login="$2"
    local number author dedup_key must_not_merge mention marker body status
    number=$(jq -r '.number // empty' <<<"$line")
    author=$(jq -r '.author // empty' <<<"$line")
    dedup_key=$(jq -r '.dedupKey // empty' <<<"$line")
    # `//` treats false as missing, so a boolean has to be read bare.
    must_not_merge=$(jq -r '.mustNotMerge' <<<"$line")
    [[ "$number" =~ $number_pattern ]] || fail "pull request number is not safe"
    [[ "$author" =~ $login_pattern ]] || fail "author login is not safe to mention"
    [[ "$dedup_key" =~ $dedup_pattern ]] || fail "dedup key is not safe"
    [ "$must_not_merge" = true ] || [ "$must_not_merge" = false ] || fail "mustNotMerge is not a boolean"

    mention=$(mention_of "$author")
    marker="<!-- review-feedback:${dedup_key} -->"
    if already_routed "$number" "$token_login" "$marker"; then
        echo "already routed ${dedup_key} on #${number}"
        return 0
    fi

    # A fork author is often not a collaborator, and assignment is then refused.
    # The mention is the request either way.
    if ! gh pr edit "$number" --repo "$GH_REPO" --add-assignee "$author"; then
        echo "could not assign ${author} on #${number}; the comment is the request" >&2
    fi

    body=$(mktemp)
    write_body "$body" "$mention" "$dedup_key" "$must_not_merge"
    set +e
    gh pr comment "$number" --repo "$GH_REPO" --body-file "$body"
    status=$?
    set -e
    rm -f "$body"
    [ "$status" -eq 0 ] || exit "$status"
}

apply() {
    require_repo
    local token_login line
    token_login=$(gh api user | jq -r '.login // empty')
    [[ "$token_login" =~ $login_pattern ]] || fail "token login is not safe to compare"
    while IFS= read -r line || [ -n "${line:-}" ]; do
        [ -n "$line" ] || continue
        apply_one "$line" "$token_login"
    done
}

route() {
    local event="$1" collected plans payload
    [ -f "$event" ] || fail "event file is missing"
    collected=$(mktemp)
    plans=$(mktemp)
    # shellcheck disable=SC2064 # the paths are fixed at this point; they must expand now
    trap "rm -f '$collected' '$plans'" RETURN
    collect "$event" >"$collected"
    if [ ! -s "$collected" ]; then
        echo "no pull request to route"
        return 0
    fi
    while IFS= read -r payload; do
        [ -n "$payload" ] || continue
        printf '%s\n' "$payload" | "$planner" >>"$plans"
    done <"$collected"
    if [ ! -s "$plans" ]; then
        echo "no feedback to route"
        return 0
    fi
    apply <"$plans"
}

case "${1:-}" in
    collect)
        [ $# -eq 2 ] || fail "usage: review-feedback.sh collect <event.json>"
        collect "$2"
        ;;
    apply)
        [ $# -eq 1 ] || fail "usage: review-feedback.sh apply < plan-lines"
        apply
        ;;
    route)
        [ $# -eq 2 ] || fail "usage: review-feedback.sh route <event.json>"
        route "$2"
        ;;
    *)
        fail "usage: review-feedback.sh collect|apply|route"
        ;;
esac
