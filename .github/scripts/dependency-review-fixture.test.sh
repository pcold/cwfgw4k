#!/usr/bin/env bash
#
# The failing case is a version the workflow must reject, queried from OSV
# rather than committed as a manifest. The severity floor is read from the
# workflow, so the two cannot drift.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
workflow="${repo}/.github/workflows/dependency-review.yml"

# Same order as dependency-review-action SEVERITIES. A vulnerability fails
# that action when its index is at or before the configured floor.
severity_rank() {
  case "$1" in
    critical) printf '0\n' ;;
    high) printf '1\n' ;;
    moderate) printf '2\n' ;;
    low) printf '3\n' ;;
    *) printf '99\n' ;;
  esac
}

permissions_body() {
  awk '
    $0 == "permissions:" { grab = 1; next }
    grab && /^[^[:space:]]/ { exit }
    grab && /^[[:space:]]*$/ { next }
    grab {
      sub(/^[[:space:]]+/, "")
      print
    }
  ' "$1"
}

yaml_value() {
  local key="$1"
  awk -v key="${key}:" '$1 == key { print $2; exit }' "${workflow}"
}

if ! command -v jq >/dev/null 2>&1; then
  echo "::error::jq is required" >&2
  exit 1
fi

# A comment may name pull_request_target to say why it is not the trigger.
if ! grep -q '^  pull_request:$' "${workflow}" || grep -Eq '^[[:space:]]*pull_request_target:' "${workflow}"; then
  echo "::error::dependency review must run on pull_request and not pull_request_target" >&2
  exit 1
fi

if [ "$(permissions_body "${workflow}")" != "contents: read" ]; then
  echo "::error::dependency review permissions must be contents: read only" >&2
  exit 1
fi

if ! grep -Eq 'uses: actions/dependency-review-action@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' "${workflow}"; then
  echo "::error::dependency-review-action must be pinned to a commit SHA with a version comment" >&2
  exit 1
fi

if ! grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' "${workflow}"; then
  echo "::error::checkout must be pinned to a commit SHA with a version comment" >&2
  exit 1
fi

if ! grep -q 'dependency-review-fixture.test.sh' "${workflow}"; then
  echo "::error::the workflow must run this fixture" >&2
  exit 1
fi

floor=$(yaml_value fail-on-severity)
floor_rank=$(severity_rank "${floor}")
if [ "${floor_rank}" -eq 99 ]; then
  echo "::error::fail-on-severity must be low, moderate, high, or critical" >&2
  exit 1
fi

scopes=$(yaml_value fail-on-scopes)
for scope in runtime development unknown; do
  case ",${scopes}," in
    *",${scope},"*) ;;
    *)
      echo "::error::fail-on-scopes is missing ${scope} (${scopes})" >&2
      exit 1
      ;;
  esac
done

if [ "$(yaml_value comment-summary-in-pr)" != "never" ]; then
  echo "::error::comment-summary-in-pr must be never; commenting needs pull-requests: write" >&2
  exit 1
fi

if [ "$(yaml_value warn-only)" = "true" ]; then
  echo "::error::warn-only would override fail-on-severity" >&2
  exit 1
fi

if [ "$(yaml_value vulnerability-check)" = "false" ]; then
  echo "::error::vulnerability-check must stay on" >&2
  exit 1
fi

# lodash 4.17.20 is below the fix for GHSA-35jh-r3h4-6jhm. The version lives
# only in this query: a manifest would make the pull request's own review fail.
package=lodash
version=4.17.20
known_ghsa=GHSA-35jh-r3h4-6jhm

if git -C "${repo}" grep -nF "lodash/-/lodash-${version}" -- '*.json' '*.kts' '*.toml' '*.gradle' '*.gradle.kts' >/dev/null 2>&1; then
  echo "::error::${package} ${version} is in a manifest, so the real review would fail" >&2
  exit 1
fi

body=$(mktemp)
trap 'rm -f "${body}"' EXIT
curl -fsS --retry 3 --retry-delay 2 --max-time 30 https://api.osv.dev/v1/query \
  -H 'Content-Type: application/json' \
  -d "{\"package\":{\"name\":\"${package}\",\"ecosystem\":\"npm\"},\"version\":\"${version}\"}" \
  -o "${body}"

known_severity=
while IFS=$'\t' read -r id severity; do
  [ -n "${id}" ] || continue
  if [ "${id}" = "${known_ghsa}" ]; then
    known_severity=$(printf '%s' "${severity}" | tr '[:upper:]' '[:lower:]')
  fi
done < <(jq -r '.vulns[]? | [.id, (.database_specific.severity // "")] | @tsv' "${body}")

if [ -z "${known_severity}" ]; then
  echo "::error::OSV did not report ${known_ghsa} for ${package} ${version}" >&2
  exit 1
fi

known_rank=$(severity_rank "${known_severity}")
if [ "${known_rank}" -eq 99 ]; then
  echo "::error::${known_ghsa} has no usable severity (${known_severity})" >&2
  exit 1
fi

if [ "${known_rank}" -gt "${floor_rank}" ]; then
  echo "::error::${package} ${version} ${known_ghsa} (${known_severity}) is below fail-on-severity ${floor}" >&2
  echo "::error::the action would let that version through" >&2
  exit 1
fi

echo "ok    ${package} ${version} ${known_ghsa} (${known_severity}) meets fail-on-severity ${floor}"
echo "dependency review fixture holds"
