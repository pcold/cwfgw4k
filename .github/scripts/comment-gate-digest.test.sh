#!/usr/bin/env bash
#
# A stub `curl` on PATH plays the issue comments API over one comments.json per
# case and logs every call it serves, so each case can assert both the comments
# a pull request ends with and that a run which should write nothing wrote
# nothing.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
commenter="${script_dir}/comment-gate-digest.sh"
marker="$(tr -d '\n' < "${script_dir}/gate-digest-marker")"
api="https://api.test"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

mkdir "${work}/bin"
cat > "${work}/bin/curl" <<'STUB'
#!/usr/bin/env bash
method=GET out=/dev/stdout url="" sent="" fail="" authorized="" connect_timeout="" max_time=""
while [ $# -gt 0 ]; do
    case "$1" in
        -X) method="$2"; shift ;;
        -H) [ "$2" = "Authorization: Bearer ${GH_TOKEN}" ] && authorized=1; shift ;;
        -o) out="$2"; shift ;;
        --data-binary) sent="${2#@}"; shift ;;
        --fail) fail=1 ;;
        --connect-timeout) connect_timeout="$2"; shift ;;
        --max-time) max_time="$2"; shift ;;
        http*) url="$1" ;;
    esac
    shift
done
path="${url#"${STUB_API}"}"
comments="${STUB_STATE}/comments.json"
echo "${method} ${path}" >> "${STUB_STATE}/calls.log"

# Without --fail, real curl writes the error body and exits 0.
answer_error() {
    if [ -n "${fail}" ]; then
        echo "curl: (22) The requested URL returned error: $1" >&2
        exit 22
    fi
    jq -n --arg message "$2" '{message: $message}' > "${out}"
    exit 0
}

if [ -z "${connect_timeout}" ] || [ -z "${max_time}" ]; then
    echo "stub curl: a call without --connect-timeout and --max-time can hang the job" >&2
    exit 2
fi
[ -n "${authorized}" ] || answer_error 401 "Requires authentication"
if grep -qx "${method}" "${STUB_STATE}/refuse" 2>/dev/null; then
    answer_error 403 "Resource not accessible by integration"
fi
case "${method} ${path}" in
    "GET /repos/o/r/issues/7/comments?per_page=100&page="*)
        if [ -f "${STUB_STATE}/answer.json" ]; then
            cp "${STUB_STATE}/answer.json" "${out}"
        else
            jq --argjson page "${path##*page=}" '.[($page - 1) * 100 : $page * 100]' "${comments}" > "${out}"
        fi
        ;;
    "POST /repos/o/r/issues/7/comments")
        jq --slurpfile sent "${sent}" \
            '. + [{id: ((map(.id) | max // 0) + 1), user: {login: "github-actions[bot]"}, body: $sent[0].body}]' \
            "${comments}" > "${comments}.next"
        mv "${comments}.next" "${comments}"
        jq '.[-1]' "${comments}" > "${out}"
        ;;
    "PATCH /repos/o/r/issues/comments/"*)
        jq --argjson id "${path##*/}" --slurpfile sent "${sent}" \
            'map(if .id == $id then .body = $sent[0].body else . end)' "${comments}" > "${comments}.next"
        mv "${comments}.next" "${comments}"
        jq --argjson id "${path##*/}" '.[] | select(.id == $id)' "${comments}" > "${out}"
        ;;
    *) answer_error 404 "Not Found" ;;
esac
STUB
chmod +x "${work}/bin/curl"

failures=0
cases=0

printf '%s\n### gradle check failed\n\nVerdict: "real" %s \\ 100%%\n' "${marker}" "\`failure\`" > "${work}/red.md"
printf '%s\n### gradle check failed\n\nVerdict: host/Gradle trouble.\n' "${marker}" > "${work}/red-again.md"
printf '%s\n### gradle check passed\n\nResolved.\n' "${marker}" > "${work}/green.md"

# seed <case> <comments-json>
seed() {
    mkdir -p "${work}/$1"
    printf '%s' "$2" > "${work}/$1/comments.json"
}

comment() {
    jq -nc --argjson id "$1" --arg login "$2" --arg body "$3" '{id: $id, user: {login: $login}, body: $body}'
}

# post <case> <gate-result> <digest> [pr-number]; each run starts a fresh call log.
post() {
    local state="${work}/$1"
    mkdir -p "${state}"
    [ -f "${state}/comments.json" ] || echo '[]' > "${state}/comments.json"
    rm -f "${state}/calls.log"
    STUB_STATE="${state}" STUB_API="${api}" PATH="${work}/bin:${PATH}" GITHUB_API_URL="${api}" \
        GITHUB_REPOSITORY=o/r GH_TOKEN=token GATE_RESULT="$2" PR_NUMBER="${4-7}" \
        "${commenter}" "$3" > "${state}/output" 2>&1
    echo "$?" > "${state}/status"
}

check() {
    local name="$1" case_name="$2"
    shift 2
    cases=$((cases + 1))
    if "$@"; then
        echo "ok    ${name}"
        return
    fi
    echo "::error::${name}"
    sed 's/^/          /' "${work}/${case_name}/output"
    failures=$((failures + 1))
}

exits() { [ "$(cat "${work}/$1/status")" -eq "$2" ]; }
says() { grep -qF -- "$2" "${work}/$1/output"; }
not_says() { ! says "$@"; }
calls() { [ "$(grep -c -- "$2" "${work}/$1/calls.log" 2>/dev/null)" -eq "$3" ]; }
no_calls() { [ ! -s "${work}/$1/calls.log" ]; }
comments_are() { jq -e "$2" "${work}/$1/comments.json" > /dev/null; }
body_is() {
    jq -e --rawfile want "$3" --argjson at "$2" '.[$at].body == $want' "${work}/$1/comments.json" > /dev/null
}

post pr failure "${work}/red.md"
check "a first red run exits 0" pr exits pr 0
check "a first red run posts one comment" pr calls pr '^POST ' 1
check "it posts the digest byte for byte" pr body_is pr 0 "${work}/red.md"

post pr failure "${work}/red-again.md"
check "a second red run posts nothing new" pr calls pr '^POST ' 0
check "a second red run updates the comment it posted" pr calls pr '^PATCH /repos/o/r/issues/comments/1$' 1
check "the pull request still has one digest" pr comments_are pr 'length == 1'
check "the digest is the second run's" pr body_is pr 0 "${work}/red-again.md"

post pr success "${work}/green.md"
check "a green run after a red one updates the digest" pr calls pr '^PATCH /repos/o/r/issues/comments/1$' 1
check "the digest now says the gate passed" pr body_is pr 0 "${work}/green.md"
check "a green run posts nothing new" pr calls pr '^POST ' 0

post green success "${work}/green.md"
check "a green run with no digest to resolve writes nothing" green calls green '^(POST|PATCH) ' 0
check "a green run with no digest to resolve leaves no comment" green comments_are green 'length == 0'

post push failure "${work}/red.md" ""
check "a push run exits 0" push exits push 0
check "a push run makes no API call at all" push no_calls push
check "a push run does not warn" push not_says push "::warning"

post malformed failure "${work}/red.md" "7/../8"
check "a malformed pull request number warns" malformed says malformed "::warning title=Gate digest not posted::"
check "a malformed pull request number makes no API call" malformed no_calls malformed

seed impostor "[$(comment 1 someone "${marker} not the bot")]"
post impostor failure "${work}/red.md"
check "a marker from another login is never rewritten" impostor comments_are impostor \
    ".[0].body == \"${marker} not the bot\""
check "a marker from another login gets a bot digest beside it" impostor comments_are impostor \
    'length == 2 and .[1].user.login == "github-actions[bot]"'
check "the bot digest beside it is this run's" impostor body_is impostor 1 "${work}/red.md"

seed quoted "[$(comment 1 'github-actions[bot]' "> ${marker} quoted mid-comment")]"
post quoted failure "${work}/red.md"
check "a bot comment that only quotes the marker is not the digest" quoted calls quoted '^PATCH ' 0
check "a bot comment that only quotes the marker gets a digest beside it" quoted comments_are quoted 'length == 2'

seed paged "$(jq -nc --arg marker "${marker}" \
    '[range(1; 151) | {id: ., user: {login: "someone"}, body: "chatter"}]
     | .[120] = {id: 121, user: {login: "github-actions[bot]"}, body: "\($marker) old"}')"
post paged failure "${work}/red.md"
check "a digest past the first hundred comments is found" paged calls paged '&page=2$' 1
check "a digest past the first hundred comments is updated" paged calls paged '^PATCH /repos/o/r/issues/comments/121$' 1
check "a digest past the first hundred comments gets no twin" paged calls paged '^POST ' 0

mkdir -p "${work}/refused" && printf 'GET\nPOST\nPATCH\n' > "${work}/refused/refuse"
post refused failure "${work}/red.md"
check "a refused API call exits 0" refused exits refused 0
check "a refused API call warns" refused says refused "::warning title=Gate digest not posted::"
check "the warning says why" refused says refused "403"

mkdir -p "${work}/fork" && printf 'POST\nPATCH\n' > "${work}/fork/refuse"
post fork failure "${work}/red.md"
check "a fork's refused post still reads the comments first" fork calls fork '^GET ' 1
check "a fork's refused post exits 0" fork exits fork 0
check "a fork's refused post warns why" fork says fork "::warning title=Gate digest not posted::POST"
check "a fork's refused post does not claim it posted" fork not_says fork "Posted"

seed twins "[$(comment 1 'github-actions[bot]' "${marker} first"),$(comment 2 'github-actions[bot]' "${marker} second")]"
post twins failure "${work}/red.md"
check "two bot digests get one update" twins calls twins '^PATCH ' 1
check "two bot digests update the first" twins calls twins '^PATCH /repos/o/r/issues/comments/1$' 1
check "two bot digests leave the second alone" twins comments_are twins ".[1].body == \"${marker} second\""
check "two bot digests get no third" twins calls twins '^POST ' 0

seed otherbot "[$(comment 1 'dependabot[bot]' "${marker} from another bot")]"
post otherbot failure "${work}/red.md"
check "a marker from another bot is never rewritten" otherbot calls otherbot '^PATCH ' 0
check "a marker from another bot gets a digest beside it" otherbot comments_are otherbot \
    'length == 2 and .[1].user.login == "github-actions[bot]"'

post cancelled cancelled "${work}/red.md"
check "a cancelled gate result exits 2" cancelled exits cancelled 2
check "a cancelled gate result makes no API call" cancelled no_calls cancelled

mkdir -p "${work}/shapeless" && echo '{"message": "Moved Permanently"}' > "${work}/shapeless/answer.json"
post shapeless failure "${work}/red.md"
check "an answer that is not a list exits 0" shapeless exits shapeless 0
check "an answer that is not a list warns" shapeless says shapeless "::warning title=Gate digest not posted::"
check "an answer that is not a list posts nothing" shapeless calls shapeless '^POST ' 0

post missing failure "${work}/absent.md"
check "a missing digest file exits 2" missing exits missing 2
check "a missing digest file makes no API call" missing no_calls missing

# wiring <case> <first-line> <sibling-prefix>: check.yml from <first-line> up to the next
# line that opens with <sibling-prefix>, as that case's output.
wiring() {
    mkdir -p "${work}/$1"
    awk -v first="$2" -v sibling="$3" 'index($0, first) == 1 { on = 1; print; next }
        on && index($0, sibling) == 1 { exit } on' "${script_dir}/../workflows/check.yml" > "${work}/$1/output"
}
has_lines() {
    local case_name="$1" line
    shift
    for line in "$@"; do
        grep -Fqx -- "${line}" "${work}/${case_name}/output" || return 1
    done
}
has_timeout() { grep -Eqx '        timeout-minutes: [0-9]+' "${work}/$1/output"; }

wiring checkout '      - uses: actions/checkout@v7' '      - '
check "check.yml leaves no write token in .git/config for the PR's code" checkout has_lines checkout \
    '          persist-credentials: false'

wiring job '  check:' '    steps:'
check "check.yml lets the gate job write its digest comment" job has_lines job '      pull-requests: write'

wiring digest '      - name: Post or resolve the gate digest' '      - '
check "check.yml posts the digest on red, green and prose-only, never failing the gate for it" digest has_lines digest \
    "        if: \${{ !cancelled() && (steps.need.outputs.needed != 'false' || github.event_name == 'pull_request') }}" \
    '        continue-on-error: true' \
    "          GH_TOKEN: \${{ github.token }}" \
    "          GATE_RESULT: \${{ job.status }}" \
    "          PR_NUMBER: \${{ github.event.pull_request.number }}" \
    '          .github/scripts/comment-gate-digest.sh gate-digest.md'
check "check.yml bounds the digest step's time" digest has_timeout digest

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the gate digest comment's behaviour failed"
    exit 1
fi

echo "comment-gate-digest.sh holds on all ${cases} cases"
