#!/usr/bin/env bash
# Drives bin/pr-monitor against a gh stub that answers the way GitHub does: --jq per page, the
# thirty newest PRs unless asked for more, one page unless --paginate.
set -uo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

check() {
  local name="$1"
  shift
  cases=$((cases + 1))
  if "$@"; then
    echo "ok    ${name}"
  else
    failures=$((failures + 1))
    echo "::error::${name}"
    [[ -f "${out:-}" ]] && sed 's/^/          /' "${out}"
    [[ -f "${err:-}" ]] && sed 's/^/          /' "${err}"
  fi
}

mkdir -p "${work}/stubs" "${work}/repo/bin"
cp "${repo_root}/bin/pr-monitor" "${work}/repo/bin/"
git -C "${work}/repo" init -q -b me/cwf-1-x
# A scenario's files live in ${GHS}; ${GHS}/r<round>/ overrides them for one round, and a round
# is one `gh pr list`.
cat > "${work}/stubs/gh" <<'EOF'
#!/usr/bin/env bash
echo "gh $*" >> "${GHS}/calls"
round="$(cat "${GHS}/round" 2>/dev/null || echo 0)"
pick() { if [[ -e "${GHS}/r${round}/$1" ]]; then echo "${GHS}/r${round}/$1"; else echo "${GHS}/$1"; fi; }
jq_filter="" paginate=false limit=30 target=""
args=("$@")
for ((i = 0; i < ${#args[@]}; i++)); do
  case "${args[i]}" in
    --jq) jq_filter="${args[i + 1]}" ;;
    --paginate) paginate=true ;;
    --limit) limit="${args[i + 1]}" ;;
  esac
done
case "$1 $2" in
  "auth status") [[ ! -e "${GHS}/unauthenticated" ]]; exit ;;
  "pr list")
    round=$((round + 1)); echo "${round}" > "${GHS}/round"
    [[ -e "$(pick list.fail)" ]] && exit 1
    jq -r "[.[]] | .[:${limit}] | ${jq_filter}" "$(pick list.json)"; exit ;;
  "pr view")
    case "$*" in
      *"--json state"*) cat "$(pick "state-$3")" 2>/dev/null || echo MERGED; exit ;;
    esac
    [[ -e "$(pick "comments-$3.fail")" ]] && exit 1
    file="$(pick "comments-$3.json")"; [[ -e "${file}" ]] || file="${GHS}/no-comments.json"
    jq -r "${jq_filter}" "${file}"; exit ;;
  "api --paginate" | "api repos/"*)
    for arg in "$@"; do [[ "${arg}" == repos/* ]] && url="${arg}"; done
    case "${url}" in
      */issues/*) name="issue" ;; */pulls/*/comments*) name="inline" ;; */reviews*) name="reviews" ;;
    esac
    pr="$(sed -E 's#.*/(issues|pulls)/([0-9]+)/.*#\2#' <<<"${url}")"
    [[ -e "$(pick "${name}-${pr}.fail")" ]] && exit 1
    file="$(pick "${name}-${pr}.json")"; [[ -e "${file}" ]] || { echo '[]' > "${GHS}/empty.json"; file="${GHS}/empty.json"; }
    if [[ "${paginate}" == true ]]; then jq -r "${jq_filter}" "${file}"; else jq -s -r ".[0] | ${jq_filter}" "${file}"; fi
    exit ;;
esac
echo "gh stub: unhandled $*" >&2
exit 1
EOF
chmod +x "${work}/stubs/gh"
export PATH="${work}/stubs:${PATH}"

scenario() {
  export GHS="${work}/$1"
  mkdir -p "${GHS}"
  state="${GHS}/state"
  echo '{"comments": []}' > "${GHS}/no-comments.json"
  prs 1
}

# The list always includes a dependabot PR the prefix filter has to ignore.
prs() {
  local file="${GHS}/list.json"
  if [[ "${*: -2:1}" == into ]]; then
    mkdir -p "${GHS}/r${*: -1}"
    file="${GHS}/r${*: -1}/list.json"
    set -- "${@:1:$#-2}"
  fi
  {
    printf '[{"number": 900, "headRefName": "dependabot/npm/x"}'
    for n in "$@"; do printf ', {"number": %s, "headRefName": "me/cwf-%s-x"}' "${n}" "${n}"; done
    printf ']\n'
  } > "${file}"
}

# "-" applies to every round. A number applies to one.
put() {
  local dir="${GHS}"
  [[ "$1" == - ]] || dir="${GHS}/r$1"
  mkdir -p "${dir}"
  printf '%s\n' "$3" > "${dir}/$2"
}

# The shape pcold/actions/claude-review posts, between two comments that are not the review.
summary() {
  jq -n --arg body "$1" '{comments: [
    {author: {login: "claude"}, body: "**Verdict: BLOCK** quoted by an @claude session", createdAt: "2026-12-01T09:00:00Z"},
    {author: {login: "github-actions"}, body: ("<!-- claude-review -->\n" + $body), createdAt: "2026-12-01T10:00:00Z"},
    {author: {login: "github-actions"}, body: "<!-- cwf-gate-digest -->\n### gradle check passed", createdAt: "2026-12-01T10:30:00Z"},
    {author: {login: "saba"}, body: "Thanks, looking", createdAt: "2026-12-01T11:00:00Z"}
  ]}'
}
review_of() { summary "Notes: the last run said
**Verdict: BLOCK** at \`fedcba9\`

**Verdict: $1** at \`0123456\`

- DEFECT: 1
- NEEDS JUSTIFICATION: 0
- NIT: 0

Review auth: \`sub\` (Claude subscription)"; }

monitor() {
  out="${GHS}/out" err="${GHS}/err"
  (cd "${work}/repo" && bin/pr-monitor --state "${state}" --interval 0 "$@") > "${out}" 2> "${err}"
  status=$?
}

exited() { [[ "${status}" -eq "$1" ]]; }
says() { grep -qF -- "$1" "${out}"; }
silent_on() { ! grep -qF -- "$1" "${out}"; }
times_said() { [[ "$(grep -cF -- "$1" "${out}")" -eq "$2" ]]; }
stderr_empty() { [[ ! -s "${err}" ]]; }
stamp_in_state() { grep -q "^$1 $2 " "${state}"; }

scenario armed
prs 1 2
monitor --rounds 1
check "it prints one armed line counting only the prefix's PRs" says "armed: 2 PRs"
check "a dependabot PR is never watched" silent_on "#900"
check "an armed run writes nothing to stderr" stderr_empty

scenario wrong-shell
out="${GHS}/out" err="${GHS}/err"
(cd "${work}/repo" && sh bin/pr-monitor --rounds 1) > "${out}" 2>&1
status=$?
check "started under sh it refuses" exited 2
check "it says to use bash" says "run it with bash"

scenario noclobber
put - state "1 - - -"
put - comments-1.json "$(review_of CLEAN)"
out="${GHS}/out" err="${GHS}/err"
(cd "${work}/repo" && env SHELLOPTS=noclobber bin/pr-monitor --state "${state}" --interval 0 --rounds 2) > "${out}" 2> "${err}"
check "an inherited noclobber does not stop the state rewrite" says "PR #1 — Verdict: CLEAN"
check "and refuses no redirect" stderr_empty

scenario bad-numbers
monitor --interval x --rounds 1
check "a non-numeric --interval is refused before it can spin" exited 2
monitor --rounds -3
check "a negative --rounds is refused" exited 2
monitor --rounds 1 --prefix 'a"b'
check "a --prefix that would break the jq string is refused" exited 2

scenario unauthenticated
touch "${GHS}/unauthenticated"
monitor --rounds 1
check "an unauthenticated gh stops it at startup" exited 3
check "before it claims to be armed" silent_on "armed"

scenario first-poll
put 1 list.fail ""
monitor --rounds 1
check "a failed first poll stops it" exited 4
check "without an armed line" silent_on "armed"

scenario first-sight
put - comments-1.json "$(review_of BLOCK)"
monitor --rounds 1
check "a verdict already on the PR at first sight still wakes" says "PR #1 — Verdict: BLOCK — read the review body and triage"

scenario two-word-verdict
put - comments-1.json "$(review_of 'PROCEED WITH JUSTIFICATIONS')"
monitor --rounds 1
check "the verdict is the summary's last, whole" says "PR #1 — Verdict: PROCEED WITH JUSTIFICATIONS"

scenario same-verdict-again
put 1 comments-1.json "$(review_of CLEAN)"
put 2 comments-1.json "$(summary "**Review running** at \`0123456\`")"
put 3 comments-1.json "$(review_of CLEAN)"
monitor --rounds 3
check "a re-review that repeats the verdict wakes again" times_said "Verdict: CLEAN" 2

scenario not-the-review
put - comments-1.json '{"comments": [{"author": {"login": "saba"}, "body": "<!-- claude-review -->\n**Verdict: CLEAN** says me"}]}'
put - issue-1.json '[{"updated_at": "2026-12-01T10:00:00Z"}]'
monitor --rounds 1
check "a verdict outside the CI review's comment is not a verdict" silent_on "Verdict: CLEAN"
check "it is feedback" says "PR #1 — feedback moved with no verdict on it"

scenario edited-in-place
put - issue-1.json '[{"updated_at": "2026-12-01T10:00:00Z"}]'
put - comments-1.json "$(review_of CLEAN)"
put 2 issue-1.json '[{"updated_at": "2026-12-01T12:00:00Z"}]'
put 2 comments-1.json "$(review_of BLOCK)"
monitor --rounds 2
check "a verdict edited in place, one comment throughout, wakes again" says "PR #1 — Verdict: BLOCK"

scenario stamp-collapse
for round in 1 2 3; do put "${round}" issue-1.json "[{\"updated_at\": \"2026-12-01T1${round}:00:00Z\"}]"; done
monitor --rounds 3
check "a run of stamp-only moves wakes once" times_said "feedback moved" 1

scenario verdict-never-collapses
put 1 comments-1.json "$(review_of BLOCK)"
put 2 comments-1.json "$(review_of CLEAN)"
put 3 comments-1.json "$(review_of BLOCK)"
monitor --rounds 3
check "every verdict change wakes" times_said "Verdict:" 3

scenario second-page
printf '[{"updated_at": "2026-12-01T09:00:00Z"}]\n[{"updated_at": "2026-12-01T15:00:00Z"}]\n' > "${GHS}/issue-1.json"
monitor --rounds 1
check "the newest stamp on page two is the stamp" stamp_in_state 1 2026-12-01T15:00:00Z

scenario review-in-progress
put - reviews-1.json '[{"submitted_at": "2026-12-01T10:00:00Z"}, {"submitted_at": null}]'
monitor --rounds 1
check "an in-progress review's null submitted_at is not the stamp" stamp_in_state 1 2026-12-01T10:00:00Z

scenario page-size
put - issue-1.json '[{"updated_at": "2026-12-01T10:00:00Z"}]'
monitor --rounds 1
every_api_call_pages() { ! grep '^gh api' "${GHS}/calls" | grep -v -e '--paginate' -e 'per_page=100' | grep -q .; }
each_api_call_sized() { ! grep '^gh api' "${GHS}/calls" | grep -qv 'per_page=100'; }
check "every api read paginates" every_api_call_pages
check "every api read sets per_page=100" each_api_call_sized

scenario long-open
prs $(seq 1 35)
monitor --rounds 1
check "more than thirty open PRs are all read" says "armed: 35 PRs"

scenario failed-polls
put 2 list.fail ""
put 3 list.fail ""
put 4 list.fail ""
monitor --rounds 4
check "three failed polls running say the queue is not confirmed quiet" \
  says "cannot read the PR list — the queue is NOT confirmed quiet"
check "a failed poll never reads as a merge" silent_on "MERGED"

scenario later-pr
prs 1 2 into 2
put - comments-2.json "$(review_of CLEAN)"
monitor --rounds 2
check "a PR opened after arming joins without re-arming" says "PR #2 — Verdict: CLEAN"

scenario merged
put - comments-1.json "$(review_of CLEAN)"
prs into 2
monitor --rounds 2
check "a PR that leaves the open set reports its state" says "PR #1 MERGED"

scenario closed
put - comments-1.json "$(review_of CLEAN)"
put - state-1 CLOSED
prs into 2
monitor --rounds 2
check "a closed PR says CLOSED, not merged" says "PR #1 CLOSED"

scenario failed-read
put - comments-1.json "$(review_of BLOCK)"
put 2 comments-1.fail ""
put 3 issue-1.fail ""
monitor --rounds 4
check "a failed read neither invents a wake nor forgets the triaged verdict" times_said "PR #1" 1

scenario many-prs
prs 1 2 3
put - comments-2.json "$(review_of CLEAN)"
monitor --rounds 3
three_rows() { [[ "$(grep -c . "${state}")" -eq 3 ]]; }
check "state keeps one row per PR across rounds" three_rows
check "and the rounds write nothing to stderr" stderr_empty

scenario rearm
put - comments-1.json "$(review_of BLOCK)"
monitor --rounds 1
monitor --rounds 1
check "a re-arm resumes from the state file, re-announcing nothing" silent_on "Verdict"

if [[ "${failures}" -ne 0 ]]; then
  echo "::error::${failures} of ${cases} bin/pr-monitor cases failed"
  exit 1
fi
echo "bin/pr-monitor holds on all ${cases} cases"
