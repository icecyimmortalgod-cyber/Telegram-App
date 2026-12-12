//! Buffered file-to-file streaming AEAD (`EncryptorBE32<XChaCha20Poly1305>` / `DecryptorBE32`)
//! and symlink-safe native `secure_wipe_file`.
//!
//! Files are processed strictly in 64 KiB buffered chunks over `std::fs::File` — entire files are
//! never loaded into a `Vec<u8>` in RAM. Every key, nonce, and plaintext I/O buffer is wrapped in
//! `Zeroizing` so sensitive bytes are wiped on drop.

use std::fs::{self, File, OpenOptions};
use std::io::{BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::Path;

use chacha20poly1305::aead::stream::{DecryptorBE32, EncryptorBE32};
use chacha20poly1305::aead::{KeyInit, Payload};
use chacha20poly1305::XChaCha20Poly1305;
use zeroize::Zeroizing;

use crate::aead::SecretKey256;
use crate::{padding, rng, VaultError};

/// Magic prefix identifying `vault_crypto` XChaCha20-Poly1305 BE32 file streams.
pub const FILE_MAGIC: &[u8; 4] = b"VXE1";
/// 19-byte random nonce prefix required by `EncryptorBE32<XChaCha20Poly1305>` (24-byte nonce - 5-byte BE32 counter/flag).
pub const STREAM_NONCE_BYTES: usize = 19;
/// Poly1305 authentication tag length per 64 KiB chunk.
pub const POLY1305_TAG_BYTES: usize = 16;
/// Header layout: `[4-byte magic "VXE1"][8-byte BE plain_size][19-byte stream nonce] = 31 bytes`.
pub const FILE_HEADER_BYTES: usize = 4 + 8 + STREAM_NONCE_BYTES;
/// 64 KiB streaming plaintext chunk size.
pub const CHUNK_BYTES: usize = 64 * 1024;

/// Encrypts `input_path` directly to `output_path` in 64 KiB streaming chunks using
/// `EncryptorBE32<XChaCha20Poly1305>` with size-bucket / Padmé zero-padding inside the
/// authenticated stream. Returns the exact plaintext byte count.
///
/// On any failure, `output_path` is securely wiped and deleted before returning.
pub fn encrypt_file(
    input_path: &Path,
    output_path: &Path,
    file_key: &[u8],
    aad: &[u8],
) -> Result<u64, VaultError> {
    let secret = SecretKey256::from_slice(file_key)?;
    let input_meta = fs::metadata(input_path)
        .map_err(|e| VaultError::Io(format!("Cannot stat input file: {e}")))?;
    if !input_meta.is_file() {
        return Err(VaultError::InvalidArgument("Input path must be a regular file"));
    }
    let declared_plain_size = input_meta.len();
    let padded_target = padding::padded_target_size(declared_plain_size);

    let result = (|| -> Result<u64, VaultError> {
        let in_file = File::open(input_path)
            .map_err(|e| VaultError::Io(format!("Cannot open input file: {e}")))?;
        let out_file = File::create(output_path)
            .map_err(|e| VaultError::Io(format!("Cannot create output file: {e}")))?;

        let mut reader = BufReader::with_capacity(CHUNK_BYTES, in_file);
        let mut writer = BufWriter::with_capacity(CHUNK_BYTES + POLY1305_TAG_BYTES, out_file);

        let mut stream_nonce = Zeroizing::new([0u8; STREAM_NONCE_BYTES]);
        rng::fill_random(&mut *stream_nonce)?;

        let mut header = [0u8; FILE_HEADER_BYTES];
        header[0..4].copy_from_slice(FILE_MAGIC);
        header[4..12].copy_from_slice(&declared_plain_size.to_be_bytes());
        header[12..FILE_HEADER_BYTES].copy_from_slice(&*stream_nonce);

        writer
            .write_all(&header)
            .map_err(|e| VaultError::Io(format!("Failed writing vault header: {e}")))?;

        let cipher = XChaCha20Poly1305::new_from_slice(secret.as_bytes())
            .map_err(|_| VaultError::InvalidArgument("Invalid XChaCha20Poly1305 key"))?;
        let mut encryptor = EncryptorBE32::from_aead(cipher, (&*stream_nonce).into());

        // Bind header (magic + declared_plain_size + nonce) and caller AAD into every chunk.
        let mut chunk_aad = Vec::with_capacity(FILE_HEADER_BYTES + aad.len());
        chunk_aad.extend_from_slice(&header);
        chunk_aad.extend_from_slice(aad);

        let mut buf = Zeroizing::new(vec![0u8; CHUNK_BYTES]);
        let mut pending = Zeroizing::new(vec![0u8; CHUNK_BYTES]);
        let mut pending_len: usize = 0;
        let mut has_pending = false;
        let mut plain_read: u64 = 0;

        loop {
            let n = read_full_chunk(&mut reader, &mut buf)?;
            if n == 0 {
                break;
            }
            plain_read = plain_read
                .checked_add(n as u64)
                .ok_or(VaultError::InvalidArgument("Input file size overflow"))?;
            if plain_read > declared_plain_size {
                return Err(VaultError::Io(
                    "Input file grew while encrypting".to_string(),
                ));
            }
            if has_pending {
                let ct = encryptor
                    .encrypt_next(Payload {
                        msg: &pending[..pending_len],
                        aad: &chunk_aad,
                    })
                    .map_err(|_| VaultError::Tamper("Streaming chunk encryption failed"))?;
                write_chunk_frame(&mut writer, &ct)?;
            }
            pending[..n].copy_from_slice(&buf[..n]);
            pending_len = n;
            has_pending = true;
        }

        if plain_read != declared_plain_size {
            return Err(VaultError::Io(
                "Input file changed size while encrypting".to_string(),
            ));
        }

        let mut pad_remaining = padded_target.saturating_sub(plain_read);
        buf.fill(0);

        while pad_remaining > 0 {
            let take = usize::try_from(pad_remaining.min(CHUNK_BYTES as u64)).unwrap_or(CHUNK_BYTES);
            if has_pending {
                let ct = encryptor
                    .encrypt_next(Payload {
                        msg: &pending[..pending_len],
                        aad: &chunk_aad,
                    })
                    .map_err(|_| VaultError::Tamper("Streaming chunk encryption failed"))?;
                write_chunk_frame(&mut writer, &ct)?;
            }
            pending[..take].fill(0);
            pending_len = take;
            has_pending = true;
            pad_remaining -= take as u64;
        }

        let final_slice = if has_pending {
            &pending[..pending_len]
        } else {
            &[][..]
        };
        let final_ct = encryptor
            .encrypt_last(Payload {
                msg: final_slice,
                aad: &chunk_aad,
            })
            .map_err(|_| VaultError::Tamper("Final streaming chunk encryption failed"))?;
        write_chunk_frame(&mut writer, &final_ct)?;

        writer
            .flush()
            .map_err(|e| VaultError::Io(format!("Failed flushing encrypted file: {e}")))?;
        Ok(plain_read)
    })();

    if result.is_err() {
        let _ = secure_wipe_file(output_path);
    }
    result
}

/// Decrypts and authenticates `input_path` directly to `output_path` in 64 KiB streaming chunks
/// using `DecryptorBE32<XChaCha20Poly1305>`. Verifies every chunk tag, exact plaintext length,
/// and all trailing zero-padding bytes. If ANY verification fails, `output_path` is securely wiped
/// and deleted before returning `VaultError::Tamper`.
pub fn decrypt_file(
    input_path: &Path,
    output_path: &Path,
    file_key: &[u8],
    aad: &[u8],
) -> Result<u64, VaultError> {
    let secret = SecretKey256::from_slice(file_key)?;
    let result = (|| -> Result<u64, VaultError> {
        let in_file = File::open(input_path)
            .map_err(|e| VaultError::Io(format!("Cannot open ciphertext file: {e}")))?;
        let out_file = File::create(output_path)
            .map_err(|e| VaultError::Io(format!("Cannot create decrypted output file: {e}")))?;

        let mut reader = BufReader::with_capacity(CHUNK_BYTES + POLY1305_TAG_BYTES + 4, in_file);
        let mut writer = BufWriter::with_capacity(CHUNK_BYTES, out_file);

        let mut header = [0u8; FILE_HEADER_BYTES];
        reader
            .read_exact(&mut header)
            .map_err(|_| VaultError::Tamper("Encrypted file header is truncated"))?;
        if &header[0..4] != FILE_MAGIC {
            return Err(VaultError::Tamper("Invalid encrypted file magic"));
        }
        let expected_plain_size = u64::from_be_bytes(
            header[4..12]
                .try_into()
                .map_err(|_| VaultError::Tamper("Invalid header length field"))?,
        );
        let expected_padded_size = padding::padded_target_size(expected_plain_size);
        let stream_nonce = &header[12..FILE_HEADER_BYTES];

        let cipher = XChaCha20Poly1305::new_from_slice(secret.as_bytes())
            .map_err(|_| VaultError::InvalidArgument("Invalid XChaCha20Poly1305 key"))?;
        // `decrypt_last` consumes the decryptor, so keep it in an Option and take() it on the final chunk.
        let mut decryptor = Some(DecryptorBE32::from_aead(cipher, stream_nonce.into()));

        let mut chunk_aad = Vec::with_capacity(FILE_HEADER_BYTES + aad.len());
        chunk_aad.extend_from_slice(&header);
        chunk_aad.extend_from_slice(aad);

        let mut total_decrypted: u64 = 0;
        let mut plain_written: u64 = 0;

        let mut current_frame = read_chunk_frame(&mut reader)?
            .ok_or(VaultError::Tamper("Encrypted file has no ciphertext chunks"))?;

        loop {
            let next_frame = read_chunk_frame(&mut reader)?;
            let is_last = next_frame.is_none();

            let plain_chunk = Zeroizing::new(if is_last {
                decryptor
                    .take()
                    .ok_or(VaultError::Tamper("Decryptor already finalized"))?
                    .decrypt_last(Payload {
                        msg: &current_frame,
                        aad: &chunk_aad,
                    })
                    .map_err(|_| VaultError::Tamper("Final chunk failed authentication"))?
            } else {
                decryptor
                    .as_mut()
                    .ok_or(VaultError::Tamper("Decryptor already finalized"))?
                    .decrypt_next(Payload {
                        msg: &current_frame,
                        aad: &chunk_aad,
                    })
                    .map_err(|_| VaultError::Tamper("Chunk failed authentication"))?
            });

            total_decrypted = total_decrypted
                .checked_add(plain_chunk.len() as u64)
                .ok_or(VaultError::Tamper("Decrypted stream length overflow"))?;
            if total_decrypted > expected_padded_size {
                return Err(VaultError::Tamper(
                    "Decrypted stream exceeded authenticated padded length",
                ));
            }

            let remaining_plain = expected_plain_size.saturating_sub(plain_written);
            let to_write = usize::try_from(remaining_plain.min(plain_chunk.len() as u64)).unwrap_or(0);
            if to_write > 0 {
                writer
                    .write_all(&plain_chunk[..to_write])
                    .map_err(|e| VaultError::Io(format!("Failed writing decrypted plaintext: {e}")))?;
                plain_written += to_write as u64;
            }

            // Verify every trailing padding byte beyond expected_plain_size is strictly 0x00.
            if plain_chunk[to_write..].iter().any(|&b| b != 0) {
                return Err(VaultError::Tamper("Non-zero padding byte detected"));
            }

            match next_frame {
                Some(nf) => current_frame = nf,
                None => break,
            }
        }

        if plain_written != expected_plain_size {
            return Err(VaultError::Tamper(
                "Encrypted file ended before expected plaintext length",
            ));
        }

        writer
            .flush()
            .map_err(|e| VaultError::Io(format!("Failed flushing decrypted file: {e}")))?;
        Ok(plain_written)
    })();

    if result.is_err() {
        let _ = secure_wipe_file(output_path);
    }
    result
}

/// Symlink-safe secure wipe: overwrites every byte of `path` with zeros in 64 KiB chunks,
/// calls `sync_all()`, and unlinks the file.
pub fn secure_wipe_file(path: &Path) -> Result<bool, VaultError> {
    let meta = match fs::symlink_metadata(path) {
        Ok(m) => m,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(true),
        Err(e) => return Err(VaultError::Io(format!("Cannot inspect file for wipe: {e}"))),
    };

    // Never follow symlinks when overwriting.
    if meta.file_type().is_symlink() {
        fs::remove_file(path)
            .map_err(|e| VaultError::Io(format!("Failed removing symlink: {e}")))?;
        return Ok(true);
    }

    if !meta.is_file() {
        return Err(VaultError::InvalidArgument(
            "secure_wipe_file target must be a regular file",
        ));
    }

    let len = meta.len();
    if len > 0 {
        if let Ok(mut file) = OpenOptions::new().write(true).open(path) {
            let zeros = [0u8; CHUNK_BYTES];
            let _ = file.seek(SeekFrom::Start(0));
            let mut left = len;
            while left > 0 {
                let n = usize::try_from(left.min(CHUNK_BYTES as u64)).unwrap_or(CHUNK_BYTES);
                if file.write_all(&zeros[..n]).is_err() {
                    break;
                }
                left -= n as u64;
            }
            let _ = file.sync_all();
        }
    }

    match fs::remove_file(path) {
        Ok(()) => Ok(true),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(true),
        Err(e) => Err(VaultError::Io(format!("Failed unlinking wiped file: {e}"))),
    }
}

fn read_full_chunk<R: Read>(reader: &mut R, buf: &mut [u8]) -> Result<usize, VaultError> {
    let mut filled = 0usize;
    while filled < buf.len() {
        let n = reader
            .read(&mut buf[filled..])
            .map_err(|e| VaultError::Io(format!("Read error: {e}")))?;
        if n == 0 {
            break;
        }
        filled += n;
    }
    Ok(filled)
}

fn write_chunk_frame<W: Write>(writer: &mut W, ct: &[u8]) -> Result<(), VaultError> {
    let len = u32::try_from(ct.len())
        .map_err(|_| VaultError::InvalidArgument("Ciphertext chunk length overflow"))?;
    writer
        .write_all(&len.to_be_bytes())
        .map_err(|e| VaultError::Io(format!("Write frame length error: {e}")))?;
    writer
        .write_all(ct)
        .map_err(|e| VaultError::Io(format!("Write frame payload error: {e}")))?;
    Ok(())
}

fn read_chunk_frame<R: Read>(reader: &mut R) -> Result<Option<Vec<u8>>, VaultError> {
    let mut len_buf = [0u8; 4];
    let mut got = 0usize;
    while got < 4 {
        let n = reader
            .read(&mut len_buf[got..])
            .map_err(|e| VaultError::Io(format!("Read frame length error: {e}")))?;
        if n == 0 {
            return if got == 0 {
                Ok(None)
            } else {
                Err(VaultError::Tamper("Truncated chunk frame length"))
            };
        }
        got += n;
    }
    let frame_len = u32::from_be_bytes(len_buf) as usize;
    if frame_len < POLY1305_TAG_BYTES || frame_len > CHUNK_BYTES + POLY1305_TAG_BYTES {
        return Err(VaultError::Tamper("Invalid ciphertext chunk frame size"));
    }
    let mut frame = vec![0u8; frame_len];
    reader
        .read_exact(&mut frame)
        .map_err(|_| VaultError::Tamper("Truncated ciphertext chunk frame"))?;
    Ok(Some(frame))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn tmp_path(label: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        std::env::temp_dir().join(format!("vault_crypto_{label}_{nanos}"))
    }

    #[test]
    fn streaming_file_encrypt_decrypt_and_wipe_roundtrip() {
        let src = tmp_path("src");
        let enc = tmp_path("enc");
        let dec = tmp_path("dec");
        let key = [0x33u8; 32];
        let aad = b"entry-xchacha-test";

        let payload: Vec<u8> = (0..(CHUNK_BYTES * 2 + 1234)).map(|i| (i % 251) as u8).collect();
        fs::write(&src, &payload).unwrap();

        let written_plain = encrypt_file(&src, &enc, &key, aad).unwrap();
        assert_eq!(written_plain, payload.len() as u64);

        let dec_len = decrypt_file(&enc, &dec, &key, aad).unwrap();
        assert_eq!(dec_len, payload.len() as u64);
        assert_eq!(fs::read(&dec).unwrap(), payload);

        // Tamper one byte in the ciphertext and verify decrypt_file fails AND wipes output.
        let mut corrupted = fs::read(&enc).unwrap();
        let last = corrupted.len() - 1;
        corrupted[last] ^= 0x01;
        fs::write(&enc, &corrupted).unwrap();
        assert!(decrypt_file(&enc, &dec, &key, aad).is_err());
        assert!(!dec.exists());

        assert!(secure_wipe_file(&src).unwrap());
        assert!(secure_wipe_file(&enc).unwrap());
        assert!(!src.exists());
        assert!(!enc.exists());
    }
}
