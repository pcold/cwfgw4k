#!/usr/bin/env bash
set -uo pipefail

base_ref="${1:-}"
body_file="${2:-}"

if [ -z "${base_ref}" ] || [ -z "${body_file}" ]; then
    echo "usage: $(basename "$0") <base-ref> <pr-body-file>" >&2
    exit 2
fi

if [ ! -f "${body_file}" ]; then
    echo "::error::${body_file} does not exist, so nothing was asserted"
    exit 1
fi

export LC_ALL=C

catalog="gradle/libs.versions.toml"
package="ui/package.json"

if ! merge_base="$(git merge-base "${base_ref}" HEAD)"; then
    echo "::error::no merge base between ${base_ref} and HEAD, so nothing was asserted"
    exit 1
fi

catalog_keys() {
    awk -v catalog="${catalog}" '
        /^[[:space:]]*\[/ { section = $1; next }
        section != "[libraries]" && section != "[plugins]" { next }
        match($0, /^[[:space:]]*"?[A-Za-z0-9_.-]+"?[[:space:]]*=/) {
            key = substr($0, RSTART, RLENGTH)
            gsub(/[[:space:]"=]/, "", key)
            print key "\t" catalog " " section
        }'
}

package_keys() {
    jq -r --arg package "${package}" '
        .dependencies, .devDependencies, .peerDependencies, .optionalDependencies
        | select(. != null) | keys[] | "\(.)\t\($package)"'
}

keys_at() {
    local revision="$1"
    if git cat-file -e "${revision}:${catalog}" 2>/dev/null; then
        git show "${revision}:${catalog}" | catalog_keys
    fi
    if git cat-file -e "${revision}:${package}" 2>/dev/null; then
        git show "${revision}:${package}" | package_keys || return 1
    fi
}

keys_on_disk() {
    [ -f "${catalog}" ] && catalog_keys < "${catalog}"
    if [ -f "${package}" ]; then
        package_keys < "${package}" || return 1
    fi
    return 0
}

if ! base_keys="$(keys_at "${merge_base}")" || ! disk_keys="$(keys_on_disk)"; then
    echo "::error::${package} did not parse as JSON, so its dependencies were not read"
    exit 1
fi

added="$(comm -13 <(sort -u <<< "${base_keys}") <(sort -u <<< "${disk_keys}") | grep -v '^$')"

if [ -z "${added}" ]; then
    echo "no dependency added since ${merge_base:0:12}"
    exit 0
fi

declared="$(awk '
    tolower($0) ~ /^[[:space:]]*(#+[[:space:]]*)?[*_]*dependencies([^a-z0-9_-]|$)/ { inside = 1; print; next }
    /^[[:space:]]*#+([[:space:]]|$)/ { inside = 0; next }
    inside { print }' "${body_file}" | tr -cs 'A-Za-z0-9@/._-' '\n' | sed 's/\.*$//')"

status=0

while IFS=$'\t' read -r key source; do
    if ! grep -qxF -- "${key}" <<< "${declared}"; then
        echo "::error::${source} adds '${key}', and the PR body's Dependencies section does not name it"
        status=1
    fi
done <<< "${added}"

if [ "${status}" -ne 0 ]; then
    echo "Name each addition in the PR body, under its own heading, with why it earns its place:"
    echo "## Dependencies"
    cut -f1 <<< "${added}" | sed 's/^/- /; s/$/: <why>/'
    exit 1
fi

echo "every dependency added since ${merge_base:0:12} is named in the PR body"
