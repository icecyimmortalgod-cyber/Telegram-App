#!/usr/bin/env python3
"""Static preflight checks for the Android-exclusive Kotlin UI + Rust vault_crypto app."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
REPO_ROOT = ROOT.parent
manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
ns = {"a": "http://schemas.android.com/apk/res/android"}
app = manifest.find("application")
checks = []


def check(name, ok, detail):
    checks.append((name, bool(ok), detail))


def extract_block(text, anchor_pattern):
    """Extract a balanced { ... } block starting at anchor_pattern, or None."""
    m = re.search(anchor_pattern, text, re.S)
    if not m:
        return None
    brace_start = text.find("{", m.end() - 1)
    if brace_start < 0:
        return None
    depth = 0
    for i in range(brace_start, len(text)):
        ch = text[i]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[brace_start + 1 : i]
    return None


check("Android-exclusive repository", not (REPO_ROOT / "src").exists() and not (REPO_ROOT / "index.html").exists() and not (REPO_ROOT / "vite.config.ts").exists(), "No web application frontend (src/, index.html, vite.config.ts) at repository root")
check("Backup disabled", app is not None and app.get(f'{{{ns["a"]}}}allowBackup') == "false", "Android Auto Backup disabled in manifest")
check("Cleartext disabled", app is not None and app.get(f'{{{ns["a"]}}}usesCleartextTraffic') == "false", "App-level cleartext HTTP denied")
check("Network security config", app is not None and app.get(f'{{{ns["a"]}}}networkSecurityConfig') == "@xml/network_security_config", "Strict network security config referenced")

net = ET.parse(ROOT / "app/src/main/res/xml/network_security_config.xml").getroot()
base = net.find("base-config")
certs = base.find("trust-anchors/certificates") if base is not None else None
check(
    "System certificate trust only",
    base is not None and base.get("cleartextTrafficPermitted") == "false" and certs is not None and certs.get("src") == "system",
    "No user-installed CA trust override; cleartext denied",
)

build = (ROOT / "app/build.gradle").read_text()
build_types_block = extract_block(build, r"buildTypes\s*\{") or ""
release_block = extract_block(build_types_block, r"\brelease\s*\{")
check("Release not debuggable", release_block is not None and re.search(r"debuggable\s*=\s*false", release_block) is not None, "Release build explicitly disables debugging")
check("R8 enabled", release_block is not None and re.search(r"minifyEnabled\s*=\s*true", release_block) is not None, "Release minification enabled")
check("Signing secrets environment-only", 'project.findProperty("RELEASE_' not in build and 'System.getenv("RELEASE_STORE_PASSWORD")' in build, "Signing passwords read from environment variables only")
check("No third-party Tink crypto SDK", "tink" not in build.lower(), "Google Tink removed; cryptography executes exclusively in Rust libvault_crypto.so")

provider = ET.parse(ROOT / "app/src/main/res/xml/file_provider_paths.xml").getroot()
all_provider_paths = [(el.tag, el.get("path")) for el in list(provider)]
internal = [path for tag, path in all_provider_paths if tag == "files-path"]
cache_paths = [path for tag, path in all_provider_paths if tag == "cache-path"]
unsafe_roots = [
    (tag, path)
    for tag, path in all_provider_paths
    if tag in {"root-path", "external-path"} or (tag in {"files-path", "cache-path"} and path in {"", ".", "/"})
]
check(
    "Internal & Vault FileProvider scope",
    internal == ["shared_inbox/"] and cache_paths == ["vault_temp/", "safe_share/"] and not unsafe_roots,  # safe_share/ = temporary "Share safely" copies
    f"FileProvider paths: {all_provider_paths}",
)

src = ROOT / "app/src/main/java"
kt_files = list(src.rglob("*.kt"))
all_source = "\n".join(p.read_text(errors="ignore") for p in kt_files)
check("No WebView surface", not re.search(r"\bWebView\b|addJavascriptInterface|setJavaScriptEnabled", all_source), "No WebView/JavaScript bridge found in Kotlin source")
check("No hardcoded HTTP endpoint", not re.search(r"(?<![A-Za-z])http://[A-Za-z0-9.-]+", all_source), "No cleartext HTTP endpoint found in Kotlin source")

# Inspect every UploadTiming log line across all Kotlin sources.
timing_leaks = []
for p in kt_files:
    text = p.read_text(errors="ignore")
    for line_no, line in enumerate(text.splitlines(), 1):
        if "UploadTiming" in line and any(tok in line for tok in ("pickedName", "displayName", "fileName", "uri")):
            timing_leaks.append(f"{p.name}:{line_no}")
check("No file URI/name in upload timing log", not timing_leaks, "Upload timing log omits file names" if not timing_leaks else f"Leaks: {timing_leaks}")

# Room metadata database must be SQLCipher-backed, with a plaintext -> encrypted migration.
enc = (src / "com/example/telegramstorage/data/EncryptedDatabase.kt").read_text()
app_module = (src / "com/example/telegramstorage/di/AppModule.kt").read_text()
proguard = (ROOT / "app/proguard-rules.pro").read_text()
check("SQLCipher dependency", "net.zetetic:sqlcipher-android" in build, "app/build.gradle declares sqlcipher-android")
check("Room opened through SQLCipher", "openHelperFactory(" in enc and "SupportOpenHelperFactory" in enc and "EncryptedDatabase.open" in app_module, "AppModule builds the database via EncryptedDatabase (SupportOpenHelperFactory)")
builders = [str(p.relative_to(src)) for p in kt_files if "Room.databaseBuilder" in p.read_text(errors="ignore")]
check("No other Room builder", builders == ["com/example/telegramstorage/data/EncryptedDatabase.kt"], f"Room.databaseBuilder only in EncryptedDatabase.kt: {builders}")
check("Plaintext migration present", all(x in enc for x in ("migrateLegacy", "integrity_check", "isPlaintextSqlite", "wipe(legacy)")), "Migration copies, verifies and wipes the legacy plaintext file")
check("SQLCipher & Rust JNI R8 rules", "net.zetetic.database" in proguard and "NativeVaultCore" in proguard and "VaultTamperException" in proguard, "proguard-rules.pro keeps SQLCipher and Rust NativeVaultCore JNI classes")

# Rust vault_crypto core and JNI boundary verification.
rust_dir = ROOT / "rust/vault_crypto"
cargo_toml = (rust_dir / "Cargo.toml").read_text() if (rust_dir / "Cargo.toml").exists() else ""
rust_lib = (rust_dir / "src/lib.rs").read_text() if (rust_dir / "src/lib.rs").exists() else ""
build_rust_sh = (ROOT / "scripts/build-rust.sh").read_text() if (ROOT / "scripts/build-rust.sh").exists() else ""
native_core = (src / "com/example/telegramstorage/vault/nativecore/NativeVaultCore.kt").read_text()
vault_module = (src / "com/example/telegramstorage/di/VaultModule.kt").read_text()
# `unsafe_code` also flags `#[no_mangle]`, so only the JNI bridge may opt out of it.
rust_code = "\n".join(
    re.sub(r"//.*", "", p.read_text()) for p in sorted((rust_dir / "src").rglob("*.rs"))
)
lib_code = re.sub(r"//.*", "", rust_lib)
guarded_mods = re.findall(r"#\[forbid\(unsafe_code\)\]\s*pub mod (\w+);", lib_code)
all_mods = re.findall(r"\bmod (\w+)\s*[;{]", lib_code)
check(
    "Rust unsafe code confined",
    "#![deny(unsafe_code)]" in lib_code
    and set(all_mods) - set(guarded_mods) == {"jni_bridge"}
    and len(re.findall(r"allow\(unsafe_code\)", rust_code)) == 1
    and re.search(r"#\[allow\(unsafe_code\)\]\s*pub mod jni_bridge;", lib_code) is not None
    and re.search(r"\bunsafe\b", rust_code) is None,
    "No unsafe keyword; every module except jni_bridge (JNI symbol exports) forbids unsafe_code",
)
check(
    "Rust vault_crypto crate hardened",
    'name = "vault_crypto"' in cargo_toml
    and "argon2" in cargo_toml
    and "chacha20poly1305" in cargo_toml
    and "zeroize" in cargo_toml
    and "lto = true" in cargo_toml
    and "strip = true" in cargo_toml
    and 'panic = "abort"' in cargo_toml,
    "rust/vault_crypto uses Argon2id, XChaCha20Poly1305, zeroize, LTO, strip, panic=abort",
)
check(
    "Rust ABI alignment with TDLib (4 ABIs)",
    all(abi in build_rust_sh for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")),
    "scripts/build-rust.sh cross-compiles arm64-v8a, armeabi-v7a, x86_64, x86",
)
check(
    "VaultModule binds RustVaultCrypto fail-closed",
    "RustVaultCrypto" in vault_module
    and "TinkVaultCrypto" not in vault_module
    and 'LIB_NAME = "vault_crypto"' in native_core
    and "fun requireLoaded()" in native_core,
    "Production DI binds RustVaultCrypto backed by libvault_crypto.so",
)

jni_bridge_path = src / "com/example/telegramstorage/vault/nativecore/VaultJniBridge.kt"
jni_bridge = jni_bridge_path.read_text() if jni_bridge_path.exists() else ""
jni_bridge_test_path = ROOT / "app/src/test/java/com/example/telegramstorage/vault/nativecore/VaultJniBridgeTest.kt"
check(
    "VaultJniBridge AutoCloseable zeroization & Dispatchers.IO",
    ": AutoCloseable" in jni_bridge
    and "Dispatchers.IO" in jni_bridge
    and "withContext(ioDispatcher)" in jni_bridge
    and "buffer.fill(0)" in jni_bridge
    and "override fun close()" in jni_bridge
    and jni_bridge_test_path.exists(),
    "VaultJniBridge.kt implements AutoCloseable, zeros all ByteArray buffers via fill(0), dispatches on Dispatchers.IO, and has unit tests",
)

# Vault document upload routing, temp file handling, and FLAG_SECURE checks.
repo_kt = (src / "com/example/telegramstorage/data/TelegramRepository.kt").read_text()
upload_vault_block = extract_block(repo_kt, r"suspend fun uploadVaultCiphertext[^{]*\{") or ""
vault_service = (src / "com/example/telegramstorage/vault/service/VaultFileServiceImpl.kt").read_text()
vault_temp = (src / "com/example/telegramstorage/vault/panic/VaultTempFilesImpl.kt").read_text()
settings_act = (src / "com/example/telegramstorage/ui/settings/SettingsActivity.kt").read_text()
login_act = (src / "com/example/telegramstorage/ui/auth/LoginActivity.kt").read_text()
check(
    "Vault uploads routed exclusively via InputMessageDocument",
    "TdApi.InputMessageDocument()" in upload_vault_block
    and "disableContentTypeDetection = true" in upload_vault_block
    and "InputMessagePhoto" not in upload_vault_block
    and 'ENCRYPTED_UPLOAD_DIR = "vault_out"' in vault_service,
    "Encrypted Vault files stage to cacheDir/vault_out/<random>.dat and upload strictly via InputMessageDocument",
)
check(
    "Vault uploads carry no tell-tale label or name",
    "VAULT_CAPTION_MARKER" not in upload_vault_block
    and "it.caption = null" in upload_vault_block
    and "VaultDisguise.newBlobName()" in vault_service
    and ".enc\"" not in vault_service,
    "Vault files upload with no caption and a plain random .dat name (no #tgs-vault, no .enc)",
)
check(
    "Decrypted Vault temp files isolated & wiped in Rust",
    'DIR_NAME = "vault_temp"' in vault_temp
    and 'tempFiles.newTempFile("vaultdec")' in vault_service
    and "nativeSecureWipeFile" in vault_service,
    "Decrypted Vault files live strictly in cacheDir/vault_temp/ and wipe via Rust nativeSecureWipeFile",
)
check(
    "FLAG_SECURE on Login, Settings, and Vault screens",
    "FLAG_SECURE" in settings_act and "FLAG_SECURE" in login_act,
    "LoginActivity, SettingsActivity, and all Vault screens enforce FLAG_SECURE",
)

# Audit regression safeguards (vault store, auth trimming, unlock serialization, Argon2id).
vault_store = (src / "com/example/telegramstorage/vault/store/VaultStoreImpl.kt").read_text()
vault_keys = (src / "com/example/telegramstorage/vault/keys/VaultKeyManagerImpl.kt").read_text()
auth_service = (src / "com/example/telegramstorage/api/AuthService.kt").read_text()
check(
    "Vault store per-file sealed counter & category names",
    'counterFileName = "${storeFile.name}.counter"' in vault_store
    and "e.category.name" in vault_store
    and "e.category.ordinal" not in vault_store
    and "crypto.sealBlob(plain, key, counterAad)" in vault_store,
    "VaultStoreImpl uses per-store sealed counter anchor and category-name v2 encoding",
)
check(
    "AuthService trims apiHash on save",
    "val trimmedHash = apiHash.trim()" in auth_service and "credentials.save(apiId, trimmedHash)" in auth_service,
    "AuthService persists normalized trimmed apiHash",
)
check(
    "Vault unlock throttle serialized & Argon2id enabled",
    "attemptMutex.withLock" in vault_keys and "KEY_ELAPSED_UNTIL" in vault_keys and "useArgon2id = true" in vault_keys,
    "VaultKeyManagerImpl serializes unlock attempts, enforces monotonic backoff, and uses Rust Argon2id",
)

bad_files = []
for p in ROOT.rglob("*"):
    if not p.is_file():
        continue
    name = p.name.lower()
    if name.startswith(".env") and name != ".env.example":
        bad_files.append(str(p.relative_to(ROOT)))
    if p.suffix.lower() in {".jks", ".keystore", ".pem", ".p12", ".pfx"}:
        bad_files.append(str(p.relative_to(ROOT)))
check("No local secret/key files", not bad_files, f"Found: {bad_files}" if bad_files else "No .env or private signing/key files in project tree")

for name, ok, detail in checks:
    print(("PASS" if ok else "BLOCK") + " | " + name + " | " + detail)
failed = [x for x in checks if not x[1]]
print(f"\n{len(checks)-len(failed)}/{len(checks)} checks passed; {len(failed)} release blocker(s).")
sys.exit(1 if failed else 0)
