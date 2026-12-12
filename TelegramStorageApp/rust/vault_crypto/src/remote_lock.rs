//! Pairing-bound HMAC-SHA256 remote-lock command signing and constant-time verification.
//!
//! All pairing secrets are passed as raw `&[u8]` (URL-safe Base64 ASCII bytes) wrapped in
//! `Zeroizing` buffers so secrets never linger in immutable JVM `String` objects.

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use hmac::{Hmac, Mac};
use sha2::Sha256;
use subtle::ConstantTimeEq;
use zeroize::Zeroizing;

use crate::{rng, VaultError};

type HmacSha256 = Hmac<Sha256>;

pub const MAX_FUTURE_SKEW_MS: i64 = 5 * 60 * 1000;
pub const MAX_COMMAND_AGE_MS: i64 = 24 * 60 * 60 * 1000;

fn decode_pairing_secret(code_bytes: &[u8]) -> Result<Zeroizing<[u8; 32]>, VaultError> {
    let trimmed = std::str::from_utf8(code_bytes)
        .map_err(|_| VaultError::InvalidArgument("Pairing code must be valid UTF-8"))?
        .trim();
    let decoded = Zeroizing::new(
        URL_SAFE_NO_PAD
            .decode(trimmed.as_bytes())
            .map_err(|_| VaultError::InvalidArgument("Invalid pairing code encoding"))?,
    );
    if decoded.len() != 32 {
        return Err(VaultError::InvalidArgument("Pairing code must be 32 bytes"));
    }
    let mut secret = Zeroizing::new([0u8; 32]);
    secret.copy_from_slice(&decoded);
    Ok(secret)
}

/// Generates a new 256-bit URL-safe Base64 pairing secret returned as ASCII bytes (`Zeroizing`).
pub fn new_pairing_code_bytes() -> Result<Zeroizing<Vec<u8>>, VaultError> {
    let mut raw = Zeroizing::new([0u8; 32]);
    rng::fill_random(&mut *raw)?;
    Ok(Zeroizing::new(URL_SAFE_NO_PAD.encode(&*raw).into_bytes()))
}

pub fn create_command(pairing_code_bytes: &[u8], now_ms: i64) -> Result<String, VaultError> {
    let secret = decode_pairing_secret(pairing_code_bytes)?;
    let mut nonce = Zeroizing::new([0u8; 16]);
    rng::fill_random(&mut *nonce)?;
    let nonce_text = URL_SAFE_NO_PAD.encode(&*nonce);
    let body = format!("{now_ms}:{nonce_text}");

    let mut mac = HmacSha256::new_from_slice(&*secret)
        .map_err(|_| VaultError::InvalidArgument("Invalid HMAC key"))?;
    mac.update(body.as_bytes());
    let tag: Zeroizing<[u8; 32]> = Zeroizing::new(mac.finalize().into_bytes().into());
    let tag_text = URL_SAFE_NO_PAD.encode(&*tag);
    Ok(format!("/vault-lock:{body}:{tag_text}"))
}

pub fn verify_command(
    pairing_code_bytes: &[u8],
    command: &str,
    now_ms: i64,
    not_before_ms: i64,
) -> Option<(i64, String)> {
    let parts: Vec<&str> = command.split(':').collect();
    if parts.len() != 4 || parts[0] != "/vault-lock" {
        return None;
    }
    let timestamp: i64 = parts[1].parse().ok()?;
    if timestamp < now_ms.saturating_sub(MAX_COMMAND_AGE_MS) {
        return None;
    }
    if timestamp < not_before_ms.saturating_sub(MAX_FUTURE_SKEW_MS)
        || timestamp > now_ms.saturating_add(MAX_FUTURE_SKEW_MS)
    {
        return None;
    }
    let nonce = parts[2];
    if nonce.trim().is_empty() {
        return None;
    }
    let secret = decode_pairing_secret(pairing_code_bytes).ok()?;
    let actual_tag = Zeroizing::new(URL_SAFE_NO_PAD.decode(parts[3].as_bytes()).ok()?);
    if actual_tag.len() != 32 {
        return None;
    }
    let body = format!("{timestamp}:{nonce}");
    let mut mac = HmacSha256::new_from_slice(&*secret).ok()?;
    mac.update(body.as_bytes());
    let expected_tag: Zeroizing<[u8; 32]> = Zeroizing::new(mac.finalize().into_bytes().into());
    if bool::from(expected_tag.as_slice().ct_eq(actual_tag.as_slice())) {
        Some((timestamp, nonce.to_string()))
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remote_lock_sign_verify_and_reject_tamper() {
        let code = new_pairing_code_bytes().unwrap();
        let now = 1_800_000_000_000i64;
        let cmd = create_command(&code, now).unwrap();
        let verified = verify_command(&code, &cmd, now, now - 1000).unwrap();
        assert_eq!(verified.0, now);

        let altered = cmd.replacen(&format!(":{now}:"), &format!(":{}:", now + 1), 1);
        assert!(verify_command(&code, &altered, now, now - 1000).is_none());
    }
}
