// ===== Leaf Notepad - Step 1 =====
// Password is NOT stored here; only its SHA-256 hash.
const PW_HASH = "a63d87bb5883d8c27708427eb2eb40c0b473cefefd23cfe068d6efa67201a448";

const $ = (id) => document.getElementById(id);
let notes = [];
let currentId = null;

// ---------- storage ----------
function load() {
  try { notes = JSON.parse(localStorage.getItem("leaf_notes") || "[]"); }
  catch (e) { notes = []; }
}
function save() {
  try { localStorage.setItem("leaf_notes", JSON.stringify(notes)); } catch (e) {}
}

// ---------- screens ----------
function show(id) {
  document.querySelectorAll(".screen").forEach((s) => s.classList.remove("active"));
  $(id).classList.add("active");
  $("menu").classList.add("hidden");
}

// ---------- notes list ----------
function renderList() {
  const list = $("noteList");
  list.innerHTML = "";
  if (!notes.length) {
    list.innerHTML = '<p class="empty">No notes yet.<br>Tap + to write one.</p>';
    return;
  }
  notes.slice().sort((a, b) => b.time - a.time).forEach((n) => {
    const d = document.createElement("div");
    d.className = "note";
    const t = document.createElement("b");
    t.textContent = n.title || "Untitled";
    const s = document.createElement("span");
    s.textContent = n.body || "No text";
    d.append(t, s);
    d.onclick = () => openEditor(n.id);
    list.appendChild(d);
  });
}

// ---------- editor ----------
function openEditor(id) {
  currentId = id;
  const n = notes.find((x) => x.id === id);
  $("noteTitle").value = n ? n.title : "";
  $("noteBody").value = n ? n.body : "";
  show("editor");
}
function saveCurrent() {
  const title = $("noteTitle").value.trim();
  const body = $("noteBody").value;
  if (!title && !body.trim()) {
    notes = notes.filter((x) => x.id !== currentId); // empty note: discard
  } else {
    const n = notes.find((x) => x.id === currentId);
    if (n) { n.title = title; n.body = body; n.time = Date.now(); }
  }
  save();
}
$("addNote").onclick = () => {
  const id = "n" + Date.now();
  notes.push({ id, title: "", body: "", time: Date.now() });
  openEditor(id);
};
$("editorBack").onclick = () => { saveCurrent(); renderList(); show("notes"); };
$("deleteNote").onclick = () => {
  if (confirm("Delete this note?")) {
    notes = notes.filter((x) => x.id !== currentId);
    save(); renderList(); show("notes");
  }
};

// ---------- menu / settings ----------
$("menuBtn").onclick = (e) => { e.stopPropagation(); $("menu").classList.toggle("hidden"); };
document.addEventListener("click", () => $("menu").classList.add("hidden"));
$("openSettings").onclick = () => show("settings");
$("settingsBack").onclick = () => show("notes");

// ---------- password ----------
async function sha256(text) {
  const buf = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(buf)).map((b) => b.toString(16).padStart(2, "0")).join("");
}
$("chamberBtn").onclick = () => { $("pw").value = ""; $("pwErr").textContent = ""; show("lock"); };
$("lockBack").onclick = () => show("settings");
async function tryOpen() {
  const h = await sha256($("pw").value);
  if (h === PW_HASH) { $("pw").value = ""; show("vault"); loadGrid(); }
  else { $("pwErr").textContent = "Wrong password. Try again."; $("pw").value = ""; }
}
$("pwOk").onclick = tryOpen;
$("pw").addEventListener("keydown", (e) => { if (e.key === "Enter") tryOpen(); });



// ---------- vault ----------
const Vault = window.Capacitor && Capacitor.Plugins ? Capacitor.Plugins.Vault : null;
let openId = null;

async function loadGrid() {
  const g = $("grid"); g.innerHTML = "";
  if (!Vault) {
    $("vEmpty").innerHTML = "Vault works only inside the installed app.";
    $("vEmpty").classList.remove("hidden"); return;
  }
  let ids = [];
  try { ids = (await Vault.list()).ids; } catch (e) {}
  $("vEmpty").innerHTML = "No images yet.<br>Tap Import.";
  $("vEmpty").classList.toggle("hidden", ids.length > 0);
  ids.forEach((id) => {
    const im = document.createElement("img");
    im.className = "thumb";
    im.onclick = () => openImage(id);
    g.appendChild(im);
    Vault.thumb({ id }).then((r) => { im.src = "data:image/jpeg;base64," + r.data; }).catch(() => {});
  });
}
async function openImage(id) {
  openId = id;
  $("vImg").removeAttribute("src");
  $("viewer").classList.remove("hidden");
  try { const r = await Vault.full({ id }); $("vImg").src = "data:image/jpeg;base64," + r.data; }
  catch (e) { alert("Could not open image."); closeViewer(); }
}
function closeViewer() {
  $("viewer").classList.add("hidden");
  $("vImg").removeAttribute("src");
  openId = null;
}
$("vClose").onclick = closeViewer;
$("vDel").onclick = async () => {
  if (openId && confirm("Delete this image from the Vault?")) {
    await Vault.remove({ id: openId });
    closeViewer(); loadGrid();
  }
};
$("importBtn").onclick = async () => {
  if (!Vault) return;
  $("busy").classList.remove("hidden");
  try {
    const r = await Vault.pickImages();
    if (r.imported && !r.originalsDeleted)
      alert("Copied to the Vault, but the originals are still in Gallery. Delete them manually.");
  } catch (e) { alert("Import failed."); }
  $("busy").classList.add("hidden");
  loadGrid();
};
$("vaultBack").onclick = () => { closeViewer(); $("grid").innerHTML = ""; show("notes"); };

// ---------- start ----------
load();
renderList();
