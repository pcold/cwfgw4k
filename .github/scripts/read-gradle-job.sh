#!/usr/bin/env bash
#
# The shared workflow's only output is its check name, so whether its job ran Gradle,
# and that run's log, are read back from the API. Only a "Run Gradle" step that GitHub
# lists as skipped counts as a skip: if the shared workflow renames the step, a
# prose-only run fails the bare-task assertion instead of passing unread.

set -uo pipefail

log="${1:-}"

if [ -z "${log}" ] || [ -z "${GITHUB_REPOSITORY:-}" ] || [ -z "${GH_TOKEN:-}" ] || [ -z "${GITHUB_OUTPUT:-}" ] \
    || [ -z "${RUN_ID:-}" ] || [ -z "${RUN_ATTEMPT:-}" ]; then
    echo "usage: GITHUB_REPOSITORY=o/r GH_TOKEN=... GITHUB_OUTPUT=file RUN_ID=n RUN_ATTEMPT=n" \
        "$(basename "$0") <gradle-check.log>" >&2
    exit 2
fi

actions_url="${GITHUB_API_URL:-https://api.github.com}/repos/${GITHUB_REPOSITORY}/actions"

# download <url> <file>. Retries all errors, because GitHub can answer 404 for the log of
# a job that has just ended. To a file, because a retry appends to what stdout already got.
download() {
    curl --silent --show-error --fail --location --retry 5 --retry-delay 3 --retry-all-errors \
        --connect-timeout 10 --max-time 60 -H "Authorization: Bearer ${GH_TOKEN}" --output "$2" "$1"
}

unread() {
    echo "::error::$*, so nothing shows what Gradle ran"
    exit 1
}

raw="$(mktemp)"
trap 'rm -f "${raw}"' EXIT

download "${actions_url}/runs/${RUN_ID}/attempts/${RUN_ATTEMPT}/jobs?per_page=100" "${raw}" \
    || unread "could not list the jobs of run ${RUN_ID}"
job="$(jq -ce 'first(.jobs[] | select(.name | startswith("gradle / ")))' "${raw}")" \
    || unread "run ${RUN_ID} lists no job of the shared Gradle workflow"

if jq -e 'any(.steps[]?; .name == "Run Gradle" and .conclusion == "skipped")' <<<"${job}" > /dev/null; then
    echo "ran=false" >> "${GITHUB_OUTPUT}"
    echo "The Gradle job did not run Gradle."
    exit 0
fi

job_id="$(jq -r '.id' <<<"${job}")"
download "${actions_url}/jobs/${job_id}/logs" "${raw}" || unread "could not read the log of job ${job_id}"
# GitHub puts a timestamp before each line, and the bare-task assertion matches whole lines.
sed -E 's/^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z //' "${raw}" > "${log}"
echo "ran=true" >> "${GITHUB_OUTPUT}"
echo "Read $(grep -c '' "${log}") lines from the log of job ${job_id}."
