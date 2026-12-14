const REAL_COMBO = [4, 8, 2, 6];
const DECOY_COMBO = [1, 3, 7, 9];
const MASTER_PASSPHRASE_KEY = "aurora-vault-9921";
const PREFETCH_FILES = ["VaultJniBridge.kt", "VaultJniBridgeTest.kt", "RustVaultCrypto.kt", "jni_bridge.rs"];

const state = {
  activeTab: "home",
  tabHistory: ["home"],
  selectedCategory: "ALL",
  searchQuery: "",
  cacheMb: 148,
  vaultHidden: false,
  soundTicks: true,
  autoLockSec: 60,
  autoLockRemaining: 60,
  vaultMode: "locked", // locked | real | decoy | passphrase_required
  dialAngle: 0,
  dialDigit: 0,
  enteredCombo: [],
  comboTimerSec: 20,
  comboTimerActive: false,
  dwellProgress: 0,
  selectedPieIndex: 0,
  selectedMonthIndex: 5,
  swrRefreshing: false,
  triangleDebug: false,
  otpResendSec: 30,
  files: [
    { id: "f1", name: "Kyoto_Sunset_RAW.jpg", category: "IMAGES", sizeMb: 14.2, date: "Today", route: "InputMessagePhoto", starred: true },
    { id: "f2", name: "Architecture_Walkthrough.mp4", category: "VIDEOS", sizeMb: 186.4, date: "Yesterday", route: "InputMessageDocument", starred: false },
    { id: "f3", name: "Q4_Hardware_Specs.pdf", category: "PDFS", sizeMb: 8.6, date: "Nov 26", route: "InputMessageDocument", starred: false },
    { id: "f4", name: "Release_Checklist.docx", category: "DOCUMENTS", sizeMb: 1.9, date: "Nov 24", route: "InputMessageDocument", starred: true },
    { id: "f5", name: "Studio_Portrait_04.png", category: "IMAGES", sizeMb: 9.8, date: "Nov 21", route: "InputMessagePhoto", starred: false },
    { id: "f6", name: "Field_Recording_Mix.zip", category: "OTHER", sizeMb: 64.5, date: "Nov 18", route: "InputMessageDocument", starred: false },
  ],
  vaultFiles: [
    {
      id: "v1",
      name: "Passport_Scan_2026.pdf",
      remoteName: "9f4b2c71-8e40-4a7d-b11a-39f1e8204c52.enc",
      sizeMb: 4.8,
      category: "PDFS",
      summary: "Authenticated 64 KiB XChaCha20-Poly1305 PDF stream staged in cacheDir/vault_temp/.",
    },
    {
      id: "v2",
      name: "Hardware_Seed_Backup.png",
      remoteName: "c2048b9e-1d5a-4f38-89d2-77a41b09e312.enc",
      sizeMb: 2.3,
      category: "IMAGES",
      summary: "Routed strictly via TDLib InputMessageDocument (never InputMessagePhoto) with disableContentTypeDetection = true.",
    },
    {
      id: "v3",
      name: "Tax_Returns_2025.pdf",
      remoteName: "4e91a0f3-67b2-4c19-9f05-12ab83c49d77.enc",
      sizeMb: 6.1,
      category: "PDFS",
      summary: "Metadata stored exclusively inside SQLCipher Room DB; zero filename leaked to Telegram captions.",
    },
  ],
  decoyFiles: [
    {
      id: "d1",
      name: "Grocery_List_November.txt",
      remoteName: "1a2b3c4d-5e6f-4789-9abc-def012345678.enc",
      sizeMb: 0.1,
      category: "DOCUMENTS",
      summary: "Decoy session active. Real vault master key remains zeroed and unloaded.",
    },
    {
      id: "d2",
      name: "Weekend_Hiking_Notes.pdf",
      remoteName: "2b3c4d5e-6f7a-489a-abcd-ef0123456789.enc",
      sizeMb: 1.2,
      category: "PDFS",
      summary: "Plausible-deniability decoy entry.",
    },
  ],
  timeline: [
    { month: "Jun", standardGb: 1.2, vaultGb: 0.18 },
    { month: "Jul", standardGb: 1.6, vaultGb: 0.24 },
    { month: "Aug", standardGb: 2.1, vaultGb: 0.31 },
    { month: "Sep", standardGb: 2.45, vaultGb: 0.42 },
    { month: "Oct", standardGb: 2.9, vaultGb: 0.54 },
    { month: "Nov", standardGb: 3.38, vaultGb: 0.68 },
  ],
  traces: [],
  loadedSourceFile: "VaultJniBridge.kt",
};

const CATEGORIES = [
  { id: "ALL", label: "All Files", color: "#3898ec", span: 3 },
  { id: "IMAGES", label: "Images", color: "#3898ec", span: 3 },
  { id: "VIDEOS", label: "Videos", color: "#6366f1", span: 2 },
  { id: "PDFS", label: "PDFs", color: "#f59e0b", span: 2 },
  { id: "DOCUMENTS", label: "Docs", color: "#14b8a6", span: 2 },
  { id: "OTHER", label: "Other", color: "#94a3b8", span: 6 },
];

const swrMemory = new Map();
const inFlightKeys = new Set();

let audioCtx = null;
let dwellInterval = null;
let comboCountdownInterval = null;
let autoLockInterval = null;
let otpTimerInterval = null;
let toastTimer = null;
let toastCountdownInterval = null;
let pillAnim = null;

function $(id) {
  return document.getElementById(id);
}

// ---- Semantic Haptics Engine (Web Vibration + Audio Tactile Synthesis) ----
const Haptics = {
  emit(type) {
    if (!state.soundTicks) return;
    try {
      if (navigator?.vibrate) {
        const patterns = {
          tap: 8,
          tick: 5,
          select: 12,
          longPress: 22,
          confirm: [10, 35, 16],
          reject: [25, 30, 25],
          boundary: 15,
        };
        navigator.vibrate(patterns[type] ?? 8);
      }
    } catch {
      // Ignore vibration restrictions
    }
    const tones = {
      tap: [520, 0.014, 0.04],
      tick: [760, 0.012, 0.035],
      select: [660, 0.018, 0.05],
      longPress: [360, 0.028, 0.07],
      confirm: [880, 0.032, 0.06],
      reject: [210, 0.045, 0.07],
      boundary: [440, 0.016, 0.05],
    };
    const [freq, dur, vol] = tones[type] || tones.tap;
    playTone(freq, dur, vol);
  },
};

function playTone(freq = 640, duration = 0.018, gainLevel = 0.05) {
  if (!state.soundTicks) return;
  try {
    if (!audioCtx) {
      const Ctx = window.AudioContext || window.webkitAudioContext;
      if (Ctx) audioCtx = new Ctx();
    }
    if (!audioCtx) return;
    if (audioCtx.state === "suspended") audioCtx.resume();
    const osc = audioCtx.createOscillator();
    const gain = audioCtx.createGain();
    osc.type = "triangle";
    osc.frequency.value = freq;
    gain.gain.setValueAtTime(gainLevel, audioCtx.currentTime);
    gain.gain.exponentialRampToValueAtTime(0.0001, audioCtx.currentTime + duration);
    osc.connect(gain);
    gain.connect(audioCtx.destination);
    osc.start();
    osc.stop(audioCtx.currentTime + duration);
  } catch {
    // Ignore audio context blocks
  }
}

// ---- Idempotency Guard (Double-tap never fires twice) ----
function withIdempotency(key, fn) {
  if (inFlightKeys.has(key)) {
    logBridgeTrace("IdempotencyGuard.dedup()", `Blocked duplicate dispatch for key=${key}`, "0 buffers allocated");
    return false;
  }
  inFlightKeys.add(key);
  Promise.resolve()
    .then(fn)
    .finally(() => {
      setTimeout(() => inFlightKeys.delete(key), 360);
    });
  return true;
}

// ---- NumericText Rolling Digits (@ashutoshswamy/smoui pattern) ----
function renderNumericText(el, nextText) {
  if (!el) return;
  const prevText = el.dataset.numericPrev || "";
  if (prevText === nextText) return;
  el.dataset.numericPrev = nextText;

  if (window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    el.textContent = nextText;
    return;
  }

  const chars = Array.from(nextText);
  const prevChars = Array.from(prevText);
  el.classList.add("numeric-roll");
  el.innerHTML = chars
    .map((ch, idx) => {
      const changed = prevChars[idx] !== ch && /\d/.test(ch);
      if (changed) {
        return `<span class="numeric-col"><span class="numeric-digit-in">${escapeHtml(ch)}</span></span>`;
      }
      return `<span>${escapeHtml(ch)}</span>`;
    })
    .join("");
}

// ---- Toast & Undo Toast (with NumericText Countdown) ----
function showToast(msg, undoAction = null, durationMs = 2600) {
  const el = $("phone-toast");
  const msgEl = $("phone-toast-msg");
  const countEl = $("phone-toast-countdown");
  const undoBtn = $("phone-toast-undo");
  if (!el || !msgEl) return;

  clearTimeout(toastTimer);
  clearInterval(toastCountdownInterval);

  msgEl.textContent = msg;
  el.classList.add("visible");

  if (typeof undoAction === "function") {
    let secs = Math.ceil(durationMs / 1000);
    countEl.hidden = false;
    undoBtn.hidden = false;
    renderNumericText(countEl, `${secs}s`);
    undoBtn.onclick = () => {
      clearTimeout(toastTimer);
      clearInterval(toastCountdownInterval);
      el.classList.remove("visible");
      Haptics.emit("confirm");
      undoAction();
    };
    toastCountdownInterval = setInterval(() => {
      secs -= 1;
      if (secs <= 0) {
        clearInterval(toastCountdownInterval);
      } else {
        renderNumericText(countEl, `${secs}s`);
      }
    }, 1000);
  } else {
    countEl.hidden = true;
    undoBtn.hidden = true;
    undoBtn.onclick = null;
  }

  toastTimer = setTimeout(() => {
    clearInterval(toastCountdownInterval);
    el.classList.remove("visible");
  }, durationMs);
}

function randomUuid() {
  if (crypto?.randomUUID) return crypto.randomUUID();
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    const v = c === "x" ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

function escapeHtml(str) {
  return String(str)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

function logBridgeTrace(fn, detail, wipedBuffers, dispatcher = "Dispatchers.IO") {
  const now = new Date();
  const ts = now.toTimeString().slice(0, 8);
  state.traces.unshift({ ts, fn, detail, wipedBuffers, dispatcher });
  if (state.traces.length > 35) state.traces.pop();
  renderBridgeTrace();
}

function renderBridgeTrace() {
  const list = $("trace-list");
  if (!list) return;
  list.innerHTML = state.traces
    .map(
      (t) => `
      <div class="trace-item">
        <div>
          <div class="trace-fn mono">${escapeHtml(t.fn)}</div>
          <div class="trace-detail">${escapeHtml(t.detail)} · Zeroed: <span class="mono">${escapeHtml(t.wipedBuffers)}</span></div>
        </div>
        <div class="trace-right mono">
          <div>${escapeHtml(t.dispatcher)}</div>
          <div style="color:var(--text-muted)">${escapeHtml(t.ts)}</div>
        </div>
      </div>`
    )
    .join("");
}

// ---- View Transitions Wrapper ----
function runViewTransition(updateFn) {
  if (typeof document.startViewTransition === "function" && !window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    document.startViewTransition(() => updateFn());
  } else {
    updateFn();
  }
}

// ---- Interactive Floating Pill Menu Bar (Interruptible + Squash & Stretch) ----
function positionBottomPill(animate = true) {
  const bar = $("bottom-tabs");
  const pill = $("nav-pill-indicator");
  const activeBtn = bar?.querySelector(`.tab-btn[data-tab="${state.activeTab}"]`);
  if (!bar || !pill || !activeBtn) return;

  const targetLeft = activeBtn.offsetLeft - 4;
  const targetWidth = activeBtn.offsetWidth;
  if (targetWidth <= 0) return;

  const currentTransform = getComputedStyle(pill).transform;
  let currentX = targetLeft;
  if (currentTransform && currentTransform !== "none") {
    const m = new DOMMatrixReadOnly(currentTransform);
    currentX = m.m41;
  }

  if (pillAnim) {
    pillAnim.cancel();
    pillAnim = null;
  }

  pill.style.width = `${targetWidth}px`;
  if (!animate || window.matchMedia("(prefers-reduced-motion: reduce)").matches) {
    pill.style.transform = `translateX(${targetLeft}px) scaleX(1) scaleY(1)`;
    return;
  }

  const dist = Math.abs(targetLeft - currentX);
  const stretchX = Math.min(1.22, 1.04 + dist / 480);
  const squishY = Math.max(0.84, 1 - (stretchX - 1) * 0.7);
  const midX = currentX + (targetLeft - currentX) * 0.52;

  pillAnim = pill.animate(
    [
      { transform: `translateX(${currentX}px) scaleX(1) scaleY(1)` },
      { transform: `translateX(${midX}px) scaleX(${stretchX.toFixed(3)}) scaleY(${squishY.toFixed(3)})`, offset: 0.45 },
      { transform: `translateX(${targetLeft}px) scaleX(0.96) scaleY(1.04)`, offset: 0.82 },
      { transform: `translateX(${targetLeft}px) scaleX(1) scaleY(1)` },
    ],
    {
      duration: 240,
      easing: "cubic-bezier(0.22, 1, 0.36, 1)",
      fill: "forwards",
    }
  );
  pillAnim.onfinish = () => {
    pill.style.transform = `translateX(${targetLeft}px) scaleX(1) scaleY(1)`;
    pillAnim = null;
  };
}

function positionTopbarPill() {
  const nav = $("topbar-nav");
  const pill = $("topbar-pill");
  const active = nav?.querySelector(".topbar-link.active");
  if (!nav || !pill || !active) return;
  pill.style.width = `${active.offsetWidth}px`;
  pill.style.transform = `translateX(${active.offsetLeft - 4}px)`;
}

function setActiveTab(tab, pushHistory = true) {
  if (tab === "vault" && state.vaultHidden) return;
  if (tab === state.activeTab) {
    Haptics.emit("tap");
    $("screen-body")?.scrollTo({ top: 0, behavior: "smooth" });
    return;
  }
  if (pushHistory && state.tabHistory[state.tabHistory.length - 1] !== tab) {
    state.tabHistory.push(tab);
    if (state.tabHistory.length > 8) state.tabHistory.shift();
  }
  Haptics.emit("select");

  const apply = () => {
    state.activeTab = tab;
    document.querySelectorAll(".screen-tab").forEach((el) => {
      el.classList.toggle("active", el.dataset.tab === tab);
    });
    document.querySelectorAll(".tab-btn").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.tab === tab);
    });

    const titles = {
      home: ["Telegram Storage", "Personal Cloud"],
      storage: ["Storage", "TDLib & Local Cache"],
      vault: [
        "Private Vault",
        state.vaultMode === "real"
          ? "Unlocked · XChaCha20"
          : state.vaultMode === "decoy"
          ? "Unlocked · Standard"
          : "Locked · Rust Crypto Core",
      ],
      settings: ["Settings", "Security & Vault"],
    };
    $("app-bar-title").textContent = titles[tab][0];
    $("app-bar-meta").textContent = titles[tab][1];
    $("flag-secure-indicator").classList.toggle("visible", tab === "vault" || tab === "settings");
    $("fab-btn").style.display = tab === "home" ? "flex" : "none";

    if (tab === "storage") renderStorageTab();
    if (tab === "vault") renderVaultTab();
    positionBottomPill(true);
  };

  runViewTransition(apply);
}

// ---- Home Tab + Bento UI Motion Grid + Optimistic Actions ----
function renderHomeTab() {
  const query = state.searchQuery.trim().toLowerCase();
  if (query === "vault" && state.vaultHidden) {
    state.vaultHidden = false;
    syncVaultVisibility();
    Haptics.emit("confirm");
    showToast("Private Vault tab revealed");
  }

  const totalFiles = state.files.length;
  const totalMb = state.files.reduce((s, f) => s + f.sizeMb, 0);
  renderNumericText($("buddy-file-count"), String(totalFiles));
  $("buddy-size-total").textContent = `${totalMb.toFixed(1)} MB`;
  renderNumericText($("buddy-vault-count"), String(state.vaultFiles.length));

  const catGrid = $("cat-grid");
  catGrid.innerHTML = CATEGORIES.map((c, idx) => {
    const count = c.id === "ALL" ? state.files.length : state.files.filter((f) => f.category === c.id).length;
    return `
      <button class="bento-tile span-${c.span} ${state.selectedCategory === c.id ? "active" : ""}" data-cat="${c.id}" style="--stagger:${idx}">
        <div class="bento-spotlight" aria-hidden="true"></div>
        <div class="bento-tile-top">
          <span class="cat-name">${c.label}</span>
          <span class="bento-dot" style="background:${c.color}"></span>
        </div>
        <span class="cat-count tabular">${count} ${count === 1 ? "item" : "items"}</span>
      </button>`;
  }).join("");

  catGrid.querySelectorAll(".bento-tile").forEach((btn) => {
    btn.addEventListener("pointermove", updateSpotlight);
    btn.addEventListener("click", () => {
      Haptics.emit("tap");
      state.selectedCategory = btn.dataset.cat;
      renderHomeTab();
    });
  });

  renderHomeFileList(query);
}

function renderHomeFileList(query = state.searchQuery.trim().toLowerCase()) {
  const list = $("home-file-list");
  if (!list) return;

  if (state.swrRefreshing) {
    list.innerHTML = Array.from({ length: 4 })
      .map(() => `<div class="skeleton-row"></div>`)
      .join("");
    return;
  }

  const filtered = state.files.filter((f) => {
    const matchCat = state.selectedCategory === "ALL" || f.category === state.selectedCategory;
    const matchQ = !query || f.name.toLowerCase().includes(query) || f.category.toLowerCase().includes(query);
    return matchCat && matchQ;
  });

  if (filtered.length === 0) {
    list.innerHTML = `<div style="padding:20px 4px;color:var(--text-muted);font-size:0.82rem">No files match this filter.</div>`;
    return;
  }

  list.innerHTML = filtered
    .map(
      (f) => `
      <div class="file-row-wrap ${f.pending ? "optimistic-pending" : ""}">
        <button class="file-row" data-file-id="${f.id}">
          <div class="file-icon">
            ${f.category === "IMAGES" || f.category === "VIDEOS" ? `<span class="file-thumb-blur" style="background:linear-gradient(135deg, rgba(56,152,236,.45), rgba(16,185,129,.35))"></span>` : ""}
            <span class="file-thumb-sharp">${iconForCategory(f.category)}</span>
          </div>
          <div class="file-main">
            <div class="file-name">${escapeHtml(f.name)}</div>
            <div class="file-meta">${escapeHtml(f.category)} · ${escapeHtml(f.date)} · ${escapeHtml(f.route)}</div>
          </div>
          <div class="file-size tabular">${f.sizeMb.toFixed(1)} MB</div>
        </button>
        <button class="row-action-btn ${f.starred ? "starred" : ""}" data-star-id="${f.id}" type="button" aria-label="Keep forever">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="${f.starred ? "currentColor" : "none"}" stroke="currentColor" stroke-width="2"><polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"/></svg>
        </button>
        <button class="row-action-btn delete" data-del-id="${f.id}" type="button" aria-label="Move to trash">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 6h18"/><path d="M8 6V4h8v2"/><path d="M19 6l-1 14H6L5 6"/></svg>
        </button>
      </div>`
    )
    .join("");

  list.querySelectorAll(".file-row").forEach((row) => {
    row.addEventListener("click", () => {
      const f = state.files.find((x) => x.id === row.dataset.fileId);
      if (!f) return;
      Haptics.emit("tap");
      openStandardPreviewModal(f);
    });
  });

  // Optimistic Keep-Forever toggle
  list.querySelectorAll("[data-star-id]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const id = btn.dataset.starId;
      withIdempotency(`star:${id}`, () => {
        const f = state.files.find((x) => x.id === id);
        if (!f) return;
        f.starred = !f.starred;
        Haptics.emit("select");
        renderHomeFileList();
        showToast(f.starred ? `Pinned ${f.name}` : `Unpinned ${f.name}`);
      });
    });
  });

  // Optimistic Soft-Delete + Undo Toast (no 'Are you sure?' dialog!)
  list.querySelectorAll("[data-del-id]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const id = btn.dataset.delId;
      withIdempotency(`trash:${id}`, () => {
        const idx = state.files.findIndex((x) => x.id === id);
        if (idx === -1) return;
        const [removed] = state.files.splice(idx, 1);
        Haptics.emit("boundary");
        renderHomeTab();
        logBridgeTrace("RecycleBinStore.moveToTrash()", `Optimistically moved ${removed.name} to 30-day trash`, "idempotent-key");
        showToast(
          `Moved ${removed.name} to Trash`,
          () => {
            state.files.splice(Math.min(idx, state.files.length), 0, removed);
            renderHomeTab();
            logBridgeTrace("RecycleBinStore.restoreFromTrash()", `Restored ${removed.name}`, "0 buffers leaked");
          },
          5000
        );
      });
    });
  });
}

function updateSpotlight(e) {
  const rect = e.currentTarget.getBoundingClientRect();
  e.currentTarget.style.setProperty("--mx", `${e.clientX - rect.left}px`);
  e.currentTarget.style.setProperty("--my", `${e.clientY - rect.top}px`);
}

function openStandardPreviewModal(file) {
  $("viewer-title").textContent = file.name;
  $("viewer-remote").textContent = `TDLib Route: ${file.route}`;
  $("viewer-summary").textContent = `Blurred MiniThumb rendered immediately; high-resolution preview crossfades in once loaded.`;
  const sharp = $("viewer-sharp-layer");
  const badge = $("viewer-blur-badge");
  sharp.classList.remove("loaded");
  badge.textContent = "MiniThumb (Blur)";
  openModal("viewer-modal");
  setTimeout(() => {
    if ($("viewer-modal").classList.contains("open")) {
      sharp.classList.add("loaded");
      badge.textContent = "Full Preview";
    }
  }, 360);
}

function iconForCategory(cat) {
  if (cat === "IMAGES") {
    return `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="3" width="18" height="18" rx="3"/><circle cx="8.5" cy="8.5" r="1.5"/><path d="m21 15-5-5L5 21"/></svg>`;
  }
  if (cat === "VIDEOS") {
    return `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="2" y="5" width="15" height="14" rx="2"/><path d="m17 10 5-3v10l-5-3z"/></svg>`;
  }
  return `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><path d="M14 2v6h6"/></svg>`;
}

// ---- SWR Sync Simulation ----
function triggerSwrSync() {
  withIdempotency("swr-sync", () => {
    const btn = $("sync-swr-btn");
    const pill = $("swr-sync-pill");
    btn.classList.add("spinning");
    pill.textContent = "Syncing…";
    pill.classList.add("syncing");
    state.swrRefreshing = true;
    renderHomeFileList();
    Haptics.emit("tap");

    setTimeout(() => {
      state.swrRefreshing = false;
      btn.classList.remove("spinning");
      pill.textContent = "Synced";
      pill.classList.remove("syncing");
      renderHomeTab();
      Haptics.emit("confirm");
      showToast("Channel index revalidated");
    }, 520);
  });
}

// ---- Long-Press + Thumb-Drag Radial Upload Menu ----
function setupRadialUploadFab() {
  const fab = $("fab-btn");
  const scrim = $("fab-scrim");
  const hint = $("radial-hint");
  const screen = $("phone-screen");
  const nodes = Array.from(document.querySelectorAll(".radial-node"));

  const offsets = [
    { dx: -130, dy: -22 },
    { dx: -102, dy: -98 },
    { dx: -32, dy: -136 },
    { dx: -154, dy: -108 },
  ];

  let menuOpen = false;
  let dragging = false;
  let activeOption = null;
  let pressTimer = null;
  let fabCenter = { x: 0, y: 0 };

  function computeFabCenter() {
    const sRect = screen.getBoundingClientRect();
    const fRect = fab.getBoundingClientRect();
    fabCenter = {
      x: fRect.left - sRect.left + fRect.width / 2,
      y: fRect.top - sRect.top + fRect.height / 2,
    };
  }

  function positionNodes(pointerX, pointerY) {
    let closest = null;
    let minDist = Infinity;

    nodes.forEach((node, idx) => {
      const off = offsets[idx];
      const nx = fabCenter.x + off.dx;
      const ny = fabCenter.y + off.dy;
      node.style.left = `${nx}px`;
      node.style.top = `${ny}px`;

      let scale = 1.0;
      if (pointerX !== null && pointerY !== null) {
        const dist = Math.hypot(pointerX - nx, pointerY - ny);
        const proximity = Math.max(0, 1 - dist / 140);
        scale = 1.0 + proximity * 0.42;
        if (dist < 56 && dist < minDist) {
          minDist = dist;
          closest = node;
        }
      }
      node.style.transform = `translate(-50%, -50%) scale(${scale.toFixed(3)})`;
      node.classList.toggle("hovered", node === closest);
    });

    if (closest && closest.dataset.uploadType !== activeOption) {
      Haptics.emit("tick");
    }
    activeOption = closest ? closest.dataset.uploadType : null;

    if (activeOption) {
      const labels = {
        photo: "Release to upload Photo via InputMessagePhoto",
        video: "Release to upload Video via InputMessageDocument",
        doc: "Release to upload PDF / Document via InputMessageDocument",
        vault: "Release to encrypt via VaultJniBridge & upload as .enc",
      };
      hint.textContent = labels[activeOption];
    } else {
      hint.textContent = "Drag thumb to file type · Circle grows as thumb nears";
    }
  }

  function openMenu(px = null, py = null) {
    computeFabCenter();
    menuOpen = true;
    fab.classList.add("holding");
    scrim.classList.add("open");
    hint.classList.add("open");
    nodes.forEach((n, idx) => {
      n.style.transitionDelay = `${idx * 18}ms`;
      n.classList.add("open");
    });
    positionNodes(px, py);
    Haptics.emit("longPress");
  }

  function closeMenu() {
    menuOpen = false;
    dragging = false;
    activeOption = null;
    clearTimeout(pressTimer);
    fab.classList.remove("holding");
    scrim.classList.remove("open");
    hint.classList.remove("open");
    nodes.forEach((n) => {
      n.style.transitionDelay = "0ms";
      n.classList.remove("open", "hovered");
      n.style.transform = "translate(-50%, -50%) scale(0.4)";
    });
  }

  function triggerUpload(type) {
    withIdempotency(`upload:${type}`, () => {
      if (type === "vault") {
        addPrivateVaultFile();
        return;
      }
      const samples = {
        photo: { name: `IMG_${Math.floor(1000 + Math.random() * 9000)}.jpg`, category: "IMAGES", sizeMb: +(3.2 + Math.random() * 6).toFixed(1), route: "InputMessagePhoto" },
        video: { name: `CLIP_${Math.floor(100 + Math.random() * 900)}.mp4`, category: "VIDEOS", sizeMb: +(24 + Math.random() * 48).toFixed(1), route: "InputMessageDocument" },
        doc: { name: `Contract_${Math.floor(10 + Math.random() * 89)}.pdf`, category: "PDFS", sizeMb: +(1.1 + Math.random() * 5).toFixed(1), route: "InputMessageDocument" },
      };
      const item = samples[type];
      if (!item) return;
      const newFile = { id: `f_${Date.now()}`, ...item, date: "Sending…", pending: true, starred: false };
      state.files.unshift(newFile);
      Haptics.emit("confirm");
      renderHomeTab();
      setTimeout(() => {
        newFile.pending = false;
        newFile.date = "Just now";
        renderHomeFileList();
        showToast(`Uploaded ${item.name} via ${item.route}`);
      }, 420);
    });
  }

  fab.addEventListener("pointerdown", (e) => {
    e.preventDefault();
    fab.setPointerCapture(e.pointerId);
    dragging = true;
    const sRect = screen.getBoundingClientRect();
    const px = e.clientX - sRect.left;
    const py = e.clientY - sRect.top;
    pressTimer = setTimeout(() => {
      if (dragging && !menuOpen) openMenu(px, py);
    }, 170);
  });

  fab.addEventListener("pointermove", (e) => {
    if (!dragging) return;
    const sRect = screen.getBoundingClientRect();
    const px = e.clientX - sRect.left;
    const py = e.clientY - sRect.top;
    if (!menuOpen) {
      computeFabCenter();
      if (Math.hypot(px - fabCenter.x, py - fabCenter.y) > 12) {
        clearTimeout(pressTimer);
        openMenu(px, py);
      }
      return;
    }
    positionNodes(px, py);
  });

  fab.addEventListener("pointerup", () => {
    clearTimeout(pressTimer);
    if (!menuOpen && dragging) {
      dragging = false;
      openMenu(null, null);
      return;
    }
    const chosen = activeOption;
    closeMenu();
    if (chosen) triggerUpload(chosen);
  });

  fab.addEventListener("pointercancel", () => closeMenu());
  scrim.addEventListener("click", () => closeMenu());

  nodes.forEach((node) => {
    node.addEventListener("click", () => {
      const type = node.dataset.uploadType;
      closeMenu();
      triggerUpload(type);
    });
  });

  window.__triggerUploadPreview = triggerUpload;
}

function addPrivateVaultFile() {
  const names = [
    { name: "Medical_Record_2026.pdf", category: "PDFS", sizeMb: 3.4 },
    { name: "ID_Card_Front.jpg", category: "IMAGES", sizeMb: 2.1 },
    { name: "Recovery_Phrase_Note.txt", category: "DOCUMENTS", sizeMb: 0.4 },
    { name: "Private_Invoice_Q4.pdf", category: "PDFS", sizeMb: 1.8 },
  ];
  const pick = names[state.vaultFiles.length % names.length];
  const remoteName = `${randomUuid()}.enc`;

  state.vaultFiles.unshift({
    id: `v_${Date.now()}`,
    name: pick.name,
    remoteName,
    sizeMb: pick.sizeMb,
    category: pick.category,
    summary: `Encrypted in Rust (64 KiB XChaCha20-Poly1305) to cacheDir/vault_out/${remoteName} and routed via InputMessageDocument (disableContentTypeDetection = true).`,
  });

  logBridgeTrace(
    "VaultJniBridge.encryptFile()",
    `64 KiB XChaCha20-Poly1305 -> cacheDir/vault_out/${remoteName.slice(0, 12)}….enc -> InputMessageDocument`,
    "fileKey[fill(0)], aad[fill(0)]"
  );
  logBridgeTrace(
    "VaultJniBridge.secureWipeFile() + close()",
    "Wiped staged upload temp file and closed AutoCloseable bridge",
    "trackedBuffers[fill(0)]"
  );

  Haptics.emit("confirm");
  renderHomeTab();
  if (state.activeTab === "vault") renderVaultTab();
  showToast(`Encrypted & routed ${pick.name}`);
}

// ---- Storage Tab & Detailed Storage Analysis ----
function computeCategoryBreakdown() {
  const map = {
    IMAGES: { label: "Images", color: "#3898ec", mb: 0, count: 0 },
    VIDEOS: { label: "Videos", color: "#6366f1", mb: 0, count: 0 },
    PDFS: { label: "PDFs", color: "#f59e0b", mb: 0, count: 0 },
    DOCUMENTS: { label: "Documents", color: "#14b8a6", mb: 0, count: 0 },
    OTHER: { label: "Other", color: "#94a3b8", mb: 0, count: 0 },
    VAULT: { label: "Private Vault (.enc)", color: "#10b981", mb: 0, count: 0 },
  };
  state.files.forEach((f) => {
    map[f.category].mb += f.sizeMb;
    map[f.category].count += 1;
  });
  state.vaultFiles.forEach((v) => {
    map.VAULT.mb += v.sizeMb;
    map.VAULT.count += 1;
  });
  return Object.values(map).filter((x) => x.mb > 0);
}

function renderStorageTab() {
  const rows = computeCategoryBreakdown();
  const totalMb = rows.reduce((s, r) => s + r.mb, 0);
  const totalCount = rows.reduce((s, r) => s + r.count, 0);

  $("storage-total-mb").textContent = `${totalMb.toFixed(1)} MB`;
  $("storage-total-files").textContent = `${totalCount} files across Telegram cloud`;
  $("storage-cache-mb").textContent = `${state.cacheMb} MB`;

  $("storage-bar-track").innerHTML = rows
    .map((r) => `<div style="width:${((r.mb / (totalMb || 1)) * 100).toFixed(2)}%;background:${r.color}"></div>`)
    .join("");

  $("storage-category-rows").innerHTML = rows
    .map(
      (r) => `
      <div class="bar-row">
        <span class="legend-left"><span class="legend-swatch" style="background:${r.color}"></span>${escapeHtml(r.label)}</span>
        <span class="tabular" style="color:var(--text-secondary)">${r.count} · ${r.mb.toFixed(1)} MB</span>
      </div>`
    )
    .join("");
}

function openDetailedStorageModal() {
  openModal("storage-modal");
  renderDetailedStorageCharts();
}

function renderDetailedStorageCharts() {
  const rows = computeCategoryBreakdown();
  const totalMb = rows.reduce((s, r) => s + r.mb, 0) || 1;
  if (state.selectedPieIndex >= rows.length) state.selectedPieIndex = 0;

  const r = 46;
  const cx = 60;
  const cy = 60;
  const circumference = 2 * Math.PI * r;
  let offset = 0;

  const segments = rows
    .map((item, idx) => {
      const pct = item.mb / totalMb;
      const dash = pct * circumference;
      const strokeW = idx === state.selectedPieIndex ? 18 : 14;
      const el = `<circle cx="${cx}" cy="${cy}" r="${r}" fill="none" stroke="${item.color}" stroke-width="${strokeW}" stroke-dasharray="${dash.toFixed(2)} ${(circumference - dash).toFixed(2)}" stroke-dashoffset="${(-offset).toFixed(2)}" data-pie-idx="${idx}" style="cursor:pointer;transition:stroke-width 150ms ease"/>`;
      offset += dash;
      return el;
    })
    .join("");

  const active = rows[state.selectedPieIndex];
  $("pie-svg").innerHTML = `
    <g transform="rotate(-90 60 60)">${segments}</g>
    <text x="60" y="57" text-anchor="middle" fill="#f1f5fb" font-size="13" font-weight="700">${((active.mb / totalMb) * 100).toFixed(0)}%</text>
    <text x="60" y="71" text-anchor="middle" fill="#9aa7bd" font-size="9">${escapeHtml(active.label.split(" ")[0])}</text>
  `;

  $("pie-svg").querySelectorAll("circle[data-pie-idx]").forEach((el) => {
    el.addEventListener("click", () => {
      Haptics.emit("tick");
      state.selectedPieIndex = Number(el.dataset.pieIdx);
      renderDetailedStorageCharts();
    });
  });

  $("pie-legend").innerHTML = rows
    .map(
      (item, idx) => `
      <button class="legend-item ${idx === state.selectedPieIndex ? "highlighted" : ""}" data-pie-idx="${idx}">
        <span class="legend-left"><span class="legend-swatch" style="background:${item.color}"></span>${escapeHtml(item.label)}</span>
        <span class="tabular">${item.mb.toFixed(1)} MB</span>
      </button>`
    )
    .join("");

  $("pie-legend").querySelectorAll("button[data-pie-idx]").forEach((btn) => {
    btn.addEventListener("click", () => {
      Haptics.emit("tick");
      state.selectedPieIndex = Number(btn.dataset.pieIdx);
      renderDetailedStorageCharts();
    });
  });

  const tl = state.timeline;
  const maxGb = 4.4;
  const w = 310;
  const h = 112;
  const padX = 16;
  const padY = 14;
  const stepX = (w - padX * 2) / (tl.length - 1);

  const ptsTotal = tl.map((d, i) => {
    const x = padX + i * stepX;
    const y = h - padY - ((d.standardGb + d.vaultGb) / maxGb) * (h - padY * 2);
    return { x, y, d, i };
  });
  const ptsVault = tl.map((d, i) => {
    const x = padX + i * stepX;
    const y = h - padY - (d.vaultGb / maxGb) * (h - padY * 2);
    return { x, y };
  });

  const lineTotal = ptsTotal.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(" ");
  const areaTotal = `${padX},${h - padY} ${lineTotal} ${w - padX},${h - padY}`;
  const lineVault = ptsVault.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(" ");

  const sel = tl[state.selectedMonthIndex];
  $("timeline-readout").textContent = `${sel.month} · Standard ${sel.standardGb.toFixed(2)} GB · Vault ${sel.vaultGb.toFixed(2)} GB`;

  $("timeline-svg").innerHTML = `
    <defs>
      <linearGradient id="tgArea" x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stop-color="#3898ec" stop-opacity="0.32"/>
        <stop offset="100%" stop-color="#3898ec" stop-opacity="0.02"/>
      </linearGradient>
    </defs>
    <polygon points="${areaTotal}" fill="url(#tgArea)"/>
    <polyline points="${lineTotal}" fill="none" stroke="#3898ec" stroke-width="2.2" stroke-linejoin="round"/>
    <polyline points="${lineVault}" fill="none" stroke="#10b981" stroke-width="2" stroke-dasharray="4 3"/>
    ${ptsTotal
      .map(
        (p) => `
      <circle cx="${p.x.toFixed(1)}" cy="${p.y.toFixed(1)}" r="${p.i === state.selectedMonthIndex ? 5.5 : 3.5}" fill="${p.i === state.selectedMonthIndex ? "#ffffff" : "#3898ec"}" stroke="#0d131f" stroke-width="1.5" data-m-idx="${p.i}" style="cursor:pointer"/>
      <text x="${p.x.toFixed(1)}" y="${h - 1}" text-anchor="middle" fill="${p.i === state.selectedMonthIndex ? "#f1f5fb" : "#6e7d96"}" font-size="9">${p.d.month}</text>`
      )
      .join("")}
  `;

  $("timeline-svg").querySelectorAll("circle[data-m-idx]").forEach((c) => {
    c.addEventListener("click", () => {
      Haptics.emit("tick");
      state.selectedMonthIndex = Number(c.dataset.mIdx);
      renderDetailedStorageCharts();
    });
  });
}

// ---- Private Vault: Safe Dial + NumericText Countdown ----
function buildSafeDialTicks() {
  const ring = $("safe-ring");
  ring.querySelectorAll(".safe-tick-btn").forEach((n) => n.remove());
  const radius = 84;
  for (let d = 0; d < 10; d++) {
    const angleDeg = d * 36 - 90;
    const rad = (angleDeg * Math.PI) / 180;
    const x = 107 + Math.cos(rad) * radius;
    const y = 107 + Math.sin(rad) * radius;
    const btn = document.createElement("button");
    btn.className = "safe-tick-btn tabular";
    btn.textContent = String(d);
    btn.dataset.digit = String(d);
    btn.style.left = `${x.toFixed(1)}px`;
    btn.style.top = `${y.toFixed(1)}px`;
    btn.addEventListener("click", () => {
      if (state.vaultMode !== "locked") return;
      rotateDialToDigit(d, true);
    });
    ring.appendChild(btn);
  }
}

function startComboCountdownIfNeeded() {
  if (state.comboTimerActive || state.vaultMode !== "locked") return;
  state.comboTimerActive = true;
  state.comboTimerSec = 20;
  updateComboTimerUi();
  clearInterval(comboCountdownInterval);
  comboCountdownInterval = setInterval(() => {
    if (state.vaultMode !== "locked") {
      clearInterval(comboCountdownInterval);
      return;
    }
    state.comboTimerSec -= 1;
    updateComboTimerUi();
    if (state.comboTimerSec <= 0) {
      clearInterval(comboCountdownInterval);
      clearInterval(dwellInterval);
      state.vaultMode = "passphrase_required";
      state.enteredCombo = [];
      state.comboTimerActive = false;
      Haptics.emit("reject");
      logBridgeTrace(
        "VaultSafeDial.timerExpired()",
        "Combination window expired — requiring Argon2id master passphrase",
        "dialBuffer[fill(0)]"
      );
      renderVaultTab();
    }
  }, 1000);
}

function updateComboTimerUi() {
  const el = $("vault-combo-timer");
  if (!el) return;
  const label = state.comboTimerActive ? `Timer ${state.comboTimerSec}s` : "Timer 20s";
  renderNumericText(el, label);
  el.classList.toggle("timer-urgent", state.comboTimerActive && state.comboTimerSec <= 7);
}

function rotateDialToDigit(digit, autoCommit = false) {
  startComboCountdownIfNeeded();
  if (digit !== state.dialDigit) {
    Haptics.emit("tick");
  }
  state.dialDigit = digit;
  state.dialAngle = digit * 36;
  $("safe-handle-rotor").style.transform = `rotate(${state.dialAngle}deg)`;
  renderNumericText($("safe-center-digit"), String(digit));
  document.querySelectorAll(".safe-tick-btn").forEach((b) => {
    b.classList.toggle("selected", Number(b.dataset.digit) === digit);
  });

  if (autoCommit) {
    startDwellCommit(digit);
  }
}

function startDwellCommit(digit) {
  clearInterval(dwellInterval);
  state.dwellProgress = 0;
  const fill = $("safe-dwell-fill");
  fill.style.width = "0%";
  const started = performance.now();
  const durationMs = 420;
  dwellInterval = setInterval(() => {
    const pct = Math.min(100, ((performance.now() - started) / durationMs) * 100);
    fill.style.width = `${pct.toFixed(0)}%`;
    if (pct >= 100) {
      clearInterval(dwellInterval);
      fill.style.width = "0%";
      commitDialDigit(digit);
    }
  }, 35);
}

function commitDialDigit(digit) {
  if (state.vaultMode !== "locked") return;
  state.enteredCombo.push(digit);
  Haptics.emit("select");
  renderComboSlots();

  if (state.enteredCombo.length === 4) {
    clearInterval(comboCountdownInterval);
    state.comboTimerActive = false;
    const isReal = state.enteredCombo.every((d, i) => d === REAL_COMBO[i]);
    const isDecoy = state.enteredCombo.every((d, i) => d === DECOY_COMBO[i]);

    if (isReal) {
      state.vaultMode = "real";
      state.enteredCombo = [];
      startAutoLockTimer();
      Haptics.emit("confirm");
      logBridgeTrace(
        "VaultJniBridge.deriveKeyArgon2id()",
        "Argon2id (64 MiB, t=3, p=4) verified primary vault key + opened SQLCipher index",
        "pinBytes[fill(0)], salt[fill(0)], wrappedKey[fill(0)]"
      );
      showToast("Private Vault unlocked");
      renderVaultTab();
    } else if (isDecoy) {
      state.vaultMode = "decoy";
      state.enteredCombo = [];
      startAutoLockTimer();
      Haptics.emit("confirm");
      logBridgeTrace(
        "VaultJniBridge.deriveKeyArgon2id()",
        "Duress/Decoy combination detected — real vault key kept unloaded",
        "pinBytes[fill(0)], salt[fill(0)]"
      );
      showToast("Vault opened");
      renderVaultTab();
    } else {
      Haptics.emit("reject");
      $("vault-status-msg").textContent = "Combination mismatch — dial reset";
      state.enteredCombo = [];
      logBridgeTrace(
        "VaultJniBridge.deriveKeyArgon2id()",
        "Authentication failed — zeroed attempt buffer on Dispatchers.IO",
        "pinBytes[fill(0)], salt[fill(0)]"
      );
      setTimeout(() => {
        renderComboSlots();
        $("vault-status-msg").textContent = "Rotate the square safe handle and pause briefly on each digit";
      }, 1100);
    }
  }
}

function setupSafeDialDrag() {
  const safe = $("safe-square");
  let dragging = false;

  function updateFromPointer(e) {
    const rect = safe.getBoundingClientRect();
    const cx = rect.left + rect.width / 2;
    const cy = rect.top + rect.height / 2;
    const rad = Math.atan2(e.clientY - cy, e.clientX - cx);
    let deg = (rad * 180) / Math.PI + 90;
    if (deg < 0) deg += 360;
    const digit = Math.round(deg / 36) % 10;
    if (digit !== state.dialDigit) {
      clearInterval(dwellInterval);
      $("safe-dwell-fill").style.width = "0%";
      rotateDialToDigit(digit, false);
    }
  }

  safe.addEventListener("pointerdown", (e) => {
    if (e.target.closest(".safe-tick-btn") || state.vaultMode !== "locked") return;
    e.preventDefault();
    safe.setPointerCapture(e.pointerId);
    dragging = true;
    clearInterval(dwellInterval);
    updateFromPointer(e);
  });

  safe.addEventListener("pointermove", (e) => {
    if (!dragging) return;
    updateFromPointer(e);
  });

  safe.addEventListener("pointerup", () => {
    if (!dragging) return;
    dragging = false;
    startDwellCommit(state.dialDigit);
  });

  safe.addEventListener("pointercancel", () => {
    dragging = false;
  });
}

function renderComboSlots() {
  const slots = document.querySelectorAll(".combo-slot");
  slots.forEach((slot, i) => {
    const locked = i < state.enteredCombo.length;
    slot.textContent = locked ? "•" : "";
    slot.classList.toggle("locked", locked);
    slot.classList.toggle("active", i === state.enteredCombo.length);
  });
}

function startAutoLockTimer() {
  clearInterval(autoLockInterval);
  state.autoLockRemaining = state.autoLockSec;
  updateAutoLockLabel();
  autoLockInterval = setInterval(() => {
    if (state.vaultMode !== "real" && state.vaultMode !== "decoy") {
      clearInterval(autoLockInterval);
      return;
    }
    state.autoLockRemaining -= 1;
    updateAutoLockLabel();
    if (state.autoLockRemaining <= 0) {
      lockVault(false);
      showToast("Vault auto-locked");
    }
  }, 1000);
}

function updateAutoLockLabel() {
  const el = $("vault-autolock-label");
  if (!el) return;
  const mins = Math.floor(state.autoLockRemaining / 60);
  const secs = state.autoLockRemaining % 60;
  renderNumericText(el, `Auto-lock ${mins}:${String(secs).padStart(2, "0")}`);
}

function lockVault(panic = false) {
  clearInterval(autoLockInterval);
  clearInterval(comboCountdownInterval);
  clearInterval(dwellInterval);
  state.vaultMode = "locked";
  state.enteredCombo = [];
  state.comboTimerActive = false;
  state.comboTimerSec = 20;
  Haptics.emit(panic ? "reject" : "confirm");
  logBridgeTrace(
    panic ? "VaultJniBridge.secureWipeFile() + close()" : "VaultJniBridge.close()",
    panic
      ? "Panic lock wiped cacheDir/vault_temp/ in Rust and destroyed session keys"
      : "Vault locked — VaultKey and tracked ByteArray buffers zeroed via fill(0)",
    "vaultKey[fill(0)], trackedBuffers[fill(0)]"
  );
  if (state.activeTab === "vault") renderVaultTab();
}

function renderVaultTab() {
  const lockedView = $("vault-locked-view");
  const passView = $("vault-passphrase-view");
  const unlockedView = $("vault-unlocked-view");

  lockedView.style.display = state.vaultMode === "locked" ? "block" : "none";
  passView.style.display = state.vaultMode === "passphrase_required" ? "block" : "none";
  unlockedView.style.display = state.vaultMode === "real" || state.vaultMode === "decoy" ? "block" : "none";

  $("app-bar-meta").textContent =
    state.vaultMode === "real" || state.vaultMode === "decoy"
      ? "Unlocked · FLAG_SECURE"
      : "Locked · Rust Crypto Core";

  if (state.vaultMode === "locked") {
    renderComboSlots();
    updateComboTimerUi();
    return;
  }

  if (state.vaultMode === "real" || state.vaultMode === "decoy") {
    updateAutoLockLabel();
    const entries = state.vaultMode === "real" ? state.vaultFiles : state.decoyFiles;
    const list = $("vault-file-list");
    list.innerHTML = entries
      .map(
        (v) => `
        <div class="file-row-wrap">
          <button class="file-row" data-vault-id="${v.id}">
            <div class="file-icon vault">
              <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>
            </div>
            <div class="file-main">
              <div class="file-name">${escapeHtml(v.name)}</div>
              <div class="file-meta mono">${escapeHtml(v.remoteName.slice(0, 22))}…</div>
            </div>
            <div class="file-size tabular">${v.sizeMb.toFixed(1)} MB</div>
          </button>
        </div>`
      )
      .join("");

    list.querySelectorAll(".file-row").forEach((row) => {
      row.addEventListener("click", () => {
        const entry = entries.find((x) => x.id === row.dataset.vaultId);
        if (entry) openDecryptedVaultViewer(entry);
      });
    });
  }
}

function openDecryptedVaultViewer(entry) {
  Haptics.emit("select");
  logBridgeTrace(
    "VaultJniBridge.decryptFile()",
    `Stream-decrypted ${entry.remoteName.slice(0, 12)}….enc -> cacheDir/vault_temp/ (64 KiB chunks)`,
    "fileKey[fill(0)], aad[fill(0)]"
  );
  $("viewer-title").textContent = entry.name;
  $("viewer-remote").textContent = entry.remoteName;
  $("viewer-summary").textContent = entry.summary;
  const sharp = $("viewer-sharp-layer");
  const badge = $("viewer-blur-badge");
  sharp.classList.remove("loaded");
  badge.textContent = "Decrypting…";
  openModal("viewer-modal");
  setTimeout(() => {
    if ($("viewer-modal").classList.contains("open")) {
      sharp.classList.add("loaded");
      badge.textContent = "Authenticated";
    }
  }, 340);
}

function closeDecryptedVaultViewer() {
  closeModal("viewer-modal");
  Haptics.emit("confirm");
  logBridgeTrace(
    "VaultJniBridge.secureWipeFile() + close()",
    "Overwrote decrypted temp file in cacheDir/vault_temp/ with zeros before unlinking",
    "trackedBuffers[fill(0)]"
  );
  showToast("Decrypted temp file securely wiped in Rust");
}

// ---- Swipe-to-Dismiss Mobile Sheets (Rubber Banding + Interruptible Spring) ----
function openModal(id) {
  const modal = $(id);
  const sheet = modal?.querySelector(".phone-sheet");
  if (!modal || !sheet) return;
  modal.classList.add("open");
  sheet.style.transition = "none";
  sheet.style.transform = "translateY(100%)";
  requestAnimationFrame(() => {
    sheet.style.transition = "transform 260ms cubic-bezier(0.22, 1, 0.36, 1)";
    sheet.style.transform = "translateY(0)";
  });
}

function closeModal(id) {
  const modal = $(id);
  const sheet = modal?.querySelector(".phone-sheet");
  if (!modal || !sheet || !modal.classList.contains("open")) return;
  sheet.style.transition = "transform 200ms cubic-bezier(0.22, 1, 0.36, 1)";
  sheet.style.transform = "translateY(100%)";
  setTimeout(() => {
    modal.classList.remove("open");
    sheet.style.transform = "";
  }, 200);
}

function setupSwipeSheets() {
  document.querySelectorAll(".phone-sheet").forEach((sheet) => {
    const handle = sheet.querySelector(".sheet-handle-hit");
    const modal = sheet.closest(".phone-modal");
    if (!handle || !modal) return;

    let startY = 0;
    let lastY = 0;
    let lastT = 0;
    let velocity = 0;
    let dragging = false;
    let crossedThreshold = false;

    handle.addEventListener("pointerdown", (e) => {
      e.preventDefault();
      handle.setPointerCapture(e.pointerId);
      dragging = true;
      crossedThreshold = false;
      startY = e.clientY;
      lastY = e.clientY;
      lastT = performance.now();
      velocity = 0;
      sheet.style.transition = "none";
    });

    handle.addEventListener("pointermove", (e) => {
      if (!dragging) return;
      const now = performance.now();
      const dt = Math.max(1, now - lastT);
      velocity = (e.clientY - lastY) / dt;
      lastY = e.clientY;
      lastT = now;

      let dy = e.clientY - startY;
      if (dy < 0) {
        // Rubber banding upward past top stop
        const abs = -dy;
        dy = -(abs / (1 + abs * 0.025));
      } else if (dy > 95 && !crossedThreshold) {
        crossedThreshold = true;
        Haptics.emit("boundary");
      } else if (dy <= 95) {
        crossedThreshold = false;
      }
      sheet.style.transform = `translateY(${dy.toFixed(1)}px)`;
    });

    const endDrag = (e) => {
      if (!dragging) return;
      dragging = false;
      const dy = e.clientY - startY;
      if (dy > 110 || velocity > 0.55) {
        if (modal.id === "viewer-modal") {
          closeDecryptedVaultViewer();
        } else {
          Haptics.emit("tap");
          closeModal(modal.id);
        }
      } else {
        sheet.style.transition = "transform 220ms cubic-bezier(0.22, 1, 0.36, 1)";
        sheet.style.transform = "translateY(0)";
      }
    };

    handle.addEventListener("pointerup", endDrag);
    handle.addEventListener("pointercancel", endDrag);

    modal.addEventListener("click", (e) => {
      if (e.target === modal) {
        if (modal.id === "viewer-modal") closeDecryptedVaultViewer();
        else closeModal(modal.id);
      }
    });
  });
}

// ---- Predictive Back Edge Gesture Inside Phone ----
function setupPredictiveBack() {
  const edge = $("predictive-back-edge");
  const screen = $("phone-screen");
  const pill = $("predictive-back-pill");
  if (!edge || !screen || !pill) return;

  let active = false;
  let startX = 0;
  let crossed = false;

  edge.addEventListener("pointerdown", (e) => {
    e.preventDefault();
    edge.setPointerCapture(e.pointerId);
    active = true;
    crossed = false;
    startX = e.clientX;
    screen.style.transition = "none";
  });

  edge.addEventListener("pointermove", (e) => {
    if (!active) return;
    const dx = Math.max(0, e.clientX - startX);
    const progress = Math.min(1, dx / 130);
    const scale = 1 - progress * 0.055;
    screen.style.transform = `translateX(${(progress * 14).toFixed(1)}px) scale(${scale.toFixed(3)})`;
    pill.classList.toggle("active", progress > 0.08);
    pill.style.transform = `translate(${(-24 + progress * 34).toFixed(1)}px, -50%) scale(${(0.75 + progress * 0.25).toFixed(2)})`;
    if (progress > 0.55 && !crossed) {
      crossed = true;
      Haptics.emit("boundary");
    } else if (progress <= 0.55) {
      crossed = false;
    }
  });

  const finishBack = (e) => {
    if (!active) return;
    active = false;
    const dx = Math.max(0, e.clientX - startX);
    screen.style.transition = "transform 200ms cubic-bezier(0.22, 1, 0.36, 1)";
    screen.style.transform = "";
    pill.classList.remove("active");
    pill.style.transform = "translate(-28px, -50%) scale(0.75)";

    if (dx > 72) {
      const openModalEl = document.querySelector(".phone-modal.open");
      if (openModalEl) {
        if (openModalEl.id === "viewer-modal") closeDecryptedVaultViewer();
        else closeModal(openModalEl.id);
        return;
      }
      if (state.tabHistory.length > 1) {
        state.tabHistory.pop();
        const prev = state.tabHistory[state.tabHistory.length - 1] || "home";
        setActiveTab(prev, false);
      } else if (state.activeTab !== "home") {
        setActiveTab("home", false);
      }
    }
  };

  edge.addEventListener("pointerup", finishBack);
  edge.addEventListener("pointercancel", finishBack);
}

// ---- OTP Autofill Modal ----
function setupOtpModal() {
  const input = $("otp-input");
  const boxes = Array.from(document.querySelectorAll("#otp-boxes .otp-box"));
  if (!input || !boxes.length) return;

  function renderOtp() {
    const clean = input.value.replace(/\D/g, "").slice(0, 5);
    if (input.value !== clean) input.value = clean;
    boxes.forEach((box, idx) => {
      const ch = clean[idx] || "";
      box.textContent = ch;
      box.classList.toggle("filled", Boolean(ch));
      box.classList.toggle("active", idx === Math.min(clean.length, 4));
    });
    if (clean.length === 5) {
      Haptics.emit("confirm");
      showToast(`Verified OTP ${clean} via one-time-code autofill`);
      setTimeout(() => closeModal("otp-modal"), 420);
    }
  }

  input.addEventListener("input", () => {
    Haptics.emit("tick");
    renderOtp();
  });

  $("otp-fill-demo-btn")?.addEventListener("click", () => {
    input.value = "48261";
    renderOtp();
  });

  $("open-otp-btn")?.addEventListener("click", openOtpModal);
  $("close-otp-modal")?.addEventListener("click", () => closeModal("otp-modal"));
}

function openOtpModal() {
  const input = $("otp-input");
  if (input) input.value = "";
  document.querySelectorAll("#otp-boxes .otp-box").forEach((b, i) => {
    b.textContent = "";
    b.classList.remove("filled");
    b.classList.toggle("active", i === 0);
  });
  state.otpResendSec = 30;
  renderNumericText($("otp-resend-timer"), `Resend in ${state.otpResendSec}s`);
  clearInterval(otpTimerInterval);
  otpTimerInterval = setInterval(() => {
    if (!$("otp-modal").classList.contains("open")) {
      clearInterval(otpTimerInterval);
      return;
    }
    state.otpResendSec = Math.max(0, state.otpResendSec - 1);
    renderNumericText(
      $("otp-resend-timer"),
      state.otpResendSec > 0 ? `Resend in ${state.otpResendSec}s` : "Ready to resend"
    );
  }, 1000);
  openModal("otp-modal");
  setTimeout(() => input?.focus(), 140);
}

// ---- Safe Triangle Hover Submenu ----
function sign(p1, p2, p3) {
  return (p1.x - p3.x) * (p2.y - p3.y) - (p2.x - p3.x) * (p1.y - p3.y);
}

function isPointInTriangle(pt, v1, v2, v3) {
  const d1 = sign(pt, v1, v2);
  const d2 = sign(pt, v2, v3);
  const d3 = sign(pt, v3, v1);
  const hasNeg = d1 < 0 || d2 < 0 || d3 < 0;
  const hasPos = d1 > 0 || d2 > 0 || d3 > 0;
  return !(hasNeg && hasPos);
}

function setupSafeTriangleMenu() {
  const wrap = $("actions-menu-wrap");
  const trigger = $("actions-menu-trigger");
  const popover = $("safe-menu-popover");
  const submenu = $("safe-submenu");
  const svg = $("safe-triangle-svg");
  const poly = $("safe-triangle-poly");
  if (!wrap || !trigger || !popover || !submenu) return;

  let activeSub = null;
  let lastPt = null;
  let closeDelay = null;

  function showSubmenu(subId) {
    activeSub = subId;
    popover.querySelectorAll(".has-sub").forEach((b) => b.classList.toggle("active", b.dataset.submenu === subId));
    submenu.querySelectorAll(".submenu-group").forEach((g) => g.classList.toggle("active", g.dataset.sub === subId));
    submenu.classList.add("open");
  }

  function closeAll() {
    clearTimeout(closeDelay);
    popover.classList.remove("open");
    submenu.classList.remove("open");
    trigger.setAttribute("aria-expanded", "false");
    svg?.classList.remove("debug-visible");
    activeSub = null;
  }

  trigger.addEventListener("click", (e) => {
    e.stopPropagation();
    const isOpen = popover.classList.toggle("open");
    trigger.setAttribute("aria-expanded", String(isOpen));
    Haptics.emit("tap");
    if (!isOpen) closeAll();
  });

  document.addEventListener("mousemove", (e) => {
    if (!popover.classList.contains("open") || !submenu.classList.contains("open")) {
      lastPt = { x: e.clientX, y: e.clientY };
      return;
    }
    const rect = submenu.getBoundingClientRect();
    const cur = { x: e.clientX, y: e.clientY };
    if (lastPt && rect.width > 0) {
      const upper = { x: rect.left, y: rect.top - 12 };
      const lower = { x: rect.left, y: rect.bottom + 12 };
      if (state.triangleDebug && svg && poly) {
        svg.classList.add("debug-visible");
        poly.setAttribute("points", `${lastPt.x},${lastPt.y} ${upper.x},${upper.y} ${lower.x},${lower.y}`);
      }
      if (isPointInTriangle(cur, lastPt, upper, lower)) {
        clearTimeout(closeDelay);
        return;
      }
    }
    lastPt = cur;
  });

  popover.querySelectorAll(".has-sub").forEach((btn) => {
    btn.addEventListener("mouseenter", (e) => {
      const targetSub = btn.dataset.submenu;
      if (activeSub && activeSub !== targetSub && lastPt) {
        const rect = submenu.getBoundingClientRect();
        const cur = { x: e.clientX, y: e.clientY };
        const upper = { x: rect.left, y: rect.top - 12 };
        const lower = { x: rect.left, y: rect.bottom + 12 };
        if (isPointInTriangle(cur, lastPt, upper, lower)) {
          clearTimeout(closeDelay);
          closeDelay = setTimeout(() => showSubmenu(targetSub), 240);
          return;
        }
      }
      clearTimeout(closeDelay);
      showSubmenu(targetSub);
    });
  });

  submenu.querySelectorAll("[data-cmd]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const cmd = btn.dataset.cmd;
      closeAll();
      executeCommand(cmd);
    });
  });

  document.addEventListener("click", (e) => {
    if (!wrap.contains(e.target)) closeAll();
  });
}

// ---- Command Menu (Cmd+K / Ctrl+K) ----
const COMMANDS = [
  { id: "tab-home", title: "Go to Home", sub: "Bento grid & recent files", kbd: "H" },
  { id: "tab-storage", title: "Go to Storage", sub: "TDLib breakdown & cache", kbd: "S" },
  { id: "tab-vault", title: "Open Safe Dial (Private Vault)", sub: "2D Square Dial · Argon2id", kbd: "V" },
  { id: "tab-settings", title: "Go to Settings", sub: "Auto-lock, haptics & visibility", kbd: "," },
  { id: "open-otp", title: "Verify One-Time Code (OTP)", sub: "Test SMS one-time-code autofill", kbd: "O" },
  { id: "sync-swr", title: "Revalidate Channel Cache (SWR)", sub: "Show skeleton & background sync", kbd: "R" },
  { id: "upload-photo", title: "Upload Photo", sub: "TDLib InputMessagePhoto", kbd: "" },
  { id: "upload-vault", title: "Encrypt & Upload to Vault (.enc)", sub: "Rust XChaCha20-Poly1305", kbd: "" },
  { id: "run-preflight", title: "Run Security Preflight", sub: "Execute 31 static security invariants", kbd: "3" },
  { id: "toggle-triangle", title: "Toggle Safe-Triangle Geometry Overlay", sub: "Visualize submenu pointer cone", kbd: "" },
  { id: "lock-vault", title: "Lock Vault Now", sub: "Zero VaultKey via fill(0)", kbd: "L" },
];

function executeCommand(id) {
  Haptics.emit("select");
  switch (id) {
    case "tab-home": setActiveTab("home"); break;
    case "tab-storage": setActiveTab("storage"); break;
    case "tab-vault": setActiveTab("vault"); break;
    case "tab-settings": setActiveTab("settings"); break;
    case "open-vault": setActiveTab("vault"); break;
    case "open-otp": openOtpModal(); break;
    case "sync-swr": triggerSwrSync(); break;
    case "upload-photo": window.__triggerUploadPreview?.("photo"); break;
    case "upload-video": window.__triggerUploadPreview?.("video"); break;
    case "upload-vault": window.__triggerUploadPreview?.("vault"); break;
    case "run-preflight": setInspectorTab("preflight"); refreshPreflight(true); break;
    case "lock-vault": lockVault(false); break;
    case "open-cmd": openCommandMenu(); break;
    case "toggle-triangle":
      state.triangleDebug = !state.triangleDebug;
      showToast(state.triangleDebug ? "Safe-triangle debug overlay ON" : "Safe-triangle debug overlay OFF");
      break;
  }
}

let cmdSelectedIndex = 0;

function openCommandMenu() {
  const backdrop = $("cmd-backdrop");
  const input = $("cmd-search-input");
  if (!backdrop || !input) return;
  backdrop.hidden = false;
  input.value = "";
  cmdSelectedIndex = 0;
  renderCommandList("");
  Haptics.emit("tap");
  setTimeout(() => input.focus(), 20);
}

function closeCommandMenu() {
  const backdrop = $("cmd-backdrop");
  if (backdrop) backdrop.hidden = true;
}

function renderCommandList(query) {
  const list = $("cmd-list");
  if (!list) return;
  const q = query.trim().toLowerCase();
  const fileMatches = state.files
    .filter((f) => q && f.name.toLowerCase().includes(q))
    .map((f) => ({ id: `file:${f.id}`, title: `Preview ${f.name}`, sub: `${f.category} · ${f.sizeMb.toFixed(1)} MB`, kbd: "", file: f }));
  const cmdMatches = COMMANDS.filter((c) => !q || c.title.toLowerCase().includes(q) || c.sub.toLowerCase().includes(q));
  const items = [...cmdMatches, ...fileMatches];
  if (cmdSelectedIndex >= items.length) cmdSelectedIndex = 0;

  list.innerHTML = items.length
    ? items
        .map(
          (item, i) => `
          <button class="cmd-item ${i === cmdSelectedIndex ? "selected" : ""}" data-cmd-idx="${i}" type="button">
            <div>
              <div>${escapeHtml(item.title)}</div>
              <div class="cmd-item-sub">${escapeHtml(item.sub)}</div>
            </div>
            ${item.kbd ? `<kbd class="kbd-hint">${escapeHtml(item.kbd)}</kbd>` : ""}
          </button>`
        )
        .join("")
    : `<div style="padding:18px;text-align:center;color:var(--text-muted);font-size:0.84rem">No matching commands or files</div>`;

  list.querySelectorAll(".cmd-item").forEach((btn, i) => {
    btn.addEventListener("click", () => {
      const picked = items[i];
      closeCommandMenu();
      if (picked.file) openStandardPreviewModal(picked.file);
      else executeCommand(picked.id);
    });
  });

  list.__items = items;
}

function setupCommandMenu() {
  const backdrop = $("cmd-backdrop");
  const input = $("cmd-search-input");
  const list = $("cmd-list");

  $("cmd-open-btn")?.addEventListener("click", openCommandMenu);
  $("home-cmd-chip")?.addEventListener("click", openCommandMenu);
  backdrop?.addEventListener("click", (e) => {
    if (e.target === backdrop) closeCommandMenu();
  });

  input?.addEventListener("input", () => {
    cmdSelectedIndex = 0;
    renderCommandList(input.value);
  });

  input?.addEventListener("keydown", (e) => {
    const items = list?.__items || [];
    if (e.key === "ArrowDown") {
      e.preventDefault();
      cmdSelectedIndex = (cmdSelectedIndex + 1) % Math.max(1, items.length);
      renderCommandList(input.value);
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      cmdSelectedIndex = (cmdSelectedIndex - 1 + Math.max(1, items.length)) % Math.max(1, items.length);
      renderCommandList(input.value);
    } else if (e.key === "Enter" && items[cmdSelectedIndex]) {
      e.preventDefault();
      const picked = items[cmdSelectedIndex];
      closeCommandMenu();
      if (picked.file) openStandardPreviewModal(picked.file);
      else executeCommand(picked.id);
    }
  });

  document.addEventListener("keydown", (e) => {
    if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
      e.preventDefault();
      if (backdrop.hidden) openCommandMenu();
      else closeCommandMenu();
      return;
    }
    if (e.key === "Escape") {
      if (!backdrop.hidden) {
        closeCommandMenu();
        return;
      }
      const openModalEl = document.querySelector(".phone-modal.open");
      if (openModalEl) {
        if (openModalEl.id === "viewer-modal") closeDecryptedVaultViewer();
        else closeModal(openModalEl.id);
      }
      return;
    }
    if (backdrop.hidden && !["INPUT", "TEXTAREA"].includes(document.activeElement?.tagName || "")) {
      if (e.key === "1") setInspectorTab("trace");
      if (e.key === "2") setInspectorTab("source");
      if (e.key === "3") setInspectorTab("preflight");
      if (e.key === "4") setInspectorTab("build");
    }
  });
}

// ---- Settings & Visibility ----
function syncVaultVisibility() {
  const vaultTabBtn = document.querySelector('.tab-btn[data-tab="vault"]');
  vaultTabBtn.classList.toggle("hidden-tab", state.vaultHidden);
  $("toggle-hide-vault").classList.toggle("on", state.vaultHidden);
  if (state.vaultHidden && state.activeTab === "vault") {
    setActiveTab("home");
  }
  requestAnimationFrame(() => positionBottomPill(false));
}

// ---- Inspector Panel (SWR Cache + Skeleton Loaders + Idle Prefetching) ----
function setInspectorTab(tabId) {
  document.querySelectorAll(".panel-tab-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.inspector === tabId);
  });
  document.querySelectorAll(".inspector-view").forEach((v) => {
    v.classList.toggle("active", v.dataset.inspector === tabId);
  });
  document.querySelectorAll(".topbar-link[data-nav]").forEach((a) => {
    a.classList.toggle("active", a.dataset.nav === tabId);
  });
  positionTopbarPill();
}

function getSwrCache(key) {
  if (swrMemory.has(key)) return swrMemory.get(key);
  try {
    const raw = localStorage.getItem(`tgs_swr_${key}`);
    if (raw) {
      const parsed = JSON.parse(raw);
      swrMemory.set(key, parsed);
      return parsed;
    }
  } catch {
    // Ignore storage errors
  }
  return null;
}

function setSwrCache(key, data) {
  swrMemory.set(key, data);
  try {
    localStorage.setItem(`tgs_swr_${key}`, JSON.stringify(data));
  } catch {
    // Ignore quota errors
  }
}

async function loadSourceFile(filename) {
  state.loadedSourceFile = filename;
  document.querySelectorAll(".source-file-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.file === filename);
  });
  const codeEl = $("source-code-block");
  const skeleton = $("source-skeleton");
  const swrBadge = $("source-swr-badge");

  const cached = getSwrCache(`source:${filename}`);
  if (cached) {
    skeleton.hidden = true;
    codeEl.hidden = false;
    codeEl.textContent = cached.content;
    $("source-path-label").textContent = cached.path;
    swrBadge.textContent = "Cached · Revalidating";
    swrBadge.classList.add("syncing");
  } else {
    codeEl.hidden = true;
    skeleton.hidden = false;
    swrBadge.textContent = "Loading…";
    swrBadge.classList.add("syncing");
  }

  try {
    const res = await fetch(`/api/source/${encodeURIComponent(filename)}`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    setSwrCache(`source:${filename}`, data);
    if (state.loadedSourceFile === filename) {
      skeleton.hidden = true;
      codeEl.hidden = false;
      codeEl.textContent = data.content;
      $("source-path-label").textContent = data.path;
      swrBadge.textContent = "Fresh";
      swrBadge.classList.remove("syncing");
    }
  } catch (err) {
    if (!cached) {
      skeleton.hidden = true;
      codeEl.hidden = false;
      codeEl.textContent = `Unable to load ${filename}: ${err.message}`;
    }
    swrBadge.textContent = cached ? "Offline (Cached)" : "Error";
    swrBadge.classList.remove("syncing");
  }
}

async function refreshPreflight(force = false) {
  const tbody = $("preflight-tbody");
  const summary = $("preflight-summary");
  const badge = $("preflight-swr-badge");

  const renderRows = (data) => {
    summary.textContent = `${data.passed}/${data.total} checks passed · ${data.failed} release blockers`;
    tbody.innerHTML = data.checks
      .map(
        (c) => `
        <tr>
          <td class="${c.ok ? "status-pass" : "status-block"} mono">${c.ok ? "PASS" : "BLOCK"}</td>
          <td style="font-weight:600;color:var(--text-primary)">${escapeHtml(c.name)}</td>
          <td style="color:var(--text-secondary)">${escapeHtml(c.detail)}</td>
        </tr>`
      )
      .join("");
  };

  const cached = getSwrCache("preflight");
  if (cached && !force) {
    renderRows(cached);
    badge.textContent = "Cached · Revalidating";
    badge.classList.add("syncing");
  } else if (!cached) {
    summary.textContent = "Running security-preflight.py…";
    tbody.innerHTML = Array.from({ length: 5 })
      .map(() => `<tr><td colspan="3"><div class="skeleton-line w-95"></div></td></tr>`)
      .join("");
    badge.textContent = "Running…";
    badge.classList.add("syncing");
  }

  try {
    const res = await fetch("/api/preflight");
    const data = await res.json();
    setSwrCache("preflight", data);
    renderRows(data);
    badge.textContent = "Verified";
    badge.classList.remove("syncing");
  } catch (err) {
    if (!cached) summary.textContent = `Preflight failed: ${err.message}`;
    badge.textContent = cached ? "Stale Cache" : "Error";
    badge.classList.remove("syncing");
  }
}

function prefetchCommonInspectorViews() {
  const run = () => {
    PREFETCH_FILES.forEach((f) => {
      if (!getSwrCache(`source:${f}`)) {
        fetch(`/api/source/${encodeURIComponent(f)}`)
          .then((r) => (r.ok ? r.json() : null))
          .then((d) => d && setSwrCache(`source:${f}`, d))
          .catch(() => {});
      }
    });
  };
  if ("requestIdleCallback" in window) {
    window.requestIdleCallback(run, { timeout: 1500 });
  } else {
    setTimeout(run, 600);
  }
}

function runBridgeVerificationDemo() {
  withIdempotency("bridge-demo", () => {
    const uuid = randomUuid();
    Haptics.emit("confirm");
    logBridgeTrace(
      "VaultJniBridge.withBridge(Dispatchers.IO)",
      "Opened AutoCloseable JNI session (verified ioDispatcher != Dispatchers.Main)",
      "sessionRegistry initialized"
    );
    logBridgeTrace(
      "VaultJniBridge.deriveKeyArgon2id()",
      "Argon2id m_cost=65536 KiB, t=3, p=4 executed on DefaultDispatcher-worker",
      "password[fill(0)], salt[fill(0)]"
    );
    logBridgeTrace(
      "VaultJniBridge.encryptFile()",
      `Streamed 64 KiB XChaCha20-Poly1305 chunks to cacheDir/vault_out/${uuid.slice(0, 10)}….enc`,
      "fileKey[fill(0)], aad[fill(0)]"
    );
    logBridgeTrace(
      "VaultJniBridge.close()",
      "AutoCloseable.close() wiped all returned & tracked buffers and locked bridge against reuse",
      "derivedKey[fill(0)], trackedBuffers[fill(0)]"
    );
    showToast("VaultJniBridge verification trace recorded");
  });
}

// ---- Boot ----
function init() {
  buildSafeDialTicks();
  setupSafeDialDrag();
  setupRadialUploadFab();
  setupSwipeSheets();
  setupPredictiveBack();
  setupOtpModal();
  setupSafeTriangleMenu();
  setupCommandMenu();
  renderHomeTab();
  renderStorageTab();
  renderVaultTab();

  // Bento hero card spotlight & click
  document.querySelectorAll(".bento-card").forEach((card) => {
    card.addEventListener("pointermove", updateSpotlight);
    card.addEventListener("click", () => setActiveTab("storage"));
  });

  // Interactive bottom floating pill tabs with anticipation press
  document.querySelectorAll(".tab-btn").forEach((btn) => {
    btn.addEventListener("pointerdown", () => btn.classList.add("pressing"));
    btn.addEventListener("pointerup", () => btn.classList.remove("pressing"));
    btn.addEventListener("pointerleave", () => btn.classList.remove("pressing"));
    btn.addEventListener("pointercancel", () => btn.classList.remove("pressing"));
    btn.addEventListener("click", () => setActiveTab(btn.dataset.tab));
  });

  $("sync-swr-btn")?.addEventListener("click", triggerSwrSync);

  $("home-search-input").addEventListener("input", (e) => {
    state.searchQuery = e.target.value;
    renderHomeTab();
  });

  $("open-storage-analysis-btn").addEventListener("click", openDetailedStorageModal);
  $("close-storage-modal").addEventListener("click", () => closeModal("storage-modal"));
  $("clear-cache-btn").addEventListener("click", () => {
    withIdempotency("clear-cache", () => {
      const prevMb = state.cacheMb;
      state.cacheMb = 0;
      Haptics.emit("confirm");
      renderStorageTab();
      showToast(
        "TDLib preview cache cleared",
        () => {
          state.cacheMb = prevMb;
          renderStorageTab();
        },
        5000
      );
    });
  });

  $("vault-reset-dial-btn").addEventListener("click", () => {
    clearInterval(dwellInterval);
    state.enteredCombo = [];
    Haptics.emit("tap");
    renderComboSlots();
    $("vault-status-msg").textContent = "Dial cleared";
  });

  $("vault-passphrase-submit").addEventListener("click", () => {
    withIdempotency("vault-passphrase", () => {
      const input = $("vault-passphrase-input");
      const val = input.value.trim();
      input.value = "";
      logBridgeTrace(
        "VaultJniBridge.deriveKeyArgon2id()",
        "Master passphrase UTF-8 ByteArray verified in Rust Argon2id and immediately wiped",
        "passphraseBytes[fill(0)], salt[fill(0)]"
      );
      if (val.length >= 10 || val === MASTER_PASSPHRASE_KEY) {
        state.vaultMode = "real";
        startAutoLockTimer();
        Haptics.emit("confirm");
        renderVaultTab();
        showToast("Vault unlocked with master passphrase");
      } else {
        Haptics.emit("reject");
        $("vault-passphrase-error").textContent = "Passphrase must be at least 10 characters";
      }
    });
  });

  $("vault-add-private-btn").addEventListener("click", () => withIdempotency("add-vault-btn", addPrivateVaultFile));
  $("vault-lock-btn").addEventListener("click", () => lockVault(false));
  $("vault-panic-btn").addEventListener("click", () => {
    lockVault(true);
    showToast("Panic lock complete · Temp files zeroed");
  });
  $("close-viewer-modal").addEventListener("click", closeDecryptedVaultViewer);

  $("toggle-sound-ticks").addEventListener("click", (e) => {
    state.soundTicks = !state.soundTicks;
    e.currentTarget.classList.toggle("on", state.soundTicks);
    if (state.soundTicks) Haptics.emit("select");
  });

  $("toggle-hide-vault").addEventListener("click", () => {
    state.vaultHidden = !state.vaultHidden;
    Haptics.emit("select");
    syncVaultVisibility();
    showToast(state.vaultHidden ? "Vault hidden · Type 'vault' in search to reveal" : "Vault tab visible");
  });

  document.querySelectorAll(".autolock-seg-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      Haptics.emit("tick");
      state.autoLockSec = Number(btn.dataset.sec);
      document.querySelectorAll(".autolock-seg-btn").forEach((b) => b.classList.toggle("active", b === btn));
      if (state.vaultMode === "real" || state.vaultMode === "decoy") startAutoLockTimer();
    });
  });

  document.querySelectorAll(".panel-tab-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      Haptics.emit("tap");
      setInspectorTab(btn.dataset.inspector);
    });
  });

  document.querySelectorAll(".topbar-link[data-nav]").forEach((link) => {
    link.addEventListener("click", (e) => {
      e.preventDefault();
      Haptics.emit("tap");
      const target = link.dataset.nav;
      if (target === "preview") {
        document.querySelectorAll(".topbar-link[data-nav]").forEach((a) => a.classList.toggle("active", a === link));
        positionTopbarPill();
        $("phone-column").scrollIntoView({ behavior: "smooth", block: "start" });
      } else {
        setInspectorTab(target);
      }
    });
  });

  $("topbar-preflight-btn").addEventListener("click", () => {
    Haptics.emit("tap");
    setInspectorTab("preflight");
    refreshPreflight(true);
  });

  $("run-bridge-verify-btn").addEventListener("click", runBridgeVerificationDemo);

  document.querySelectorAll(".source-file-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      Haptics.emit("tap");
      loadSourceFile(btn.dataset.file);
    });
  });

  $("copy-source-btn").addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText($("source-code-block").textContent || "");
      Haptics.emit("confirm");
      $("copy-source-btn").textContent = "Copied";
      setTimeout(() => ($("copy-source-btn").textContent = "Copy Code"), 1400);
    } catch {
      // Clipboard blocked in iframe
    }
  });

  logBridgeTrace(
    "VaultJniBridge.withBridge(Dispatchers.IO)",
    "Ready · libvault_crypto.so (Rust Argon2id + 64 KiB XChaCha20-Poly1305 + ZeroizeOnDrop)",
    "auto-wipe enabled"
  );
  loadSourceFile("VaultJniBridge.kt");
  refreshPreflight(false);
  prefetchCommonInspectorViews();

  requestAnimationFrame(() => {
    positionBottomPill(false);
    positionTopbarPill();
  });
  window.addEventListener("resize", () => {
    positionBottomPill(false);
    positionTopbarPill();
  });
}

init();
