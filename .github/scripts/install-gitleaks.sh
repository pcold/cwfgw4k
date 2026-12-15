#!/usr/bin/env bash
#
# Installs the pinned gitleaks release into <dest-dir>. A release tag can be
# moved; the checksum is what the download is checked against.

set -euo pipefail

version=8.30.1

dest="${1:?usage: install-gitleaks.sh <dest-dir>}"
mkdir -p "${dest}"

if [ -x "${dest}/gitleaks" ] && [ "$("${dest}/gitleaks" version 2>/dev/null || true)" = "${version}" ]; then
  exit 0
fi

uname_s=$(uname -s)
uname_m=$(uname -m)
case "${uname_s}-${uname_m}" in
  Linux-x86_64)
    asset=linux_x64
    checksum=551f6fc83ea457d62a0d98237cbad105af8d557003051f41f3e7ca7b3f2470eb
    ;;
  Linux-aarch64 | Linux-arm64)
    asset=linux_arm64
    checksum=e4a487ee7ccd7d3a7f7ec08657610aa3606637dab924210b3aee62570fb4b080
    ;;
  Darwin-x86_64)
    asset=darwin_x64
    checksum=dfe101a4db2255fc85120ac7f3d25e4342c3c20cf749f2c20a18081af1952709
    ;;
  Darwin-arm64)
    asset=darwin_arm64
    checksum=b40ab0ae55c505963e365f271a8d3846efbc170aa17f2607f13df610a9aeb6a5
    ;;
  *)
    echo "::error::no pinned gitleaks binary for ${uname_s}-${uname_m}" >&2
    exit 1
    ;;
esac

tmp=$(mktemp -d)
trap 'rm -rf "${tmp}"' EXIT
archive="${tmp}/gitleaks.tar.gz"
curl -fsSL --retry 3 --retry-delay 2 --max-time 60 \
  -o "${archive}" \
  "https://github.com/gitleaks/gitleaks/releases/download/v${version}/gitleaks_${version}_${asset}.tar.gz"

if command -v sha256sum >/dev/null 2>&1; then
  printf '%s  %s\n' "${checksum}" "${archive}" | sha256sum -c -
else
  printf '%s  %s\n' "${checksum}" "${archive}" | shasum -a 256 -c -
fi

tar -xzf "${archive}" -C "${dest}" gitleaks
chmod 755 "${dest}/gitleaks"

got=$("${dest}/gitleaks" version)
if [ "${got}" != "${version}" ]; then
  echo "::error::gitleaks version ${got} does not match pin ${version}" >&2
  exit 1
fi
