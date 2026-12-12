//! Memory-safe Rust cryptography core (`libvault_crypto.so`) for TelegramStorageApp.
//!
//! Architectural guarantees:
//! - No `unsafe` blocks, functions or impls. Every module except `jni_bridge` is
//!   `#[forbid(unsafe_code)]`. The crate root is `#![deny(unsafe_code)]`, with one exception for
//!   `jni_bridge`, whose `#[no_mangle]` JNI exports are reported by that lint.
//! - Deterministic secret erasure via `zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing}` on every key
//!   struct, password buffer, derived key, nonce, and plaintext I/O staging buffer.
//! - Buffered 64 KiB streaming AEAD (`EncryptorBE32` / `DecryptorBE32`) for file-to-file vault
//!   encryption and decryption so multi-GB files never enter RAM as a monolithic `Vec<u8>`.
//! - Argon2id (`m_cost >= 65536` [64 MiB], `t_cost >= 3`, `p_cost >= 4`) for new vault passphrases
//!   plus wire-compatible PBKDF2-HMAC-SHA256 for v1 vault headers.

#![deny(unsafe_code)]

#[forbid(unsafe_code)]
pub mod aead;
#[forbid(unsafe_code)]
pub mod file_crypto;
#[forbid(unsafe_code)]
pub mod kdf;
#[forbid(unsafe_code)]
pub mod padding;
#[forbid(unsafe_code)]
pub mod remote_lock;
#[forbid(unsafe_code)]
pub mod rng;
#[forbid(unsafe_code)]
pub mod streaming;

// JNI requires unmangled `Java_*` symbol names, and the `unsafe_code` lint covers `#[no_mangle]`.
// `forbid` cannot be overridden, which is why the crate root uses `deny`.
#[cfg(feature = "android-jni")]
#[allow(unsafe_code)]
pub mod jni_bridge;

/// Domain-level cryptographic errors mapped cleanly across JNI to Kotlin exceptions.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum VaultError {
    /// Invalid key size, malformed argument, or out-of-range KDF parameter.
    InvalidArgument(&'static str),
    /// AEAD authentication tag mismatch, truncated stream, or tampered padding.
    Tamper(&'static str),
    /// OS CSPRNG or file I/O failure.
    Io(String),
}

impl std::fmt::Display for VaultError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            VaultError::InvalidArgument(msg) => f.write_str(msg),
            VaultError::Tamper(msg) => f.write_str(msg),
            VaultError::Io(msg) => f.write_str(msg),
        }
    }
}

impl std::error::Error for VaultError {}
