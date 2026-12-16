#!/usr/bin/env bash
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
guard="${script_dir}/vitest-threshold-guard.sh"
config="ui/vite.config.ts"

work="$(mktemp -d)"
trap 'rm -rf "${work}"' EXIT

failures=0
cases=0

in_repo() {
    local repo="$1"
    shift
    git -C "${repo}" -c user.name=t -c user.email=t@t "$@"
}

template="${work}/template"
mkdir -p "${template}/ui"
in_repo "${template}" init -q -b main
cat > "${template}/${config}" <<'EOF'
export default defineConfig({
  test: {
    coverage: {
      thresholds: {
        lines: 93,
        statements: 93,
        functions: 93,
        branches: 89.5,
      },
    },
  },
});
EOF
in_repo "${template}" add -A
in_repo "${template}" commit -q -m base
in_repo "${template}" checkout -q -b pr

fresh() {
    cp -R "${template}" "${work}/$1"
    echo "${work}/$1"
}

edit() {
    sed -i.bak "$2" "$1/${config}"
}

expect() {
    local wanted="$1" name="$2" repo="$3"
    local actual
    cases=$((cases + 1))
    (cd "${repo}" && "${guard}" main) > "${work}/output" 2>&1
    actual=$?
    if [ "${actual}" -eq "${wanted}" ]; then
        echo "ok    ${name}"
    else
        echo "::error::${name}: wanted exit ${wanted}, got ${actual}"
        sed 's/^/          /' "${work}/output"
        failures=$((failures + 1))
    fi
}

untouched="$(fresh untouched)"

raised="$(fresh raised)"
edit "${raised}" 's/branches: 89.5/branches: 90/'

added="$(fresh added)"
edit "${added}" 's/lines: 93,/lines: 93, perFile: true, extra: 50,/'

one_line="$(fresh one-line)"
edit "${one_line}" '/thresholds: {/,/},/c\      thresholds: { lines: 93, statements: 93, functions: 93, branches: 89.5 },'

main_raised="$(fresh main-raised)"
in_repo "${main_raised}" checkout -q main
edit "${main_raised}" 's/lines: 93/lines: 95/'
in_repo "${main_raised}" commit -q -am "main raises lines"
in_repo "${main_raised}" checkout -q pr

no_base_block="$(fresh no-base-block)"
in_repo "${no_base_block}" checkout -q main
edit "${no_base_block}" '/thresholds: {/,/},/d'
in_repo "${no_base_block}" commit -q -am "main predates the floors"
in_repo "${no_base_block}" checkout -q -b fresh-pr

lowered="$(fresh lowered)"
edit "${lowered}" 's/functions: 93/functions: 92/'

fraction_lowered="$(fresh fraction-lowered)"
edit "${fraction_lowered}" 's/branches: 89.5/branches: 89.4/'

committed="$(fresh committed)"
edit "${committed}" 's/lines: 93/lines: 80/'
in_repo "${committed}" commit -q -am "lower lines"

dropped="$(fresh dropped)"
edit "${dropped}" '/statements: 93,/d'

commented="$(fresh commented)"
edit "${commented}" 's/branches: 89.5/branches: 50, \/\/ branches: 89.5/'

block_commented="$(fresh block-commented)"
edit "${block_commented}" 's/branches: 89.5/branches: 50, \/\/* branches: 89.5 *\\/'

block_gone="$(fresh block-gone)"
edit "${block_gone}" '/thresholds: {/,/},/d'

decoy="$(fresh decoy)"
cat > "${decoy}/${config}" <<'EOF'
export default defineConfig({
  coverageThresholds: {
    lines: 1,
    statements: 1,
    functions: 1,
    branches: 1,
  },
  coveragethresholds: {
    lines: 1,
    statements: 1,
    functions: 1,
    branches: 1,
  },
  test: {
    coverage: {
      thresholds: {
        lines: 93,
        statements: 93,
        functions: 93,
        branches: 89.5,
      },
    },
  },
});
EOF

expect 0 "thresholds unchanged"                          "${untouched}"
expect 0 "a threshold raised"                            "${raised}"
expect 0 "thresholds added"                              "${added}"
expect 0 "the same floors on one line"                   "${one_line}"
expect 0 "main raised a floor after the fork"            "${main_raised}"
expect 0 "a base with no thresholds block"               "${no_base_block}"
expect 1 "a threshold lowered by a point"                "${lowered}"
expect 1 "a fractional threshold lowered by a tenth"     "${fraction_lowered}"
expect 1 "a lowered threshold committed on the branch"   "${committed}"
expect 1 "a threshold dropped"                           "${dropped}"
expect 1 "the thresholds block removed"                  "${block_gone}"
expect 1 "a lowered threshold hidden behind a line comment" "${commented}"
expect 1 "a lowered threshold hidden behind a block comment" "${block_commented}"
expect 0 "a coverageThresholds decoy is not the floor" "${decoy}"

if [ "${failures}" -ne 0 ]; then
    echo "::error::${failures} case(s) of the vitest threshold guard's own behaviour failed"
    exit 1
fi

echo "vitest-threshold-guard.sh holds on all ${cases} cases"
