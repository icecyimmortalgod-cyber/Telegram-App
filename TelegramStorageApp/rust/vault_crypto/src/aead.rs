//! Authenticated AES-256-GCM primitives for Vault blobs, wrapped file keys, and KeyWrap envelopes.
//!
//! Wire formats:
//! - `seal_blob` / `wrap_file_key`: `[version = 1][12-byte random nonce][ciphertext][16-byte tag]`
//!   with domain-separated AAD `[version = 1][domain_byte][caller_aad]`, as the earlier Tink engine used.
//! - `key_wrap_seal`: `[12-byte random nonce][ciphertext][16-byte tag]` with raw `aad`.

use aes_gcm::aead::{Aead, KeyInit, Payload};
use aes_gcm::{Aes256Gcm, Nonce};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::{rng, VaultError};

pub const KEY_BYTES: usize = 32;
pub const NONCE_BYTES: usize = 12;
pub const TAG_BYTES: usize = 16;
pub const FORMAT_VERSION: u8 = 1;

pub const DOMAIN_FILE_KEY: u8 = 2;
pub const DOMAIN_BLOB: u8 = 3;

/// Strongly typed 256-bit secret key that deterministically wipes itself on drop.
#[derive(Zeroize, ZeroizeOnDrop)]
pub struct SecretKey256([u8; KEY_BYTES]);

impl SecretKey256 {
    pub fn from_slice(raw: &[u8]) -> Result<Self, VaultError> {
        if raw.len() != KEY_BYTES {
            return Err(VaultError::InvalidArgument("Key must be 32 bytes"));
        }
        let mut buf = [0u8; KEY_BYTES];
        buf.copy_from_slice(raw);
        Ok(Self(buf))
    }

    pub fn as_bytes(&self) -> &[u8; KEY_BYTES] {
        &self.0
    }
}

fn domain_aad(domain: u8, aad: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(2 + aad.len());
    out.push(FORMAT_VERSION);
    out.push(domain);
    out.extend_from_slice(aad);
    out
}

fn seal_versioned(domain: u8, plain: &[u8], key: &[u8], aad: &[u8]) -> Result<Vec<u8>, VaultError> {
    let secret = SecretKey256::from_slice(key)?;
    let cipher = Aes256Gcm::new_from_slice(secret.as_bytes())
        .map_err(|_| VaultError::InvalidArgument("Invalid AES-256 key"))?;

    let mut nonce_bytes = Zeroizing::new([0u8; NONCE_BYTES]);
    rng::fill_random(&mut *nonce_bytes)?;
    let nonce = Nonce::from_slice(&*nonce_bytes);
    let tagged_aad = domain_aad(domain, aad);

    let ct = cipher
        .encrypt(
            nonce,
            Payload {
                msg: plain,
                aad: &tagged_aad,
            },
        )
        .map_err(|_| VaultError::Tamper("AES-256-GCM encryption failed"))?;

    let mut out = Vec::with_capacity(1 + NONCE_BYTES + ct.len());
    out.push(FORMAT_VERSION);
    out.extend_from_slice(&*nonce_bytes);
    out.extend_from_slice(&ct);
    Ok(out)
}

fn open_versioned(
    domain: u8,
    sealed: &[u8],
    key: &[u8],
    aad: &[u8],
) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    let secret = SecretKey256::from_slice(key)?;
    if sealed.len() < 1 + NONCE_BYTES + TAG_BYTES {
        return Err(VaultError::Tamper("Sealed data is too short"));
    }
    if sealed[0] != FORMAT_VERSION {
        return Err(VaultError::Tamper("Unsupported ciphertext version"));
    }
    let cipher = Aes256Gcm::new_from_slice(secret.as_bytes())
        .map_err(|_| VaultError::InvalidArgument("Invalid AES-256 key"))?;
    let nonce = Nonce::from_slice(&sealed[1..1 + NONCE_BYTES]);
    let tagged_aad = domain_aad(domain, aad);

    let plain = cipher
        .decrypt(
            nonce,
            Payload {
                msg: &sealed[1 + NONCE_BYTES..],
                aad: &tagged_aad,
            },
        )
        .map_err(|_| VaultError::Tamper("Sealed data failed authentication"))?;
    Ok(Zeroizing::new(plain))
}

pub fn seal_blob(plain: &[u8], vault_key: &[u8], aad: &[u8]) -> Result<Vec<u8>, VaultError> {
    seal_versioned(DOMAIN_BLOB, plain, vault_key, aad)
}

pub fn open_blob(
    sealed: &[u8],
    vault_key: &[u8],
    aad: &[u8],
) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    open_versioned(DOMAIN_BLOB, sealed, vault_key, aad)
}

pub fn wrap_file_key(file_key: &[u8], vault_key: &[u8], aad: &[u8]) -> Result<Vec<u8>, VaultError> {
    let _fk = SecretKey256::from_slice(file_key)?;
    seal_versioned(DOMAIN_FILE_KEY, file_key, vault_key, aad)
}

pub fn unwrap_file_key(
    wrapped: &[u8],
    vault_key: &[u8],
    aad: &[u8],
) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    let plain = open_versioned(DOMAIN_FILE_KEY, wrapped, vault_key, aad)?;
    if plain.len() != KEY_BYTES {
        return Err(VaultError::Tamper("Wrapped file key has wrong length"));
    }
    Ok(plain)
}

/// Raw AES-256-GCM wrap used by `VaultKeyHeader`: `[12-byte nonce][ciphertext][16-byte tag]`.
pub fn key_wrap_seal(wrap_key: &[u8], plain: &[u8], aad: &[u8]) -> Result<Vec<u8>, VaultError> {
    let secret = SecretKey256::from_slice(wrap_key)?;
    let cipher = Aes256Gcm::new_from_slice(secret.as_bytes())
        .map_err(|_| VaultError::InvalidArgument("Invalid AES-256 key"))?;

    let mut nonce_bytes = Zeroizing::new([0u8; NONCE_BYTES]);
    rng::fill_random(&mut *nonce_bytes)?;
    let nonce = Nonce::from_slice(&*nonce_bytes);

    let ct = cipher
        .encrypt(nonce, Payload { msg: plain, aad })
        .map_err(|_| VaultError::Tamper("Key wrap encryption failed"))?;

    let mut out = Vec::with_capacity(NONCE_BYTES + ct.len());
    out.extend_from_slice(&*nonce_bytes);
    out.extend_from_slice(&ct);
    Ok(out)
}

pub fn key_wrap_open(
    wrap_key: &[u8],
    sealed: &[u8],
    aad: &[u8],
) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    let secret = SecretKey256::from_slice(wrap_key)?;
    if sealed.len() < NONCE_BYTES + TAG_BYTES {
        return Err(VaultError::Tamper("Key wrap failed authentication"));
    }
    let cipher = Aes256Gcm::new_from_slice(secret.as_bytes())
        .map_err(|_| VaultError::InvalidArgument("Invalid AES-256 key"))?;
    let nonce = Nonce::from_slice(&sealed[..NONCE_BYTES]);
    let plain = cipher
        .decrypt(
            nonce,
            Payload {
                msg: &sealed[NONCE_BYTES..],
                aad,
            },
        )
        .map_err(|_| VaultError::Tamper("Key wrap failed authentication"))?;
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
    fn blob_and_key_wrap_kat_match_wire_format() {
        // Same vectors as the Kotlin known-answer test (earlier Tink engine layout).
        let vault_key: Vec<u8> = (1u8..=32u8).collect();

        let sealed_blob = hex(
            "01101112131415161718191a1bc48acf74ff5677c43f7deffa1fa6b90be99cc1ec04daad0ff6f1c622eebfe1ab3d",
        );
        let opened = open_blob(&sealed_blob, &vault_key, b"kat-blob").unwrap();
        assert_eq!(&opened[..], b"vault-kat-payload");

        let wrapped_key = hex(
            "01101112131415161718191a1b174e1fbd2edeb900eef53a3ec36f73cf282fbc3c729a507ce46bd1730cf135d0932918f057a03f0300c4e902878df858",
        );
        let unwrapped = unwrap_file_key(&wrapped_key, &vault_key, b"kat-file-key").unwrap();
        assert_eq!(&unwrapped[..], &[0xA5u8; 32][..]);
    }

    #[test]
    fn tamper_and_domain_separation_rejected() {
        let vk = [0x42u8; 32];
        let fk = [0x11u8; 32];
        let aad = b"entry-1";
        let wrapped = wrap_file_key(&fk, &vk, aad).unwrap();
        assert!(open_blob(&wrapped, &vk, aad).is_err());

        let mut flipped = wrapped.clone();
        flipped[15] ^= 0x01;
        assert!(unwrap_file_key(&flipped, &vk, aad).is_err());
    }
}
