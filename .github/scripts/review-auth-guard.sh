#!/usr/bin/env bash
#
# Reads whether each credential is set, never its value, so no message here can
# print one. Claude Code uses an API key over the subscription token whenever it
# sees both, so an unexpected key would be billed without a sign of it.

set -euo pipefail

has_api_key="${HAS_API_KEY:?HAS_API_KEY must be true or false}"
has_oauth_token="${HAS_OAUTH_TOKEN:?HAS_OAUTH_TOKEN must be true or false}"

refuse() {
    echo "::error::$1"
    exit 1
}

case "${REVIEW_AUTH:-sub}" in
    sub) auth_path=subscription ;;
    api) auth_path=API ;;
    # The value stays out of the message: variables are not masked in logs, and
    # a credential pasted into the wrong field would land here.
    *) refuse "The REVIEW_AUTH repository variable must be sub or api. Unset means sub." ;;
esac

case "${has_api_key}/${has_oauth_token}" in
    true/true) refuse "ANTHROPIC_API_KEY and CLAUDE_CODE_OAUTH_TOKEN are both set. Remove the one REVIEW_AUTH does not name." ;;
    true/false) available=API ;;
    false/true) available=subscription ;;
    false/false) refuse "Neither CLAUDE_CODE_OAUTH_TOKEN nor ANTHROPIC_API_KEY is set, so no review can run." ;;
    *) refuse "HAS_API_KEY and HAS_OAUTH_TOKEN must each be true or false." ;;
esac

if [ "${available}" != "${auth_path}" ]; then
    refuse "REVIEW_AUTH expects ${auth_path} auth, but only the ${available} credential is set."
fi

echo "Auth path: ${auth_path}"
echo "auth_path=${auth_path}" >>"${GITHUB_OUTPUT}"
