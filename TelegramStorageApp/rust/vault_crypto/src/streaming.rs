//! Wire-compatible `AES256_GCM_HKDF_1MB` streaming AEAD for Private Vault files.
//!
//! Layout:
//! - 40-byte header: `[0x28][32-byte salt][7-byte nonce_prefix]`
//! - HKDF-SHA256(ikm = file_key, salt = header[1..33], info = [0x01 version || 0x01 stream domain || caller_aad]) -> 32-byte subkey
//! - Segment `i` nonce: `[7-byte nonce_prefix][4-byte big-endian i][1-byte last_flag]`
//! - Segment `0` ciphertext capacity: `1_048_576 - 40` bytes; later segments: `1_048_576` bytes.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use hkdf::Hkdf;
use sha2::Sha256;
use zeroize::Zeroizing;

use crate::aead::{SecretKey256, FORMAT_VERSION, KEY_BYTES, NONCE_BYTES, TAG_BYTES};
use crate::{rng, VaultError};

pub const DOMAIN_FILE_STREAM: u8 = 1;
pub const SALT_BYTES: usize = 32;
pub const NONCE_PREFIX_BYTES: usize = 7;
pub const HEADER_BYTES: usize = 1 + SALT_BYTES + NONCE_PREFIX_BYTES; // 40
pub const SEGMENT_BYTES: usize = 1024 * 1024; // 1 MiB
pub const FIRST_SEGMENT_PLAIN_CAP: usize = SEGMENT_BYTES - HEADER_BYTES - TAG_BYTES;
pub const LATER_SEGMENT_PLAIN_CAP: usize = SEGMENT_BYTES - TAG_BYTES;

pub fn new_stream_header() -> Result<[u8; HEADER_BYTES], VaultError> {
    let mut header = [0u8; HEADER_BYTES];
    header[0] = HEADER_BYTES as u8;
    rng::fill_random(&mut header[1..])?;
    Ok(header)
}

pub fn derive_stream_key(
    file_key: &[u8],
    header: &[u8],
    aad: &[u8],
) -> Result<Zeroizing<[u8; KEY_BYTES]>, VaultError> {
    let secret = SecretKey256::from_slice(file_key)?;
    if header.len() != HEADER_BYTES || header[0] != HEADER_BYTES as u8 {
        return Err(VaultError::Tamper("Invalid stream header"));
    }
    let salt = &header[1..1 + SALT_BYTES];
    let mut info = Vec::with_capacity(2 + aad.len());
    info.push(FORMAT_VERSION);
    info.push(DOMAIN_FILE_STREAM);
    info.extend_from_slice(aad);

    let hk = Hkdf::<Sha256>::new(Some(salt), secret.as_bytes());
    let mut okm = Zeroizing::new([0u8; KEY_BYTES]);
    hk.expand(&info, &mut *okm)
        .map_err(|_| VaultError::Tamper("HKDF expansion failed"))?;
    Ok(okm)
}

fn segment_nonce(header: &[u8], segment_index: u32, is_last: bool) -> Result<[u8; NONCE_BYTES], VaultError> {
    if header.len() != HEADER_BYTES || header[0] != HEADER_BYTES as u8 {
        return Err(VaultError::Tamper("Invalid stream header"));
    }
    let mut nonce = [0u8; NONCE_BYTES];
    nonce[0..NONCE_PREFIX_BYTES].copy_from_slice(&header[1 + SALT_BYTES..HEADER_BYTES]);
    nonce[NONCE_PREFIX_BYTES..NONCE_PREFIX_BYTES + 4].copy_from_slice(&segment_index.to_be_bytes());
    nonce[NONCE_BYTES - 1] = if is_last { 1 } else { 0 };
    Ok(nonce)
}

pub fn encrypt_segment(
    derived_key: &[u8],
    header: &[u8],
    segment_index: u32,
    is_last: bool,
    plain: &[u8],
) -> Result<Vec<u8>, VaultError> {
    let secret = SecretKey256::from_slice(derived_key)?;
    let max_plain = if segment_index == 0 {
        FIRST_SEGMENT_PLAIN_CAP
    } else {
        LATER_SEGMENT_PLAIN_CAP
    };
    if plain.len() > max_plain {
        return Err(VaultError::InvalidArgument("Plaintext segment exceeds capacity"));
    }
    let nonce_bytes = segment_nonce(header, segment_index, is_last)?;
    let cipher = Aes256Gcm::new_from_slice(secret.as_bytes())
        .map_err(|_| VaultError::InvalidArgument("Invalid derived key"))?;
    cipher
        .encrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: plain,
                aad: &[],
            },
        )
        .map_err(|_| VaultError::Tamper("Segment encryption failed"))
}

pub fn decrypt_segment(
    derived_key: &[u8],
    header: &[u8],
    segment_index: u32,
    is_last: bool,
    cipher_segment: &[u8],
) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    let secret = SecretKey256::from_slice(derived_key)?;
    let max_cipher = if segment_index == 0 {
        SEGMENT_BYTES - HEADER_BYTES
    } else {
        SEGMENT_BYTES
    };
    if cipher_segment.len() < TAG_BYTES || cipher_segment.len() > max_cipher {
        return Err(VaultError::Tamper("Invalid ciphertext segment length"));
    }
    let nonce_bytes = segment_nonce(header, segment_index, is_last)?;
    let cipher = Aes256Gcm::new_from_slice(secret.as_bytes())
        .map_err(|_| VaultError::InvalidArgument("Invalid derived key"))?;
    let plain = cipher
        .decrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: cipher_segment,
                aad: &[],
            },
        )
        .map_err(|_| VaultError::Tamper("Encrypted stream failed authentication"))?;
    Ok(Zeroizing::new(plain))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex(s: &str) -> Vec<u8> {
        (0..s.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
            .collect()
    }

    #[test]
    fn stream_kat_matches_aes256_gcm_hkdf_1mb() {
        // Same vector as the Kotlin known-answer test (earlier Tink engine layout).
        let file_key: Vec<u8> = (1u8..=32u8).collect();
        let aad = b"kat-stream";
        let stream_kat = hex(
            "28202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f010203040506071ab04d21377a7161aa19e9db64458e77bcf437b9c2a25619a88bb1408bb08891c6686638cf555892",
        );
        let header = &stream_kat[..HEADER_BYTES];
        let seg0 = &stream_kat[HEADER_BYTES..];
        let dk = derive_stream_key(&file_key, header, aad).unwrap();
        let plain = decrypt_segment(&*dk, header, 0, true, seg0).unwrap();
        assert_eq!(&plain[..], b"vault-stream-kat-payload");
    }
}
