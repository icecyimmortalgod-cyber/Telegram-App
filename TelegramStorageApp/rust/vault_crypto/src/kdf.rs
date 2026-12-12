//! Passphrase key derivation (Argon2id + PBKDF2-HMAC-SHA256) and 160-bit recovery codes.

use argon2::{Algorithm, Argon2, Params, Version};
use hmac::{Hmac, Mac};
use pbkdf2::pbkdf2_hmac;
use sha2::Sha256;
use zeroize::Zeroizing;

use crate::{rng, VaultError};

type HmacSha256 = Hmac<Sha256>;

/// Minimum Argon2id parameters mandated for Vault passphrases:
/// 64 MiB memory, 3 iterations, 4 lanes, >= 16-byte CSPRNG salt.
pub const ARGON2_MIN_M_COST_KIB: u32 = 65_536;
pub const ARGON2_MIN_T_COST: u32 = 3;
pub const ARGON2_MIN_P_COST: u32 = 4;
pub const ARGON2_MIN_SALT_BYTES: usize = 16;

pub const RECOVERY_RANDOM_BYTES: usize = 20;
pub const RECOVERY_CHARS: usize = 32;
const RECOVERY_ALPHABET: &[u8] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const LABEL_RECOVERY_KDF: &[u8] = b"vault-b/recovery-key/v1";

/// Memory-hard Argon2id v1.3 key derivation in pure Rust.
/// Enforces minimum `m_cost >= 65536` (64 MiB), `t_cost >= 3`, `p_cost >= 4`, and `salt.len() >= 16`.
pub fn argon2id_derive(
    password: &[u8],
    salt: &[u8],
    m_cost_kib: u32,
    t_cost: u32,
    p_cost: u32,
    dk_len: usize,
) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    if password.is_empty() {
        return Err(VaultError::InvalidArgument("Empty password"));
    }
    if salt.len() < ARGON2_MIN_SALT_BYTES {
        return Err(VaultError::InvalidArgument(
            "Argon2id salt must be at least 16 bytes",
        ));
    }
    if m_cost_kib < ARGON2_MIN_M_COST_KIB {
        return Err(VaultError::InvalidArgument(
            "Argon2id m_cost must be at least 65536 KiB (64 MiB)",
        ));
    }
    if t_cost < ARGON2_MIN_T_COST {
        return Err(VaultError::InvalidArgument(
            "Argon2id t_cost must be at least 3",
        ));
    }
    if p_cost < ARGON2_MIN_P_COST {
        return Err(VaultError::InvalidArgument(
            "Argon2id p_cost must be at least 4",
        ));
    }
    if dk_len < 16 || dk_len > 64 {
        return Err(VaultError::InvalidArgument("Bad Argon2id derived key length"));
    }

    let params = Params::new(m_cost_kib, t_cost, p_cost, Some(dk_len))
        .map_err(|_| VaultError::InvalidArgument("Invalid Argon2id parameters"))?;
    let argon2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut out = Zeroizing::new(vec![0u8; dk_len]);
    argon2
        .hash_password_into(password, salt, &mut out)
        .map_err(|_| VaultError::Tamper("Argon2id key derivation failed"))?;
    Ok(out)
}

/// RFC 8018 PBKDF2-HMAC-SHA256 in native Rust (used for v1 Vault headers).
pub fn pbkdf2_sha256(
    password: &[u8],
    salt: &[u8],
    iterations: u32,
    dk_len: usize,
) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    if password.is_empty() {
        return Err(VaultError::InvalidArgument("Empty password"));
    }
    if iterations < 1 {
        return Err(VaultError::InvalidArgument("Iterations must be at least 1"));
    }
    if dk_len == 0 || dk_len > 32 * 255 {
        return Err(VaultError::InvalidArgument("Bad derived key length"));
    }
    let mut out = Zeroizing::new(vec![0u8; dk_len]);
    pbkdf2_hmac::<Sha256>(password, salt, iterations, &mut out);
    Ok(out)
}

/// Generates a 160-bit recovery code formatted as 8 Crockford Base32 groups (`XXXX-XXXX-...`).
pub fn generate_recovery_code() -> Result<Zeroizing<String>, VaultError> {
    let mut bytes = Zeroizing::new([0u8; RECOVERY_RANDOM_BYTES]);
    rng::fill_random(&mut *bytes)?;
    let mut raw = Zeroizing::new(String::with_capacity(RECOVERY_CHARS + 7));
    let mut acc: u32 = 0;
    let mut bits: u32 = 0;
    let mut emitted = 0usize;
    for &b in bytes.iter() {
        acc = (acc << 8) | (b as u32);
        bits += 8;
        while bits >= 5 {
            if emitted > 0 && emitted % 4 == 0 {
                raw.push('-');
            }
            let idx = ((acc >> (bits - 5)) & 31) as usize;
            raw.push(RECOVERY_ALPHABET[idx] as char);
            emitted += 1;
            bits -= 5;
            acc &= (1 << bits) - 1;
        }
    }
    Ok(raw)
}

/// Normalizes a user-entered Crockford Base32 recovery code into 32 uppercase ASCII bytes.
pub fn normalize_recovery_code(input: &[u8]) -> Option<Zeroizing<[u8; RECOVERY_CHARS]>> {
    let mut out = Zeroizing::new([0u8; RECOVERY_CHARS]);
    let mut count = 0usize;
    for &b in input {
        if b == b'-' || b.is_ascii_whitespace() {
            continue;
        }
        let mapped = match b.to_ascii_uppercase() {
            b'I' | b'L' => b'1',
            b'O' => b'0',
            other => other,
        };
        if !RECOVERY_ALPHABET.contains(&mapped) || count >= RECOVERY_CHARS {
            return None;
        }
        out[count] = mapped;
        count += 1;
    }
    if count == RECOVERY_CHARS {
        Some(out)
    } else {
        None
    }
}

/// Derives the 32-byte recovery wrap key: `HMAC-SHA256(key = salt, data = label || normalized_code)`.
pub fn derive_recovery_key(
    code_utf8: &[u8],
    salt: &[u8],
) -> Result<Option<Zeroizing<[u8; 32]>>, VaultError> {
    let normalized = match normalize_recovery_code(code_utf8) {
        Some(n) => n,
        None => return Ok(None),
    };
    let mut mac = HmacSha256::new_from_slice(salt)
        .map_err(|_| VaultError::InvalidArgument("Invalid recovery salt"))?;
    mac.update(LABEL_RECOVERY_KDF);
    mac.update(&*normalized);
    let mut key = Zeroizing::new([0u8; 32]);
    key.copy_from_slice(&mac.finalize().into_bytes());
    Ok(Some(key))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn argon2id_enforces_minimum_parameters_and_is_deterministic() {
        let salt = [0x17u8; 16];
        // Below-minimum cost must be rejected.
        assert!(argon2id_derive(b"correct-horse", &salt, 1024, 3, 4, 32).is_err());
        assert!(argon2id_derive(b"correct-horse", &salt[..8], 65_536, 3, 4, 32).is_err());

        let k1 = argon2id_derive(b"correct-horse", &salt, 65_536, 3, 4, 32).unwrap();
        let k2 = argon2id_derive(b"correct-horse", &salt, 65_536, 3, 4, 32).unwrap();
        let k3 = argon2id_derive(b"other-horse", &salt, 65_536, 3, 4, 32).unwrap();
        assert_eq!(k1.len(), 32);
        assert_eq!(&k1[..], &k2[..]);
        assert_ne!(&k1[..], &k3[..]);
    }

    #[test]
    fn pbkdf2_matches_rfc_test_vector() {
        let dk = pbkdf2_sha256(b"password", b"salt", 1, 32).unwrap();
        let expected = [
            0x12, 0x0f, 0xb6, 0xcf, 0xfc, 0xf8, 0xb3, 0x2c, 0x43, 0xe7, 0x22, 0x52, 0x56, 0xc4,
            0xf8, 0x37, 0xa8, 0x65, 0x48, 0xc9, 0x2c, 0xcc, 0x35, 0x48, 0x08, 0x05, 0x98, 0x7c,
            0xb7, 0x0b, 0xe1, 0x7b,
        ];
        assert_eq!(&dk[..], &expected[..]);
    }

    #[test]
    fn recovery_code_normalizes_and_derives_deterministically() {
        let code = generate_recovery_code().unwrap();
        assert_eq!(code.len(), 32 + 7);
        let salt = [0x55u8; 32];
        let k1 = derive_recovery_key(code.as_bytes(), &salt).unwrap().unwrap();
        let lower = code.to_lowercase().replace('-', " ");
        let k2 = derive_recovery_key(lower.as_bytes(), &salt).unwrap().unwrap();
        assert_eq!(&k1[..], &k2[..]);
    }
}
