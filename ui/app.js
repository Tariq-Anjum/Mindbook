"use strict";
// Mindbook page. Talks only to its own server; the key comes from the launcher link (#t=...) and stays in this browser.
const $ = s => document.querySelector(s);
const el = (tag, props = {}, ...kids) => { const n = Object.assign(document.createElement(tag), props); n.append(...kids); return n; };

const hash = new URLSearchParams(location.hash.slice(1));
if (hash.get("t")) { localStorage.setItem("mb-token", hash.get("t")); history.replaceState(null, "", location.pathname); }
const token = localStorage.getItem("mb-token") || "";

async function api(path, opts = {}) {
  const r = await fetch("/api/" + path, { ...opts, headers: { Authorization: "Bearer " + token, ...(opts.headers || {}) } });
  const type = r.headers.get("content-type") || "";
  const body = type.includes("json") ? await r.json() : await r.text();
  if (!r.ok) throw Object.assign(new Error(body.error || r.statusText), { status: r.status });
  return body;
}
const enc = encodeURIComponent;

let toastTimer;
function toast(msg) {
  const t = $("#toast"); t.textContent = msg; t.hidden = false;
  clearTimeout(toastTimer); toastTimer = setTimeout(() => (t.hidden = true), 3500);
}

// ---------- looks ----------
const looks = ["dark", "light", "oled"];
function setLook(l) { document.documentElement.dataset.theme = l; localStorage.setItem("mb-look", l); }
setLook(localStorage.getItem("mb-look") || "dark");
$("#theme").onclick = () => setLook(looks[(looks.indexOf(document.documentElement.dataset.theme) + 1) % looks.length]);

// ---------- views ----------
let view = "home";
function show(v) {
  if (v === "files") { document.body.classList.toggle("files"); return; }
  document.body.classList.remove("files");
  view = v;
  for (const s of document.querySelectorAll(".view")) s.hidden = s.id !== v;
  for (const b of document.querySelectorAll("#dock [data-view]")) b.setAttribute("aria-current", String(b.dataset.view === v));
  $("#composer").hidden = v !== "agents" || !agent;
  if (v === "agents") loadAgents();
  if (v === "inbox") loadInbox();
  if (v === "home") loadHome();
}
for (const b of document.querySelectorAll("#dock [data-view]")) b.onclick = () => show(b.dataset.view);

// ---------- notes ----------
let files = [];
const open = new Map(); // path -> {sha, text, dirty}
let current = null;

const named = p => (files.find(f => f.path === p) || {}).title;
const title = p => (named(p) || p.split("/").pop().replace(/\.(md|txt)$/, "").replace(/^\d{8}-\d{6}-/, "").replace(/-/g, " ")) + (p.includes(".conflict-") ? " (other version)" : "");

async function loadFiles() {
  files = await api("files");
  const root = {};
  for (const f of files) {
    let node = root;
    const parts = f.path.split("/");
    for (const d of parts.slice(0, -1)) node = node[d + "/"] ||= {};
    node[parts.at(-1)] = f;
  }
  const build = (node, depth) => {
    const out = [];
    for (const [k, v] of Object.entries(node).sort(([a], [b]) => (b.endsWith("/") - a.endsWith("/")) || a.localeCompare(b))) {
      if (k.endsWith("/")) {
        const d = el("details", { open: depth < 1 }, el("summary", {}, k.slice(0, -1)));
        d.append(...build(v, depth + 1));
        out.push(d);
      } else {
        out.push(el("button", { textContent: title(k), title: v.path, onclick: () => openNote(v.path), ariaCurrent: String(v.path === current) }));
      }
    }
    return out;
  };
  $("#tree").replaceChildren(...build(root, 0));
  if (!files.length) $("#tree").append(el("p", { className: "vr-muted", textContent: "No notes yet. Make the first one." }));
}

async function openNote(path) {
  if (!open.has(path)) {
    const text = await api("file?path=" + enc(path));
    open.set(path, { sha: (files.find(f => f.path === path) || {}).sha || "", text, dirty: false });
  }
  current = path;
  show("note");
  renderNote();
  loadFiles();
}

function renderNote() {
  const n = open.get(current);
  $("#editor").value = n.text;
  $("#where").textContent = current;
  $("#saved").textContent = n.dirty ? "Not saved" : "Saved";
  const tabs = [...open.keys()].map(p => el("button", { textContent: title(p), ariaCurrent: p === current ? "page" : "false", onclick: () => { current = p; renderNote(); } }));
  document.querySelector(".tabs .vr-tabs").replaceChildren(...tabs);
  setPreview($("#preview").getAttribute("aria-pressed") === "true");
}

let saveTimer;
$("#editor").oninput = () => {
  const n = open.get(current); n.text = $("#editor").value; n.dirty = true;
  $("#saved").textContent = "Not saved";
  clearTimeout(saveTimer); saveTimer = setTimeout(save, 800);
};
async function save() {
  const path = current, n = open.get(path);
  if (!n || !n.dirty) return;
  const sent = n.text;
  try {
    const r = await api("file?path=" + enc(path) + "&base=" + enc(n.sha), { method: "PUT", body: sent });
    if (r.conflict) { toast("Changed elsewhere. Your text was kept as " + r.conflict); open.delete(path); await openNote(r.conflict); return; }
    n.sha = r.sha; n.dirty = n.text !== sent;
    if (path === current) $("#saved").textContent = n.dirty ? "Not saved" : "Saved";
  } catch (e) { toast("Not saved: " + e.message); }
}
window.addEventListener("beforeunload", e => { if ([...open.values()].some(n => n.dirty)) e.preventDefault(); });
$("#close").onclick = async () => { await save(); open.delete(current); current = [...open.keys()].pop() || null; current ? renderNote() : show("home"); };

$("#new").onclick = async () => {
  const t = prompt("Title of the new note");
  if (!t) return;
  const r = await api("add", { method: "POST", body: JSON.stringify({ title: t, text: "" }) });
  await loadFiles(); openNote(r.path);
};

// Small safe Markdown: escape first, then a few line rules. No raw HTML, links only http(s).
const esc = s => s.replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
const inline = s => esc(s).replace(/`([^`]+)`/g, "<code>$1</code>").replace(/\*\*([^*]+)\*\*/g, "<b>$1</b>")
  .replace(/\[([^\]]+)\]\((https?:[^)\s]+)\)/g, '<a href="$2" rel="noreferrer noopener" target="_blank">$1</a>');
function markdown(src) {
  let out = "", code = null, list = null;
  const close = () => { if (list) { out += "</" + list + ">"; list = null; } };
  for (const line of src.split("\n")) {
    if (line.startsWith("```")) { if (code === null) { close(); code = ""; } else { out += "<pre>" + esc(code) + "</pre>"; code = null; } continue; }
    if (code !== null) { code += line + "\n"; continue; }
    let m;
    if ((m = line.match(/^(#{1,3})\s+(.*)/))) { close(); out += "<h" + (m[1].length + 1) + ">" + inline(m[2]) + "</h" + (m[1].length + 1) + ">"; }
    else if ((m = line.match(/^\s*([-*]|\d+\.)\s+(.*)/))) { const t = /\d/.test(m[1]) ? "ol" : "ul"; if (list !== t) { close(); out += "<" + t + ">"; list = t; } out += "<li>" + inline(m[2]) + "</li>"; }
    else if (line.trim()) { close(); out += "<p>" + inline(line) + "</p>"; }
    else close();
  }
  close();
  return code === null ? out : out + "<pre>" + esc(code) + "</pre>";
}
function setPreview(on) {
  $("#preview").setAttribute("aria-pressed", String(on));
  $("#editor").hidden = on; $("#rendered").hidden = !on;
  if (on) $("#rendered").innerHTML = markdown($("#editor").value);
}
$("#preview").onclick = () => setPreview($("#preview").getAttribute("aria-pressed") !== "true");

// ---------- home ----------
function tick() {
  const d = new Date();
  $("#clock").textContent = d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" }).replace(/\s?[AP]M$/i, "");
  $("#date").textContent = d.toLocaleDateString([], { weekday: "long", day: "numeric", month: "long" });
}
tick(); setInterval(tick, 15000); // a minute clock does not need more; nothing else moves while idle
async function loadHome() {
  const recent = [...files].filter(f => !f.path.startsWith("Inbox/")).sort((a, b) => b.mtime - a.mtime).slice(0, 6);
  $("#recent").replaceChildren(...recent.map(f => el("button", { onclick: () => openNote(f.path) },
    el("b", { textContent: title(f.path) }), el("small", { textContent: f.path.includes("/") ? f.path.split("/")[0] : "Notes" }))));
  $("#recent").hidden = $("#home .label").hidden = !recent.length;
  const unread = inbox().length;
  $("#status").textContent = unread ? unread + (unread === 1 ? " message" : " messages") + " from your agents" : "All quiet";
}

// ---------- inbox ----------
const inbox = () => files.filter(f => f.path.startsWith("Inbox/")).sort((a, b) => b.mtime - a.mtime);
function loadInbox() {
  const rows = inbox().map(f => el("li", {}, el("button", { className: "vr-row", onclick: () => openNote(f.path) },
    el("span", { className: "vr-row__main" }, el("span", { className: "vr-row__title", textContent: title(f.path) }),
      el("small", { textContent: new Date(f.mtime * 1000).toLocaleString() })))));
  $("#messages").replaceChildren(...rows);
  if (!rows.length) $("#messages").append(el("li", { className: "vr-row", textContent: "No messages." }));
}
function badge() { const n = inbox().length; $("#badge").hidden = !n; $("#badge").textContent = n; }

// ---------- search ----------
let scope = "all";
for (const c of document.querySelectorAll("[data-scope]")) c.onclick = () => {
  scope = c.dataset.scope;
  for (const x of document.querySelectorAll("[data-scope]")) x.setAttribute("aria-pressed", String(x === c));
  runSearch();
};
$("#find").onsubmit = e => { e.preventDefault(); show("search"); runSearch(); };
async function runSearch() {
  const q = $("#q").value.trim();
  if (!q) return;
  $("#hits").replaceChildren(el("li", { className: "vr-row", textContent: "Searching…" }));
  $("#excerpt").hidden = true;
  const hits = await api("search?q=" + enc(q) + "&scope=" + scope);
  $("#hits").replaceChildren(...hits.map(h => el("li", {}, el("button", { className: "vr-row", onclick: () => openHit(h) },
    el("span", { className: "vr-row__main" }, el("span", { className: "vr-row__title", textContent: h.path.split("/").pop() }),
      el("small", { textContent: h.text })), el("span", { className: "vr-badge", textContent: h.root })))));
  if (!hits.length) $("#hits").append(el("li", { className: "vr-row", textContent: "Nothing found." }));
}
async function openHit(h) {
  if (h.root === "notes") return openNote(h.path);
  const x = $("#excerpt");
  x.textContent = await api("excerpt?root=" + enc(h.root) + "&path=" + enc(h.path) + "&line=" + h.line);
  x.hidden = false; x.scrollIntoView({ block: "nearest" });
}

// ---------- agents ----------
let agent = null, screenTimer;
async function loadAgents() {
  try {
    const list = await api("agents");
    $("#agentlist").replaceChildren(...list.map(a => el("li", {}, el("button", { className: "vr-row", ariaCurrent: String(a.pane === agent), onclick: () => pick(a.pane) },
      el("span", { className: "vr-row__main" }, el("span", { className: "vr-row__title", textContent: a.title || a.agent }), el("small", { textContent: a.task || a.pane })),
      el("span", { className: "vr-badge" + ({ working: " vr-badge--warning", idle: " vr-badge--success", done: " vr-badge--success", blocked: " vr-badge--danger" }[a.status] || ""), textContent: a.status })))));
  } catch (e) { $("#agentlist").replaceChildren(el("li", { className: "vr-row", textContent: "Agents unavailable: " + e.message })); }
}
async function pick(pane) {
  agent = pane; $("#composer").hidden = false; $("#screen").hidden = false;
  await refreshScreen(); loadAgents();
}
async function refreshScreen() {
  clearTimeout(screenTimer);
  if (view !== "agents" || !agent || document.hidden) return;
  const s = $("#screen"), atEnd = s.scrollTop + s.clientHeight >= s.scrollHeight - 30;
  let text;
  try { text = await api("agent?pane=" + enc(agent)); } catch (e) { text = "Your computer said: " + e.message; }
  if (text !== s.textContent) { const top = s.scrollTop; s.textContent = text; s.scrollTop = atEnd ? s.scrollHeight : top; }
  screenTimer = setTimeout(refreshScreen, 4000); // only while this screen is visible
}
document.addEventListener("visibilitychange", refreshScreen);
$("#composer").onsubmit = async e => {
  e.preventDefault();
  const text = $("#ask").value.trim();
  if (!text || !agent) return;
  try { await api("agent", { method: "POST", body: JSON.stringify({ pane: agent, text }) }); $("#ask").value = ""; toast("Sent"); setTimeout(refreshScreen, 1500); }
  catch (err) { toast("Not sent: " + err.message); }
};
$("#ask").onkeydown = e => { if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) $("#composer").requestSubmit(); };

// ---------- live updates: long-poll the server, refresh the list when anything changes ----------
async function follow() {
  let mark = "";
  for (;;) {
    try { mark = (await api("wait?since=" + enc(mark))).mark; await loadFiles(); badge(); if (view === "home") loadHome(); if (view === "inbox") loadInbox(); }
    catch (e) {
      if (e.status === 401) { $("#status").textContent = "Open Mindbook from its launcher to sign in."; return; }
      await new Promise(r => setTimeout(r, 5000));
    }
  }
}

show("home");
follow();

// A newer version on GitHub: say how to get it (the computer never updates itself).
api("info").then(i => { if (i.update) toast("Mindbook " + i.update + " is available. On this computer run: mindbook update"); }).catch(() => {});
