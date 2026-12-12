//! Cryptographically secure random generation backed by `rand_core::OsRng`.

use rand_core::{OsRng, RngCore};
use zeroize::Zeroizing;

use crate::VaultError;

pub const REMOTE_NAME_LEN: usize = 24;
const NAME_ALPHABET: &[u8] = b"0123456789abcdefghijklmnopqrstuvwxyz";

/// Fills `buf` directly from the OS CSPRNG (`getrandom` / `/dev/urandom`).
pub fn fill_random(buf: &mut [u8]) -> Result<(), VaultError> {
    OsRng
        .try_fill_bytes(buf)
        .map_err(|e| VaultError::Io(format!("OS CSPRNG failed: {e}")))
}

/// Allocates and returns `len` cryptographically random bytes inside a `Zeroizing` buffer.
pub fn random_bytes(len: usize) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    if len == 0 || len > 1024 * 1024 {
        return Err(VaultError::InvalidArgument("Random byte length out of range"));
    }
    let mut out = Zeroizing::new(vec![0u8; len]);
    fill_random(&mut out)?;
    Ok(out)
}

/// Generates a randomized UUIDv4 filename with `.enc` extension (`<uuid>.enc`) using `OsRng`
/// so encrypted Vault uploads sent via TDLib `InputMessageDocument` never leak original names.
pub fn random_vault_filename() -> Result<String, VaultError> {
    let mut b = Zeroizing::new([0u8; 16]);
    fill_random(&mut *b)?;
    // RFC 4122 version 4, variant 1
    b[6] = (b[6] & 0x0f) | 0x40;
    b[8] = (b[8] & 0x3f) | 0x80;
    Ok(format!(
        "{:02x}{:02x}{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}.enc",
        b[0], b[1], b[2], b[3],
        b[4], b[5],
        b[6], b[7],
        b[8], b[9],
        b[10], b[11], b[12], b[13], b[14], b[15],
    ))
}

/// Generates a uniform 24-character lowercase alphanumeric identifier via rejection sampling.
pub fn random_remote_name() -> Result<String, VaultError> {
    const LIMIT: u8 = 252; // 252 = 7 * 36 (zero modulo bias)
    let mut out = String::with_capacity(REMOTE_NAME_LEN);
    let mut raw = Zeroizing::new([0u8; 64]);
    while out.len() < REMOTE_NAME_LEN {
        fill_random(&mut *raw)?;
        for &byte in raw.iter() {
            if byte < LIMIT {
                out.push(NAME_ALPHABET[(byte % 36) as usize] as char);
                if out.len() == REMOTE_NAME_LEN {
                    break;
                }
            }
        }
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vault_filename_is_uuid_v4_with_enc_extension() {
        let name = random_vault_filename().unwrap();
        assert_eq!(name.len(), 36 + 4);
        assert!(name.ends_with(".enc"));
        assert_eq!(&name[14..15], "4");
    }

    #[test]
    fn remote_name_has_exact_length_and_alphabet() {
        for _ in 0..128 {
            let name = random_remote_name().unwrap();
            assert_eq!(name.len(), REMOTE_NAME_LEN);
            assert!(name.bytes().all(|b| NAME_ALPHABET.contains(&b)));
        }
    }
}
