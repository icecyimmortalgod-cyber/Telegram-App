#!/usr/bin/env bash
# Download the TDLib AAR once and keep it in the repo, so builds no longer depend on JitPack being up.
# app/build.gradle uses app/libs/td.aar automatically when it exists.
#
#   scripts/vendor-tdlib.sh            # download the version in gradle/libs.versions.toml
#   scripts/vendor-tdlib.sh --verify   # check app/libs/td.aar against app/libs/td.aar.sha256
#
# Commit app/libs/td.aar (Git LFS recommended: `git lfs track "*.aar"`) and app/libs/td.aar.sha256.
set -euo pipefail
cd "$(dirname "$0")/.."

version="$(sed -n 's/^tdlib = "\(.*\)"/\1/p' gradle/libs.versions.toml)"
[ -n "$version" ] || { echo "tdlib version not found in gradle/libs.versions.toml" >&2; exit 1; }
aar="app/libs/td.aar"
sumfile="app/libs/td.aar.sha256"

if [ "${1:-}" = "--verify" ]; then
  [ -f "$aar" ] && [ -f "$sumfile" ] || { echo "missing $aar or $sumfile" >&2; exit 1; }
  (cd app/libs && sha256sum -c td.aar.sha256)
  exit 0
fi

mkdir -p app/libs
url="https://jitpack.io/com/github/tdlibx/td/${version}/td-${version}.aar"
echo "Downloading $url"
curl --fail --location --retry 3 --output "$aar" "$url"
unzip -tq "$aar" >/dev/null || { echo "download is not a valid AAR" >&2; rm -f "$aar"; exit 1; }
(cd app/libs && sha256sum td.aar > td.aar.sha256)
echo "Saved $aar ($(du -h "$aar" | cut -f1)), checksum in $sumfile:"
cat "$sumfile"
echo "Check that the AAR contains jni/<abi>/libtdjni.so for the ABIs you ship:  unzip -l $aar | grep '\.so'"
