#!/usr/bin/env bash
#
# The workflow's scan and this fixture share gitleaks-scan.sh, so a flag that
# hides findings fails here. The credential is generated in a throwaway
# repository; this file does not contain one.

# No -e: a non-zero scan is a recorded case, not an abort.
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "${script_dir}/../.." && pwd)"
workflow="${repo}/.github/workflows/secret-scan.yml"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0

# aws-access-token matches AKIA plus 16 chars from this alphabet, and drops a
# match that ends in EXAMPLE. Generated here so the tree never contains one.
generate_token() {
  local alphabet token
  alphabet='ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'
  token="AKIA$(LC_ALL=C tr -dc "${alphabet}" </dev/urandom | head -c 16 || true)"
  printf '%s' "${token}"
}

init_repo() {
  local dir="$1"
  git -C "${dir}" init -q
  git -C "${dir}" config user.email fixture@example.com
  git -C "${dir}" config user.name Fixture
  git -C "${dir}" config commit.gpgsign false
  mkdir -p "${dir}/no-hooks"
  git -C "${dir}" config core.hooksPath "${dir}/no-hooks"
}

commit_file() {
  local dir="$1"
  git -C "${dir}" add -A
  git -C "${dir}" commit -q -m fixture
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

pinned_version() {
  awk -F= '/^version=/ { gsub(/[[:space:]]/, "", $2); print $2; exit }' "$1"
}

expect() {
  local wanted="$1" name="$2"
  local actual
  shift 2
  cases=$((cases + 1))
  "$@" >"${work}/output" 2>&1
  actual=$?
  if [ "${actual}" -eq "${wanted}" ]; then
    echo "ok    ${name}"
  else
    echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
    sed 's/^/          /' "${work}/output"
    failures=$((failures + 1))
  fi
}

check() {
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

workflow_is_pull_request_only() {
  # A comment may name pull_request_target to say why it is not the trigger.
  grep -q '^  pull_request:$' "${workflow}" && ! grep -Eq '^[[:space:]]*pull_request_target:' "${workflow}"
}

permissions_are_contents_read() {
  [ "$(permissions_body "${workflow}")" = "contents: read" ]
}

checkout_is_pinned() {
  grep -Eq 'uses: actions/checkout@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$' "${workflow}"
}

checkout_is_full_history() {
  grep -q 'fetch-depth: 0' "${workflow}" && grep -q 'persist-credentials: false' "${workflow}"
}

workflow_uses_scan_script() {
  grep -q 'gitleaks-scan.sh' "${workflow}" && grep -q 'secret-scan.test.sh' "${workflow}"
}

version_matches() {
  [ "$(gitleaks version)" = "${want}" ]
}

cases=0

want=$(pinned_version "${script_dir}/install-gitleaks.sh")
if [ -z "${want}" ]; then
  echo "::error::install-gitleaks.sh has no version pin"
  exit 1
fi

if ! command -v gitleaks >/dev/null 2>&1 || [ "$(gitleaks version 2>/dev/null || true)" != "${want}" ]; then
  if ! "${script_dir}/install-gitleaks.sh" "${work}/bin"; then
    echo "::error::could not install gitleaks ${want}"
    exit 1
  fi
  export PATH="${work}/bin:${PATH}"
fi

check "installed gitleaks is the pinned release" version_matches
check "the workflow is pull_request only" workflow_is_pull_request_only
check "the workflow grants contents: read and nothing else" permissions_are_contents_read
check "checkout is pinned to a commit SHA with a version comment" checkout_is_pinned
check "the checkout is a full history without persisted credentials" checkout_is_full_history
check "the workflow runs the fixture and the history scan" workflow_uses_scan_script

clean="${work}/clean"
mkdir "${clean}"
init_repo "${clean}"
printf 'hello\n' >"${clean}/README.txt"
commit_file "${clean}"
expect 0 "a repository with no credential passes" \
  "${script_dir}/gitleaks-scan.sh" "${clean}"

token=$(generate_token)
while [[ "${token}" == *EXAMPLE ]]; do
  token=$(generate_token)
done
if [[ ! "${token}" =~ ^AKIA[A-Z2-7]{16}$ ]]; then
  echo "::error::could not generate a fixture credential"
  exit 1
fi

dirty="${work}/dirty"
mkdir "${dirty}"
init_repo "${dirty}"
printf 'aws_access_key_id=%s\n' "${token}" >"${dirty}/creds.txt"
commit_file "${dirty}"

cases=$((cases + 1))
scan_out="${work}/dirty-out"
"${script_dir}/gitleaks-scan.sh" "${dirty}" >"${scan_out}" 2>&1
actual=$?
# The raw log is what must not contain the credential. Scrub only when printing.
if grep -qF "${token}" "${scan_out}"; then
  echo "::error::a generated credential fails the scan: gitleaks printed the credential"
  sed "s/${token}/<generated>/g" "${scan_out}" | sed 's/^/          /'
  failures=$((failures + 1))
elif [ "${actual}" -eq 1 ]; then
  echo "ok    a generated credential fails the scan"
else
  echo "::error::a generated credential fails the scan: wanted exit 1, got ${actual}"
  sed "s/${token}/<generated>/g" "${scan_out}" | sed 's/^/          /'
  failures=$((failures + 1))
fi

if [ "${failures}" -ne 0 ]; then
  echo "::error::${failures} case(s) of the secret scan failed"
  exit 1
fi

echo "secret scan holds on all ${cases} cases"
