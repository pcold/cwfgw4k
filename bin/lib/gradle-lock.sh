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

take_lock_dir() {
  local dir="$1" holder waited=""
  trap release_lock_dir EXIT
  # Deferred until the dir is recorded as held: a signal acted on just after mkdir returned would
  # leave a dir no exit removes.
  trap 'caught_signal=129' HUP
  trap 'caught_signal=130' INT
  trap 'caught_signal=143' TERM
  until mkdir "${dir}" 2> /dev/null && held_lock_dir="${dir}"; do
    [[ -z "${caught_signal}" ]] || exit "${caught_signal}"
    holder="$(cat "${dir}/pid" 2> /dev/null || true)"
    if stale "${dir}" "${holder}" && clear_stale_lock_dir "${dir}" "${holder}"; then
      continue
    fi
    [[ -n "${waited}" ]] || echo "${0##*/}: waiting for ${dir}, held by pid ${holder:-?}"
    waited=1
    sleep 0.5
  done
  echo "$$" > "${dir}/pid"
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
  mkdir "${dir}/stale" 2> /dev/null || return 1
  if [[ "$(cat "${dir}/pid" 2> /dev/null)" != "${expected}" ]]; then
    rmdir "${dir}/stale" 2> /dev/null || true
    return 1
  fi
  echo "${0##*/}: ${expected:+pid }${expected:-a run that never wrote its pid} died holding ${dir}; taking it over"
  mv "${dir}" "${dir}.$$" 2> /dev/null || return 1
  rm -rf "${dir}.$$" || true
}

release_lock_dir() {
  [[ -z "${held_lock_dir}" ]] || rm -rf "${held_lock_dir}"
}
