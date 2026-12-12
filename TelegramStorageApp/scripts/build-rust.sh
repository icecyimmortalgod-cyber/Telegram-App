#!/usr/bin/env bash
# Cross-compiles the Rust cryptography core (`rust/vault_crypto`) into Android JNI shared
# libraries matching all 4 TDLib ABIs under `app/src/main/jniLibs/<abi>/libvault_crypto.so`.
#
# Prerequisites:
#   rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
#   cargo install cargo-ndk
#   ANDROID_NDK_HOME (or ANDROID_HOME/ndk/<version>) set in environment

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
RUST_DIR="${APP_ROOT}/rust/vault_crypto"
OUT_DIR="${APP_ROOT}/app/src/main/jniLibs"

if ! command -v cargo-ndk >/dev/null 2>&1; then
  echo "error: cargo-ndk is required (install with: cargo install cargo-ndk)" >&2
  exit 1
fi

mkdir -p "${OUT_DIR}"

echo "Building Rust vault_crypto (libvault_crypto.so) for all 4 TDLib Android ABIs (minSdk 23)..."
(
  cd "${RUST_DIR}"
  cargo ndk \
    --platform 23 \
    -t arm64-v8a \
    -t armeabi-v7a \
    -t x86_64 \
    -t x86 \
    -o "${OUT_DIR}" \
    build --release
)

echo "Built libvault_crypto.so for arm64-v8a, armeabi-v7a, x86_64, x86 into ${OUT_DIR}"
