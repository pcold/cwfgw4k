#!/usr/bin/env bash
# Drives bin/ticket-worktree against a local origin, with npm and curl stubbed, so no case needs
# the network.
set -uo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(cd "$(mktemp -d)" && pwd -P)"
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
  fi
}

mkdir -p "${work}/stubs"
cat > "${work}/stubs/npm" <<'EOF'
#!/usr/bin/env bash
echo "$PWD npm $*" >> "${CTL}/npm.calls"
EOF
cat > "${work}/stubs/curl" <<'EOF'
#!/usr/bin/env bash
echo "curl $*" >> "${CTL}/curl.calls"
echo '{"data":{"issue":{"branchName":"me/cwf-9-from_linear"}}}'
EOF
chmod +x "${work}/stubs/npm" "${work}/stubs/curl"
export PATH="${work}/stubs:${PATH}"

# fixture <name>: ${work}/<name>/clone, cloned from ${work}/<name>/origin, which then moves on.
fixture() {
  local root="${work}/$1"
  export CTL="${root}/ctl"
  mkdir -p "${root}/origin/ui" "${CTL}"
  echo '{}' > "${root}/origin/ui/package-lock.json"
  git -C "${root}/origin" init -q -b main
  git -C "${root}/origin" add -A
  git -C "${root}/origin" -c user.name=t -c user.email=t@t commit -qm one
  git clone -q "${root}/origin" "${root}/clone"
  git -C "${root}/origin" -c user.name=t -c user.email=t@t commit -q --allow-empty -m two
  mkdir -p "${root}/clone/bin"
  cp "${repo_root}/bin/ticket-worktree" "${root}/clone/bin/"
  clone="${root}/clone"
  origin_main="$(git -C "${root}/origin" rev-parse HEAD)"
  unset LINEAR_API_KEY
}

runs=0
worktree() {
  out="${CTL}/out.$((++runs))"
  (cd "${clone}" && bin/ticket-worktree "$@") > "${out}" 2>&1
  status=$?
}

exited() { [[ "${status}" -eq "$1" ]]; }
says() { grep -qF -- "$1" "${out}"; }
on_branch() { [[ "$(git -C "$1" branch --show-current)" == "$2" ]]; }
no_branches() { [[ "$(git -C "${clone}" branch --list '*/*')" == "" ]]; }
at_latest_main() { [[ "$(git -C "$1" rev-parse HEAD)" == "${origin_main}" ]]; }

fixture created
worktree CWF-7 --branch me/cwf-7-fix_the-thing
check "a ticket's worktree is created" exited 0
check "beside the clone by default" test -d "${work}/created/cwf-7"
check "_ in Linear's name becomes -" on_branch "${work}/created/cwf-7" me/cwf-7-fix-the-thing
check "it branches from origin/main as fetched now, not as cloned" at_latest_main "${work}/created/cwf-7"
untracked() { ! git -C "$1" rev-parse --abbrev-ref '@{upstream}' > /dev/null 2>&1; }
check "the branch does not track origin/main" untracked "${work}/created/cwf-7"
check "it runs npm ci in the worktree's ui/" grep -qxF "${work}/created/cwf-7/ui npm ci" "${CTL}/npm.calls"

fixture extra-ticket
worktree CWF-7 --branch me/cwf-7-follow-up-to-cwf-12-and-cwf-345 --path "${work}/extra-ticket/wt"
check "every other cwf-N is dropped from the slug" on_branch "${work}/extra-ticket/wt" me/cwf-7-follow-up-to-and
check "it says which it dropped" says "dropped cwf-12"

fixture missing-own-ticket
worktree CWF-7 --branch me/tidy-up --path "${work}/missing-own-ticket/wt"
check "a name without the ticket gets it" on_branch "${work}/missing-own-ticket/wt" me/cwf-7-tidy-up

fixture bad-name
worktree CWF-7 --branch 'me/cwf-7-Fix The Thing'
check "a name the branch check would reject is refused" exited 2
check "before any branch is created" no_branches
worktree CWF-7 --branch cwf-7-no-owner
check "a name with no <user>/ prefix is refused" exited 2
worktree CWF-7 --branch me/cwf-7
check "a name with no slug is refused" exited 2

fixture nested
worktree CWF-7 --branch me/cwf-7-x --path "${clone}/worktrees/cwf-7"
check "a path inside the clone is refused" exited 2
check "and nothing is created" no_branches
worktree CWF-7 --branch me/cwf-7-x --path "${work}/nested/elsewhere/../clone/cwf-7"
check "a path that climbs back into the clone is refused" exited 2
ln -s "${clone}" "${work}/nested/link"
worktree CWF-7 --branch me/cwf-7-x --path "${work}/nested/link/cwf-7"
check "a symlink into the clone is refused" exited 2
mkdir -p "${clone}/sub"
(cd "${clone}/sub" && "${clone}/bin/ticket-worktree" CWF-7 --branch me/cwf-7-x --path ../inside) > "${out}" 2>&1
status=$?
check "a relative path inside the clone is refused" exited 2

fixture nested-worktree
git -C "${clone}" worktree add -q --detach "${work}/nested-worktree/linked" origin/main
worktree CWF-7 --branch me/cwf-7-x --path "${work}/nested-worktree/linked/sub"
check "a path inside another worktree of the clone is refused" exited 2
check "it names that worktree" says "inside the worktree at ${work}/nested-worktree/linked"
check "and nothing is created there" no_branches

fixture zero-padded
worktree CWF-07 --branch me/cwf-7-pad --path "${work}/zero-padded/wt"
check "a zero-padded ticket number keeps Linear's own cwf-N" on_branch "${work}/zero-padded/wt" me/cwf-7-pad

fixture no-source
worktree CWF-7
check "with no --branch and no LINEAR_API_KEY it asks for one" exited 2

fixture linear
LINEAR_API_KEY=test-key worktree CWF-9 --path "${work}/linear/wt"
check "with LINEAR_API_KEY it reads gitBranchName from Linear" on_branch "${work}/linear/wt" me/cwf-9-from-linear
check "it asks Linear for the ticket's branchName" grep -qF 'issue(id: \"CWF-9\") { branchName }' "${CTL}/curl.calls"

fixture bad-ticket
worktree 2064 --branch me/cwf-2064-x
check "a ticket that is not CWF-<n> is refused" exited 2

if [[ "${failures}" -ne 0 ]]; then
  echo "::error::${failures} of ${cases} bin/ticket-worktree cases failed"
  exit 1
fi
echo "bin/ticket-worktree holds on all ${cases} cases"
