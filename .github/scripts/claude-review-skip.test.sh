#!/usr/bin/env bash
#
# The job used to skip only when Dependabot itself was the actor. A later push
# is a different account, and the action then refuses the pull request author.

set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
workflow="${script_dir}/../workflows/claude-review.yml"

if ! grep -Fq "github.event.pull_request.user.login != 'dependabot[bot]'" "${workflow}"; then
    echo "::error::Automated PR review still skips Dependabot by actor alone."
    exit 1
fi

echo "the automated review skips a Dependabot pull request by its author"
