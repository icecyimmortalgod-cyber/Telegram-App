import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const PORT = Number(process.env.PORT || 3000);
const SCRIPT_DIR = path.dirname(fileURLToPath(import.meta.url));
const REPO_ROOT = path.resolve(SCRIPT_DIR, "..");

const ALLOWED_SOURCES = {
  "VaultJniBridge.kt": "TelegramStorageApp/app/src/main/java/com/example/telegramstorage/vault/nativecore/VaultJniBridge.kt",
  "VaultJniBridgeTest.kt": "TelegramStorageApp/app/src/test/java/com/example/telegramstorage/vault/nativecore/VaultJniBridgeTest.kt",
  "NativeVaultCore.kt": "TelegramStorageApp/app/src/main/java/com/example/telegramstorage/vault/nativecore/NativeVaultCore.kt",
  "RustVaultCrypto.kt": "TelegramStorageApp/app/src/main/java/com/example/telegramstorage/vault/crypto/RustVaultCrypto.kt",
  "jni_bridge.rs": "TelegramStorageApp/rust/vault_crypto/src/jni_bridge.rs",
};

function runPreflight() {
  try {
    const out = execFileSync("python3", ["TelegramStorageApp/scripts/security-preflight.py"], {
      cwd: REPO_ROOT,
      encoding: "utf8",
      timeout: 5000,
    });
    return parsePreflight(true, out);
  } catch (err) {
    const stdout = err?.stdout ? String(err.stdout) : "";
    const stderr = err?.stderr ? String(err.stderr) : String(err?.message || err);
    return parsePreflight(false, `${stdout}\n${stderr}`);
  }
}

function parsePreflight(ok, output) {
  const checks = output
    .trim()
    .split("\n")
    .filter((line) => line.startsWith("PASS |") || line.startsWith("BLOCK |"))
    .map((line) => {
      const [status, name, ...rest] = line.split(" | ");
      return {
        ok: status === "PASS",
        name: name || "",
        detail: rest.join(" | "),
      };
    });
  const passed = checks.filter((c) => c.ok).length;
  return {
    ok: ok && passed === checks.length,
    passed,
    failed: checks.length - passed,
    total: checks.length,
    checks,
  };
}

function renderHtml() {
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
  <title>Telegram Storage</title>
  <meta name="description" content="Your private cloud, powered by your own Telegram account. Browse categories, track dusty files, view storage &amp; calendar timelines, and protect files in an encrypted vault." />
  <meta property="og:title" content="Telegram Storage" />
  <meta property="og:description" content="Your private cloud, powered by your own Telegram account. Browse categories, track dusty files, view storage &amp; calendar timelines, and protect files in an encrypted vault." />
  <link rel="preconnect" href="https://fonts.googleapis.com" />
  <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin />
  <link rel="prefetch" href="/api/preflight" as="fetch" crossorigin />
  <link rel="prefetch" href="/api/source/VaultJniBridge.kt" as="fetch" crossorigin />
  <link href="https://fonts.googleapis.com/css2?family=JetBrains+Mono:wght@400;600;700&family=Plus+Jakarta+Sans:wght@400;500;600;700&display=swap" rel="stylesheet" />
  <link rel="stylesheet" href="/preview.css" />
  <script type="speculationrules">
    {
      "prefetch": [
        { "source": "list", "urls": ["/api/preflight", "/api/source/VaultJniBridge.kt", "/api/source/jni_bridge.rs"] }
      ]
    }
  </script>
</head>
<body>
  <header class="topbar">
    <a href="#preview" class="brand-wordmark">Telegram Storage</a>

    <!-- Interactive Morphing Menu Bar + Safe-Triangle Submenu -->
    <nav class="topbar-nav" id="topbar-nav" aria-label="Workspace navigation">
      <div class="topbar-pill" id="topbar-pill" aria-hidden="true"></div>
      <a href="#preview" class="topbar-link active" data-nav="preview">
        <span>Preview</span>
      </a>
      <a href="#source" class="topbar-link" data-nav="source">
        <span>VaultJniBridge</span>
        <kbd class="kbd-hint">2</kbd>
      </a>
      <a href="#preflight" class="topbar-link" data-nav="preflight">
        <span>Preflight</span>
        <kbd class="kbd-hint">3</kbd>
      </a>
      <a href="#build" class="topbar-link" data-nav="build">
        <span>Build</span>
        <kbd class="kbd-hint">4</kbd>
      </a>

      <!-- Safe-Triangle Hover Menu -->
      <div class="menu-dropdown-wrap" id="actions-menu-wrap">
        <button type="button" class="topbar-link menu-trigger" id="actions-menu-trigger" aria-haspopup="true" aria-expanded="false">
          <span>Actions</span>
          <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2"><path d="m6 9 6 6 6-6"/></svg>
        </button>
        <div class="safe-menu-popover" id="safe-menu-popover" role="menu">
          <button class="safe-menu-item has-sub" type="button" data-submenu="sub-upload" role="menuitem">
            <span>Upload Route</span>
            <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="m9 18 6-6-6-6"/></svg>
          </button>
          <button class="safe-menu-item has-sub" type="button" data-submenu="sub-vault" role="menuitem">
            <span>Vault &amp; Auth</span>
            <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="m9 18 6-6-6-6"/></svg>
          </button>
          <button class="safe-menu-item has-sub" type="button" data-submenu="sub-ux" role="menuitem">
            <span>Motion &amp; UX Tools</span>
            <svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="m9 18 6-6-6-6"/></svg>
          </button>

          <!-- Submenu Flyout -->
          <div class="safe-submenu" id="safe-submenu" role="menu">
            <div class="submenu-group" data-sub="sub-upload">
              <button class="safe-menu-item" type="button" data-cmd="upload-photo">Upload Photo (InputMessagePhoto)</button>
              <button class="safe-menu-item" type="button" data-cmd="upload-video">Upload Video (InputMessageDocument)</button>
              <button class="safe-menu-item" type="button" data-cmd="upload-vault">Encrypt to Private Vault (.enc)</button>
            </div>
            <div class="submenu-group" data-sub="sub-vault">
              <button class="safe-menu-item" type="button" data-cmd="open-vault">Open Safe Dial</button>
              <button class="safe-menu-item" type="button" data-cmd="open-otp">Verify OTP Autofill</button>
              <button class="safe-menu-item" type="button" data-cmd="lock-vault">Lock Vault Now</button>
            </div>
            <div class="submenu-group" data-sub="sub-ux">
              <button class="safe-menu-item" type="button" data-cmd="sync-swr">Simulate SWR Sync (Skeleton)</button>
              <button class="safe-menu-item" type="button" data-cmd="toggle-triangle">Toggle Safe-Triangle Overlay</button>
              <button class="safe-menu-item" type="button" data-cmd="open-cmd">Open Command Menu (⌘K)</button>
            </div>
          </div>
          <svg class="safe-triangle-svg" id="safe-triangle-svg" aria-hidden="true">
            <polygon id="safe-triangle-poly" points="0,0 0,0 0,0" />
          </svg>
        </div>
      </div>
    </nav>

    <div class="topbar-actions">
      <button id="cmd-open-btn" class="cmd-trigger-btn" type="button" aria-label="Open Command Menu">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"/><path d="m21 21-4.3-4.3"/></svg>
        <span>Commands</span>
        <kbd class="kbd-hint">⌘K</kbd>
      </button>
      <button id="topbar-preflight-btn" class="primary-cta" type="button">Run Preflight</button>
    </div>
  </header>

  <main class="workspace">
    <!-- Left Focal Anchor: Interactive Android App Preview -->
    <section class="phone-column" id="phone-column" aria-label="Interactive Android app preview">
      <div class="phone-caption">
        <strong>Android App Preview</strong>
        <span>Kotlin UI · Rust libvault_crypto.so</span>
      </div>

      <div class="phone-shell">
        <div class="phone-screen" id="phone-screen">
          <!-- Predictive Back Edge Scrim + Visual Peel Indicator -->
          <div class="predictive-back-edge" id="predictive-back-edge" aria-hidden="true"></div>
          <div class="predictive-back-pill" id="predictive-back-pill" aria-hidden="true">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4"><path d="m15 18-6-6 6-6"/></svg>
          </div>

          <div class="android-status">
            <span class="tabular">9:41</span>
            <span class="camera-punch" aria-hidden="true"></span>
            <span class="status-right">
              <span id="flag-secure-indicator" class="flag-secure-text">FLAG_SECURE</span>
              <span class="tabular">5G · 96%</span>
            </span>
          </div>

          <div class="app-bar">
            <div>
              <h2 id="app-bar-title" class="app-bar-title">Telegram Storage</h2>
              <span id="app-bar-meta" class="app-bar-meta">Personal Cloud</span>
            </div>
            <button id="sync-swr-btn" class="app-bar-action" type="button" title="Refresh channel cache (SWR)" aria-label="Refresh channel cache">
              <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M21 12a9 9 0 0 0-9-9 9.75 9.75 0 0 0-6.74 2.74L3 8"/><path d="M3 3v5h5"/><path d="M3 12a9 9 0 0 0 9 9 9.75 9.75 0 0 0 6.74-2.74L21 16"/><path d="M16 16h5v5"/></svg>
            </button>
          </div>

          <div class="screen-body" id="screen-body">
            <!-- TAB 1: HOME -->
            <div class="screen-tab active" data-tab="home">
              <div class="search-box">
                <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="#6e7d96" stroke-width="2"><circle cx="11" cy="11" r="8"/><path d="m21 21-4.3-4.3"/></svg>
                <input id="home-search-input" type="search" placeholder="Search files or type 'vault'" aria-label="Search files" />
                <button id="home-cmd-chip" class="search-kbd-chip" type="button" title="Command Menu (Ctrl+K)">⌘K</button>
              </div>

              <!-- Bento UI Motion Grid -->
              <div class="bento-grid" id="bento-grid">
                <div class="bento-card bento-hero squircle-card" data-bento-action="storage">
                  <div class="bento-spotlight" aria-hidden="true"></div>
                  <div class="bento-top">
                    <div>
                      <h3 class="buddy-title">Personal Cloud</h3>
                      <p class="buddy-sub">Hold + and drag thumb to upload standard or Vault files.</p>
                    </div>
                    <span id="swr-sync-pill" class="swr-pill">Cached</span>
                  </div>
                  <div class="buddy-metrics">
                    <div>
                      <div id="buddy-file-count" class="metric-val tabular numeric-slot">6</div>
                      <div class="metric-lbl">Files</div>
                    </div>
                    <div>
                      <div id="buddy-size-total" class="metric-val tabular">285.4 MB</div>
                      <div class="metric-lbl">Standard</div>
                    </div>
                    <div>
                      <div id="buddy-vault-count" class="metric-val tabular numeric-slot">3</div>
                      <div class="metric-lbl">Vault</div>
                    </div>
                  </div>
                </div>
              </div>

              <div class="section-label">
                <span>Categories</span>
                <span style="font-weight:400;color:var(--text-muted)">Bento Motion Grid</span>
              </div>
              <div id="cat-grid" class="bento-cat-grid"></div>

              <div class="section-label">
                <span>Recent Files</span>
                <button id="open-otp-btn" class="inline-text-btn" type="button">OTP Login Test</button>
              </div>
              <div id="home-file-list" class="file-list"></div>
            </div>

            <!-- TAB 2: STORAGE -->
            <div class="screen-tab" data-tab="storage">
              <div class="storage-summary squircle-card">
                <div style="font-size:0.78rem;color:var(--text-secondary)">Total Telegram Storage</div>
                <div id="storage-total-mb" class="storage-big tabular">0 MB</div>
                <div id="storage-total-files" style="font-size:0.76rem;color:var(--text-muted);margin-top:2px">0 files</div>
                <div id="storage-bar-track" class="bar-track"></div>
                <div id="storage-category-rows"></div>
                <button id="open-storage-analysis-btn" class="action-btn-full" type="button">Detailed Storage Analysis</button>
              </div>

              <div class="storage-summary squircle-card">
                <div style="display:flex;align-items:center;justify-content:space-between">
                  <div>
                    <div style="font-size:0.84rem;font-weight:600">Local TDLib Preview Cache</div>
                    <div style="font-size:0.74rem;color:var(--text-muted);margin-top:2px">Stored in noBackupFilesDir</div>
                  </div>
                  <div id="storage-cache-mb" class="mono tabular" style="font-weight:700">148 MB</div>
                </div>
                <button id="clear-cache-btn" class="action-btn-secondary" type="button">Clear Preview Cache</button>
              </div>
            </div>

            <!-- TAB 3: PRIVATE VAULT -->
            <div class="screen-tab" data-tab="vault">
              <div id="vault-locked-view">
                <div class="vault-header-row">
                  <span>2D Square Safe Dial</span>
                  <span id="vault-combo-timer" class="mono tabular numeric-timer">Timer 20s</span>
                </div>

                <div class="combo-slots" aria-label="Entered combination digits">
                  <div class="combo-slot active"></div>
                  <div class="combo-slot"></div>
                  <div class="combo-slot"></div>
                  <div class="combo-slot"></div>
                </div>

                <div class="safe-square squircle-card" id="safe-square" aria-label="Rotate vault safe dial">
                  <span class="safe-bolt tl" aria-hidden="true"></span>
                  <span class="safe-bolt tr" aria-hidden="true"></span>
                  <span class="safe-bolt bl" aria-hidden="true"></span>
                  <span class="safe-bolt br" aria-hidden="true"></span>
                  <span class="safe-pointer" aria-hidden="true"></span>

                  <div class="safe-ring" id="safe-ring">
                    <div class="safe-handle-rotor" id="safe-handle-rotor">
                      <span class="safe-handle-bar" aria-hidden="true"></span>
                      <div class="safe-center-readout">
                        <div id="safe-center-digit" class="safe-center-digit tabular">0</div>
                        <div class="safe-dwell-bar"><div id="safe-dwell-fill" class="safe-dwell-fill"></div></div>
                      </div>
                    </div>
                  </div>
                </div>

                <div id="vault-status-msg" class="vault-status-msg">
                  Rotate the square safe handle and pause briefly on each digit
                </div>
                <button id="vault-reset-dial-btn" class="action-btn-secondary" type="button">Reset Dial</button>
              </div>

              <div id="vault-passphrase-view" style="display:none">
                <div class="vault-passphrase-box squircle-card">
                  <h3 style="margin:0 0 6px;font-size:0.95rem">Dial Timer Expired</h3>
                  <p style="margin:0;font-size:0.78rem;color:var(--text-secondary)">
                    Enter your master passphrase to derive the 256-bit key via Rust Argon2id (64 MiB, t=3, p=4).
                  </p>
                  <input id="vault-passphrase-input" type="password" placeholder="Enter master passphrase" autocomplete="off" />
                  <div id="vault-passphrase-error" style="font-size:0.75rem;color:var(--accent-rose);margin-top:6px;min-height:18px"></div>
                  <button id="vault-passphrase-submit" class="action-btn-full" type="button">Unlock with Passphrase</button>
                </div>
              </div>

              <div id="vault-unlocked-view" style="display:none">
                <div class="vault-header-row">
                  <span style="color:var(--accent-emerald);font-weight:600">Encrypted Vault Open</span>
                  <span id="vault-autolock-label" class="mono tabular numeric-timer">Auto-lock 1:00</span>
                </div>

                <div class="vault-controls-row">
                  <button id="vault-lock-btn" class="vault-btn" type="button">Lock Now</button>
                  <button id="vault-panic-btn" class="vault-btn danger" type="button">Panic Wipe</button>
                </div>

                <button id="vault-add-private-btn" class="action-btn-full" type="button" style="margin-top:0;margin-bottom:14px">
                  Add Private File (.enc)
                </button>

                <div class="section-label">
                  <span>Encrypted Files</span>
                  <span style="font-weight:400;color:var(--text-muted)">Tap to decrypt</span>
                </div>
                <div id="vault-file-list" class="file-list"></div>
              </div>
            </div>

            <!-- TAB 4: SETTINGS -->
            <div class="screen-tab" data-tab="settings">
              <div class="setting-group squircle-card">
                <div class="setting-row">
                  <div>
                    <div class="setting-title">Auto-Lock Timer</div>
                    <div class="setting-desc">Wipes VaultKey from memory after inactivity</div>
                  </div>
                  <div class="seg-group">
                    <button class="seg-btn autolock-seg-btn" data-sec="30" type="button">30s</button>
                    <button class="seg-btn autolock-seg-btn active" data-sec="60" type="button">1m</button>
                    <button class="seg-btn autolock-seg-btn" data-sec="300" type="button">5m</button>
                  </div>
                </div>
                <div class="setting-row">
                  <div>
                    <div class="setting-title">Dial Sound &amp; Haptics</div>
                    <div class="setting-desc">Tactile clicks and Web Vibration feedback</div>
                  </div>
                  <button id="toggle-sound-ticks" class="toggle-switch on" type="button" aria-label="Toggle dial sound ticks"></button>
                </div>
                <div class="setting-row">
                  <div>
                    <div class="setting-title">Hide Vault Tab</div>
                    <div class="setting-desc">Conceals Private Vault until searched in Home</div>
                  </div>
                  <button id="toggle-hide-vault" class="toggle-switch" type="button" aria-label="Toggle hide vault tab"></button>
                </div>
              </div>

              <div class="setting-group squircle-card">
                <div class="setting-row">
                  <div>
                    <div class="setting-title">Screen Capture Protection</div>
                    <div class="setting-desc">FLAG_SECURE enabled on Login, Settings, and Vault</div>
                  </div>
                  <span class="mono" style="font-size:0.74rem;color:var(--accent-emerald)">Active</span>
                </div>
                <div class="setting-row">
                  <div>
                    <div class="setting-title">Rust Cryptography Engine</div>
                    <div class="setting-desc">VaultJniBridge · AutoCloseable · Dispatchers.IO</div>
                  </div>
                  <span class="mono" style="font-size:0.74rem;color:var(--text-secondary)">XChaCha20</span>
                </div>
                <div class="setting-row">
                  <div>
                    <div class="setting-title">Local Database</div>
                    <div class="setting-desc">Room + SQLCipher · Auto Backup excluded</div>
                  </div>
                  <span class="mono" style="font-size:0.74rem;color:var(--text-secondary)">Encrypted</span>
                </div>
              </div>
            </div>
          </div>

          <!-- Long-Press + Thumb-Drag Radial Upload Overlay -->
          <div class="fab-layer">
            <div id="fab-scrim" class="fab-scrim"></div>
            <div id="radial-hint" class="radial-hint">Drag thumb to file type · Circle grows as thumb nears</div>

            <button class="radial-node" data-upload-type="photo" type="button" aria-label="Upload Photo">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="3" width="18" height="18" rx="3"/><circle cx="8.5" cy="8.5" r="1.5"/><path d="m21 15-5-5L5 21"/></svg>
              <span>Photo</span>
            </button>
            <button class="radial-node" data-upload-type="video" type="button" aria-label="Upload Video">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="2" y="5" width="15" height="14" rx="2"/><path d="m17 10 5-3v10l-5-3z"/></svg>
              <span>Video</span>
            </button>
            <button class="radial-node" data-upload-type="doc" type="button" aria-label="Upload Document">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><path d="M14 2v6h6"/></svg>
              <span>Doc</span>
            </button>
            <button class="radial-node vault-node" data-upload-type="vault" type="button" aria-label="Add Private Vault File">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="#10b981" stroke-width="2"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>
              <span>Vault</span>
            </button>

            <button id="fab-btn" class="fab-btn" type="button" aria-label="Hold and drag to upload file">
              <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4"><path d="M12 5v14M5 12h14"/></svg>
            </button>
          </div>

          <!-- Detailed Storage Analysis Swipeable Sheet -->
          <div id="storage-modal" class="phone-modal" role="dialog" aria-label="Detailed Storage Analysis">
            <div class="phone-sheet" data-swipe-sheet="storage-modal">
              <div class="sheet-handle-hit" title="Drag down to dismiss"><div class="sheet-handle"></div></div>
              <div class="sheet-header">
                <h3>Detailed Storage Analysis</h3>
                <button id="close-storage-modal" class="sheet-close" type="button">Done</button>
              </div>
              <div class="chart-block">
                <h4>Storage Breakdown by File Type</h4>
                <div class="pie-layout">
                  <svg id="pie-svg" width="120" height="120" viewBox="0 0 120 120"></svg>
                  <div id="pie-legend" class="pie-legend"></div>
                </div>
              </div>
              <div class="chart-block">
                <h4>6-Month Usage Timeline (Standard vs Vault)</h4>
                <div id="timeline-readout" class="mono tabular" style="font-size:0.72rem;color:var(--text-secondary);margin-bottom:8px"></div>
                <svg id="timeline-svg" width="100%" height="118" viewBox="0 0 310 118"></svg>
              </div>
            </div>
          </div>

          <!-- Decrypted Vault / Media Preview Swipeable Sheet -->
          <div id="viewer-modal" class="phone-modal" role="dialog" aria-label="Decrypted Vault Viewer">
            <div class="phone-sheet" data-swipe-sheet="viewer-modal">
              <div class="sheet-handle-hit" title="Drag down to dismiss"><div class="sheet-handle"></div></div>
              <div class="sheet-header">
                <h3 id="viewer-title">Decrypted File</h3>
                <button id="close-viewer-modal" class="sheet-close" type="button">Close &amp; Wipe</button>
              </div>
              <div class="blur-preview-box" id="viewer-blur-box">
                <div class="blur-placeholder" id="viewer-blur-placeholder"></div>
                <div class="blur-sharp-layer" id="viewer-sharp-layer"></div>
                <span class="blur-badge mono" id="viewer-blur-badge">MiniThumb -> Full</span>
              </div>
              <div class="chart-block">
                <h4>Authenticated Plaintext Preview (cacheDir/vault_temp/)</h4>
                <p id="viewer-summary" style="margin:0 0 10px;font-size:0.8rem;color:var(--text-secondary)"></p>
                <div style="font-size:0.72rem;color:var(--text-muted)">Telegram Remote Ciphertext Name</div>
                <div id="viewer-remote" class="mono" style="font-size:0.74rem;color:var(--accent-emerald);word-break:break-all;margin-top:3px"></div>
              </div>
            </div>
          </div>

          <!-- One-Time Code Autofill Swipeable Sheet -->
          <div id="otp-modal" class="phone-modal" role="dialog" aria-label="One-time code verification">
            <div class="phone-sheet" data-swipe-sheet="otp-modal">
              <div class="sheet-handle-hit" title="Drag down to dismiss"><div class="sheet-handle"></div></div>
              <div class="sheet-header">
                <h3>Enter Telegram Code</h3>
                <button id="close-otp-modal" class="sheet-close" type="button">Close</button>
              </div>
              <p class="otp-sub">Supports SMS one-time-code autofill and clipboard paste. Try typing or pasting 5 digits.</p>
              <div class="otp-wrap">
                <div class="otp-boxes" id="otp-boxes" aria-hidden="true">
                  <div class="otp-box active"></div>
                  <div class="otp-box"></div>
                  <div class="otp-box"></div>
                  <div class="otp-box"></div>
                  <div class="otp-box"></div>
                </div>
                <input id="otp-input" class="otp-hidden-input" type="text" inputmode="numeric" autocomplete="one-time-code" pattern="[0-9]*" maxlength="5" aria-label="5-digit verification code" />
              </div>
              <div class="otp-footer">
                <span id="otp-resend-timer" class="mono tabular numeric-timer">Resend in 30s</span>
                <button id="otp-fill-demo-btn" class="inline-text-btn" type="button">Autofill 48261</button>
              </div>
            </div>
          </div>

          <!-- Undo / Status Toast with NumericText Countdown -->
          <div id="phone-toast" class="phone-toast" role="status" aria-live="polite">
            <span id="phone-toast-msg"></span>
            <span id="phone-toast-countdown" class="toast-countdown tabular" hidden></span>
            <button id="phone-toast-undo" class="toast-undo-btn" type="button" hidden>Undo</button>
          </div>

          <!-- Interactive Floating Glass Pill Bottom Menu Bar + Gesture Safe Area -->
          <div class="bottom-dock">
            <nav class="bottom-tabs" id="bottom-tabs" aria-label="Android bottom navigation">
              <div class="nav-pill-indicator" id="nav-pill-indicator" aria-hidden="true"></div>
              <button class="tab-btn active" data-tab="home" type="button">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="m3 9 9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/></svg>
                <span>Home</span>
              </button>
              <button class="tab-btn" data-tab="storage" type="button">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><ellipse cx="12" cy="5" rx="9" ry="3"/><path d="M3 5v14c0 1.66 4 3 9 3s9-1.34 9-3V5"/><path d="M3 12c0 1.66 4 3 9 3s9-1.34 9-3"/></svg>
                <span>Storage</span>
              </button>
              <button class="tab-btn" data-tab="vault" type="button">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>
                <span>Vault</span>
              </button>
              <button class="tab-btn" data-tab="settings" type="button">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.01a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51h.01a1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.01a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"/></svg>
                <span>Settings</span>
              </button>
            </nav>
            <div class="gesture-home-bar" aria-hidden="true"><span></span></div>
          </div>
        </div>
      </div>
    </section>

    <!-- Right Column: VaultJniBridge & Security Engineering Workspace -->
    <section class="inspector-column" aria-label="Kotlin and Rust security inspector">
      <div class="hero-summary">
        <h1>Kotlin UI + Rust Cryptography Core</h1>
        <p>
          Android-exclusive personal cloud storage powered by TDLib, Room + SQLCipher, and an
          <code>AutoCloseable</code> <code>VaultJniBridge</code> that zeroes every <code>ByteArray</code>
          via <code>fill(0)</code> and dispatches all <code>libvault_crypto.so</code> calls on <code>Dispatchers.IO</code>.
        </p>
        <div class="meta-line">
          <span>Argon2id 64 MiB · t=3 · p=4</span>
          <span aria-hidden="true">·</span>
          <span>64 KiB XChaCha20-Poly1305 Streaming</span>
          <span aria-hidden="true">·</span>
          <span>TDLib InputMessageDocument (.enc)</span>
        </div>
      </div>

      <div class="panel-card squircle-card">
        <div class="panel-tabs">
          <div class="panel-seg" role="tablist">
            <button class="panel-tab-btn active" data-inspector="trace" type="button">Live Bridge Trace <kbd class="kbd-hint">1</kbd></button>
            <button class="panel-tab-btn" data-inspector="source" type="button">VaultJniBridge.kt <kbd class="kbd-hint">2</kbd></button>
            <button class="panel-tab-btn" data-inspector="preflight" type="button">Security Preflight <kbd class="kbd-hint">3</kbd></button>
            <button class="panel-tab-btn" data-inspector="build" type="button">Build Commands <kbd class="kbd-hint">4</kbd></button>
          </div>
          <button id="run-bridge-verify-btn" class="subtle-btn" type="button">Run Bridge Trace</button>
        </div>

        <!-- Inspector Tab 1: Live Bridge Trace -->
        <div class="inspector-view active" data-inspector="trace">
          <div class="trace-toolbar">
            <p>Interact with the Android preview on the left to observe live <code>VaultJniBridge</code> zeroization, haptics, and idempotency keys.</p>
          </div>
          <div id="trace-list" class="trace-list"></div>
          <div class="guide-strip">
            <div>
              <strong>Interactive Safe Dial Reference</strong>
              Primary Vault: <span class="mono">4 - 8 - 2 - 6</span> · Decoy / Duress: <span class="mono">1 - 3 - 7 - 9</span>. Rotate the square handle or tap digits; each digit auto-locks after a short pause.
            </div>
            <div>
              <strong>Thumb-Drag Radial Upload</strong>
              Hold the blue <strong>+</strong> button on Home and drag toward Photo, Video, Doc, or Vault. Circle size scales dynamically with thumb proximity.
            </div>
          </div>
        </div>

        <!-- Inspector Tab 2: Source Code Viewer -->
        <div class="inspector-view" data-inspector="source">
          <div class="source-toolbar">
            <div class="panel-seg">
              <button class="panel-tab-btn source-file-btn active" data-file="VaultJniBridge.kt" type="button">VaultJniBridge.kt</button>
              <button class="panel-tab-btn source-file-btn" data-file="VaultJniBridgeTest.kt" type="button">VaultJniBridgeTest.kt</button>
              <button class="panel-tab-btn source-file-btn" data-file="RustVaultCrypto.kt" type="button">RustVaultCrypto.kt</button>
              <button class="panel-tab-btn source-file-btn" data-file="jni_bridge.rs" type="button">jni_bridge.rs</button>
            </div>
            <div style="display:flex;align-items:center;gap:8px">
              <span id="source-swr-badge" class="swr-pill">Idle</span>
              <button id="copy-source-btn" class="subtle-btn" type="button">Copy Code</button>
            </div>
          </div>
          <div id="source-path-label" class="mono" style="font-size:0.75rem;color:var(--text-muted);margin-bottom:8px"></div>
          <div id="source-skeleton" class="skeleton-stack" hidden>
            <div class="skeleton-line w-80"></div>
            <div class="skeleton-line w-95"></div>
            <div class="skeleton-line w-65"></div>
            <div class="skeleton-line w-90"></div>
          </div>
          <pre id="source-code-block" class="code-viewer mono"></pre>
        </div>

        <!-- Inspector Tab 3: Live Security Preflight -->
        <div class="inspector-view" data-inspector="preflight">
          <div class="trace-toolbar">
            <p id="preflight-summary" class="mono tabular">Loading preflight verification…</p>
            <span id="preflight-swr-badge" class="swr-pill">Idle</span>
          </div>
          <div style="overflow-x:auto">
            <table class="preflight-table">
              <thead>
                <tr>
                  <th>Status</th>
                  <th>Verification Check</th>
                  <th>Details</th>
                </tr>
              </thead>
              <tbody id="preflight-tbody"></tbody>
            </table>
          </div>
        </div>

        <!-- Inspector Tab 4: Build & Test Commands -->
        <div class="inspector-view" data-inspector="build">
          <p style="margin:0 0 12px;font-size:0.84rem;color:var(--text-secondary)">
            Run on Android Studio / Linux / macOS with Rust <code>cargo-ndk</code> and Android SDK installed:
          </p>
          <pre class="code-viewer mono"># 1. Run pure-Rust cryptography unit tests &amp; hardened release build
cd TelegramStorageApp/rust/vault_crypto &amp;&amp; cargo test --no-default-features &amp;&amp; cargo build --release

# 2. Cross-compile libvault_crypto.so for all 4 TDLib ABIs (arm64-v8a, armeabi-v7a, x86_64, x86)
cd ../.. &amp;&amp; bash scripts/build-rust.sh

# 3. Verify static security invariants including VaultJniBridge zeroization &amp; Dispatchers.IO
python3 scripts/security-preflight.py

# 4. Run Kotlin JVM unit tests (including VaultJniBridgeTest) &amp; build Android APK
./gradlew testDebugUnitTest lintDebug assembleDebug</pre>
        </div>
      </div>
    </section>
  </main>

  <!-- Command Menu (Cmd+K / Ctrl+K) -->
  <div id="cmd-backdrop" class="cmd-backdrop" hidden>
    <div id="cmd-dialog" class="cmd-dialog squircle-card" role="dialog" aria-modal="true" aria-label="Command Menu">
      <div class="cmd-input-row">
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="8"/><path d="m21 21-4.3-4.3"/></svg>
        <input id="cmd-search-input" type="text" placeholder="Type a command or file name…" autocomplete="off" />
        <kbd class="kbd-hint">Esc</kbd>
      </div>
      <div id="cmd-list" class="cmd-list" role="listbox"></div>
      <div class="cmd-footer">
        <span><kbd class="kbd-hint">↑</kbd><kbd class="kbd-hint">↓</kbd> Navigate</span>
        <span><kbd class="kbd-hint">↵</kbd> Run</span>
        <span><kbd class="kbd-hint">Esc</kbd> Close</span>
      </div>
    </div>
  </div>

  <script type="module" src="/preview-app.js"></script>
</body>
</html>`;
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);

  if (url.pathname === "/health") {
    res.writeHead(200, { "Content-Type": "application/json; charset=utf-8" });
    res.end(JSON.stringify({ status: "ok", platform: "android-exclusive" }));
    return;
  }

  if (url.pathname === "/preview.css") {
    const css = fs.readFileSync(path.join(SCRIPT_DIR, "android-preview.css"), "utf8");
    res.writeHead(200, { "Content-Type": "text/css; charset=utf-8", "Cache-Control": "no-store" });
    res.end(css);
    return;
  }

  if (url.pathname === "/preview-app.js") {
    const js = fs.readFileSync(path.join(SCRIPT_DIR, "android-preview-app.js"), "utf8");
    res.writeHead(200, { "Content-Type": "application/javascript; charset=utf-8", "Cache-Control": "no-store" });
    res.end(js);
    return;
  }

  if (url.pathname === "/api/preflight") {
    const data = runPreflight();
    res.writeHead(200, { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" });
    res.end(JSON.stringify(data));
    return;
  }

  if (url.pathname.startsWith("/api/source/")) {
    const key = decodeURIComponent(url.pathname.slice("/api/source/".length));
    const relPath = ALLOWED_SOURCES[key];
    if (!relPath) {
      res.writeHead(404, { "Content-Type": "application/json; charset=utf-8" });
      res.end(JSON.stringify({ error: "File not allowlisted" }));
      return;
    }
    const fullPath = path.join(REPO_ROOT, relPath);
    if (!fs.existsSync(fullPath)) {
      res.writeHead(404, { "Content-Type": "application/json; charset=utf-8" });
      res.end(JSON.stringify({ error: "File not found" }));
      return;
    }
    const content = fs.readFileSync(fullPath, "utf8");
    res.writeHead(200, { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" });
    res.end(JSON.stringify({ file: key, path: relPath, content }));
    return;
  }

  res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" });
  res.end(renderHtml());
});

server.listen(PORT, "0.0.0.0", () => {
  console.log(`Telegram Storage Android preview server listening on http://0.0.0.0:${PORT}`);
});
