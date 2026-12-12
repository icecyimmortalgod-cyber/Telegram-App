const REAL_COMBO = [4, 8, 2, 6];
const DECOY_COMBO = [1, 3, 7, 9];
const MASTER_PASSPHRASE_KEY = "aurora-vault-9921";

const state = {
  activeTab: "home",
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
  files: [
    { id: "f1", name: "Kyoto_Sunset_RAW.jpg", category: "IMAGES", sizeMb: 14.2, date: "Today", route: "InputMessagePhoto" },
    { id: "f2", name: "Architecture_Walkthrough.mp4", category: "VIDEOS", sizeMb: 186.4, date: "Yesterday", route: "InputMessageDocument" },
    { id: "f3", name: "Q4_Hardware_Specs.pdf", category: "PDFS", sizeMb: 8.6, date: "Nov 26", route: "InputMessageDocument" },
    { id: "f4", name: "Release_Checklist.docx", category: "DOCUMENTS", sizeMb: 1.9, date: "Nov 24", route: "InputMessageDocument" },
    { id: "f5", name: "Studio_Portrait_04.png", category: "IMAGES", sizeMb: 9.8, date: "Nov 21", route: "InputMessagePhoto" },
    { id: "f6", name: "Field_Recording_Mix.zip", category: "OTHER", sizeMb: 64.5, date: "Nov 18", route: "InputMessageDocument" },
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
  { id: "ALL", label: "All Files", color: "#3898ec" },
  { id: "IMAGES", label: "Images", color: "#3898ec" },
  { id: "VIDEOS", label: "Videos", color: "#6366f1" },
  { id: "PDFS", label: "PDFs", color: "#f59e0b" },
  { id: "DOCUMENTS", label: "Documents", color: "#14b8a6" },
  { id: "OTHER", label: "Other", color: "#94a3b8" },
];

let audioCtx = null;
let dwellInterval = null;
let comboCountdownInterval = null;
let autoLockInterval = null;
let toastTimer = null;

function $(id) {
  return document.getElementById(id);
}

function playTick(freq = 640, duration = 0.018) {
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
    gain.gain.setValueAtTime(0.06, audioCtx.currentTime);
    gain.gain.exponentialRampToValueAtTime(0.0001, audioCtx.currentTime + duration);
    osc.connect(gain);
    gain.connect(audioCtx.destination);
    osc.start();
    osc.stop(audioCtx.currentTime + duration);
  } catch {
    // Ignore audio context blocks
  }
}

function showToast(msg) {
  const el = $("phone-toast");
  if (!el) return;
  el.textContent = msg;
  el.classList.add("visible");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove("visible"), 2600);
}

function randomUuid() {
  if (crypto?.randomUUID) return crypto.randomUUID();
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    const v = c === "x" ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

function logBridgeTrace(fn, detail, wipedBuffers, dispatcher = "Dispatchers.IO") {
  const now = new Date();
  const ts = now.toTimeString().slice(0, 8);
  state.traces.unshift({
    ts,
    fn,
    detail,
    wipedBuffers,
    dispatcher,
  });
  if (state.traces.length > 30) state.traces.pop();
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

function escapeHtml(str) {
  return String(str)
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

// ---- Phone Tab Navigation ----
function setActiveTab(tab) {
  if (tab === "vault" && state.vaultHidden) return;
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
    vault: ["Private Vault", state.vaultMode === "real" ? "Unlocked · AES-256 / XChaCha20" : state.vaultMode === "decoy" ? "Unlocked · Standard" : "Locked · Rust Crypto Core"],
    settings: ["Settings", "Security & Vault"],
  };
  $("app-bar-title").textContent = titles[tab][0];
  $("app-bar-meta").textContent = titles[tab][1];

  const secureFlag = $("flag-secure-indicator");
  secureFlag.classList.toggle("visible", tab === "vault" || tab === "settings");

  const fab = $("fab-btn");
  fab.style.display = tab === "home" ? "flex" : "none";

  if (tab === "storage") renderStorageTab();
  if (tab === "vault") renderVaultTab();
}

// ---- Home Tab Rendering ----
function renderHomeTab() {
  const query = state.searchQuery.trim().toLowerCase();
  if (query === "vault" && state.vaultHidden) {
    state.vaultHidden = false;
    syncVaultVisibility();
    showToast("Private Vault tab revealed");
  }

  const totalFiles = state.files.length;
  const totalMb = state.files.reduce((s, f) => s + f.sizeMb, 0);
  $("buddy-file-count").textContent = String(totalFiles);
  $("buddy-size-total").textContent = `${totalMb.toFixed(1)} MB`;
  $("buddy-vault-count").textContent = String(state.vaultFiles.length);

  const catGrid = $("cat-grid");
  catGrid.innerHTML = CATEGORIES.map((c) => {
    const count = c.id === "ALL" ? state.files.length : state.files.filter((f) => f.category === c.id).length;
    return `
      <button class="cat-tile ${state.selectedCategory === c.id ? "active" : ""}" data-cat="${c.id}">
        <span class="cat-name">${c.label}</span>
        <span class="cat-count tabular">${count} ${count === 1 ? "item" : "items"}</span>
      </button>`;
  }).join("");

  catGrid.querySelectorAll(".cat-tile").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.selectedCategory = btn.dataset.cat;
      renderHomeTab();
    });
  });

  const filtered = state.files.filter((f) => {
    const matchCat = state.selectedCategory === "ALL" || f.category === state.selectedCategory;
    const matchQ = !query || f.name.toLowerCase().includes(query) || f.category.toLowerCase().includes(query);
    return matchCat && matchQ;
  });

  const list = $("home-file-list");
  if (filtered.length === 0) {
    list.innerHTML = `<div style="padding:20px 4px;color:var(--text-muted);font-size:0.82rem">No files match this filter.</div>`;
    return;
  }

  list.innerHTML = filtered
    .map(
      (f) => `
      <button class="file-row" data-file-id="${f.id}">
        <div class="file-icon">
          ${iconForCategory(f.category)}
        </div>
        <div class="file-main">
          <div class="file-name">${escapeHtml(f.name)}</div>
          <div class="file-meta">${escapeHtml(f.category)} · ${escapeHtml(f.date)} · ${escapeHtml(f.route)}</div>
        </div>
        <div class="file-size tabular">${f.sizeMb.toFixed(1)} MB</div>
      </button>`
    )
    .join("");

  list.querySelectorAll(".file-row").forEach((row) => {
    row.addEventListener("click", () => {
      const f = state.files.find((x) => x.id === row.dataset.fileId);
      if (f) showToast(`${f.name} · Uploaded via TDLib ${f.route}`);
    });
  });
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

// ---- Long-Press + Thumb-Drag Radial Upload Menu ----
function setupRadialUploadFab() {
  const fab = $("fab-btn");
  const scrim = $("fab-scrim");
  const hint = $("radial-hint");
  const screen = $("phone-screen");
  const nodes = Array.from(document.querySelectorAll(".radial-node"));

  const offsets = [
    { dx: -130, dy: -22 },  // Photo
    { dx: -102, dy: -98 },  // Video
    { dx: -32, dy: -136 },  // Doc
    { dx: -154, dy: -108 }, // Private Vault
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
      playTick(820, 0.015);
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
    nodes.forEach((n) => n.classList.add("open"));
    positionNodes(px, py);
    playTick(540, 0.02);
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
      n.classList.remove("open", "hovered");
      n.style.transform = "translate(-50%, -50%) scale(0.4)";
    });
  }

  function triggerUpload(type) {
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
    state.files.unshift({ id: `f_${Date.now()}`, ...item, date: "Just now" });
    renderHomeTab();
    showToast(`Uploaded ${item.name} via TDLib ${item.route}`);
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
    }, 180);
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
      // Quick tap toggles radial menu open so desktop click users can pick too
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
    `Wiped staged upload temp file and closed AutoCloseable bridge`,
    "trackedBuffers[fill(0)]"
  );

  renderHomeTab();
  if (state.activeTab === "vault") renderVaultTab();
  showToast(`Encrypted & routed ${pick.name} as ${remoteName.slice(0, 8)}….enc`);
}

// ---- Storage Tab & Detailed Storage Analysis Modal ----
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
    .map((r) => `<div style="width:${((r.mb / totalMb) * 100).toFixed(2)}%;background:${r.color}"></div>`)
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
  const modal = $("storage-modal");
  modal.classList.add("open");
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
      state.selectedPieIndex = Number(btn.dataset.pieIdx);
      renderDetailedStorageCharts();
    });
  });

  // Timeline SVG chart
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
      state.selectedMonthIndex = Number(c.dataset.mIdx);
      renderDetailedStorageCharts();
    });
  });
}

// ---- Private Vault: 2D Square Safe Dial, Auto-Lock Dwell, Passphrase Timer & Decoy ----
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
  el.textContent = state.comboTimerActive ? `Timer ${state.comboTimerSec}s` : "Timer 20s";
  el.classList.toggle("timer-urgent", state.comboTimerActive && state.comboTimerSec <= 7);
}

function rotateDialToDigit(digit, autoCommit = false) {
  startComboCountdownIfNeeded();
  if (digit !== state.dialDigit) {
    playTick(580 + digit * 24, 0.016);
  }
  state.dialDigit = digit;
  state.dialAngle = digit * 36;
  $("safe-handle-rotor").style.transform = `rotate(${state.dialAngle}deg)`;
  $("safe-center-digit").textContent = String(digit);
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
  playTick(920, 0.032);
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
      logBridgeTrace(
        "VaultJniBridge.deriveKeyArgon2id()",
        "Duress/Decoy combination detected — real vault key kept unloaded",
        "pinBytes[fill(0)], salt[fill(0)]"
      );
      showToast("Vault opened");
      renderVaultTab();
    } else {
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
  el.textContent = `Auto-lock ${mins}:${String(secs).padStart(2, "0")}`;
}

function lockVault(panic = false) {
  clearInterval(autoLockInterval);
  clearInterval(comboCountdownInterval);
  clearInterval(dwellInterval);
  state.vaultMode = "locked";
  state.enteredCombo = [];
  state.comboTimerActive = false;
  state.comboTimerSec = 20;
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
    state.vaultMode === "real"
      ? "Unlocked · FLAG_SECURE"
      : state.vaultMode === "decoy"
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
        <button class="file-row" data-vault-id="${v.id}">
          <div class="file-icon vault">
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>
          </div>
          <div class="file-main">
            <div class="file-name">${escapeHtml(v.name)}</div>
            <div class="file-meta mono">${escapeHtml(v.remoteName.slice(0, 22))}…</div>
          </div>
          <div class="file-size tabular">${v.sizeMb.toFixed(1)} MB</div>
        </button>`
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
  logBridgeTrace(
    "VaultJniBridge.decryptFile()",
    `Stream-decrypted ${entry.remoteName.slice(0, 12)}….enc -> cacheDir/vault_temp/ (64 KiB chunks)`,
    "fileKey[fill(0)], aad[fill(0)]"
  );
  $("viewer-title").textContent = entry.name;
  $("viewer-remote").textContent = entry.remoteName;
  $("viewer-summary").textContent = entry.summary;
  $("viewer-modal").classList.add("open");
}

function closeDecryptedVaultViewer() {
  $("viewer-modal").classList.remove("open");
  logBridgeTrace(
    "VaultJniBridge.secureWipeFile() + close()",
    "Overwrote decrypted temp file in cacheDir/vault_temp/ with zeros before unlinking",
    "trackedBuffers[fill(0)]"
  );
  showToast("Decrypted temp file securely wiped in Rust");
}

// ---- Settings & Visibility ----
function syncVaultVisibility() {
  const vaultTabBtn = document.querySelector('.tab-btn[data-tab="vault"]');
  vaultTabBtn.classList.toggle("hidden-tab", state.vaultHidden);
  $("toggle-hide-vault").classList.toggle("on", state.vaultHidden);
  if (state.vaultHidden && state.activeTab === "vault") {
    setActiveTab("home");
  }
}

// ---- Inspector Panel (Source, Preflight, Verification) ----
function setInspectorTab(tabId) {
  document.querySelectorAll(".panel-tab-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.inspector === tabId);
  });
  document.querySelectorAll(".inspector-view").forEach((v) => {
    v.classList.toggle("active", v.dataset.inspector === tabId);
  });
  document.querySelectorAll(".topbar-link").forEach((a) => {
    a.classList.toggle("active", a.dataset.nav === tabId);
  });
}

async function loadSourceFile(filename) {
  state.loadedSourceFile = filename;
  document.querySelectorAll(".source-file-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.file === filename);
  });
  const codeEl = $("source-code-block");
  codeEl.textContent = "Loading source file…";
  try {
    const res = await fetch(`/api/source/${encodeURIComponent(filename)}`);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const data = await res.json();
    codeEl.textContent = data.content;
    $("source-path-label").textContent = data.path;
  } catch (err) {
    codeEl.textContent = `Unable to load ${filename}: ${err.message}`;
  }
}

async function refreshPreflight() {
  const tbody = $("preflight-tbody");
  const summary = $("preflight-summary");
  summary.textContent = "Running security-preflight.py…";
  try {
    const res = await fetch("/api/preflight");
    const data = await res.json();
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
  } catch (err) {
    summary.textContent = `Preflight failed: ${err.message}`;
  }
}

function runBridgeVerificationDemo() {
  const uuid = randomUuid();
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
}

// ---- Boot ----
function init() {
  buildSafeDialTicks();
  setupSafeDialDrag();
  setupRadialUploadFab();
  renderHomeTab();
  renderStorageTab();
  renderVaultTab();

  // Bottom phone tabs
  document.querySelectorAll(".tab-btn").forEach((btn) => {
    btn.addEventListener("click", () => setActiveTab(btn.dataset.tab));
  });

  // Search box
  $("home-search-input").addEventListener("input", (e) => {
    state.searchQuery = e.target.value;
    renderHomeTab();
  });

  // Storage controls
  $("open-storage-analysis-btn").addEventListener("click", openDetailedStorageModal);
  $("close-storage-modal").addEventListener("click", () => $("storage-modal").classList.remove("open"));
  $("clear-cache-btn").addEventListener("click", () => {
    state.cacheMb = 0;
    renderStorageTab();
    showToast("TDLib preview cache cleared");
  });

  // Vault controls
  $("vault-reset-dial-btn").addEventListener("click", () => {
    clearInterval(dwellInterval);
    state.enteredCombo = [];
    renderComboSlots();
    $("vault-status-msg").textContent = "Dial cleared";
  });

  $("vault-passphrase-submit").addEventListener("click", () => {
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
      renderVaultTab();
      showToast("Vault unlocked with master passphrase");
    } else {
      $("vault-passphrase-error").textContent = "Passphrase must be at least 10 characters";
    }
  });

  $("vault-add-private-btn").addEventListener("click", () => addPrivateVaultFile());
  $("vault-lock-btn").addEventListener("click", () => lockVault(false));
  $("vault-panic-btn").addEventListener("click", () => {
    lockVault(true);
    showToast("Panic lock complete · Temp files zeroed");
  });
  $("close-viewer-modal").addEventListener("click", closeDecryptedVaultViewer);

  // Settings controls
  $("toggle-sound-ticks").addEventListener("click", (e) => {
    state.soundTicks = !state.soundTicks;
    e.currentTarget.classList.toggle("on", state.soundTicks);
    if (state.soundTicks) playTick(740, 0.02);
  });

  $("toggle-hide-vault").addEventListener("click", () => {
    state.vaultHidden = !state.vaultHidden;
    syncVaultVisibility();
    showToast(state.vaultHidden ? "Vault hidden · Type 'vault' in search to reveal" : "Vault tab visible");
  });

  document.querySelectorAll(".autolock-seg-btn").forEach((btn) => {
    btn.addEventListener("click", () => {
      state.autoLockSec = Number(btn.dataset.sec);
      document.querySelectorAll(".autolock-seg-btn").forEach((b) => b.classList.toggle("active", b === btn));
      if (state.vaultMode === "real" || state.vaultMode === "decoy") startAutoLockTimer();
    });
  });

  // Inspector & Top Bar navigation
  document.querySelectorAll(".panel-tab-btn").forEach((btn) => {
    btn.addEventListener("click", () => setInspectorTab(btn.dataset.inspector));
  });

  document.querySelectorAll(".topbar-link").forEach((link) => {
    link.addEventListener("click", (e) => {
      e.preventDefault();
      const target = link.dataset.nav;
      if (target === "preview") {
        $("phone-column").scrollIntoView({ behavior: "smooth", block: "start" });
      } else {
        setInspectorTab(target);
      }
    });
  });

  $("topbar-preflight-btn").addEventListener("click", () => {
    setInspectorTab("preflight");
    refreshPreflight();
  });

  $("run-bridge-verify-btn").addEventListener("click", runBridgeVerificationDemo);

  document.querySelectorAll(".source-file-btn").forEach((btn) => {
    btn.addEventListener("click", () => loadSourceFile(btn.dataset.file));
  });

  $("copy-source-btn").addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText($("source-code-block").textContent || "");
      $("copy-source-btn").textContent = "Copied";
      setTimeout(() => ($("copy-source-btn").textContent = "Copy Code"), 1400);
    } catch {
      // Clipboard blocked in iframe
    }
  });

  // Initial trace & live backend fetches
  logBridgeTrace(
    "VaultJniBridge.withBridge(Dispatchers.IO)",
    "Ready · libvault_crypto.so (Rust Argon2id + 64 KiB XChaCha20-Poly1305 + ZeroizeOnDrop)",
    "auto-wipe enabled"
  );
  loadSourceFile("VaultJniBridge.kt");
  refreshPreflight();
}

init();
