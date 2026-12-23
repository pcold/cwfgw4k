#!/usr/bin/env bash
#
# Prints the model that served a Claude Code session, from the action's
# execution file. A skip leaves EXECUTION_FILE unset. The init model is the
# session model; modelUsage also lists background models such as Haiku.
# A session whose init model is not the expected Sonnet fails, and so does
# a modelUsage map that names a different Sonnet.

set -euo pipefail

expected="${EXPECTED_MODEL:-claude-sonnet-5-6}"
file="${EXECUTION_FILE:-}"

if [ -z "${file}" ] || [ ! -f "${file}" ]; then
    echo "Serving model: none (no Claude session ran)"
    exit 0
fi

init_model=$(jq -r '[.[] | select(.type == "system" and .subtype == "init") | .model] | last // empty' "${file}")
usage=$(jq -r '[.[] | select(.type == "result") | .modelUsage // {} | keys[]] | unique | join(" ")' "${file}")

if [ -z "${init_model}" ]; then
    echo "::error::Claude session wrote no init model"
    exit 1
fi

echo "Serving model: ${init_model}"
if [ -n "${usage}" ]; then
    echo "Model usage: ${usage}"
fi

if [ "${init_model}" != "${expected}" ]; then
    echo "::error::Serving model ${init_model} is not ${expected}"
    exit 1
fi

if [ -n "${usage}" ]; then
    if ! grep -qw -- "${expected}" <<<"${usage}"; then
        echo "::error::Model usage does not include ${expected}"
        exit 1
    fi
    other_sonnet=$(tr ' ' '\n' <<<"${usage}" | grep -E '^claude-sonnet-' | grep -vx -- "${expected}" || true)
    if [ -n "${other_sonnet}" ]; then
        echo "::error::Model usage includes another Sonnet: ${other_sonnet}"
        exit 1
    fi
fi
