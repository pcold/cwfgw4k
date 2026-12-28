#!/usr/bin/env bash
#
# Which events reach the shared review workflow is decided by an expression in
# claude-review.yml that no other test executes. The cases below evaluate the
# workflow's own expressions against event payloads, so a weakened one fails here.
# That a push or an edit starts no review is decided in the shared workflow.

set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
workflow="${repo}/.github/workflows/claude-review.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

# Reads the block-style YAML subset GitHub workflows use here, and evaluates
# GitHub expressions with their documented semantics: && and || return an
# operand, string == is case-insensitive, mismatched types compare as numbers.
cat >"${work}/workflow.py" <<'PY'
import json
import math
import re
import sys


def load(path):
    raw = open(path).read().split("\n")

    def indent(line):
        return len(line) - len(line.lstrip(" "))

    def next_significant(i):
        while i < len(raw) and (raw[i].strip() == "" or raw[i].strip().startswith("#")):
            i += 1
        return i

    def scalar(text):
        text = text.strip()
        if text.startswith("'") and text.endswith("'"):
            return text[1:-1].replace("''", "'")
        if text.startswith('"') and text.endswith('"'):
            return json.loads(text)
        text = re.sub(r"\s+#.*$", "", text)
        if text.startswith("[") and text.endswith("]"):
            return [scalar(item) for item in text[1:-1].split(",") if item.strip()]
        return {"true": True, "false": False, "{}": {}}.get(text, text)

    def block(i, level):
        i = next_significant(i)
        if raw[i].lstrip().startswith("- "):
            items = []
            while True:
                i = next_significant(i)
                if i >= len(raw) or indent(raw[i]) != level or not raw[i].lstrip().startswith("- "):
                    return items, i
                raw[i] = " " * (level + 2) + raw[i].lstrip()[2:]
                value, i = block(i, level + 2)
                items.append(value)
        mapping = {}
        while True:
            i = next_significant(i)
            if i >= len(raw) or indent(raw[i]) != level:
                return mapping, i
            key, _, rest = raw[i].strip().partition(":")
            rest = rest.strip()
            if rest == "" or rest.startswith("#"):
                j = next_significant(i + 1)
                nested = j < len(raw) and (
                    indent(raw[j]) > level or (indent(raw[j]) == level and raw[j].lstrip().startswith("- "))
                )
                if nested:
                    mapping[key], i = block(j, indent(raw[j]))
                else:
                    mapping[key], i = None, i + 1
            elif rest in ("|", ">-"):
                j = i + 1
                while j < len(raw) and (raw[j].strip() == "" or indent(raw[j]) > level):
                    j += 1
                body = raw[i + 1:j]
                while body and body[-1].strip() == "":
                    body.pop()
                base = min(indent(line) for line in body if line.strip())
                lines = [line[base:] for line in body]
                mapping[key] = " ".join(lines) if rest == ">-" else "\n".join(lines) + "\n"
                i = j
            else:
                mapping[key], i = scalar(rest), i + 1

    return block(0, 0)[0]


TOKEN = re.compile(
    r"\s*(?:(?P<str>'(?:[^']|'')*')|(?P<num>\d+)|(?P<op>==|!=|&&|\|\||!|\(|\)|,)"
    r"|(?P<name>[A-Za-z_][\w-]*(?:\.[A-Za-z_][\w\-\[\]]*)*))"
)


def tokenize(text):
    tokens, pos = [], 0
    while pos < len(text.rstrip()):
        match = TOKEN.match(text, pos)
        if not match:
            raise SyntaxError("cannot read expression at: " + text[pos:])
        kind = match.lastgroup
        tokens.append((kind, match.group(kind)))
        pos = match.end()
    return tokens


def truthy(value):
    return value not in (None, False, 0, "")


def as_number(value):
    if value is None:
        return 0
    if isinstance(value, bool):
        return int(value)
    if isinstance(value, (int, float)):
        return value
    try:
        return float(value) if value.strip() else 0
    except ValueError:
        return math.nan


def equal(left, right):
    if isinstance(left, str) and isinstance(right, str):
        return left.lower() == right.lower()
    return as_number(left) == as_number(right)


def as_string(value):
    if value is None:
        return ""
    if isinstance(value, bool):
        return "true" if value else "false"
    return str(value)


def evaluate(text, context, needs_ran=True):
    tokens = tokenize(text)
    pos = [0]

    def peek():
        return tokens[pos[0]][1] if pos[0] < len(tokens) else None

    def take():
        pos[0] += 1
        return tokens[pos[0] - 1]

    def either():
        value = both()
        while peek() == "||":
            take()
            right = both()
            value = value if truthy(value) else right
        return value

    def both():
        value = compare()
        while peek() == "&&":
            take()
            right = compare()
            value = right if truthy(value) else value
        return value

    def compare():
        value = unary()
        if peek() in ("==", "!="):
            operator = take()[1]
            same = equal(value, unary())
            value = same if operator == "==" else not same
        return value

    def unary():
        if peek() == "!":
            take()
            return not truthy(unary())
        return primary()

    def primary():
        kind, text = take()
        if text == "(":
            value = either()
            take()
            return value
        if kind == "str":
            return text[1:-1].replace("''", "'")
        if kind == "num":
            return int(text)
        if text in ("true", "false", "null"):
            return {"true": True, "false": False, "null": None}[text]
        if peek() == "(":
            take()
            args = []
            while peek() != ")":
                args.append(either())
                if peek() == ",":
                    take()
            take()
            if text == "always":
                return True
            if text == "success":
                return needs_ran
            if text == "contains":
                return as_string(args[1]).lower() in as_string(args[0]).lower()
            raise SyntaxError("unsupported function " + text)
        value = context
        for part in text.split("."):
            value = value.get(part) if isinstance(value, dict) else None
        return value

    value = either()
    if pos[0] != len(tokens):
        raise SyntaxError("trailing tokens in: " + text)
    return value


def condition(text, context, needs_ran=True):
    text = text.strip()
    if text.startswith("${{") and text.endswith("}}"):
        text = text[3:-2]
    # GitHub prefixes success() to a condition with no status function.
    if not re.search(r"\b(always|success|failure|cancelled)\(", text):
        text = "success() && (" + text + ")"
    return truthy(evaluate(text, context, needs_ran))


def interpolate(text, context):
    return re.sub(r"\$\{\{(.*?)\}\}", lambda m: as_string(evaluate(m.group(1), context)), text)


def needs(job):
    listed = job.get("needs") or []
    return [listed] if isinstance(listed, str) else listed


def job_runs(name, context):
    job = workflow["jobs"][name]
    needs_ran = all(job_runs(need, context) for need in needs(job))
    return condition(job.get("if", "success()"), context, needs_ran)


def step(job, name):
    return next(s for s in job["steps"] if s.get("name") == name)


workflow = load(sys.argv[1])
command, args = sys.argv[2], sys.argv[3:]
if command == "get":
    value = workflow
    for part in args[0].split("."):
        value = value[part]
    print(value if isinstance(value, str) else json.dumps(value))
    sys.exit(0)
if command == "needs":
    print("\n".join(needs(workflow["jobs"][args[0]])))
    sys.exit(0)
if command == "step":
    print(json.dumps(step(workflow["jobs"][args[0]], args[1]).get(args[2])))
    sys.exit(0)
context = json.load(open(args[0]))
job = workflow["jobs"][args[1]]
if command == "runs":
    sys.exit(0 if job_runs(args[1], context) else 1)
if command == "step-env":
    print(interpolate(step(job, args[2])["env"][args[3]], context))
    sys.exit(0)
sys.exit(2)
PY

query() {
    python3 "${work}/workflow.py" "${workflow}" "$@"
}

# event <name> <event_name> <action> <label|""> <pr number> [actor] [author] [head repository] [actor's account type]
event() {
    jq -n \
        --arg event_name "$2" \
        --arg action "$3" \
        --arg label "$4" \
        --argjson number "$5" \
        --arg actor "${6:-octocat}" \
        --arg author "${7:-octocat}" \
        --arg head_repo "${8:-owner/repo}" \
        --arg sender_type "${9:-User}" \
        '{github: {
            event_name: $event_name,
            repository: "owner/repo",
            actor: $actor,
            event: ({action: $action, sender: {type: $sender_type}, pull_request: {number: $number, user: {login: $author}, head: {repo: {full_name: $head_repo}}}}
                + (if $label == "" then {} else {label: {name: $label}} end))
        }}' >"${work}/$1.json"
}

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

step_value() {
    query step "$1" "$2" "$3" | jq -r .
}

is_true() {
    [ "$1" = true ]
}

has_text() {
    grep -qF -- "$2" <<<"$1"
}

has_line() {
    grep -qxF -- "$2" <<<"$1"
}

event opened pull_request opened "" 7
event reopened pull_request reopened "" 7
event pushed pull_request synchronize "" 7
event edited pull_request edited "" 7
event relabeled pull_request labeled re-review 7
event other_label pull_request labeled bug 7
event bot_acted pull_request opened "" 9 'dependabot[bot]' octocat owner/repo Bot
event bot_authored pull_request reopened "" 9 octocat 'dependabot[bot]'
event from_fork pull_request opened "" 9 octocat octocat octocat/repo
event bot_pushed pull_request synchronize "" 9 'other[bot]' octocat owner/repo Bot
event bot_authored_edited pull_request edited "" 9 octocat 'dependabot[bot]'
event fork_pushed pull_request synchronize "" 9 octocat octocat octocat/repo
event listed_bot pull_request labeled re-review 7 "$(query get env.ALLOWED_BOTS)[bot]" octocat owner/repo Bot
event unlisted_bot pull_request labeled re-review 7 'other[bot]' octocat owner/repo Bot
event suffixless_bot pull_request labeled re-review 7 Copilot octocat owner/repo Bot
event comment issue_comment created "" 7

expect 0 "opening a pull request starts a review" query runs "${work}/opened.json" review
expect 0 "reopening a pull request starts a review" query runs "${work}/reopened.json" review
expect 0 "a push to an open pull request reaches the shared workflow" query runs "${work}/pushed.json" review
expect 0 "an edit to a pull request reaches the shared workflow" query runs "${work}/edited.json" review
expect 0 "adding the re-review label starts a review" query runs "${work}/relabeled.json" review
expect 1 "adding any other label starts no review" query runs "${work}/other_label.json" review
expect 1 "an event Dependabot triggers starts no review" query runs "${work}/bot_acted.json" review
expect 1 "a Dependabot pull request is not reviewed when someone else triggers the event" \
    query runs "${work}/bot_authored.json" review
expect 1 "a pull request from a fork, which gets no credential, starts no review" \
    query runs "${work}/from_fork.json" review
expect 1 "a push by a bot that is not allowed does not reach the shared workflow" \
    query runs "${work}/bot_pushed.json" review
expect 1 "an edit to a Dependabot pull request does not reach the shared workflow" \
    query runs "${work}/bot_authored_edited.json" review
expect 1 "a push to a pull request from a fork does not reach the shared workflow" \
    query runs "${work}/fork_pushed.json" review
expect 1 "a pull request comment starts no automated review" query runs "${work}/comment.json" review
expect 0 "the bot in ALLOWED_BOTS can start a review" query runs "${work}/listed_bot.json" review
expect 1 "any other bot starts no review" query runs "${work}/unlisted_bot.json" review
expect 1 "a bot whose login has no [bot] suffix starts no review" query runs "${work}/suffixless_bot.json" review

triggers=$(query get on.pull_request.types)
for trigger in opened reopened synchronize edited labeled; do
    expect 0 "the workflow is triggered on ${trigger}" has_line "$(jq -r '.[]' <<<"${triggers}")" "${trigger}"
done

expect 0 "the head-review check waits for the review" has_line "$(query needs head-review)" review
expect 0 "a push still runs the head-review check" query runs "${work}/pushed.json" head-review
expect 0 "an edit still runs the head-review check" query runs "${work}/edited.json" head-review
expect 0 "an unrelated label still runs the head-review check" query runs "${work}/other_label.json" head-review
expect 1 "a pull request comment runs no head-review check" query runs "${work}/comment.json" head-review
# shellcheck disable=SC2016 # a workflow expression, not a shell one
expect 0 "the head-review check looks up the pull request's head, not its merge commit" \
    test "$(query step head-review "Has a high-risk head been reviewed?" env | jq -r .HEAD_SHA)" \
    = '${{ github.event.pull_request.head.sha }}'

# shellcheck disable=SC2016 # expanded by the step's shell, not this one
expect 0 "the head-review check runs the script that decides" \
    test "$(query step head-review "Has a high-risk head been reviewed?" run | jq -r .)" \
    = '.github/scripts/review-head-check.sh "$PR_NUMBER" "$HEAD_SHA"'
expect 0 "nothing can skip the head-review step or ignore its failure" \
    is_true "$(query get jobs.head-review | jq '[., (.steps[] | select(.name == "Has a high-risk head been reviewed?"))]
        | (.[1] | has("if") | not) and all(.[]; has("continue-on-error") | not)')"

# shellcheck disable=SC2016 # a workflow expression, not a shell one
expect 0 "the on-demand review allows the same bots" \
    test "$(query get jobs.claude-mention.steps | jq -r '.[] | .with.allowed_bots // empty')" = '${{ env.ALLOWED_BOTS }}'

mention_uses=$(query get jobs.claude-mention.steps | jq -r '.[] | select(.id == "claude") | .uses')
mention_args=$(query get jobs.claude-mention.steps | jq -r '.[] | select(.id == "claude") | .with.claude_args')
mention_log=$(query get jobs.claude-mention.steps | jq -r '.[] | select(.name == "Log the serving model") | .run')

review=$(query get jobs.review)
review_input() {
    jq -r --arg name "$1" '.with[$name] // empty' <<<"${review}"
}
expect 0 "the review tracks the main branch of the shared workflow" \
    test "$(jq -r .uses <<<"${review}")" = "pcold/actions/.github/workflows/claude-review.yml@main"
expect 0 "the review grants the shared workflow exactly these permissions" \
    is_true "$(jq '.permissions == {contents: "write", "pull-requests": "write", "id-token": "write"}' <<<"${review}")"
expect 0 "no name on the review job replaces its id in the check name" \
    is_true "$(jq 'has("name") | not' <<<"${review}")"
expect 0 "the review contract exists" test -f "${repo}/$(review_input contract)"
rule_files=$(review_input rule-files | sed -n 's/^- //p')
for rule_file in .claude/CLAUDE.md src/CLAUDE.md ui/CLAUDE.md; do
    expect 0 "the review reads ${rule_file}" has_line "${rule_files}" "${rule_file}"
done
while read -r rule_file; do
    expect 0 "the rule file ${rule_file} exists" test -f "${repo}/${rule_file}"
done <<<"${rule_files}"
expect 0 "the review is told where declined findings are" \
    has_text "$(review_input instructions)" "\`## Review\` section lists findings that were declined"
expect 0 "the pull request template has the section the review is sent to" \
    grep -qx '## Review' "${repo}/.github/pull_request_template.md"
expect 0 "the on-demand action pin is the commit that installs Claude Code 2.1.357" \
    test "${mention_uses}" = "anthropics/claude-code-action@d5bb3f4e60fb9de377ffdd760488cd5aaa44232a"
expect 1 "no review still asks for Sonnet 5.5" grep -q 'claude-sonnet-5-5' "${workflow}"
expect 0 "the on-demand review asks for Sonnet 5.6" has_text "${mention_args}" "--model claude-sonnet-5-6"
expect 0 "the on-demand review sets effort high" has_text "${mention_args}" "--effort high"
expect 0 "the on-demand review logs the serving model" \
    test "${mention_log}" = ".github/scripts/log-review-model.sh"
expect 0 "the mention job names the action step so its outputs exist" \
    test "$(query get jobs.claude-mention.steps | jq -r '.[] | select(.uses != null and (.uses | test("claude-code-action"))) | .id')" = claude
expect 0 "the mention job logs the serving model after the action" \
    is_true "$(query get jobs.claude-mention.steps | jq '(map(.id == "claude") | index(true))
        < (map(.name == "Log the serving model") | index(true))')"
# shellcheck disable=SC2016 # a workflow expression, not a shell one
expect 0 "the mention job still logs that no model served" \
    test "$(query get jobs.claude-mention.steps | jq -r '.[] | select(.name == "Log the serving model") | .if')" = '${{ always() }}'
# shellcheck disable=SC2016
expect 0 "the mention log step reads the action execution file" \
    test "$(query get jobs.claude-mention.steps | jq -r '.[] | select(.name == "Log the serving model") | .env.EXECUTION_FILE')" = '${{ steps.claude.outputs.execution_file }}'

# runs_before <job> <step name>: the step always runs, and comes before the agent
runs_before() {
    query get "jobs.$1.steps" | jq -e --arg step "$2" '
        (map(.name == $step) | index(true)) as $at
        | $at != null and $at < (map(.id == "claude") | index(true))
        and (.[$at] | has("if") or has("continue-on-error") | not)' >/dev/null
}

expect 1 "an @claude session can still edit files, which the subprocess scrub would refuse" \
    has_text "$(query get env)$(query get jobs.claude-mention)" CLAUDE_CODE_SUBPROCESS_ENV_SCRUB
expect 0 "an @claude session cannot run a program it wrote through a repo hook" \
    is_true "$(query get jobs.claude-mention.steps | jq '.[] | select(.id == "claude") | .with.settings // "{}" | fromjson | .disableAllHooks')"

# auth_state <name> <secret API key> <secret token> <environment API key>
auth_state() {
    jq -n --arg key "$2" --arg token "$3" --arg env_key "$4" \
        '{secrets: ({ANTHROPIC_API_KEY: $key, CLAUDE_CODE_OAUTH_TOKEN: $token} | with_entries(select(.value != ""))),
          env: (if $env_key == "" then {} else {ANTHROPIC_API_KEY: $env_key} end)}' >"${work}/$1.json"
}
auth_state token_only "" a-token ""
auth_state key_only a-key "" ""
auth_state both a-key a-token ""
auth_state key_in_env "" a-token a-key
auth_state neither "" "" ""

# guarded <context> <job>: "<has API key> <has token>" as the guard step gets them
guarded() {
    local key
    for key in HAS_API_KEY HAS_OAUTH_TOKEN; do
        query step-env "${work}/$1.json" "$2" "Check the review credentials" "${key}"
    done | paste -sd ' '
}

agent=$(query get jobs.claude-mention.steps | jq '.[] | select(.id == "claude")')
expect 0 "claude-mention: the agent's file tools are denied all of /proc" \
    has_line "$(jq -r .with.claude_args <<<"${agent}")" '--disallowedTools "Read(//proc/**)"'
expect 0 "claude-mention: the agent starts only after the credentials are checked" \
    runs_before claude-mention "Check the review credentials"
expect 0 "claude-mention: the credential check runs the guard" \
    test "$(step_value claude-mention "Check the review credentials" run)" = .github/scripts/review-auth-guard.sh

expect 0 "claude-mention: the guard sees a lone subscription token" test "$(guarded token_only claude-mention)" = "false true"
expect 0 "claude-mention: the guard sees a lone API key" test "$(guarded key_only claude-mention)" = "true false"
expect 0 "claude-mention: the guard sees both credentials" test "$(guarded both claude-mention)" = "true true"
expect 0 "claude-mention: the guard sees an API key set in the environment" \
    test "$(guarded key_in_env claude-mention)" = "true true"
expect 0 "claude-mention: the guard sees that no credential is set" test "$(guarded neither claude-mention)" = "false false"
# shellcheck disable=SC2016 # workflow expressions, not shell ones
expect 0 "claude-mention: the guard reads the REVIEW_AUTH repository variable" \
    test "$(step_value claude-mention "Check the review credentials" env | jq -r .REVIEW_AUTH)" = '${{ vars.REVIEW_AUTH }}'
# shellcheck disable=SC2016
expect 0 "claude-mention: the action gets the API key the guard checked" \
    test "$(jq -r .with.anthropic_api_key <<<"${agent}")" = '${{ secrets.ANTHROPIC_API_KEY }}'

# The shared workflow checks its own credentials.
# shellcheck disable=SC2016 # workflow expressions, not shell ones
expect 0 "the review pays with the REVIEW_AUTH path" test "$(review_input review-auth)" = '${{ vars.REVIEW_AUTH }}'
expect 0 "the review is offered only the subscription token" \
    is_true "$(jq '.secrets == {CLAUDE_CODE_OAUTH_TOKEN: "${{ secrets.CLAUDE_CODE_OAUTH_TOKEN }}"}' <<<"${review}")"

# A label from a bot the review does not allow starts nothing, so "an app token"
# sends a worker down a dead end.
skill="${repo}/.claude/skills/resolve-reviews/SKILL.md"
expect 1 "no guidance says any app can start a review" grep -qi 'app token' "${workflow}" "${skill}"
expect 0 "the worker guidance names the bots that can start a review" grep -q 'ALLOWED_BOTS' "${skill}"

while read -r script; do
    expect 0 "the workflow runs ${script}, which exists" test -x "${repo}/${script}"
done < <(grep -oE '\.github/scripts/[A-Za-z0-9._-]+' "${workflow}" | sort -u)

echo
echo "${cases} cases, ${failures} failed"
[ "${failures}" -eq 0 ]
