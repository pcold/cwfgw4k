#!/usr/bin/env bash
#
# Exit 0 when git history at the path has no finding, 1 when it does.
# --redact keeps a finding's value out of the log; the count is the signal.

set -euo pipefail

source_dir="${1:?usage: gitleaks-scan.sh <source-dir>}"

gitleaks detect \
  --source "${source_dir}" \
  --redact \
  --no-banner \
  --no-color \
  --exit-code 1
