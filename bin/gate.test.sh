#!/usr/bin/env bash
# Drives bin/gate in a throwaway clone whose ./gradlew and npm are stubs, so each refusal is
# planted for real: a dirty tree, a formatter rewrite, a tree edited mid-run, a cached :test.
set -uo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

ok() {
  cases=$((cases + 1))
  echo "ok    $1"
}

bad() {
  cases=$((cases + 1))
  failures=$((failures + 1))
  echo "::error::$1"
  [[ -f "${out:-}" ]] && sed 's/^/          /' "${out}"
}

check() {
  local name="$1"
  shift
  if "$@"; then ok "${name}"; else bad "${name}"; fi
}

mkdir -p "${work}/bin"
cat > "${work}/bin/npm" <<'EOF'
#!/usr/bin/env bash
echo "npm $*" >> "${CTL}/npm.calls"
case "$*" in
  ci) mkdir -p node_modules ;;
  "run format") [[ -f "${CTL}/npm-format-rewrites" ]] && echo "reformatted" >> App.tsx ;;
esac
exit 0
EOF
chmod +x "${work}/bin/npm"
export PATH="${work}/bin:${PATH}"

# fixture <name>: a fresh clone at ${work}/<name> on branch me/cwf-1-thing, with a control dir.
fixture() {
  repo="${work}/$1"
  export CTL="${work}/$1.ctl"
  export CWF_GATE_GRADLE_HOME="${work}/$1.gradle-home"
  export CWF_GRADLE_LOCK="${work}/$1.lock"
  mkdir -p "${repo}/bin/lib" "${repo}/.github/scripts" "${repo}/ui" "${repo}/src" "${CTL}"
  cp "${repo_root}/bin/gate" "${repo}/bin/gate"
  cp "${repo_root}/bin/lib/gradle-lock.sh" "${repo}/bin/lib/"
  cp "${repo_root}/.github/scripts/assert-gate-tasks-ran-bare.sh" "${repo}/.github/scripts/"
  printf 'rootProject.name = "fixture"\n\ninclude("detekt-rules")\n' > "${repo}/settings.gradle.kts"
  printf 'build/\nnode_modules/\n' > "${repo}/.gitignore"
  echo '{"lockfileVersion": 3}' > "${repo}/ui/package-lock.json"
  echo 'export {};' > "${repo}/ui/App.tsx"
  echo 'fun main() {}' > "${repo}/src/Main.kt"
  cat > "${repo}/gradlew" <<'EOF'
#!/usr/bin/env bash
echo "$*" >> "${CTL}/gradle.calls"
case " $* " in
  *" ktlintFormat "*)
    [[ -f "${CTL}/ktlint-rewrites" ]] && echo "// reformatted" >> src/Main.kt
    exit 0
    ;;
esac
echo "start $$" >> "${CTL}/order"
mode="$(cat "${CTL}/mode" 2>/dev/null || echo green)"
[[ -f "${CTL}/check-sleep" ]] && sleep "$(cat "${CTL}/check-sleep")"
[[ -f "${CTL}/check-dirties" ]] && echo "// edited mid-gate" >> src/Main.kt
if [[ "${mode}" == compile-red ]]; then
  printf '> Task :compileKotlin\ne: file:///src/Main.kt:1:1 Unresolved reference\n'
  printf '> Task :compileKotlin FAILED\n\nBUILD FAILED in 3s\n'
  exit 1
fi
mkdir -p build/test-results/test detekt-rules/build/test-results/test
echo '<testsuite name="com.example.MainSpec" tests="1" failures="0" time="0.4"/>' \
  > build/test-results/test/TEST-com.example.MainSpec.xml
echo '<testsuite name="com.example.FormSpec" tests="1" failures="0" time="0.2"/>' \
  > detekt-rules/build/test-results/test/TEST-com.example.FormSpec.xml
test_suffix=""
[[ "${mode}" == cached ]] && test_suffix=" FROM-CACHE"
printf '> Task :test%s\n> Task :detekt\n> Task :detektBench\n> Task :detektJooqCodegen\n' "${test_suffix}"
printf '> Task :generateSchemaDump\n> Task :checkSchemaDump\n'
printf '> Task :uiTest\n> Task :uiBuild\n> Task :uiLint\n> Task :uiFormatCheck\n'
printf '> Task :detekt-rules:test\n> Task :detekt-rules:detekt\n'
echo "end $$" >> "${CTL}/order"
case "${mode}" in
  red)
    printf '> Task :test FAILED\n\nBUILD FAILED in 3s\n'
    exit 1
    ;;
  no-build-line) exit 0 ;;
  *) printf '\nBUILD SUCCESSFUL in 3s\n' ;;
esac
EOF
  chmod +x "${repo}/gradlew" "${repo}/bin/gate"
  git -C "${repo}" init -q -b me/cwf-1-thing
  git -C "${repo}" add -A
  git -C "${repo}" -c user.name=t -c user.email=t@t commit -qm init
}

# gate: run the fixture's bin/gate, output in ${out}, exit status in ${status}.
gate() {
  out="${CTL}/out.$((++runs))"
  (cd "${repo}" && bin/gate "$@") > "${out}" 2>&1
  status=$?
}
runs=0

says() { grep -qF -- "$1" "${out}"; }
absent() { ! grep -qF -- "$1" "$2"; }
called() { grep -qF -- "$1" "${CTL}/$2.calls" 2>/dev/null; }
exited() { [[ "${status}" -eq "$1" ]]; }
log_of() { echo "${repo}/.git/cwf-gate/logs/$1.log"; }

fixture green
gate --max-workers=2
tree="$(git -C "${repo}" rev-parse 'HEAD^{tree}')"
check "a green run passes" exited 0
check "it prints the tree it verified" says "PASSED tree ${tree}"
check "it runs check with --rerun-tasks and the given args" called "check --rerun-tasks --max-workers=2" gradle
every_call_has_gate_home() { ! grep -v -- "^-g ${CWF_GATE_GRADLE_HOME} " "${CTL}/gradle.calls"; }
check "every gradle call gets the gate home as -g" every_call_has_gate_home
first_call_formats() { head -1 "${CTL}/gradle.calls" | grep -q ktlintFormat; }
check "it runs ktlintFormat before check" first_call_formats
check "it runs the UI formatter" called "npm run format" npm
check "it writes the log to a per-branch path" grep -qF "BUILD SUCCESSFUL" "$(log_of me_cwf-1-thing)"
check "a first gate runs npm ci" called "npm ci" npm

: > "${CTL}/npm.calls"
gate
check "an unchanged package-lock skips npm ci" absent "npm ci" "${CTL}/npm.calls"
echo '{"lockfileVersion": 3, "x": 1}' > "${repo}/ui/package-lock.json"
git -C "${repo}" -c user.name=t -c user.email=t@t commit -qam "bump lock"
gate
check "a changed package-lock runs npm ci again" called "npm ci" npm

echo red > "${CTL}/mode"
gate
echo green > "${CTL}/mode"
gate
check "the next run overwrites the branch's log" absent "BUILD FAILED" "$(log_of me_cwf-1-thing)"
git -C "${repo}" checkout -qb me/cwf-2-other
gate
check "another branch gets its own log" test -f "$(log_of me_cwf-2-other)"

fixture dirty
echo "// uncommitted" >> "${repo}/src/Main.kt"
gate
check "a dirty tree is refused" exited 3
check "a dirty tree never reaches gradle" test ! -f "${CTL}/gradle.calls"

fixture untracked
touch "${repo}/src/New.kt"
gate
check "an untracked file is refused as dirt" exited 3

fixture ktlint-rewrite
touch "${CTL}/ktlint-rewrites"
gate
check "a ktlintFormat rewrite stops the gate" exited 4
check "it names the rewritten file" says "src/Main.kt"
check "a formatter rewrite never reaches check" absent check "${CTL}/gradle.calls"

fixture npm-rewrite
touch "${CTL}/npm-format-rewrites"
gate
check "an npm run format rewrite stops the gate" exited 4

fixture changed-mid-gate
touch "${CTL}/check-dirties"
gate
check "a tree edited during check is red" exited 5
check "it says the run verified no commit" says "the tree changed during the gate"

fixture cached
echo cached > "${CTL}/mode"
gate
check "a :test FROM-CACHE is red even over BUILD SUCCESSFUL" exited 1
check "it says which task did not run bare" says "':test' did not run bare"

fixture red
echo red > "${CTL}/mode"
gate
check "a BUILD FAILED log is red" exited 1
results="$(sed -n 's/^bin\/gate: test results copied to //p' "${out}")"
check "a red run copies the root module's results aside" test -f "${results}/build/test-results/test/TEST-com.example.MainSpec.xml"
check "a red run copies the other modules' results aside" \
  test -f "${results}/detekt-rules/build/test-results/test/TEST-com.example.FormSpec.xml"
timestamped() { [[ "${results}" =~ me_cwf-1-thing-[0-9]{8}T[0-9]{6}$ ]]; }
check "the copy is timestamped" timestamped
check "a red run with no digest script still names the failure" says "RED:"

fixture digest
cat > "${repo}/.github/scripts/summarize-gate.sh" <<'EOF'
#!/usr/bin/env bash
echo "Verdict: STUB"
EOF
chmod +x "${repo}/.github/scripts/summarize-gate.sh"
git -C "${repo}" add -A
git -C "${repo}" -c user.name=t -c user.email=t@t commit -qm "digest"
echo red > "${CTL}/mode"
gate
check "a red run prints the digest when summarize-gate.sh is present" says "Verdict: STUB"

fixture stale-results
mkdir -p "${repo}/build/test-results/test"
printf '<testsuite name="com.example.StaleSpec" tests="1" failures="1" time="0.3">\n<testcase classname="com.example.StaleSpec" name="old">\n<failure message="from an earlier run">\n</testcase>\n' \
  > "${repo}/build/test-results/test/TEST-com.example.StaleSpec.xml"
echo compile-red > "${CTL}/mode"
gate
results="$(sed -n 's/^bin\/gate: test results copied to //p' "${out}")"
check "a red before any test ran does not blame an earlier run's failing XML" absent "StaleSpec" "${out}"
check "it names the build failure instead" says "BUILD FAILED"
check "an earlier run's XML is not copied as this run's" test ! -e "${results}/build/test-results/test/TEST-com.example.StaleSpec.xml"

fixture no-build-line
echo no-build-line > "${CTL}/mode"
gate
check "a log with no BUILD line is red even when gradle exits 0" exited 1

fixture locked
(flock 8 && sleep 2) 8>> "${CWF_GRADLE_LOCK}" &
holder=$!
sleep 0.3
gate
wait "${holder}"
check "a gate waits for a lock another gradle run holds" says "waiting for ${CWF_GRADLE_LOCK}"
check "and still passes once it is free" exited 0

fixture serial
echo 1 > "${CTL}/check-sleep"
(cd "${repo}" && bin/gate > "${CTL}/a.out" 2>&1) &
first=$!
(cd "${repo}" && bin/gate > "${CTL}/b.out" 2>&1) &
second=$!
wait "${first}" "${second}"
never_overlap() { [[ "$(cut -d' ' -f1 "${CTL}/order" | tr '\n' ' ')" == "start end start end " ]]; }
check "two concurrent gates run check one after the other" never_overlap

fixture default-lock
gate --help
check "--help names the machine-wide default lock" says "(default: /tmp/cwf-gradle.lock)"
default_lock() { [[ "$(unset CWF_GRADLE_LOCK && . "${repo_root}/bin/lib/gradle-lock.sh" && gradle_lock_path)" == /tmp/cwf-gradle.lock ]]; }
check "the lock defaults to /tmp/cwf-gradle.lock" default_lock
overridden_lock() { [[ "$(. "${repo_root}/bin/lib/gradle-lock.sh" && gradle_lock_path)" == "${CWF_GRADLE_LOCK}" ]]; }
check "CWF_GRADLE_LOCK overrides it" overridden_lock

no_flock_path="${work}/no-flock-path"
mkdir -p "${no_flock_path}"
IFS=: read -ra path_dirs <<<"${PATH}"
for dir in "${path_dirs[@]}"; do
  for tool in "${dir}"/*; do
    name="${tool##*/}"
    [[ -x "${tool}" && ! -d "${tool}" && "${name}" != flock && ! -e "${no_flock_path}/${name}" ]] &&
      ln -s "${tool}" "${no_flock_path}/${name}"
  done
done

fallback_gate() {
  out="${CTL}/${1:-out.$((++runs))}"
  (cd "${repo}" && PATH="${no_flock_path}" bin/gate) > "${out}" 2>&1
  status=$?
}
lock_dir_gone() { [[ ! -e "${CWF_GRADLE_LOCK}.d" ]]; }
order_is() {
  local got
  got="$(cut -d' ' -f1 "${CTL}/order" | tr '\n' ' ')"
  [[ "${got}" == "$1" ]] || {
    echo "order was: [${got}]"
    return 1
  }
}

fixture fallback
fallback_gate
check "without flock a gate still passes" exited 0
check "it leaves no lock dir behind" lock_dir_gone
check "it never touched the lock file flock would take" test ! -e "${CWF_GRADLE_LOCK}"

fixture fallback-serial
echo 1 > "${CTL}/check-sleep"
fallback_gate a.out &
first=$!
fallback_gate b.out &
second=$!
wait "${first}" "${second}"
check "without flock two concurrent gates run check one after the other" order_is "start end start end "
check "and leave no lock dir behind" lock_dir_gone

fixture fallback-signal
echo 2 > "${CTL}/check-sleep"
out="${CTL}/out.signal"
(cd "${repo}" && PATH="${no_flock_path}" exec bin/gate) > "${out}" 2>&1 &
gate_pid=$!
for _ in $(seq 1 50); do
  [[ -s "${CTL}/order" ]] && break
  sleep 0.1
done
check "the gate holds the lock dir while check runs" test -d "${CWF_GRADLE_LOCK}.d"
kill -TERM "${gate_pid}"
wait "${gate_pid}"
status=$?
check "a TERM gate exits as terminated" exited 143
check "only once the check it was running returned" order_is "start end "
check "and removes the lock dir" lock_dir_gone

fixture fallback-stale
sh -c 'exit 0' &
dead=$!
wait "${dead}"
mkdir "${CWF_GRADLE_LOCK}.d"
echo "${dead}" > "${CWF_GRADLE_LOCK}.d/pid"
fallback_gate
check "a lock dir whose pid is dead is taken over" says "pid ${dead} died holding"
check "and the gate passes" exited 0
check "and removes the lock dir it took over" lock_dir_gone

fixture fallback-stale-race
echo 1 > "${CTL}/check-sleep"
sh -c 'exit 0' &
dead=$!
wait "${dead}"
mkdir "${CWF_GRADLE_LOCK}.d"
echo "${dead}" > "${CWF_GRADLE_LOCK}.d/pid"
fallback_gate a.out &
first=$!
fallback_gate b.out &
second=$!
wait "${first}" "${second}"
check "two gates finding one stale lock dir still run check one after the other" order_is "start end start end "

fixture fallback-live
lock_dir="${CWF_GRADLE_LOCK}.d"
mkdir "${lock_dir}"
(sleep 1.5 && echo "release" >> "${CTL}/order" && rm -rf "${lock_dir}") &
holder=$!
echo "${holder}" > "${lock_dir}/pid"
fallback_gate
wait "${holder}"
check "a gate waits on a lock dir whose pid is alive" says "waiting for ${lock_dir}, held by pid ${holder}"
check "and runs check only after its holder lets go" order_is "release start end "
check "and passes" exited 0

fixture fallback-pidless-stale
mkdir "${CWF_GRADLE_LOCK}.d"
touch -t 200001010000 "${CWF_GRADLE_LOCK}.d"
fallback_gate
check "a lock dir with no pid for over a minute is taken over" says "never wrote its pid died holding"
check "and the gate passes" exited 0
check "and removes the lock dir it took over" lock_dir_gone

fixture fallback-pidless-fresh
lock_dir="${CWF_GRADLE_LOCK}.d"
mkdir "${lock_dir}"
(sleep 1.5 && echo "release" >> "${CTL}/order" && rm -rf "${lock_dir}") &
holder=$!
fallback_gate
wait "${holder}"
check "a gate waits on a fresh lock dir with no pid yet" says "waiting for ${lock_dir}, held by pid ?"
check "and runs check only after its holder lets go" order_is "release start end "

fixture fallback-stale-crowd
sh -c 'exit 0' &
dead=$!
wait "${dead}"
mkdir "${CWF_GRADLE_LOCK}.d"
echo "${dead}" > "${CWF_GRADLE_LOCK}.d/pid"
crowd=()
for name in a b c d; do
  (cd "${repo}" && PATH="${no_flock_path}" timeout 30 bin/gate) > "${CTL}/${name}.out" 2>&1 &
  crowd+=($!)
done
crowd_passed() {
  local gate
  for gate in "${crowd[@]}"; do wait "${gate}" || return 1; done
}
check "four gates finding one stale lock dir all pass" crowd_passed
check "running check one at a time" order_is "start end start end start end start end "
check "and leave no lock dir behind" lock_dir_gone

fixture fallback-signal-at-mkdir
signal_path="${work}/signal-at-mkdir"
mkdir -p "${signal_path}"
cat > "${signal_path}/mkdir" <<SHIM
#!${no_flock_path}/bash
"${no_flock_path}/mkdir" "\$@" || exit
[[ "\$*" != *.lock.d ]] || kill -TERM "\${PPID}"
SHIM
chmod +x "${signal_path}/mkdir"
out="${CTL}/out.signal-at-mkdir"
(cd "${repo}" && PATH="${signal_path}:${no_flock_path}" bin/gate) > "${out}" 2>&1
status=$?
check "a TERM that lands as the gate's mkdir returns exits as terminated" exited 143
check "before running check" test ! -e "${CTL}/order"
check "and removes the lock dir" lock_dir_gone

if [[ "${failures}" -ne 0 ]]; then
  echo "::error::${failures} of ${cases} bin/gate cases failed"
  exit 1
fi
echo "bin/gate holds on all ${cases} cases"
