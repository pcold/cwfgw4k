#!/usr/bin/env bash
# Drives bin/mutation-check, through the real bin/test-specs, in a throwaway clone whose ./gradlew
# stub goes red the way Gradle does for whatever the applied patch planted.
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

fixture() {
  repo="${work}/$1"
  export CTL="${work}/$1.ctl"
  export CWF_GRADLE_LOCK="${work}/$1.lock"
  mkdir -p "${repo}/bin/lib" "${repo}/src/main/kotlin/com/ex" "${repo}/src/test/kotlin/com/ex" "${CTL}"
  cp "${repo_root}/bin/test-specs" "${repo_root}/bin/mutation-check" "${repo}/bin/"
  cp "${repo_root}/bin/lib/gradle-lock.sh" "${repo}/bin/lib/"
  printf 'build/\n*.local\n' > "${repo}/.gitignore"
  printf 'package com.ex\n\nfun addOne(x: Int) = x + 1\n' > "${repo}/src/main/kotlin/com/ex/Lib.kt"
  printf 'package com.ex\n\nclass AlphaSpec : FunSpec({\n    test("adds one") {}\n})\n' \
    > "${repo}/src/test/kotlin/com/ex/AlphaSpec.kt"
  printf 'package com.ex\n\nclass SweptSpec : FunSpec({\n    tags(Sweep)\n    test("sweeps") {}\n})\n' \
    > "${repo}/src/test/kotlin/com/ex/SweptSpec.kt"
  cat > "${repo}/gradlew" <<'EOF'
#!/usr/bin/env bash
case " $* " in *" --tests "*) ;; *) exit 0 ;; esac
lib="$(cat src/main/kotlin/com/ex/Lib.kt)"
# A grandchild orphaned at once, like a daemon task that outlives the client it served.
[[ -f "${CTL}/late-write" ]] && ( (sleep 1.5 && echo '// late' >> src/main/kotlin/com/ex/Lib.kt && touch "${CTL}/late-wrote") &)
[[ -f "${CTL}/sleep" ]] && { echo "started" > "${CTL}/started"; sleep 30; }
case "${lib}" in
  *LINTBREAK*) printf '> Task :ktlintMainSourceSetCheck FAILED\n\nBUILD FAILED in 2s\n'; exit 1 ;;
  *COMPILEBREAK*) printf '> Task :compileKotlin FAILED\ne: Lib.kt:3:1 Unresolved reference\n\nBUILD FAILED\n'; exit 1 ;;
  *"x - 1"*) failed='com.ex.AlphaSpec > adds one FAILED' ;;
  *"x - 2"*) failed='AlphaSpec > addOne > adds one FAILED' ;;
  *"x + 2"*) failed='com.ex.SweptSpec > sweeps FAILED' ;;
esac
if [[ -n "${failed:-}" ]]; then
  printf '> Task :test\n\n%s\n    expected:<2> but was:<0>\n\n' "${failed}"
  printf '> Task :test FAILED\n\nBUILD FAILED in 4s\n'
  exit 1
fi
[[ -f "${CTL}/no-tests" ]] && { echo "BUILD SUCCESSFUL"; exit 0; }
mkdir -p build/test-results/test
for fqn in com.ex.AlphaSpec com.ex.SweptSpec; do
  echo "<testsuite name=\"${fqn}\" tests=\"1\" time=\"0.2\">" > "build/test-results/test/TEST-${fqn}.xml"
done
echo "BUILD SUCCESSFUL"
EOF
  chmod +x "${repo}/gradlew" "${repo}/bin/test-specs" "${repo}/bin/mutation-check"
  git -C "${repo}" init -q -b main
  git -C "${repo}" add -A
  git -C "${repo}" -c user.name=t -c user.email=t@t commit -qm init
}

# mutation <name> <sed expression | new:<path>>: a patch against the fixture, written outside it.
mutation() {
  patch="${work}/$1.patch"
  case "$2" in
    new:*) echo 'package com.ex' > "${repo}/${2#new:}" && git -C "${repo}" add -f -N "${2#new:}" ;;
    *) sed -i.orig "$2" "${repo}/src/main/kotlin/com/ex/Lib.kt" && rm "${repo}/src/main/kotlin/com/ex/Lib.kt.orig" ;;
  esac
  git -C "${repo}" diff > "${patch}"
  git -C "${repo}" reset -q
  git -C "${repo}" checkout -q -- .
  git -C "${repo}" clean -fdq
  [[ "$2" != new:* ]] || rm -f "${repo}/${2#new:}"
}

runs=0
mutate() {
  out="${CTL}/out.$((++runs))"
  (cd "${repo}" && bin/mutation-check "$@") > "${out}" 2>&1
  status=$?
}

exited() { [[ "${status}" -eq "$1" ]]; }
says() { grep -qF -- "$1" "${out}"; }
restored() { [[ -z "$(git -C "${repo}" status --porcelain --untracked-files=all)" ]]; }

fixture killed
mutation killed 's/x + 1/x - 1/'
mutate "${patch}" AlphaSpec
check "a mutation a :test catches passes" exited 0
check "it prints the failing test from the console" says "com.ex.AlphaSpec > adds one FAILED"
check "the tree is restored after a kill" restored

fixture nested
mutation nested 's/x + 1/x - 2/'
mutate "${patch}" AlphaSpec
check "a nested test of a named spec, under its simple name, counts as a kill" exited 0
check "it prints the nested test" says "AlphaSpec > addOne > adds one FAILED"

fixture sweep-only
mutation sweep-only 's/x + 1/x + 2/'
mutate "${patch}" AlphaSpec
check "a red only in a Sweep spec the caller did not name fails" exited 1
check "it says the named specs did not kill it" says "NOT KILLED by the named specs"
check "the tree is restored after a Sweep-only red" restored

fixture survived
mutation survived 's/addOne/addOneRenamed/'
mutate "${patch}" AlphaSpec
check "a mutation every spec survives fails" exited 1
check "it says the mutation survived" says "SURVIVED"
check "the tree is restored after a survivor" restored

fixture lint
mutation lint 's/x + 1/x + 1 \/\/ LINTBREAK/'
mutate "${patch}" AlphaSpec
check "a mutation red at ktlint fails" exited 1
check "it names the lint task" says "red at :ktlintMainSourceSetCheck rather than :test"
check "the tree is restored after a lint red" restored

fixture compile
mutation compile 's/x + 1/COMPILEBREAK/'
mutate "${patch}" AlphaSpec
check "a mutation red at compilation fails" exited 1
check "it names the compile task" says "red at :compileKotlin rather than :test"

fixture no-tests
touch "${CTL}/no-tests"
mutation no-tests 's/addOne/addOneRenamed/'
mutate "${patch}" AlphaSpec
check "a run whose spec ran nothing fails" exited 1
check "it says no :test went red" says "NOT KILLED: bin/test-specs exited 3"

fixture new-file
mutation new-file new:src/main/kotlin/com/ex/Added.kt
mutate "${patch}" AlphaSpec
check "a file the patch created is removed" restored

fixture new-ignored
mutation new-ignored new:app.local
mutate "${patch}" AlphaSpec
gone() { [[ ! -e "${repo}/app.local" ]]; }
check "a file the patch created that .gitignore matches is removed" gone

fixture no-flock
mutation no-flock 's/x + 1/x - 1/'
mkdir -p "${CTL}/path"
IFS=: read -ra path_dirs <<<"${PATH}"
for dir in "${path_dirs[@]}"; do
  for tool in "${dir}"/*; do
    name="${tool##*/}"
    [[ -x "${tool}" && ! -d "${tool}" && "${name}" != flock && ! -e "${CTL}/path/${name}" ]] &&
      ln -s "${tool}" "${CTL}/path/${name}"
  done
done
out="${CTL}/out.no-flock"
(cd "${repo}" && PATH="${CTL}/path" bin/mutation-check "${patch}" AlphaSpec) > "${out}" 2>&1
status=$?
check "a machine without flock still runs the check" exited 0
check "and restores the tree" restored
check "and leaves no lock dir behind" test ! -e "${CWF_GRADLE_LOCK}.d"

fixture dirty
mutation dirty 's/x + 1/x - 1/'
echo "// mine" >> "${repo}/src/main/kotlin/com/ex/Lib.kt"
mutate "${patch}" AlphaSpec
check "a dirty tree is refused" exited 3
check "the refused patch was never applied" grep -q "// mine" "${repo}/src/main/kotlin/com/ex/Lib.kt"

fixture stale
mutation stale 's/x + 1/x - 1/'
echo 'fun other() = 2' >> "${repo}/src/main/kotlin/com/ex/Lib.kt"
sed -i 's/x + 1/x * 1/' "${repo}/src/main/kotlin/com/ex/Lib.kt"
git -C "${repo}" -c user.name=t -c user.email=t@t commit -qam moved
mutate "${patch}" AlphaSpec
check "a patch that does not apply is refused" exited 2

fixture interrupted
mutation interrupted 's/x + 1/x - 1/'
touch "${CTL}/sleep" "${CTL}/late-write"
(cd "${repo}" && exec bin/mutation-check "${patch}" AlphaSpec) > "${CTL}/out.int" 2>&1 &
checker=$!
for _ in $(seq 1 50); do
  [[ -f "${CTL}/started" ]] && break
  sleep 0.1
done
mutated() { grep -q "x - 1" "${repo}/src/main/kotlin/com/ex/Lib.kt"; }
check "the patch is applied while the specs run" mutated
kill -TERM "${checker}"
started_wait="${SECONDS}"
sleep 0.5
kill -TERM "${checker}" 2>/dev/null
wait "${checker}"
status=$?
check "an interrupted check exits as terminated" exited 143
for _ in $(seq 1 30); do
  [[ -f "${CTL}/late-wrote" ]] && break
  sleep 0.1
done
check "an interrupted check restores the tree, a second TERM and a late write included" restored
prompt() { [[ $((SECONDS - started_wait)) -lt 10 ]]; }
check "it restores without waiting for gradle to finish" prompt

if [[ "${failures}" -ne 0 ]]; then
  echo "::error::${failures} of ${cases} bin/mutation-check cases failed"
  exit 1
fi
echo "bin/mutation-check holds on all ${cases} cases"
