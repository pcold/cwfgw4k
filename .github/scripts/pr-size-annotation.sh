#!/usr/bin/env bash
set -uo pipefail

base="${1:-}"
head="${2:-}"
limit=400

if [ -z "${base}" ] || [ -z "${head}" ]; then
    echo "usage: $(basename "$0") <base> <head>" >&2
    exit 2
fi

if ! git merge-base "${base}" "${head}" > /dev/null; then
    echo "::error::git could not diff ${base}...${head}, so nothing was counted"
    exit 1
fi

paths=()
added=()
deleted=()
while IFS= read -r -d '' record; do
    IFS=$'\t' read -r plus minus path <<< "${record}"
    if [ -z "${path}" ]; then
        IFS= read -r -d '' _
        IFS= read -r -d '' path
    fi
    paths+=("${path}")
    added+=("${plus}")
    deleted+=("${minus}")
done < <(git diff --numstat -z "${base}...${head}")

declare -A generated=()
if [ "${#paths[@]}" -gt 0 ]; then
    while IFS= read -r -d '' path && IFS= read -r -d '' _ && IFS= read -r -d '' value; do
        [ "${value}" = "true" ] && generated["${path}"]=1
    done < <(printf '%s\0' "${paths[@]}" | git check-attr -z --stdin linguist-generated)
fi

test_path='(^|/)src/test/|(^|/)test/|(^|/)fixtures/|\.test\.[^/]+$'
counted=0
excluded=()
for i in "${!paths[@]}"; do
    path="${paths[i]}"
    if [ "${added[i]}" = "-" ]; then
        excluded+=("binary     ${path}")
    elif [ -n "${generated[${path}]:-}" ]; then
        excluded+=("generated  ${path} (+${added[i]} -${deleted[i]})")
    elif [[ "${path}" =~ ${test_path} ]]; then
        excluded+=("test       ${path} (+${added[i]} -${deleted[i]})")
    else
        counted=$((counted + added[i] + deleted[i]))
    fi
done

echo "${counted} non-test lines changed in ${base}...${head}"
echo "::group::${#excluded[@]} file(s) excluded from the count"
for line in "${excluded[@]}"; do
    echo "${line}"
done
echo "::endgroup::"

if [ "${counted}" -gt "${limit}" ]; then
    echo "::warning::${counted} non-test lines changed, past ${limit}; a change this size should propose its split"
fi
