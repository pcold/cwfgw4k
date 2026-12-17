#!/usr/bin/env bash
#
# Fails when more than 400 non-test lines change in <base>...<head>.
#
# Not counted: binaries; generated files — package-lock.json, *.generated.*, and
# what <base> marks linguist-generated, so a pull request cannot exempt its own
# files through .gitattributes; and tests — anything under a test/ or fixtures/
# directory, *.test.* and *.spec.* files, and *Test.kt and *Spec.kt files
# wherever they live.
#
# The one exception is the pull request label size-exception, read from
# PR_LABELS as a JSON array of label names.
set -uo pipefail

base="${1:-}"
head="${2:-}"
limit=400
exception_label="size-exception"

if [ -z "${base}" ] || [ -z "${head}" ]; then
    echo "usage: PR_LABELS='[...]' $(basename "$0") <base> <head>" >&2
    exit 2
fi

if ! labelled="$(printf '%s' "${PR_LABELS:-[]}" \
    | jq --arg label "${exception_label}" 'any(.[]; . == $label)' 2> /dev/null)"; then
    echo "::error::PR_LABELS is not a JSON array of label names, so the ${exception_label} label could not be read"
    exit 1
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
    done < <(printf '%s\0' "${paths[@]}" | git check-attr --source "${base}" -z --stdin linguist-generated)
fi

generated_path='(^|/)package-lock\.json$|\.generated\.[^/]+$'
test_path='(^|/)src/test/|(^|/)test/|(^|/)fixtures/|\.(test|spec)\.[^/]+$|(Test|Spec)\.kt$'
counted=0
excluded=()
for i in "${!paths[@]}"; do
    path="${paths[i]}"
    if [ "${added[i]}" = "-" ]; then
        excluded+=("binary     ${path}")
    elif [ -n "${generated[${path}]:-}" ] || [[ "${path}" =~ ${generated_path} ]]; then
        excluded+=("generated  ${path} (+${added[i]} -${deleted[i]})")
    elif [[ "${path}" =~ ${test_path} ]]; then
        excluded+=("test       ${path} (+${added[i]} -${deleted[i]})")
    else
        counted=$((counted + added[i] + deleted[i]))
    fi
done

echo "${counted} non-test lines changed in ${base}...${head}, limit ${limit}"
echo "::group::${#excluded[@]} file(s) excluded from the count: tests, specs, fixtures, generated files and binaries"
for line in "${excluded[@]}"; do
    echo "${line}"
done
echo "::endgroup::"

if [ "${counted}" -le "${limit}" ]; then
    exit 0
fi
if [ "${labelled}" = "true" ]; then
    echo "::warning::${counted} non-test lines changed, past ${limit}; passing only because the ${exception_label} label is set"
    exit 0
fi
echo "::error::${counted} non-test lines changed, past ${limit}; split the change, or the repository owner adds the ${exception_label} label"
exit 1
