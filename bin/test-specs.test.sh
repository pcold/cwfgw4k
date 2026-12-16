#!/usr/bin/env bash
# Drives bin/test-specs in a throwaway clone whose ./gradlew is a stub that writes the JUnit XML a
# real run would, or the XML a filter that matched nothing leaves behind.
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
  fi
}

spec() {
  mkdir -p "${repo}/$(dirname "$1")"
  printf 'package %s\n\nclass %s : FunSpec({\n%s\n    test("x") {}\n})\n' "$2" "$3" "${4:-}" > "${repo}/$1"
}

fixture() {
  repo="${work}/$1"
  export CTL="${work}/$1.ctl"
  export CWF_GRADLE_LOCK="${work}/$1.lock"
  mkdir -p "${repo}/bin/lib" "${CTL}"
  cp "${repo_root}/bin/test-specs" "${repo}/bin/"
  cp "${repo_root}/bin/lib/gradle-lock.sh" "${repo}/bin/lib/"
  printf 'build/\n' > "${repo}/.gitignore"
  echo 'plugins {}' > "${repo}/build.gradle.kts"
  spec src/test/kotlin/com/ex/AlphaSpec.kt com.ex AlphaSpec
  spec src/test/kotlin/com/ex/sweep/SweptSpec.kt com.ex.sweep SweptSpec "    tags(Sweep)"
  spec detekt-rules/src/test/kotlin/com/ex/fm/BetaSpec.kt com.ex.fm BetaSpec
  spec src/test/kotlin/com/ex/a/DupSpec.kt com.ex.a DupSpec
  spec src/test/kotlin/com/ex/b/DupSpec.kt com.ex.b DupSpec
  cat > "${repo}/gradlew" <<'EOF'
#!/usr/bin/env bash
echo "$*" >> "${CTL}/gradle.calls"
case " $* " in
  *" ktlintFormat "*) exit 0 ;;
  *" --tests "*) ;;
  *)
    [[ -f "${CTL}/lint-red" ]] && { echo "BUILD FAILED"; exit 1; }
    echo "BUILD SUCCESSFUL"
    exit 0
    ;;
esac
[[ -f "${CTL}/test-red" ]] && { printf '> Task :test FAILED\nBUILD FAILED\n'; exit 1; }
project=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    :test) project="" ;;
    :*:test) project="${1#:}"; project="${project%:test}"; project="${project//:/\/}/" ;;
    --tests)
      shift
      dir="${project}build/test-results/test"
      mkdir -p "${dir}"
      [[ -f "${CTL}/skip.$1" ]] && { shift; continue; }
      tests="$(cat "${CTL}/tests.$1" 2>/dev/null || echo 2)"
      time="$(cat "${CTL}/time.$1" 2>/dev/null || echo 0.31)"
      echo "<testsuite name=\"$1\" tests=\"${tests}\" skipped=\"0\" failures=\"0\" errors=\"0\" time=\"${time}\">" \
        > "${dir}/TEST-$1.xml"
      ;;
  esac
  shift
done
echo "BUILD SUCCESSFUL"
EOF
  chmod +x "${repo}/gradlew" "${repo}/bin/test-specs"
  git -C "${repo}" init -q -b main
  git -C "${repo}" add -A
  git -C "${repo}" -c user.name=t -c user.email=t@t commit -qm init
}

runs=0
specs() {
  out="${CTL}/out.$((++runs))"
  (cd "${repo}" && bin/test-specs "$@") > "${out}" 2>&1
  status=$?
}

exited() { [[ "${status}" -eq "$1" ]]; }
says() { grep -qF -- "$1" "${out}"; }
absent_from_out() { ! grep -qF -- "$1" "${out}"; }
called() { grep -qxF -- "$1" "${CTL}/gradle.calls"; }
never_called() { [[ ! -s "${CTL}/gradle.calls" ]]; }
nth_call() { [[ "$(sed -n "$1p" "${CTL}/gradle.calls")" == "$2" ]]; }
# A whole task, so the detekt-rules project path is not a lint run.
no_lint_call() { ! grep -qE '(^| )(ktlintCheck|detekt|ktlintKotlinScriptCheck)( |$)' "${CTL}/gradle.calls"; }

union=":detekt-rules:test --tests com.ex.fm.BetaSpec :test --tests com.ex.AlphaSpec --tests com.ex.sweep.SweptSpec --rerun-tasks"

fixture resolve
specs AlphaSpec BetaSpec
check "two named specs pass" exited 0
check "ktlintFormat runs first, as its own invocation" nth_call 1 "ktlintFormat"
check "every spec runs in one --tests union, each under its own project, with --rerun-tasks" nth_call 2 "${union}"
check "a clean tree runs no lint" no_lint_call
check "it reports each spec's count" says "com.ex.fm.BetaSpec: tests=2 time=0.31"

fixture nested
spec nested/child/src/test/kotlin/com/ex/GammaSpec.kt com.ex GammaSpec
specs GammaSpec
check "a two-level project is :nested:child:test" nth_call 2 ":nested:child:test --tests com.ex.GammaSpec :test --tests com.ex.sweep.SweptSpec --rerun-tasks"
check "its TEST xml is read from nested/child/build" says "com.ex.GammaSpec: tests=2 time=0.31"

fixture sweep
specs AlphaSpec -- --max-workers=2
check "a Sweep-tagged spec joins every run" called ":test --tests com.ex.AlphaSpec --tests com.ex.sweep.SweptSpec --rerun-tasks --max-workers=2"

fixture untracked-spec
spec src/test/kotlin/com/ex/NewSpec.kt com.ex NewSpec
spec src/test/kotlin/com/ex/NewSweptSpec.kt com.ex NewSweptSpec "    tags(Sweep)"
specs NewSpec
check "an untracked spec resolves" says "com.ex.NewSpec: tests=2"
check "an untracked Sweep-tagged spec joins the run" says "com.ex.NewSweptSpec: tests=2"

fixture renamed-sweep
spec src/test/kotlin/com/ex/sweep/Census.kt com.ex.sweep CensusSpec "    tags(Sweep)"
specs AlphaSpec
check "a Sweep-tagged file named apart from its class joins the run" says "com.ex.sweep.CensusSpec: tests=2"

fixture two-classes
printf '\nclass OtherSpec : FunSpec({})\n' >> "${repo}/src/test/kotlin/com/ex/sweep/SweptSpec.kt"
specs AlphaSpec
check "a Sweep-tagged file declaring two classes is refused" exited 2
check "it names the file" says "src/test/kotlin/com/ex/sweep/SweptSpec.kt calls tags(Sweep) but declares 2"

fixture deleted-spec
rm "${repo}/src/test/kotlin/com/ex/a/DupSpec.kt"
specs AlphaSpec
check "a tracked spec deleted from the worktree does not break the run" exited 0
check "it prints no grep noise for it" absent_from_out "No such file"

fixture wildcard
specs '*AlphaSpec*'
check "a wildcard is refused" exited 2
check "it says why a wildcard is refused" says "is a wildcard"
check "a refused name never reaches gradle" never_called
specs 'AlphaSpec,BetaSpec'
check "a comma list is refused" exited 2
check "it says why a comma list is refused" says "is a comma list"
specs com.ex.AlphaSpec
check "a qualified name is refused" exited 2
specs AlphaSpec -- --tests com.ex.Other
check "a --tests of the caller's is refused" exited 2
specs AlphaSpec -- '-Dkotest.filter.specs=*Alpha*'
check "a Kotest filter is refused" exited 2
specs AlphaSpec -- --system-prop kotest.filter.tests=adds
check "a Kotest filter passed as --system-prop is refused" exited 2
specs NoSuchSpec
check "a name no test source declares is refused" exited 2
specs DupSpec
check "a name two packages declare is refused" exited 2
check "it names both files" says "src/test/kotlin/com/ex/a/DupSpec.kt src/test/kotlin/com/ex/b/DupSpec.kt"

fixture missing-xml
touch "${CTL}/skip.com.ex.AlphaSpec"
specs AlphaSpec
check "a spec with no TEST xml fails" exited 3
check "it says the filter matched nothing" says "com.ex.AlphaSpec wrote no"

fixture stale-xml
specs AlphaSpec
touch "${CTL}/skip.com.ex.AlphaSpec"
specs AlphaSpec
check "a previous run's TEST xml does not count" exited 3

fixture zero-tests
echo 0 > "${CTL}/tests.com.ex.AlphaSpec"
specs AlphaSpec
check "a spec with tests=0 fails" exited 3

fixture zero-time
echo 0.0 > "${CTL}/time.com.ex.AlphaSpec"
specs AlphaSpec
check "a spec with time=0 fails" exited 3

fixture red
touch "${CTL}/test-red"
specs AlphaSpec
check "a red test run is red" exited 1

fixture kts
echo '// changed' >> "${repo}/build.gradle.kts"
specs AlphaSpec
check "a changed .kts adds ktlintKotlinScriptCheck, as its own invocation" nth_call 3 "ktlintKotlinScriptCheck"

fixture kt
echo '// changed' >> "${repo}/src/test/kotlin/com/ex/AlphaSpec.kt"
specs AlphaSpec
check "a changed .kt adds ktlintCheck and detekt, as its own invocation" nth_call 3 "ktlintCheck detekt"

fixture untracked-kt
touch "${repo}/src/test/kotlin/com/ex/New.kt"
touch "${CTL}/lint-red"
specs AlphaSpec
check "an untracked .kt counts as changed" nth_call 3 "ktlintCheck detekt"
check "a red lint run is red" exited 4

fixture locked
(flock 8 && sleep 1) 8>> "${CWF_GRADLE_LOCK}" &
holder=$!
sleep 0.3
specs AlphaSpec
wait "${holder}"
check "it waits for the lock bin/gate takes" says "waiting for ${CWF_GRADLE_LOCK}"
check "and runs once it is free" exited 0

fixture default-lock
specs --help
check "--help names the machine-wide default lock" says "(default: /tmp/cwf-gradle.lock)"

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
fallback_specs() {
  out="${CTL}/out.$((++runs))"
  (cd "${repo}" && PATH="${no_flock_path}" bin/test-specs "$@") > "${out}" 2>&1
  status=$?
}
lock_dir_gone() { [[ ! -e "${CWF_GRADLE_LOCK}.d" ]]; }

fixture fallback
fallback_specs AlphaSpec
check "without flock it still runs" exited 0
check "it leaves no lock dir behind" lock_dir_gone

fixture fallback-live
lock_dir="${CWF_GRADLE_LOCK}.d"
mkdir "${lock_dir}"
(sleep 1 && touch "${CTL}/released" && rm -rf "${lock_dir}") &
holder=$!
echo "${holder}" > "${lock_dir}/pid"
fallback_specs AlphaSpec
wait "${holder}"
check "without flock it waits on a lock dir whose pid is alive" says "waiting for ${lock_dir}, held by pid ${holder}"
check "and runs once its holder lets go" exited 0

if [[ "${failures}" -ne 0 ]]; then
  echo "::error::${failures} of ${cases} bin/test-specs cases failed"
  exit 1
fi
echo "bin/test-specs holds on all ${cases} cases"
