#!/usr/bin/env bash
#
# CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1 runs each Bash command in a bubblewrap PID
# namespace, so /proc does not show it the process that holds the credential.
# The action installs bubblewrap and socat only for allowed_non_write_users.

set -euo pipefail

if ! command -v bwrap >/dev/null || ! command -v socat >/dev/null; then
    sudo apt-get -o Acquire::Retries=3 update -qq
    sudo apt-get -o Acquire::Retries=3 install -y -qq --no-install-recommends bubblewrap socat >/dev/null
fi

# Ubuntu 24.04 blocks unprivileged user namespaces, which bubblewrap needs.
# Older kernels have no such setting.
if [ -f /proc/sys/kernel/apparmor_restrict_unprivileged_userns ]; then
    sudo sysctl -q -w kernel.apparmor_restrict_unprivileged_userns=0
fi

canary="isolation-canary-$$"
env -i PATH="${PATH}" ISOLATION_CANARY="${canary}" sleep 60 &
holder=$!
trap 'kill "${holder}" 2>/dev/null || true' EXIT

# shellcheck disable=SC2016 # expanded by the shell that runs it
find_canary='grep -qs -- "$1" /proc/[0-9]*/environ && echo visible || echo hidden'

outside=hidden
for _ in $(seq 50); do
    outside=$(bash -c "${find_canary}" _ "${canary}")
    [ "${outside}" = visible ] && break
    sleep 0.1
done
if [ "${outside}" != visible ]; then
    echo "::error::The isolation check cannot find its own canary in /proc, so it proves nothing."
    exit 1
fi

inside=$(env -i PATH="${PATH}" bwrap --ro-bind / / --dev /dev --unshare-pid --proc /proc \
    bash -c "${find_canary}" _ "${canary}") || inside="unknown, because bubblewrap failed"
if [ "${inside}" != hidden ]; then
    echo "::error::A sandboxed command's view of another process's /proc environ is: ${inside}."
    exit 1
fi

echo "Isolation: a sandboxed command cannot read another process's /proc environ"
