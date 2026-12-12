//! Panic-safe JNI bridge exposing `libvault_crypto.so` to Kotlin on Android.
//!
//! Boundary guarantees:
//! - Every entry point wraps execution in `catch_unwind` so a Rust panic never unwinds across C ABI.
//! - All secret inputs (passwords, keys, recovery codes, pairing codes) arrive as `JByteArray` and
//!   are immediately wrapped in `Zeroizing<Vec<u8>>` so they are wiped on drop — never `JString`.
//! - Typed `VaultError` values map cleanly to Kotlin `VaultTamperException`,
//!   `IllegalArgumentException`, or `java.io.IOException`.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::ptr;

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use zeroize::Zeroizing;

use crate::{aead, file_crypto, kdf, padding, remote_lock, rng, streaming, VaultError};

const EXC_TAMPER: &str = "com/example/telegramstorage/vault/VaultTamperException";
const EXC_ILLEGAL_ARG: &str = "java/lang/IllegalArgumentException";
const EXC_IO: &str = "java/io/IOException";
const EXC_RUNTIME: &str = "java/lang/RuntimeException";

fn throw_vault_error(env: &mut JNIEnv, err: VaultError) {
    let (class, msg) = match &err {
        VaultError::InvalidArgument(m) => (EXC_ILLEGAL_ARG, m.to_string()),
        VaultError::Tamper(m) => (EXC_TAMPER, m.to_string()),
        VaultError::Io(m) => (EXC_IO, m.clone()),
    };
    let _ = env.throw_new(class, msg);
}

fn read_secret_bytes(env: &JNIEnv, arr: &JByteArray) -> Result<Zeroizing<Vec<u8>>, VaultError> {
    env.convert_byte_array(arr)
        .map(Zeroizing::new)
        .map_err(|_| VaultError::InvalidArgument("Could not read byte array from JNI"))
}

fn read_bytes(env: &JNIEnv, arr: &JByteArray) -> Result<Vec<u8>, VaultError> {
    env.convert_byte_array(arr)
        .map_err(|_| VaultError::InvalidArgument("Could not read byte array from JNI"))
}

fn read_public_string(env: &mut JNIEnv, s: &JString) -> Result<String, VaultError> {
    env.get_string(s)
        .map(Into::into)
        .map_err(|_| VaultError::InvalidArgument("Could not read string from JNI"))
}

fn to_jbyte_array(env: &mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => {
            let _ = env.throw_new(EXC_RUNTIME, "Failed to allocate JNI byte array");
            ptr::null_mut()
        }
    }
}

fn to_jstring(env: &mut JNIEnv, value: &str) -> jstring {
    match env.new_string(value) {
        Ok(s) => s.into_raw(),
        Err(_) => {
            let _ = env.throw_new(EXC_RUNTIME, "Failed to allocate JNI string");
            ptr::null_mut()
        }
    }
}

fn guard_bytes<F>(env: &mut JNIEnv, f: F) -> jbyteArray
where
    F: FnOnce(&mut JNIEnv) -> Result<Zeroizing<Vec<u8>>, VaultError>,
{
    match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(out)) => to_jbyte_array(env, &out),
        Ok(Err(err)) => {
            throw_vault_error(env, err);
            ptr::null_mut()
        }
        Err(_) => {
            let _ = env.throw_new(EXC_RUNTIME, "Native vault_crypto encountered an internal error");
            ptr::null_mut()
        }
    }
}

fn guard_string<F>(env: &mut JNIEnv, f: F) -> jstring
where
    F: FnOnce(&mut JNIEnv) -> Result<Option<String>, VaultError>,
{
    match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(Some(out))) => to_jstring(env, &out),
        Ok(Ok(None)) => ptr::null_mut(),
        Ok(Err(err)) => {
            throw_vault_error(env, err);
            ptr::null_mut()
        }
        Err(_) => {
            let _ = env.throw_new(EXC_RUNTIME, "Native vault_crypto encountered an internal error");
            ptr::null_mut()
        }
    }
}

fn guard_long<F>(env: &mut JNIEnv, f: F) -> jlong
where
    F: FnOnce(&mut JNIEnv) -> Result<i64, VaultError>,
{
    match catch_unwind(AssertUnwindSafe(|| f(env))) {
        Ok(Ok(v)) => v,
        Ok(Err(err)) => {
            throw_vault_error(env, err);
            -1
        }
        Err(_) => {
            let _ = env.throw_new(EXC_RUNTIME, "Native vault_crypto encountered an internal error");
            -1
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeRandomBytes(
    mut env: JNIEnv,
    _class: JClass,
    len: jint,
) -> jbyteArray {
    guard_bytes(&mut env, |_| {
        if len <= 0 {
            return Err(VaultError::InvalidArgument("Length must be positive"));
        }
        rng::random_bytes(len as usize)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeRandomRemoteName(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    guard_string(&mut env, |_| rng::random_remote_name().map(Some))
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeGenerateVaultFilename(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    guard_string(&mut env, |_| rng::random_vault_filename().map(Some))
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeSealBlob(
    mut env: JNIEnv,
    _class: JClass,
    plain: JByteArray,
    vault_key: JByteArray,
    aad: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        let plain_buf = read_secret_bytes(env, &plain)?;
        let key_buf = read_secret_bytes(env, &vault_key)?;
        let aad_buf = read_bytes(env, &aad)?;
        aead::seal_blob(&plain_buf, &key_buf, &aad_buf).map(Zeroizing::new)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeOpenBlob(
    mut env: JNIEnv,
    _class: JClass,
    sealed: JByteArray,
    vault_key: JByteArray,
    aad: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        let sealed_buf = read_bytes(env, &sealed)?;
        let key_buf = read_secret_bytes(env, &vault_key)?;
        let aad_buf = read_bytes(env, &aad)?;
        aead::open_blob(&sealed_buf, &key_buf, &aad_buf)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeWrapFileKey(
    mut env: JNIEnv,
    _class: JClass,
    file_key: JByteArray,
    vault_key: JByteArray,
    aad: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        let fk_buf = read_secret_bytes(env, &file_key)?;
        let vk_buf = read_secret_bytes(env, &vault_key)?;
        let aad_buf = read_bytes(env, &aad)?;
        aead::wrap_file_key(&fk_buf, &vk_buf, &aad_buf).map(Zeroizing::new)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeUnwrapFileKey(
    mut env: JNIEnv,
    _class: JClass,
    wrapped: JByteArray,
    vault_key: JByteArray,
    aad: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        let wrapped_buf = read_bytes(env, &wrapped)?;
        let vk_buf = read_secret_bytes(env, &vault_key)?;
        let aad_buf = read_bytes(env, &aad)?;
        aead::unwrap_file_key(&wrapped_buf, &vk_buf, &aad_buf)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeKeyWrapSeal(
    mut env: JNIEnv,
    _class: JClass,
    wrap_key: JByteArray,
    plain: JByteArray,
    aad: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        let wk = read_secret_bytes(env, &wrap_key)?;
        let p = read_secret_bytes(env, &plain)?;
        let a = read_bytes(env, &aad)?;
        aead::key_wrap_seal(&wk, &p, &a).map(Zeroizing::new)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeKeyWrapOpen(
    mut env: JNIEnv,
    _class: JClass,
    wrap_key: JByteArray,
    sealed: JByteArray,
    aad: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        let wk = read_secret_bytes(env, &wrap_key)?;
        let s = read_bytes(env, &sealed)?;
        let a = read_bytes(env, &aad)?;
        aead::key_wrap_open(&wk, &s, &a)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeNewStreamHeader(
    mut env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    guard_bytes(&mut env, |_| {
        streaming::new_stream_header().map(|h| Zeroizing::new(h.to_vec()))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeDeriveStreamKey(
    mut env: JNIEnv,
    _class: JClass,
    file_key: JByteArray,
    header: JByteArray,
    aad: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        let fk = read_secret_bytes(env, &file_key)?;
        let hdr = read_bytes(env, &header)?;
        let a = read_bytes(env, &aad)?;
        let derived = streaming::derive_stream_key(&fk, &hdr, &a)?;
        Ok(Zeroizing::new(derived.to_vec()))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeEncryptSegment(
    mut env: JNIEnv,
    _class: JClass,
    derived_key: JByteArray,
    header: JByteArray,
    segment_index: jint,
    is_last: jboolean,
    plain: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        if segment_index < 0 {
            return Err(VaultError::InvalidArgument("Negative segment index"));
        }
        let dk = read_secret_bytes(env, &derived_key)?;
        let hdr = read_bytes(env, &header)?;
        let p = read_secret_bytes(env, &plain)?;
        streaming::encrypt_segment(&dk, &hdr, segment_index as u32, is_last == JNI_TRUE, &p)
            .map(Zeroizing::new)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeDecryptSegment(
    mut env: JNIEnv,
    _class: JClass,
    derived_key: JByteArray,
    header: JByteArray,
    segment_index: jint,
    is_last: jboolean,
    cipher: JByteArray,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        if segment_index < 0 {
            return Err(VaultError::Tamper("Invalid segment index"));
        }
        let dk = read_secret_bytes(env, &derived_key)?;
        let hdr = read_bytes(env, &header)?;
        let c = read_bytes(env, &cipher)?;
        streaming::decrypt_segment(&dk, &hdr, segment_index as u32, is_last == JNI_TRUE, &c)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeEncryptFile(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
    output_path: JString,
    file_key: JByteArray,
    aad: JByteArray,
) -> jlong {
    guard_long(&mut env, |env| {
        let in_p = read_public_string(env, &input_path)?;
        let out_p = read_public_string(env, &output_path)?;
        let fk = read_secret_bytes(env, &file_key)?;
        let a = read_bytes(env, &aad)?;
        let plain_len = file_crypto::encrypt_file(Path::new(&in_p), Path::new(&out_p), &fk, &a)?;
        i64::try_from(plain_len)
            .map_err(|_| VaultError::InvalidArgument("File length exceeds i64"))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeDecryptFile(
    mut env: JNIEnv,
    _class: JClass,
    input_path: JString,
    output_path: JString,
    file_key: JByteArray,
    aad: JByteArray,
) -> jlong {
    guard_long(&mut env, |env| {
        let in_p = read_public_string(env, &input_path)?;
        let out_p = read_public_string(env, &output_path)?;
        let fk = read_secret_bytes(env, &file_key)?;
        let a = read_bytes(env, &aad)?;
        let plain_len = file_crypto::decrypt_file(Path::new(&in_p), Path::new(&out_p), &fk, &a)?;
        i64::try_from(plain_len)
            .map_err(|_| VaultError::InvalidArgument("File length exceeds i64"))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeSecureWipeFile(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> jboolean {
    match catch_unwind(AssertUnwindSafe(|| {
        let p = read_public_string(&mut env, &path)?;
        file_crypto::secure_wipe_file(Path::new(&p))
    })) {
        Ok(Ok(true)) => JNI_TRUE,
        Ok(Ok(false)) => JNI_FALSE,
        Ok(Err(err)) => {
            throw_vault_error(&mut env, err);
            JNI_FALSE
        }
        Err(_) => {
            let _ = env.throw_new(EXC_RUNTIME, "Native vault_crypto encountered an internal error");
            JNI_FALSE
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeArgon2id(
    mut env: JNIEnv,
    _class: JClass,
    password: JByteArray,
    salt: JByteArray,
    m_cost_kib: jint,
    t_cost: jint,
    p_cost: jint,
    dk_len: jint,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        if m_cost_kib < 1 || t_cost < 1 || p_cost < 1 || dk_len < 1 {
            return Err(VaultError::InvalidArgument("Invalid Argon2id parameters"));
        }
        let pw = read_secret_bytes(env, &password)?;
        let s = read_bytes(env, &salt)?;
        kdf::argon2id_derive(
            &pw,
            &s,
            m_cost_kib as u32,
            t_cost as u32,
            p_cost as u32,
            dk_len as usize,
        )
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativePbkdf2Sha256(
    mut env: JNIEnv,
    _class: JClass,
    password: JByteArray,
    salt: JByteArray,
    iterations: jint,
    dk_len: jint,
) -> jbyteArray {
    guard_bytes(&mut env, |env| {
        if iterations < 1 || dk_len < 1 {
            return Err(VaultError::InvalidArgument("Invalid PBKDF2 parameters"));
        }
        let pw = read_secret_bytes(env, &password)?;
        let s = read_bytes(env, &salt)?;
        kdf::pbkdf2_sha256(&pw, &s, iterations as u32, dk_len as usize)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeGenerateRecoveryCodeBytes(
    mut env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    guard_bytes(&mut env, |_| {
        kdf::generate_recovery_code().map(|s| Zeroizing::new(s.as_bytes().to_vec()))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeDeriveRecoveryKey(
    mut env: JNIEnv,
    _class: JClass,
    code_utf8: JByteArray,
    salt: JByteArray,
) -> jbyteArray {
    match catch_unwind(AssertUnwindSafe(|| -> Result<Option<Zeroizing<Vec<u8>>>, VaultError> {
        let code = read_secret_bytes(&env, &code_utf8)?;
        let s = read_bytes(&env, &salt)?;
        Ok(kdf::derive_recovery_key(&code, &s)?.map(|k| Zeroizing::new(k.to_vec())))
    })) {
        Ok(Ok(Some(out))) => to_jbyte_array(&mut env, &out),
        Ok(Ok(None)) => ptr::null_mut(),
        Ok(Err(err)) => {
            throw_vault_error(&mut env, err);
            ptr::null_mut()
        }
        Err(_) => {
            let _ = env.throw_new(EXC_RUNTIME, "Native vault_crypto encountered an internal error");
            ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativePaddedTargetSize(
    mut env: JNIEnv,
    _class: JClass,
    plain_size: jlong,
) -> jlong {
    guard_long(&mut env, |_| {
        if plain_size < 0 {
            Err(VaultError::InvalidArgument("plainSize must be non-negative"))
        } else {
            Ok(padding::padded_target_size(plain_size as u64) as i64)
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeNewPairingCodeBytes(
    mut env: JNIEnv,
    _class: JClass,
) -> jbyteArray {
    guard_bytes(&mut env, |_| remote_lock::new_pairing_code_bytes())
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeCreateRemoteLockCommand(
    mut env: JNIEnv,
    _class: JClass,
    pairing_code_utf8: JByteArray,
    now_ms: jlong,
) -> jstring {
    guard_string(&mut env, |env| {
        let code = read_secret_bytes(env, &pairing_code_utf8)?;
        remote_lock::create_command(&code, now_ms).map(Some)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_example_telegramstorage_vault_nativecore_NativeVaultCore_nativeVerifyRemoteLockCommand(
    mut env: JNIEnv,
    _class: JClass,
    pairing_code_utf8: JByteArray,
    command: JString,
    now_ms: jlong,
    not_before_ms: jlong,
) -> jstring {
    guard_string(&mut env, |env| {
        let code = read_secret_bytes(env, &pairing_code_utf8)?;
        let cmd = read_public_string(env, &command)?;
        Ok(
            remote_lock::verify_command(&code, &cmd, now_ms, not_before_ms)
                .map(|(ts, nonce)| format!("{ts}:{nonce}")),
        )
    })
}
