#!/usr/bin/env bash
#
# The route to the author is a decision over an event, and a weakened one still
# exits zero: it can mention the wrong login, or copy a review body into the
# shell, and nothing in Actions will say so. The cases below drive the planner,
# the API reduction, and the two workflow files.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
planner="${script_dir}/review-feedback-plan.sh"
router="${script_dir}/review-feedback.sh"
event_workflow="${repo}/.github/workflows/review-feedback-event.yml"
writer_workflow="${repo}/.github/workflows/review-feedback.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

expect() {
    local wanted="$1" name="$2"
    local actual
    shift 2
    cases=$((cases + 1))
    "$@" >"${work}/output" 2>"${work}/err"
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/err"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

expect_stdout() {
    local name="$1" wanted="$2"
    shift 2
    cases=$((cases + 1))
    if "$@" >"${work}/output" 2>"${work}/err"; then
        if [ "$(cat "${work}/output")" = "${wanted}" ]; then
            echo "ok    ${name}"
        else
            echo "::error::${name}: stdout differed"
            printf 'wanted:\n%s\ngot:\n%s\n' "${wanted}" "$(cat "${work}/output")" | sed 's/^/          /'
            failures=$((failures + 1))
        fi
    else
        echo "::error::${name}: command failed"
        sed 's/^/          /' "${work}/err"
        failures=$((failures + 1))
    fi
}

# expect_file <name> <command>... — command writes the path of a file to compare
# against stdin? Simpler helpers below read files directly.

assert_true() {
    local name="$1"
    shift
    cases=$((cases + 1))
    if "$@"; then
        echo "ok    ${name}"
    else
        echo "::error::${name}"
        failures=$((failures + 1))
    fi
}

plan() {
    printf '%s\n' "$1" | "${planner}"
}

base='{"number":42,"author":"octocat","actor":"reviewer","runCreatedAt":"2026-12-15T18:00:00Z"}'

with_feedback() {
    local reviews="$1" comments="$2"
    jq -nc \
        --argjson reviews "$reviews" \
        --argjson comments "$comments" \
        "${base} + {reviews:\$reviews, comments:\$comments}"
}

review_json() {
    jq -nc \
        --argjson id "$1" \
        --arg user "$2" \
        --arg state "$3" \
        --arg submittedAt "$4" \
        --argjson bodyPresent "$5" \
        '{id:$id, user:$user, state:$state, submittedAt:$submittedAt, bodyPresent:$bodyPresent}'
}

comment_json() {
    local reply="${5:-null}"
    jq -nc \
        --argjson id "$1" \
        --arg user "$2" \
        --argjson reviewId "$3" \
        --arg createdAt "$4" \
        --argjson inReplyTo "$reply" \
        '{id:$id, user:$user, reviewId:$reviewId, inReplyTo:$inReplyTo, createdAt:$createdAt}'
}

inside="2026-12-15T17:50:00Z"
outside="2026-12-15T15:00:00Z"

changes=$(review_json 7 reviewer changes_requested "$inside" false)
commented=$(review_json 8 reviewer commented "$inside" false)
approved_empty=$(review_json 9 reviewer approved "$inside" false)
approved_body=$(review_json 10 reviewer APPROVED "$inside" true)
old=$(review_json 11 reviewer changes_requested "$outside" false)
other_user=$(review_json 12 someone-else changes_requested "$inside" false)
planted=$(jq -nc \
    --arg submittedAt "$inside" \
    '{id:13, user:"reviewer", state:"commented", submittedAt:$submittedAt, bodyPresent:false, body:"PLANT-BODY-TEXT"}')

inline=$(comment_json 20 reviewer 7 "$inside")
reply=$(comment_json 21 reviewer 11 "2026-12-15T17:55:00Z" 4)
other_comment=$(comment_json 22 someone-else 7 "$inside")
relative=$(jq -nc '{id:14, user:"reviewer", state:"changes_requested", submittedAt:"yesterday", bodyPresent:true}')

empty_comments='[]'

expect_stdout "changes requested" \
    '{"number":42,"author":"octocat","dedupKey":"review:7","mustNotMerge":true}' \
    plan "$(with_feedback "[$changes]" "[$inline]")"

expect_stdout "a comment review" \
    '{"number":42,"author":"octocat","dedupKey":"review:8","mustNotMerge":false}' \
    plan "$(with_feedback "[$commented]" "$empty_comments")"

expect_stdout "an approval with no body and no comments" "" \
    plan "$(with_feedback "[$approved_empty]" "$empty_comments")"

expect_stdout "an approval whose body has text" \
    '{"number":42,"author":"octocat","dedupKey":"review:10","mustNotMerge":false}' \
    plan "$(with_feedback "[$approved_body]" "$empty_comments")"

expect_stdout "an approval with inline comments and an empty body" \
    '{"number":42,"author":"octocat","dedupKey":"review:9","mustNotMerge":false}' \
    plan "$(with_feedback "[$approved_empty]" "[$(comment_json 23 reviewer 9 "$inside"),$(comment_json 24 reviewer 9 "$inside")]")"

expect_stdout "a thread reply on an older review" \
    '{"number":42,"author":"octocat","dedupKey":"comment:21","mustNotMerge":false}' \
    plan "$(with_feedback "[$old]" "[$reply]")"

expect_stdout "the author's own review" "" \
    plan "$(jq -nc --argjson reviews "[$changes]" "${base} + {actor:\"octocat\", reviews:\$reviews, comments:[]}")"

expect_stdout "a review outside the window" "" \
    plan "$(with_feedback "[$old]" "$empty_comments")"

expect_stdout "feedback from someone other than the actor" "" \
    plan "$(with_feedback "[$other_user]" "[$other_comment]")"

expect_stdout "a relative timestamp is not parsed" "" \
    plan "$(with_feedback "[$relative]" "$empty_comments")"

expect 2 "an author login that is not safe to mention" \
    plan "$(jq -nc "${base} + {author:\"octo cat\", reviews:[], comments:[]}")"

expect 2 "an actor login that is not safe to compare" \
    plan "$(jq -nc "${base} + {actor:\"rev;id\", reviews:[], comments:[]}")"

planted_out=$(plan "$(with_feedback "[$planted]" "$empty_comments")")
assert_true "a review body is not copied into the decision" \
    bash -c '[ -n "$1" ] && ! printf "%s" "$1" | grep -q "PLANT-BODY-TEXT"' bash "$planted_out"

expect_stdout "an app author is addressed" \
    '{"number":42,"author":"helper[bot]","dedupKey":"review:7","mustNotMerge":true}' \
    plan "$(jq -nc --argjson reviews "[$changes]" "${base} + {author:\"helper[bot]\", reviews:\$reviews, comments:[]}")"

pattern_lines() {
    grep -E '^(login_pattern|number_pattern|dedup_pattern)=' "$1" | sort
}
direct_patterns() {
    diff -q <(pattern_lines "${planner}") <(pattern_lines "${router}") >/dev/null
}
assert_true "planner and router share the safe-token patterns" direct_patterns

# --- gh mock ---

mock_bin="${work}/bin"
mkdir -p "${mock_bin}"
cat >"${mock_bin}/gh" <<'EOF'
#!/usr/bin/env bash
printf '%q ' "$@" >>"${MOCK_DIR}/args"
printf '\n' >>"${MOCK_DIR}/args"
if [ "$1" = pr ]; then
    if [ "$2" = edit ]; then
        [ "${MOCK_ASSIGN_FAIL:-0}" = 1 ] && exit 1
        printf 'edit %s\n' "$*" >>"${MOCK_DIR}/edits"
        exit 0
    fi
    if [ "$2" = comment ]; then
        prev=""
        for arg in "$@"; do
            if [ "$prev" = --body-file ]; then
                cp "$arg" "${MOCK_DIR}/comment-body"
            fi
            prev="$arg"
        done
        printf 'comment\n' >>"${MOCK_DIR}/comments-made"
        exit 0
    fi
    echo "unexpected pr $*" >&2
    exit 1
fi
[ "$1" = api ] || { echo "unexpected $*" >&2; exit 1; }
slurp=0
endpoint=""
for arg in "$@"; do
    [ "$arg" = --slurp ] && slurp=1
    case "$arg" in
        repos/* | user) endpoint="$arg" ;;
    esac
done
fixture=""
case "$endpoint" in
    user) fixture="${MOCK_DIR}/user.json" ;;
    repos/*/pulls) fixture="${MOCK_DIR}/pulls.json" ;;
    repos/*/pulls/*/reviews) fixture="${MOCK_DIR}/reviews.json" ;;
    repos/*/pulls/*/comments) fixture="${MOCK_DIR}/review-comments.json" ;;
    repos/*/issues/*/comments) fixture="${MOCK_DIR}/issue-comments.json" ;;
    repos/*/pulls/*) fixture="${MOCK_DIR}/pull.json" ;;
    *)
        echo "no fixture for ${endpoint}" >&2
        exit 1
        ;;
esac
if [ "$slurp" -eq 1 ]; then
    jq -c '[.]' "$fixture"
else
    cat "$fixture"
fi
EOF
chmod +x "${mock_bin}/gh"

export PATH="${mock_bin}:${PATH}"
export GH_REPO="pcold/cwfgw4k"
export GH_TOKEN="supersecret-token"
export MOCK_ASSIGN_FAIL=0

prepare_mock() {
    MOCK_DIR="${work}/mock-$$-${cases}"
    mkdir -p "${MOCK_DIR}"
    export MOCK_DIR
    : >"${MOCK_DIR}/args"
    printf '%s\n' '{"login":"workflow-token"}' >"${MOCK_DIR}/user.json"
    printf '%s\n' '[]' >"${MOCK_DIR}/issue-comments.json"
    printf '%s\n' '[]' >"${MOCK_DIR}/reviews.json"
    printf '%s\n' '[]' >"${MOCK_DIR}/review-comments.json"
    rm -f "${MOCK_DIR}/comment-body" "${MOCK_DIR}/comments-made" "${MOCK_DIR}/edits"
}

write_event() {
    local pull_requests="$1" branch="$2" conclusion="${3:-success}" event_name="${4:-pull_request_review}"
    jq -nc \
        --argjson pull_requests "$pull_requests" \
        --arg branch "$branch" \
        --arg conclusion "$conclusion" \
        --arg event_name "$event_name" \
        '{
            action: "completed",
            workflow_run: {
                conclusion: $conclusion,
                event: $event_name,
                created_at: "2026-12-15T18:00:00Z",
                actor: {login: "reviewer"},
                head_branch: $branch,
                head_repository: {owner: {login: "pcold"}},
                pull_requests: $pull_requests
            }
        }' >"${work}/event.json"
}

planted_pull='{
  "number": 42,
  "state": "open",
  "title": "PLANT-TITLE",
  "body": "PLANT-BODY-TEXT",
  "user": {"login": "octocat"}
}'

route_changes() {
    prepare_mock
    printf '%s\n' "$planted_pull" >"${MOCK_DIR}/pull.json"
    jq -nc --arg at "$inside" '[{
        id: 7, user: {login: "reviewer"}, state: "CHANGES_REQUESTED",
        submitted_at: $at, body: "PLANT-BODY-TEXT"
    }]' >"${MOCK_DIR}/reviews.json"
    jq -nc --arg at "$inside" '[{
        id: 20, user: {login: "reviewer"}, pull_request_review_id: 7,
        in_reply_to_id: null, created_at: $at, body: "PLANT-BODY-TEXT"
    }]' >"${MOCK_DIR}/review-comments.json"
    write_event '[{"number":42}]' "ada/cwf-1-fix"
    "${router}" route "${work}/event.json"
}

changes_body='@octocat Review feedback on this pull request is waiting on you, the author.

Reply in each thread, then resolve the thread once the point is fixed. This review requests changes, so the pull request must not merge yet: mark it as a draft until the threads are resolved.

<!-- review-feedback:review:7 -->'

expect 0 "route a changes-requested review to the author" route_changes
assert_true "the comment asks the author to reply, resolve, and mark a draft" \
    bash -c '[ "$(cat "$1")" = "$2" ]' bash "${MOCK_DIR}/comment-body" "${changes_body}"
assert_true "one comment covers the review and its inline comments" \
    bash -c '[ "$(wc -l < "$1")" -eq 1 ]' bash "${MOCK_DIR}/comments-made"
assert_true "a review body never reaches the comment or the log" \
    bash -c '! grep -q PLANT-BODY-TEXT "$1" "$2" "$3"' \
    bash "${MOCK_DIR}/comment-body" "${MOCK_DIR}/args" "${work}/output"
assert_true "the token is not written to the log or the comment" \
    bash -c '! grep -q supersecret-token "$1" "$2" "${3:-/dev/null}"' \
    bash "${MOCK_DIR}/comment-body" "${MOCK_DIR}/args" "${work}/err"

# The assign assertion above accepts any login. Pin octocat.
assert_true "assignment uses the author login" \
    grep -q -- "--add-assignee octocat" "${MOCK_DIR}/edits"

collect_strips() {
    # route_changes left the fixtures in place. collect must drop the body.
    "${router}" collect "${work}/event.json"
}
expect_stdout "collect keeps a body flag and drops the body text" \
    "$(jq -nc --arg at "$inside" '{
        number:42, author:"octocat", actor:"reviewer", runCreatedAt:"2026-12-15T18:00:00Z",
        reviews:[{id:7, user:"reviewer", state:"CHANGES_REQUESTED", submittedAt:$at, bodyPresent:true}],
        comments:[{id:20, user:"reviewer", reviewId:7, inReplyTo:null, createdAt:$at}]
    }')" \
    collect_strips

list_route() {
    prepare_mock
    printf '%s\n' "[${planted_pull}]" >"${MOCK_DIR}/pulls.json"
    printf '%s\n' "$planted_pull" >"${MOCK_DIR}/pull.json"
    printf '%s\n' '[]' >"${MOCK_DIR}/reviews.json"
    jq -nc --arg at "$inside" '[{
        id: 21, user: {login: "reviewer"}, pull_request_review_id: 3,
        in_reply_to_id: 4, created_at: $at, body: "PLANT-BODY-TEXT"
    }]' >"${MOCK_DIR}/review-comments.json"
    write_event '[]' "ada/cwf-1-fix" success pull_request_review_comment
    "${router}" route "${work}/event.json"
}

expect 0 "a thread reply is found from the head branch when the event has no pull request" list_route
assert_true "the head query uses owner:branch and does not interpolate it" \
    grep -q 'head=pcold:ada/cwf-1-fix' "${MOCK_DIR}/args"
assert_true "a thread reply does not tell the author the review requested changes" \
    bash -c 'grep -q "If the pull request must not merge yet" "$1" && ! grep -q "requests changes" "$1"' \
    bash "${MOCK_DIR}/comment-body"

dedup() {
    prepare_mock
    printf '%s\n' "$planted_pull" >"${MOCK_DIR}/pull.json"
    jq -nc --arg at "$inside" '[{
        id: 7, user: {login: "reviewer"}, state: "commented",
        submitted_at: $at, body: ""
    }]' >"${MOCK_DIR}/reviews.json"
    jq -nc '[{
        user: {login: "workflow-token"},
        body: "earlier\n<!-- review-feedback:review:7 -->\n"
    }, {
        user: {login: "reviewer"},
        body: "<!-- review-feedback:review:7 -->"
    }]' >"${MOCK_DIR}/issue-comments.json"
    write_event '[{"number":42}]' "ada/cwf-1-fix"
    "${router}" route "${work}/event.json"
}

expect 0 "a marker from the workflow token suppresses a second comment" dedup
assert_true "no second comment is posted" bash -c '[ ! -e "$1" ]' bash "${MOCK_DIR}/comments-made"
assert_true "the existing marker is what suppressed the comment" \
    bash -c 'grep -q "already routed review:7" "$1"' bash "${work}/output"

reviewer_marker() {
    prepare_mock
    printf '%s\n' "$planted_pull" >"${MOCK_DIR}/pull.json"
    jq -nc --arg at "$inside" '[{
        id: 7, user: {login: "reviewer"}, state: "commented",
        submitted_at: $at, body: ""
    }]' >"${MOCK_DIR}/reviews.json"
    jq -nc '[{
        user: {login: "reviewer"},
        body: "<!-- review-feedback:review:7 -->"
    }]' >"${MOCK_DIR}/issue-comments.json"
    write_event '[{"number":42}]' "ada/cwf-1-fix"
    "${router}" route "${work}/event.json"
}
expect 0 "a marker pasted by the reviewer does not suppress the comment" reviewer_marker
assert_true "the comment is posted despite the reviewer's marker" \
    bash -c '[ -s "$1" ]' bash "${MOCK_DIR}/comment-body"

assign_fails() {
    prepare_mock
    export MOCK_ASSIGN_FAIL=1
    printf '%s\n' "$planted_pull" >"${MOCK_DIR}/pull.json"
    jq -nc --arg at "$inside" '[{
        id: 7, user: {login: "reviewer"}, state: "changes_requested",
        submitted_at: $at, body: null
    }]' >"${MOCK_DIR}/reviews.json"
    write_event '[{"number":42}]' "ada/cwf-1-fix"
    "${router}" route "${work}/event.json"
    status=$?
    export MOCK_ASSIGN_FAIL=0
    return "$status"
}

expect 0 "assignment can fail and the comment is still the request" assign_fails
assert_true "the comment is posted when assignment is refused" \
    bash -c '[ -s "$1" ]' bash "${MOCK_DIR}/comment-body"

bad_branch() {
    prepare_mock
    write_event '[]' 'pcold/cwf-$(id)'
    "${router}" route "${work}/event.json"
}

expect 2 "a head branch that is not safe to query is refused" bad_branch
assert_true "the refused branch is not passed to gh" \
    bash -c '! grep -q "cwf-\$(id)" "$1"' bash "${MOCK_DIR}/args"

closed_event() {
    prepare_mock
    write_event '[{"number":42}]' "ada/cwf-1-fix" failure
    "${router}" route "${work}/event.json"
}
expect 0 "a failed triggering run is ignored" closed_event
assert_true "an ignored run does not call gh" \
    bash -c '! grep -q api "$1"' bash "${MOCK_DIR}/args"

author_acted() {
    prepare_mock
    jq '.workflow_run.actor.login = "octocat"' "${work}/event.json" >"${work}/author-event.json" || true
    # closed_event left an event; rewrite fully.
    jq -nc '{
        action: "completed",
        workflow_run: {
            conclusion: "success",
            event: "pull_request_review",
            created_at: "2026-12-15T18:00:00Z",
            actor: {login: "octocat"},
            head_branch: "ada/cwf-1-fix",
            head_repository: {owner: {login: "pcold"}},
            pull_requests: [{number: 42}]
        }
    }' >"${work}/author-event.json"
    printf '%s\n' "$planted_pull" >"${MOCK_DIR}/pull.json"
    jq -nc --arg at "$inside" '[{
        id: 7, user: {login: "octocat"}, state: "commented",
        submitted_at: $at, body: "mine"
    }]' >"${MOCK_DIR}/reviews.json"
    "${router}" route "${work}/author-event.json"
}
expect 0 "the author acting on their own pull request is not notified" author_acted
assert_true "no comment is posted for the author's own review" \
    bash -c '[ ! -e "$1" ]' bash "${MOCK_DIR}/comments-made"

unsafe_plan() {
    prepare_mock
    printf '%s\n' '{"number":42,"author":"octocat","dedupKey":"review:1;touch","mustNotMerge":false}' \
        | "${router}" apply
}
expect 2 "apply refuses a dedup key that is not safe" unsafe_plan
assert_true "a refused plan does not comment" \
    bash -c '[ ! -e "$1" ]' bash "${MOCK_DIR}/comments-made"

bot_plan() {
    prepare_mock
    printf '%s\n' '{"number":42,"author":"helper[bot]","dedupKey":"review:3","mustNotMerge":false}' \
        | "${router}" apply
}
expect 0 "apply mentions an app author without the [bot] suffix" bot_plan
assert_true "the mention drops [bot] and the assignee keeps it" \
    bash -c 'grep -q "^@helper " "$1" && ! grep -q "@helper\[bot\]" "$1" && grep -q "helper\[bot\]" "$2"' \
    bash "${MOCK_DIR}/comment-body" "${MOCK_DIR}/edits"

# Workflow files. The event half is untrusted on a fork; the writer is not.
assert_true "the event workflow requests no permissions" \
    grep -qx 'permissions: {}' "${event_workflow}"
assert_true "the event workflow triggers on a submitted review and a created diff comment" \
    bash -c 'grep -q "pull_request_review:" "$1" \
        && grep -q "pull_request_review_comment:" "$1" \
        && grep -q "submitted" "$1" \
        && grep -q "created" "$1"' \
    bash "${event_workflow}"
assert_true "the event workflow does not check out or take a token" \
    bash -c '! grep -q "checkout\|GH_TOKEN\|secrets\.\|pull_request_target\|head_sha" "$1"' \
    bash "${event_workflow}"

writer_permissions=$(awk '
    /^permissions:/ {p=1; print; next}
    p && /^[^ ]/ {exit}
    p && /^ *[^ ]/ {print}
' "${writer_workflow}")
expected_permissions="$(printf '%s\n' 'permissions:' '  contents: read' '  issues: write' '  pull-requests: write')"
assert_true "the writer workflow's permissions are contents read, issues write, pull-requests write" \
    bash -c '[ "$1" = "$2" ]' bash "${writer_permissions}" "${expected_permissions}"

event_name=$(awk '/^name: /{print substr($0, 7); exit}' "${event_workflow}")
assert_true "the writer runs after the event workflow and only on success" \
    bash -c 'grep -q "workflows: \[\"$1\"\]" "$2" && grep -q "conclusion == '\''success'\''" "$2"' \
    bash "${event_name}" "${writer_workflow}"
assert_true "the writer checks out github.sha with credentials unpersisted and the checkout action pinned" \
    bash -c 'grep -q "actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1" "$1" \
        && grep -q "ref: \${{ github.sha }}" "$1" \
        && grep -q "persist-credentials: false" "$1"' \
    bash "${writer_workflow}"
assert_true "the writer does not check out a pull request or download an artifact" \
    bash -c '! grep -Eq "head_sha|refs/pull|pull_request_target|download-artifact|github.event.pull_request" "$1"' \
    bash "${writer_workflow}"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the review-feedback checks failed"
    exit 1
fi

echo "review-feedback holds on all ${cases} cases"
