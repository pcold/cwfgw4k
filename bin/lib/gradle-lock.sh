# shellcheck shell=bash

gradle_lock_path() { echo "${CWF_GRADLE_LOCK:-/tmp/cwf-gradle.lock}"; }

take_gradle_lock() {
  local lock="$1"
  if command -v flock > /dev/null; then
    exec 9>>"${lock}"
    flock -n 9 && return
    echo "${0##*/}: waiting for ${lock}, held by another Gradle run"
    flock 9
  else
    take_lock_dir "${lock}.d"
  fi
}

held_lock_dir=""
caught_signal=""

# O_EXCL via noclobber. mkdir is not the claim: two callers can both be told they created the
# directory, and both would then run Gradle.
claim_file() {
  local path="$1" content="$2"
  (set -o noclobber; printf '%s\n' "${content}" > "${path}") 2> /dev/null
}

take_lock_dir() {
  local dir="$1" holder waited=""
  trap release_lock_dir EXIT
  # Deferred until the dir is recorded as held: a signal acted on just after mkdir returned would
  # leave a dir no exit removes.
  trap 'caught_signal=129' HUP
  trap 'caught_signal=130' INT
  trap 'caught_signal=143' TERM
  while true; do
    [[ -z "${caught_signal}" ]] || exit "${caught_signal}"
    if mkdir "${dir}" 2> /dev/null; then
      held_lock_dir="${dir}"
      claim_file "${dir}/pid" "$$" && break
      held_lock_dir=""
      continue
    fi
    holder="$(cat "${dir}/pid" 2> /dev/null || true)"
    if stale "${dir}" "${holder}" && clear_stale_lock_dir "${dir}" "${holder}"; then
      continue
    fi
    [[ -n "${waited}" ]] || echo "${0##*/}: waiting for ${dir}, held by pid ${holder:-?}"
    waited=1
    sleep 0.5
  done
  # exit, not bash's default: that runs the EXIT trap at once and frees the lock under a Gradle run
  # that is still going.
  trap 'exit 129' HUP
  trap 'exit 130' INT
  trap 'exit 143' TERM
  [[ -z "${caught_signal}" ]] || exit "${caught_signal}"
}

# A holder writes its pid just after its mkdir, so a dir without one for over a minute was left by
# a SIGKILL in between.
stale() {
  local dir="$1" holder="$2"
  if [[ -z "${holder}" ]]; then
    [[ -n "$(find "${dir}" -maxdepth 0 -mmin +1 2> /dev/null)" ]]
  else
    [[ "${holder}" =~ ^[0-9]+$ ]] && ! alive "${holder}"
  fi
}

# kill -0 also fails on another user's live process, which ps still lists.
alive() { kill -0 "$1" 2> /dev/null || ps -p "$1" > /dev/null 2>&1; }

# The rename makes the removal atomic, so a late waiter's token can't land in a half-removed <dir>.
clear_stale_lock_dir() {
  local dir="$1" expected="$2"
  claim_file "${dir}/stale" "$$" || return 1
  if [[ "$(cat "${dir}/pid" 2> /dev/null)" != "${expected}" ]]; then
    rm -f "${dir}/stale" 2> /dev/null || true
    return 1
  fi
  echo "${0##*/}: ${expected:+pid }${expected:-a run that never wrote its pid} died holding ${dir}; taking it over"
  mv "${dir}" "${dir}.$$" 2> /dev/null || return 1
  rm -rf "${dir}.$$" || true
}

release_lock_dir() {
  local dir="${held_lock_dir}"
  # A later run may already own this path. Removing it would drop that run's lock.
  [[ -n "${dir}" && "$(cat "${dir}/pid" 2> /dev/null)" == "$$" ]] || return 0
  mv "${dir}" "${dir}.$$" 2> /dev/null || return 0
  rm -rf "${dir}.$$" || true
}
