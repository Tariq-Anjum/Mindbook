"use strict";
// Mindbook workbench. Talks only to its own server; the key comes from the launcher link (#t=...) and stays in this browser.
const $ = s => document.querySelector(s);
const el = (tag, props = {}, ...kids) => { const n = Object.assign(document.createElement(tag), props); n.append(...kids.filter(k => k != null)); return n; };
const enc = encodeURIComponent;
// Let every replaceChildren call skip optional parts passed as null.
const rc = Element.prototype.replaceChildren;
Element.prototype.replaceChildren = function (...k) { return rc.apply(this, k.filter(x => x != null)); };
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
const post = (path, data) => api(path, { method: "POST", body: JSON.stringify(data) });
let toastTimer;
function toast(msg) { const t = $("#toast"); t.textContent = msg; t.hidden = false; clearTimeout(toastTimer); toastTimer = setTimeout(() => (t.hidden = true), 4000); }
const fail = e => toast(e.status === 401 ? "Open Mindbook from its launcher (or the link from: mindbook url)" : String(e.message || e));

// ---------- looks ----------
const looks = ["dark", "light", "oled"];
function setLook(l) { document.documentElement.dataset.theme = l; localStorage.setItem("mb-look", l); }
setLook(localStorage.getItem("mb-look") || (matchMedia("(prefers-color-scheme: light)").matches ? "light" : "dark"));
$("#theme").onclick = () => setLook(looks[(looks.indexOf(document.documentElement.dataset.theme) + 1) % looks.length]);

// ---------- state ----------
let term = { spaces: [], tabs: [] }, files = [], tools = { tasks: [], agents: [], home: "" }, seq = 0, firstEvents = true;
const items = [{ kind: "home", id: "home" }];   // open tabs in the main area
let active = "home";
let selPane = null;                            // the pane the composer types into
const STATUS = { working: "working", blocked: "needs you", done: "finished", idle: "ready", unknown: "" };
const agentsOf = () => term.tabs.flatMap(t => t.panes.filter(p => p.agent).map(p => ({ ...p, tabLabel: t.label, space: t.space })));
const tabById = id => term.tabs.find(t => t.id === id);
const cleanLabel = s => String(s || "").replace(/^\[\d+\]\s*/, "");
const dot = s => el("span", { className: "dot " + (s || "") });
const ago = secs => { const d = Date.now() / 1000 - secs; return d < 90 ? "now" : d < 3600 ? Math.round(d / 60) + " min" : d < 86400 ? Math.round(d / 3600) + " h" : Math.round(d / 86400) + " d"; };

// ---------- sidebar ----------
function renderSide() {
  const needs = agentsOf().filter(a => a.status === "blocked");
  $("#needs-box").hidden = !needs.length;
  $("#needs").replaceChildren(...needs.map(a => el("button", { className: "item", onclick: () => openTerm(a.tab, a.id) },
    dot("blocked"), el("span", { className: "t", textContent: a.title || cleanLabel(a.tabLabel) }), el("small", { textContent: a.agent }))));
  $("#spaces").replaceChildren(...term.spaces.map(s => {
    const d = el("details", { className: "space", open: localStorage.getItem("mb-closed-" + s.id) !== "1" },
      el("summary", {}, dot(s.status), el("span", { className: "t", textContent: cleanLabel(s.label) })));
    d.ontoggle = () => localStorage.setItem("mb-closed-" + s.id, d.open ? "0" : "1");
    for (const t of term.tabs.filter(t => t.space === s.id)) {
      const ag = t.panes.find(p => p.agent);
      d.append(el("button", { className: "item", ariaCurrent: String(active === "t:" + t.id), onclick: () => openTerm(t.id) },
        dot(t.status), el("span", { className: "t", textContent: cleanLabel(t.label) }), el("small", { textContent: ag ? ag.agent : "" })));
    }
    return d;
  }));
  if (!term.spaces.length) $("#spaces").append(el("p", { className: "muted", textContent: term.error ? "Herdr is not running here. Start it with: herdr" : "No spaces yet." }));
}

const named = p => (files.find(f => f.path === p) || {}).title;
const noteTitle = p => (named(p) || p.split("/").pop().replace(/\.(md|txt)$/, "").replace(/^\d{8}-\d{6}-/, "").replace(/-/g, " ")) + (p.includes(".conflict-") ? " (other version)" : "");
async function loadFiles() {
  files = await api("files");
  const root = {};
  for (const f of files) {
    if (f.path.startsWith(".trash/")) continue;
    let node = root; const parts = f.path.split("/");
    for (const d of parts.slice(0, -1)) node = node[d + "/"] ||= {};
    node[parts.at(-1)] = f;
  }
  const build = (node, depth) => Object.entries(node).sort(([a], [b]) => (b.endsWith("/") - a.endsWith("/")) || a.localeCompare(b)).map(([k, v]) => {
    if (!k.endsWith("/")) return el("button", { className: "item", title: v.path, ariaCurrent: String(active === "n:" + v.path), onclick: () => openNote(v.path) }, el("span", { className: "t", textContent: noteTitle(v.path) }));
    const d = el("details", { open: localStorage.getItem("mb-open-" + k) === "1" }, el("summary", {}, k.slice(0, -1)));
    d.ontoggle = () => localStorage.setItem("mb-open-" + k, d.open ? "1" : "0");
    d.append(...build(v, depth + 1)); return d;
  });
  $("#tree").replaceChildren(...build(root, 0));
  const inbox = files.filter(f => f.path.startsWith("Inbox/")).length;
  $("#inbox-n").textContent = inbox || "";
}
async function loadRoots() {
  const info = await api("info");
  $("#ver").textContent = "v" + info.version;
  if (info.update) toast("Mindbook " + info.update + " is available. On this computer run: mindbook update");
  $("#roots").replaceChildren(...info.roots.map(r => el("button", { className: "item", onclick: () => openRoot(r, "") }, el("span", { className: "t", textContent: r }))));
}

// ---------- main tabs ----------
function itemTitle(it) {
  if (it.kind === "home") return "Overview";
  if (it.kind === "term") { const t = tabById(it.tab); return t ? cleanLabel(t.label) : "closed"; }
  if (it.kind === "note") return noteTitle(it.path);
  return it.title;
}
function renderTabs() {
  $("#tabs").replaceChildren(...items.map(it => {
    const t = it.kind === "term" && tabById(it.tab);
    const b = el("button", { role: "tab", ariaSelected: String(active === it.id), onclick: () => activate(it.id) },
      t ? dot(t.status) : null, el("span", { className: "t", textContent: itemTitle(it) }));
    if (it.id !== "home") b.append(el("span", { className: "x", textContent: "×", title: "Close this view", onclick: e => { e.stopPropagation(); closeItem(it.id); } }));
    return b;
  }));
}
function addItem(it) { const i = items.findIndex(x => x.id === it.id); if (i < 0) items.push(it); else items[i] = it; activate(it.id); }
function closeItem(id) { const i = items.findIndex(x => x.id === id); if (i > 0) items.splice(i, 1); if (active === id) activate(items[Math.max(0, i - 1)].id); else renderTabs(); }
function activate(id) {
  active = id;
  const it = items.find(i => i.id === id) || items[0];
  for (const v of document.querySelectorAll(".view")) v.hidden = true;
  if (it.kind === "home") { $("#v-home").hidden = false; renderHome(); }
  else if (it.kind === "term") { $("#v-term").hidden = false; renderPanes(true); }
  else if (it.kind === "note") { $("#v-note").hidden = false; renderNote(it.path); }
  else { $("#v-list").hidden = false; it.render($("#v-list")); }
  renderTabs(); renderSide(); loadFiles().catch(() => {});
  document.body.classList.remove("menu");
}

// ---------- overview ----------
function renderHome() {
  const h = $("#v-home");
  const ags = agentsOf();
  const order = { blocked: 0, working: 1, done: 2, idle: 3, unknown: 4 };
  ags.sort((a, b) => (order[a.status] ?? 5) - (order[b.status] ?? 5));
  const counts = s => ags.filter(a => a.status === s).length;
  const board = el("table", { className: "board" }, ...ags.map(a => el("tr", { onclick: () => openTerm(a.tab, a.id) },
    el("td", {}, dot(a.status)), el("td", {}, el("b", { textContent: a.agent })),
    el("td", { className: "title", textContent: a.title || cleanLabel(a.tabLabel) }),
    el("td", {}, el("span", { className: "pill", textContent: STATUS[a.status] ?? a.status })),
    el("td", { className: "muted", textContent: [a.context, a.limit].filter(Boolean).join(" · ") }))));
  const task = taskForm();
  const recent = files.filter(f => !f.path.startsWith(".trash/") && !f.path.startsWith("Inbox/")).sort((a, b) => b.mtime - a.mtime).slice(0, 8);
  const inbox = files.filter(f => f.path.startsWith("Inbox/")).sort((a, b) => b.mtime - a.mtime).slice(0, 6);
  h.replaceChildren(
    el("p", { className: "hello", textContent: greeting() }),
    el("p", { className: "muted", textContent: ags.length ? counts("working") + " working · " + counts("blocked") + " need you · " + counts("done") + " finished · " + counts("idle") + " ready" : "No agents running. Start one with New agent." }),
    el("div", { className: "grid" },
      el("div", { className: "card", style: "grid-column:1/-1" }, el("h3", { textContent: "Agents" }), ags.length ? board : el("p", { className: "muted", textContent: "Agents you start in Herdr show up here." })),
      el("div", { className: "card" }, el("h3", { textContent: "Ask an agent in the background" }), task),
      el("div", { className: "card" }, el("h3", { textContent: "Inbox" }), list(inbox, f => [el("span", { className: "muted", textContent: ago(f.mtime) }), el("button", { className: "link", textContent: noteTitle(f.path), onclick: () => openNote(f.path) })], "Nothing new.")),
      el("div", { className: "card" }, el("h3", { textContent: "Recent notes" }), list(recent, f => [el("button", { className: "link", textContent: noteTitle(f.path), onclick: () => openNote(f.path) }), el("span", { className: "muted", textContent: f.path.split("/")[0] })], "No notes yet.")),
      el("div", { className: "card", id: "todo-card" }, el("h3", { textContent: "Open to-dos" }), el("p", { className: "muted", textContent: "…" }))));
  // the card's style attribute is set through CSSOM, which the page's security policy allows
  h.querySelector(".card").removeAttribute("style"); h.querySelector(".card").style.gridColumn = "1/-1";
  api("todo").then(t => { const open = t.filter(x => !x.done); $("#todo-n").textContent = open.length || ""; const c = $("#todo-card"); if (c) c.replaceChildren(el("h3", { textContent: "Open to-dos" }), todoList(open.slice(0, 8))); }).catch(e => console.warn("to-dos not loaded:", e));
}
function greeting() { const h = new Date().getHours(); return h < 5 ? "Working late" : h < 12 ? "Good morning" : h < 18 ? "Good afternoon" : "Good evening"; }
function list(arr, row, empty) { return arr.length ? el("ul", { className: "plain" }, ...arr.map(x => el("li", {}, ...row(x)))) : el("p", { className: "muted", textContent: empty }); }
function todoList(arr) {
  return list(arr, t => [el("input", { type: "checkbox", checked: t.done, onchange: e => post("todo", { path: t.path, line: t.line, done: e.target.checked }).then(() => toast(e.target.checked ? "Done" : "Open again")).catch(fail) }),
    el("span", { textContent: t.text }), el("button", { className: "link muted", textContent: "· " + t.title, onclick: () => openNote(t.path) })], "Nothing open. Add lines like - [ ] something in any note.");
}
function taskForm() {
  const tool = el("select", {}, ...tools.tasks.map(t => el("option", { value: t, textContent: t })));
  const dir = el("input", { type: "text", value: localStorage.getItem("mb-task-dir") || "~", placeholder: "Folder, for example ~/project" });
  const ask = el("textarea", { rows: 3, placeholder: "A question or small job. Only the final answer comes back, to your Inbox." });
  const go = el("button", { className: "primary", textContent: "Run in background" });
  go.onclick = async () => {
    if (!ask.value.trim()) return;
    localStorage.setItem("mb-task-dir", dir.value);
    try { await post("task", { tool: tool.value, cwd: dir.value, prompt: ask.value }); toast("Started. The answer arrives in your Inbox."); ask.value = ""; } catch (e) { fail(e); }
  };
  if (!tools.tasks.length) return el("p", { className: "muted", textContent: "No agent tools found on this computer (claude, codex, pi, opencode, agy)." });
  return el("div", { className: "task-form" }, el("div", { className: "two" }, tool, dir), ask, go);
}

// ---------- terminals ----------
function openTerm(tab, pane) {
  const t = tabById(tab); if (!t) return;
  selPane = pane || (t.panes.find(p => p.agent) || t.panes.find(p => p.label !== "Sidebar") || t.panes[0] || {}).id;
  addItem({ kind: "term", id: "t:" + tab, tab });
}
const shown = new Map(); // pane id -> {rev, at}
function visiblePanes(t) {
  const lay = t.layout && t.layout.panes ? t.layout.panes : t.panes.map(p => ({ pane_id: p.id, rect: { x: 0, y: 0, width: 1, height: 1 } }));
  return lay.filter(l => { const p = t.panes.find(x => x.id === l.pane_id); return p && p.label !== "Sidebar"; });
}
function renderPanes(force) {
  const it = items.find(i => i.id === active); if (!it || it.kind !== "term") return;
  const t = tabById(it.tab);
  const box = $("#panes");
  if (!t) { box.replaceChildren(el("p", { className: "muted", textContent: "This tab was closed." })); return; }
  const lay = visiblePanes(t);
  if (!lay.some(l => l.pane_id === selPane)) selPane = (lay[0] || {}).pane_id;
  const minX = Math.min(...lay.map(l => l.rect.x)), minY = Math.min(...lay.map(l => l.rect.y));
  const W = Math.max(...lay.map(l => l.rect.x + l.rect.width)) - minX || 1, H = Math.max(...lay.map(l => l.rect.y + l.rect.height)) - minY || 1;
  const narrow = innerWidth < 760;
  const ids = new Set(lay.map(l => l.pane_id));
  for (const n of [...box.children]) if (!ids.has(n.dataset.id)) n.remove();
  lay.forEach((l, i) => {
    const p = t.panes.find(x => x.id === l.pane_id);
    let n = box.querySelector('[data-id="' + CSS.escape(p.id) + '"]');
    if (!n) {
      n = el("div", { className: "pane" }); n.dataset.id = p.id;
      n.append(el("header"), el("pre", { className: "term", tabIndex: 0 }));
      n.onclick = () => { selPane = p.id; renderPanes(); };
      box.append(n); shown.delete(p.id);
    }
    const r = narrow ? { x: 0, y: i / lay.length, w: 1, h: 1 / lay.length } : { x: (l.rect.x - minX) / W, y: (l.rect.y - minY) / H, w: l.rect.width / W, h: l.rect.height / H };
    Object.assign(n.style, { left: r.x * 100 + "%", top: r.y * 100 + "%", width: r.w * 100 + "%", height: r.h * 100 + "%" });
    n.classList.toggle("sel", p.id === selPane);
    n.querySelector("header").replaceChildren(dot(p.status), el("b", { textContent: p.agent || "shell" }),
      el("span", { className: "t", textContent: p.title || p.cwd || "" }),
      p.context ? el("span", { className: "muted", textContent: p.context }) : null,
      el("button", { textContent: "Changes", title: "What changed in this folder", onclick: e => { e.stopPropagation(); openDrawer("changes", p.cwd); } }),
      el("button", { textContent: "Files", onclick: e => { e.stopPropagation(); openDrawer("files", p.cwd); } }),
      p.agent ? el("button", { textContent: "Finish", title: "Save what it did as a note in Jobs, then close the tab", onclick: e => { e.stopPropagation(); finishJob(t, p); } }) : null);
    const s = shown.get(p.id);
    if (force || !s || s.rev !== p.rev || Date.now() - s.at > (p.id === selPane ? 1500 : 6000)) loadPane(p, n.querySelector("pre"));
  });
  renderComposer(t);
}
async function loadPane(p, pre) {
  shown.set(p.id, { rev: p.rev, at: Date.now() });
  try {
    const text = await api("pane?id=" + enc(p.id) + "&lines=300&ansi=1");
    const atEnd = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 30;
    pre.replaceChildren(ansi(text.replace(/\s+$/, "")));
    if (atEnd) pre.scrollTop = pre.scrollHeight;
    if (p.id === selPane) ownerChips(text);
  } catch (e) { pre.textContent = "Could not read this pane: " + e.message; }
}
// Colours: 16-colour classes, 256 and true colour through CSSOM. Only SGR codes are interpreted; everything else is text.
const XT = [0, 95, 135, 175, 215, 255];
function c256(n) { if (n < 16) return null; if (n >= 232) { const v = 8 + (n - 232) * 10; return "rgb(" + v + "," + v + "," + v + ")"; } n -= 16; return "rgb(" + XT[Math.floor(n / 36)] + "," + XT[Math.floor(n / 6) % 6] + "," + XT[n % 6] + ")"; }
function ansi(s) {
  const frag = document.createDocumentFragment();
  let st = {}; const re = /\x1b\[([0-9;]*)m|\x1b\[[0-9;?]*[A-Za-ln-z]|\x1b\][^\x07]*\x07|\r/g;
  let last = 0, m;
  const push = text => {
    if (!text) return;
    if (!st.fg && !st.bg && !st.b && !st.i && !st.u && !st.d) { frag.append(text); return; }
    const sp = el("span", { textContent: text });
    const cls = [st.b && "b", st.i && "i", st.u && "u", st.d && "d", typeof st.fg === "number" && "f" + st.fg, typeof st.bg === "number" && "g" + st.bg].filter(Boolean);
    sp.className = cls.join(" ");
    if (typeof st.fg === "string") sp.style.color = st.fg;
    if (typeof st.bg === "string") sp.style.background = st.bg;
    frag.append(sp);
  };
  while ((m = re.exec(s))) {
    push(s.slice(last, m.index)); last = re.lastIndex;
    if (m[1] === undefined) continue;
    const a = (m[1] || "0").split(";").map(Number);
    for (let i = 0; i < a.length; i++) {
      const c = a[i];
      if (c === 0) st = {}; else if (c === 1) st.b = 1; else if (c === 2) st.d = 1; else if (c === 3) st.i = 1; else if (c === 4) st.u = 1;
      else if (c === 22) st.b = st.d = 0; else if (c === 23) st.i = 0; else if (c === 24) st.u = 0;
      else if (c >= 30 && c <= 37) st.fg = c - 30; else if (c >= 90 && c <= 97) st.fg = c - 82; else if (c === 39) st.fg = null;
      else if (c >= 40 && c <= 47) st.bg = c - 40; else if (c >= 100 && c <= 107) st.bg = c - 92; else if (c === 49) st.bg = null;
      else if ((c === 38 || c === 48) && a[i + 1] === 5) { const v = a[i + 2]; const col = v < 16 ? v : c256(v); if (c === 38) st.fg = col; else st.bg = col; i += 2; }
      else if ((c === 38 || c === 48) && a[i + 1] === 2) { const col = "rgb(" + a[i + 2] + "," + a[i + 3] + "," + a[i + 4] + ")"; if (c === 38) st.fg = col; else st.bg = col; i += 4; }
    }
  }
  push(s.slice(last));
  return frag;
}
// Agents often ask the owner to run a command themselves ("! bash script"). Offer those lines as one-tap chips.
function ownerChips(text) {
  const plain = text.replace(/\x1b\[[0-9;?]*[A-Za-z]/g, "");
  const cmds = [...new Set([...plain.matchAll(/(?:^|\s|\x60)(! ?(?:bash|sh|sudo|systemctl|git|gh|cd)[^\n\x60]{2,200})/g)].map(m => m[1].trim()))].slice(-3);
  const quick = ["yes", "no", "continue", "1", "2", "3"];
  $("#chips").replaceChildren(
    ...cmds.map(c => el("button", { className: "owner", textContent: c, title: "Put this owner command in the box (you still press Send)", onclick: () => { $("#say").value = c; $("#say").focus(); } })),
    ...quick.map(q => el("button", { textContent: q, onclick: () => sendText(q) })));
}
function renderComposer(t) {
  const p = t.panes.find(x => x.id === selPane);
  $("#say").placeholder = p ? (p.agent ? "Message " + p.agent + ". Enter sends, Shift+Enter for a new line." : "Command for this shell. Enter runs it.") : "";
}
const KEYS = [["Esc", "esc"], ["Tab", "tab"], ["⇧Tab", "shift+tab"], ["↑", "up"], ["↓", "down"], ["←", "left"], ["→", "right"], ["Enter", "enter"], ["Ctrl C", "ctrl+c"], ["Ctrl D", "ctrl+d"], ["Ctrl L", "ctrl+l"], ["PgUp", "pageup"], ["PgDn", "pagedown"]];
$("#keys").append(...KEYS.map(([label, k]) => el("button", { textContent: label, title: "Send " + k, onclick: () => sendKeys([k]) })),
  el("label", { title: "Every key you press here goes straight to the terminal" }, el("input", { type: "checkbox", id: "live" }), "Live keys"));
async function sendKeys(keys) { if (!selPane) return; try { await post("keys", { pane: selPane, keys }); poke(); } catch (e) { fail(e); } }
async function sendText(text) { if (!selPane || !text) return; try { await post("type", { pane: selPane, text, enter: true }); poke(); } catch (e) { fail(e); } }
function poke() { shown.forEach(v => (v.at = 0)); setTimeout(() => renderPanes(), 350); }
$("#send").onclick = () => { const v = $("#say").value; if (v.trim()) { sendText(v); $("#say").value = ""; } };
$("#say").addEventListener("keydown", e => {
  if ($("#live").checked) { e.preventDefault(); const k = liveKey(e); if (k) { if (k.text) post("type", { pane: selPane, text: k.text, enter: false }).then(poke).catch(fail); else sendKeys([k.key]); } return; }
  if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); $("#send").click(); }
});
$("#say").addEventListener("input", () => { const s = $("#say"); s.style.height = "auto"; s.style.height = Math.min(180, s.scrollHeight) + "px"; });
function liveKey(e) {
  const map = { Escape: "esc", Enter: "enter", Tab: e.shiftKey ? "shift+tab" : "tab", Backspace: "backspace", ArrowUp: "up", ArrowDown: "down", ArrowLeft: "left", ArrowRight: "right", PageUp: "pageup", PageDown: "pagedown", Home: "home", End: "end", Delete: "delete" };
  if (map[e.key]) return { key: map[e.key] };
  if (e.ctrlKey && /^[a-z]$/i.test(e.key)) return { key: "ctrl+" + e.key.toLowerCase() };
  if (e.key.length === 1 && !e.ctrlKey && !e.metaKey) return { text: e.key };
  return null;
}
async function finishJob(t, p) {
  const title = prompt("Save this job as a note in Jobs, then close its tab. Title:", p.title || cleanLabel(t.label));
  if (title === null) return;
  try { const r = await post("finish", { tab: t.id, pane: p.id, title, close: true }); toast("Saved as " + r.path + " and closed the tab"); closeItem("t:" + t.id); refresh(); } catch (e) { fail(e); }
}

// ---------- drawer: changes and files ----------
let drawer = { kind: "changes", cwd: "" };
function openDrawer(kind, cwd) { drawer = { kind, cwd: cwd || drawer.cwd || "~", path: cwd || "~" }; $("#drawer").hidden = false; renderDrawer(); }
$("#drawer-x").onclick = () => ($("#drawer").hidden = true);
for (const b of document.querySelectorAll("#drawer-tabs button")) b.onclick = () => { drawer.kind = b.dataset.d; drawer.path = drawer.cwd; renderDrawer(); };
async function renderDrawer() {
  for (const b of document.querySelectorAll("#drawer-tabs button")) b.setAttribute("aria-pressed", String(b.dataset.d === drawer.kind));
  const body = $("#drawer-body"); body.replaceChildren(el("p", { className: "muted", textContent: "Loading…" }));
  try {
    if (drawer.kind === "changes") {
      const c = await api("changes?cwd=" + enc(drawer.cwd));
      if (!c.repo) { body.replaceChildren(el("p", { className: "muted", textContent: drawer.cwd + " is not in a git repository." })); return; }
      const pre = el("pre", { className: "diff" });
      for (const line of (c.diff || "").split("\n")) pre.append(el("span", { className: line.startsWith("+++") || line.startsWith("---") || line.startsWith("diff ") ? "file" : line.startsWith("+") ? "add" : line.startsWith("-") ? "del" : line.startsWith("@@") ? "hunk" : "", textContent: line + "\n" }));
      body.replaceChildren(el("p", {}, el("b", { textContent: c.repo.split("/").pop() }), " on ", el("code", { textContent: c.branch || "?" })),
        el("pre", { className: "file", textContent: c.status || "No uncommitted changes." }), el("h4", { textContent: "Recent commits" }), el("pre", { className: "file muted", textContent: c.log }), el("h4", { textContent: "Diff" }), pre);
    } else {
      const d = await api("dir?path=" + enc(drawer.path));
      const up = d.path.split("/").slice(0, -1).join("/") || "/";
      body.replaceChildren(el("p", { className: "muted", textContent: d.path }),
        el("ul", { className: "plain" }, el("li", {}, el("button", { className: "link", textContent: "↑ up", onclick: () => { drawer.path = up; renderDrawer(); } })),
          ...d.entries.map(e => el("li", {}, el("button", { className: "link", textContent: (e.dir ? "▸ " : "") + e.name, onclick: () => e.dir ? (drawer.path = d.path + "/" + e.name, renderDrawer()) : showFile(d.path + "/" + e.name) })))));
    }
  } catch (e) { body.replaceChildren(el("p", { textContent: e.message })); }
}
async function showFile(path) {
  try { const t = await api("cat?path=" + enc(path)); $("#drawer-body").replaceChildren(el("p", {}, el("button", { className: "link", textContent: "← back", onclick: renderDrawer }), " ", el("span", { className: "muted", textContent: path })), el("pre", { className: "file", textContent: t })); } catch (e) { fail(e); }
}

// ---------- notes ----------
const openNotes = new Map(); // path -> {sha, text, dirty}
async function openNote(path) {
  try {
    if (!openNotes.has(path)) openNotes.set(path, { sha: (files.find(f => f.path === path) || {}).sha || "", text: await api("file?path=" + enc(path)), dirty: false });
    addItem({ kind: "note", id: "n:" + path, path });
  } catch (e) { fail(e); }
}
let current = null;
function renderNote(path) {
  current = path; const n = openNotes.get(path);
  $("#editor").value = n.text; $("#where").textContent = path; $("#saved").textContent = n.dirty ? "Not saved" : "Saved";
  const addOnly = path.startsWith("Memory/");
  $("#editor").readOnly = addOnly; $("#del-note").hidden = addOnly;
  if (addOnly) $("#saved").textContent = "Memory is add-only: it cannot be changed";
  setPreview(addOnly || $("#preview").getAttribute("aria-pressed") === "true");
}
let saveTimer;
$("#editor").oninput = () => { const n = openNotes.get(current); n.text = $("#editor").value; n.dirty = true; $("#saved").textContent = "Not saved"; clearTimeout(saveTimer); saveTimer = setTimeout(save, 800); };
async function save() {
  const path = current, n = openNotes.get(path); if (!n || !n.dirty) return;
  const sent = n.text;
  try {
    const r = await api("file?path=" + enc(path) + "&base=" + enc(n.sha), { method: "PUT", body: sent });
    if (r.conflict) { toast("Changed elsewhere. Your text was kept as " + r.conflict); openNotes.delete(path); closeItem("n:" + path); openNote(r.conflict); return; }
    n.sha = r.sha; n.dirty = n.text !== sent; if (current === path) $("#saved").textContent = n.dirty ? "Not saved" : "Saved";
  } catch (e) { fail(e); }
}
$("#del-note").onclick = async () => {
  if (!confirm("Move this note to the trash? You can get it back from the .trash folder.")) return;
  const n = openNotes.get(current);
  try { await api("file?path=" + enc(current) + "&base=" + enc(n.sha), { method: "DELETE" }); openNotes.delete(current); closeItem("n:" + current); loadFiles(); } catch (e) { fail(e); }
};
const esc = s => s.replace(/[&<>"]/g, c => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
const inline = s => esc(s).replace(/\x60([^\x60]+)\x60/g, "<code>$1</code>").replace(/\*\*([^*]+)\*\*/g, "<b>$1</b>")
  .replace(/\[([^\]]+)\]\((https?:[^)\s]+)\)/g, '<a href="$2" rel="noreferrer noopener" target="_blank">$1</a>');
function markdown(src) {
  let out = "", code = null, list = null;
  const close = () => { if (list) { out += "</" + list + ">"; list = null; } };
  for (const line of src.split("\n")) {
    if (line.startsWith("\x60\x60\x60") || line.startsWith("~~~")) { if (code === null) { close(); code = ""; } else { out += "<pre>" + esc(code) + "</pre>"; code = null; } continue; }
    if (code !== null) { code += line + "\n"; continue; }
    let m;
    if ((m = line.match(/^(#{1,3})\s+(.*)/))) { close(); out += "<h" + (m[1].length + 1) + ">" + inline(m[2]) + "</h" + (m[1].length + 1) + ">"; }
    else if ((m = line.match(/^\s*([-*]|\d+\.)\s+(.*)/))) { const t = /\d/.test(m[1]) ? "ol" : "ul"; if (list !== t) { close(); out += "<" + t + ">"; list = t; } out += "<li>" + inline(m[2]).replace(/^\[ \] /, "☐ ").replace(/^\[x\] /i, "☑ ") + "</li>"; }
    else if (line.trim()) { close(); out += "<p>" + inline(line) + "</p>"; }
    else close();
  }
  close();
  return code === null ? out : out + "<pre>" + esc(code) + "</pre>";
}
function setPreview(on) { $("#preview").setAttribute("aria-pressed", String(on)); $("#editor").hidden = on; $("#rendered").hidden = !on; if (on) $("#rendered").innerHTML = markdown($("#editor").value); }
$("#preview").onclick = () => setPreview($("#preview").getAttribute("aria-pressed") !== "true");

// ---------- lists: search, inbox, memory, to-dos, shared folders ----------
function openList(id, title, render) { addItem({ kind: "list", id, title, render }); }
for (const b of document.querySelectorAll("[data-open]")) b.onclick = () => {
  const k = b.dataset.open;
  if (k === "todo") openList("todo", "To-dos", async box => { box.replaceChildren(el("h2", { textContent: "To-dos" })); const t = await api("todo"); box.append(el("h3", { textContent: "Open" }), todoList(t.filter(x => !x.done)), el("h3", { textContent: "Done" }), todoList(t.filter(x => x.done).slice(0, 30))); });
  else openList(k, k === "inbox" ? "Inbox" : "Memory", box => folderList(box, k === "inbox" ? "Inbox" : "Memory"));
};
function folderList(box, folder) {
  const fs = files.filter(f => f.path.startsWith(folder + "/")).sort((a, b) => b.mtime - a.mtime);
  box.replaceChildren(el("h2", { textContent: folder }),
    folder === "Memory" ? el("p", { className: "muted", textContent: "Memories can be added, never changed or deleted. Agents add them with: mindbook remember TITLE TEXT" }) : null,
    folder === "Memory" ? el("button", { className: "primary", textContent: "Add a memory", onclick: addMemory }) : null,
    list(fs, f => [el("span", { className: "muted", textContent: ago(f.mtime) }), el("button", { className: "link", textContent: noteTitle(f.path), onclick: () => openNote(f.path) })], "Nothing here yet."));
}
$("#q").addEventListener("keydown", e => { if (e.key === "Enter" && $("#q").value.trim()) search($("#q").value.trim()); });
document.addEventListener("keydown", e => { if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") { e.preventDefault(); $("#q").focus(); $("#q").select(); } });
function search(q) {
  openList("search", "Search: " + q, async box => {
    box.replaceChildren(el("h2", { textContent: "Search: " + q }), el("p", { className: "muted", textContent: "Searching…" }));
    const hits = await api("search?q=" + enc(q));
    box.replaceChildren(el("h2", { textContent: "Search: " + q }), list(hits, h => [el("span", { className: "pill", textContent: h.root || "notes" }),
      el("button", { className: "link", textContent: (h.title || h.path) + (h.line ? " — " + h.text : ""), onclick: () => h.root ? openRoot(h.root, h.path) : openNote(h.path) })], "Nothing found."));
  });
  items.find(i => i.id === "search").title = "Search: " + q; activate("search");
}
function openRoot(root, path) {
  const id = "r:" + root + ":" + path;
  openList(id, root + (path ? " / " + path.split("/").pop() : ""), async box => {
    box.replaceChildren(el("p", { className: "muted", textContent: "Loading…" }));
    try {
      const entries = await api("tree?root=" + enc(root) + "&path=" + enc(path));
      box.replaceChildren(el("h2", { textContent: root + (path ? " / " + path : "") }), list(entries, e => [el("button", { className: "link", textContent: (e.dir ? "▸ " : "") + e.name, onclick: () => openRoot(root, (path ? path + "/" : "") + e.name) })], "Empty folder."));
    } catch {
      const text = await api("read?root=" + enc(root) + "&path=" + enc(path));
      box.replaceChildren(el("h2", { textContent: path.split("/").pop() }), el("pre", { className: "file", textContent: text }));
    }
  });
}


// ---------- bots: helpers that wake on a schedule, report to the Inbox and act only after a yes ----------
const BOT_LOOK = { watcher: "Watches your projects", keeper: "Keeps this computer healthy", tidy: "Tidies your folders", scout: "Reads the news for you", updater: "Updates your projects' libraries every week", custom: "Your own helper" };
const BOT_STATE = { idle: "Resting", working: "Working…", needs: "Needs your yes", paused: "Paused" };
const EVERY = { hourly: "Every hour", daily: "Every day", weekdays: "Weekdays", weekly: "Every week" };
const DAYS = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const ACT = { ARCHIVE: "Archive", TRASH: "Move to bin", AGENT: "Agent job", "RUN-YOURSELF": "You run" };
let botData = { bots: [], kinds: [], suggestions: [], tools: [] }, botSig = "";
// One drawing for every bot; the kind adds its tool (radar, gear, broom, magnifier, sparkle). Moves come from app.css.
function botSvg(kind, state, size) {
  const extra = {
    watcher: '<g class="acc radar"><path class="mast" d="M30 40 L20 30"/><path class="dish" d="M22 12a18 18 0 0 0 -12 22z"/><path class="sweep" d="M18 26 L6 14"/></g>',
    keeper: '<g class="acc gear"><circle cx="60" cy="86" r="7"/><path d="M60 75v4M60 93v4M49 86h4M67 86h4M52 78l3 3M65 91l3 3M52 94l3-3M65 81l3-3"/></g>',
    tidy: '<g class="acc broom"><path class="stick" d="M96 58 L112 104"/><path class="bristle" d="M104 100l14-4 4 14-14 4z"/><circle class="dust d1" cx="104" cy="112" r="2"/><circle class="dust d2" cx="112" cy="114" r="1.6"/><circle class="dust d3" cx="98" cy="110" r="1.4"/></g>',
    scout: '<g class="acc glass"><circle cx="98" cy="70" r="9"/><path d="M104 77l8 9"/></g><g class="waves"><path class="w1" d="M50 9a14 14 0 0 1 20 0"/><path class="w2" d="M45 4a21 21 0 0 1 30 0"/></g>',
    updater: '<g class="acc glass"><path d="M98 88V64M89 73l9-9 9 9"/></g>',
    custom: '<g class="acc spark"><path d="M100 22l3 7 7 3-7 3-3 7-3-7-7-3 7-3z"/></g>',
  }[kind] || "";
  return '<svg class="botsvg k-' + kind + ' s-' + state + '" viewBox="0 0 120 124" width="' + size + '" height="' + size + '" aria-hidden="true">' +
    '<ellipse class="shadow" cx="60" cy="118" rx="26" ry="4"/>' +
    '<g class="float">' +
    '<path class="ant" d="M60 30V18"/><circle class="bulb" cx="60" cy="15" r="5"/>' +
    '<rect class="head" x="30" y="30" width="60" height="44" rx="16"/>' +
    '<rect class="visor" x="37" y="40" width="46" height="24" rx="10"/>' +
    '<g class="eyes"><rect class="eye" x="45" y="46" width="9" height="12" rx="4.5"/><rect class="eye" x="66" y="46" width="9" height="12" rx="4.5"/></g>' +
    '<path class="lid" d="M45 53h9M66 53h9"/>' +
    '<rect class="torso" x="40" y="76" width="40" height="26" rx="10"/>' +
    '<path class="arm l" d="M40 82 Q28 88 30 98"/><path class="arm r" d="M80 82 Q92 88 90 98"/>' +
    '<circle class="chest" cx="60" cy="89" r="4"/>' + extra + '</g>' +
    '<g class="zzz"><text x="88" y="30">z</text><text x="96" y="20">z</text></g>' +
    '<g class="bang"><circle cx="96" cy="26" r="11"/><text x="96" y="31">!</text></g>' +
    '<g class="think"><circle cx="48" cy="6" r="2.6"/><circle cx="60" cy="4" r="2.6"/><circle cx="72" cy="6" r="2.6"/></g>' +
    '</svg>';
}
function botFace(kind, state, size) { const s = el("span", { className: "botface" }); s.innerHTML = botSvg(kind, state, size); return s; }
const when = b => (EVERY[b.every] || b.every) + (b.every === "hourly" ? "" : (b.every === "weekly" ? " on " + DAYS[b.day || 0] : "") + " at " + b.at);
const until = t => { if (!t) return ""; const d = t - Date.now() / 1000; return d < 3600 ? "in " + Math.max(1, Math.round(d / 60)) + " min" : d < 86400 ? "in " + Math.round(d / 3600) + " h" : "in " + Math.round(d / 86400) + " d"; };
async function loadBots() {
  botData = await api("bots");
  const sig = JSON.stringify(botData);
  const changed = sig !== botSig; botSig = sig;
  renderBotSide();
  if (changed && active === "bots") renderBots($("#v-list"));
}
function renderBotSide() {
  const box = $("#bots-side"); if (!box) return;
  const waiting = botData.suggestions.length;
  $("#bots-n").textContent = waiting || "";
  box.replaceChildren(...botData.bots.map(b => el("button", { className: "item", onclick: openBots },
    botFace(b.kind, b.state, 26), el("span", { className: "t", textContent: b.name }), el("small", { textContent: BOT_STATE[b.state] }))),
    botData.bots.length ? null : el("button", { className: "item", onclick: openBots }, el("span", { className: "t muted", textContent: "Add a bot…" })));
}
function openBots() { openList("bots", "Bots", renderBots); }
function latestReport(b) {
  const tag = "-" + b.name.toLowerCase().replace(/[^a-z0-9]+/g, "-") + "-report";
  return files.filter(f => f.path.startsWith("Inbox/") && f.path.includes(tag)).sort((x, y) => y.mtime - x.mtime)[0];
}
function renderBots(box) {
  const waiting = botData.suggestions;
  const byBot = id => botData.bots.find(b => b.id === id) || { kind: "custom", name: id };
  const yes = (s, approve) => post("suggestion", { id: s.id, approve }).then(r => { toast(r.result); loadBots(); }).catch(fail);
  const sugg = waiting.length ? el("div", { className: "card yes-box" }, el("h3", { textContent: "Waiting for your yes" }),
    el("p", { className: "muted", textContent: "Nothing happens until you say yes. Binned things can be brought back from the desktop bin." }),
    el("ul", { className: "plain sugg" }, ...waiting.map(s => {
      const b = byBot(s.bot);
      const btns = s.act === "RUN-YOURSELF"
        ? [el("button", { textContent: "Copy", onclick: () => navigator.clipboard.writeText(s.target).then(() => toast("Copied. Run it in a terminal.")) }), el("button", { className: "primary", textContent: "Done", onclick: () => yes(s, true) }), el("button", { textContent: "No", onclick: () => yes(s, false) })]
        : [el("button", { className: "primary", textContent: s.act === "AGENT" ? "Start it" : "Yes", onclick: () => yes(s, true) }), el("button", { textContent: "No", onclick: () => yes(s, false) })];
      return el("li", {}, botFace(b.kind, "needs", 34), el("div", { className: "what" },
        el("div", {}, el("span", { className: "pill act-" + s.act.toLowerCase() }, ACT[s.act] || s.act), " ", el("code", { textContent: s.target })),
        el("div", { className: "muted", textContent: b.name + ": " + s.why })), el("div", { className: "btns" }, ...btns));
    }))) : null;
  const cards = botData.bots.map(b => {
    const last = (b.runs || []).at(-1);
    const rep = latestReport(b);
    return el("div", { className: "card bot s-" + b.state },
      el("div", { className: "bot-top" }, botFace(b.kind, b.state, 96),
        el("div", {}, el("h3", { textContent: b.name }), el("div", { className: "muted", textContent: BOT_LOOK[b.kind] || "" }),
          el("div", { className: "bot-state" }, el("span", { className: "dot " + ({ working: "working", needs: "blocked", idle: "done", paused: "" })[b.state] }), BOT_STATE[b.state] + (b.waiting ? " (" + b.waiting + ")" : "")),
          el("div", { className: "muted", textContent: b.on ? when(b) + " · next " + until(b.next) + " · " + b.tool : "Paused · " + when(b) }))),
      el("p", { className: "last", textContent: last ? "Last time (" + ago(last.at) + " ago): " + (last.summary || (last.ok ? "done" : "did not finish")) : "Not run yet. Wake it to see what it finds." }),
      el("div", { className: "btns" },
        el("button", { className: "primary", textContent: "Wake now", disabled: !!botData.working, onclick: () => post("bot", { id: b.id, run: true }).then(() => { toast(b.name + " is working. The report arrives in your Inbox."); loadBots(); }).catch(fail) }),
        rep ? el("button", { textContent: "Report", onclick: () => openNote(rep.path) }) : null,
        el("button", { textContent: "Job", title: "Its SOUL.md: job, folders and feeds. Edit it like any note.", onclick: () => openNote(b.folder + "/SOUL.md") }),
        el("button", { textContent: "Memory", onclick: () => openNote(b.folder + "/MEMORY.md") }),
        el("button", { textContent: "Settings", onclick: () => botSchedule(b) }),
        el("button", { textContent: b.on ? "Pause" : "Resume", onclick: () => post("bot", { id: b.id, on: !b.on }).then(loadBots).catch(fail) }),
        el("button", { className: "ghost", textContent: "Remove", onclick: () => confirm("Remove " + b.name + "? Its notes (job and memory) stay in Bots/.") && post("bot", { id: b.id, remove: true }).then(loadBots).catch(fail) })));
  });
  box.replaceChildren(el("div", { className: "bots-head" }, el("h2", { textContent: "Bots" }), el("button", { className: "primary", textContent: "+ New bot", onclick: newBot })),
    el("p", { className: "muted", textContent: "Bots look around on their schedule, write a report to your Inbox and suggest what to do. They start coding jobs on their own (you can turn that off per bot); moving files to the bin always waits for your yes." }),
    sugg, botData.bots.length ? el("div", { className: "grid bots" }, ...cards) : el("div", { className: "card empty-bots" }, botFace("custom", "idle", 120), el("p", { textContent: "No bots yet. Start with Watcher for your projects, Keeper for this computer, Tidy for old files or Scout for news." }), el("button", { className: "primary", textContent: "+ New bot", onclick: newBot })));
}
function newBot() {
  const kind = el("select", {}, ...botData.kinds.map(k => el("option", { value: k.id, textContent: k.name + " — " + k.blurb })));
  const face = el("div", { className: "kind-face" });
  const show = () => face.replaceChildren(botFace(kind.value, "idle", 90));
  kind.onchange = show; show();
  const tool = el("select", {}, ...botData.tools.map(t => el("option", { value: t, textContent: t })));
  dialog("New bot", [["kind", "Kind", kind], ["name", "Name (optional)", el("input", { type: "text", placeholder: "Leave empty for the kind's name" })],
    ["folders", "Folders it looks at, one per line (Watcher, Tidy, Scout, Updater)", el("textarea", { rows: 3, value: tools.home || "~" })], ["tool", "Agent tool (harness) that thinks for it", tool],
    ["model", "Model (optional; empty = the tool's default)", el("input", { type: "text", placeholder: "for example opus or gpt-6.3-astra" })]], async v => {
    const r = await post("bot", { make: v.kind, name: v.name, folders: v.folders.split("\n").map(s => s.trim()).filter(Boolean), tool: v.tool });
    if (v.model.trim()) await post("bot", { id: r.id, model: v.model.trim() });
    toast("Made. It wakes on its schedule; Wake now runs it at once."); await loadFiles(); await loadBots(); return r;
  }, "Make it");
  $("#dlg-form").querySelector("h3").after(face);
}
function botSchedule(b) {
  const every = el("select", {}, ...Object.entries(EVERY).map(([k, t]) => el("option", { value: k, textContent: t, selected: k === b.every })));
  const at = el("input", { type: "time", value: b.at });
  const day = el("select", {}, ...DAYS.map((d, i) => el("option", { value: i, textContent: d, selected: i === (b.day || 0) })));
  const tool = el("select", {}, ...botData.tools.map(t => el("option", { value: t, textContent: t, selected: t === b.tool })));
  const model = el("input", { type: "text", value: b.model || "", placeholder: "empty = the tool's default" });
  const auto = el("select", {}, el("option", { value: "yes", textContent: "Yes, start them on its own", selected: b.auto !== false }), el("option", { value: "no", textContent: "No, wait for my yes", selected: b.auto === false }));
  dialog(b.name + " settings", [["every", "How often", every], ["at", "At", at], ["day", "Day (every week)", day], ["tool", "Agent tool (harness)", tool], ["model", "Model", model],
    ["auto", "Coding jobs (deleting files always waits for your yes)", auto]],
    v => post("bot", { id: b.id, every: v.every, at: v.at, day: Number(v.day), tool: v.tool, model: v.model.trim(), auto: v.auto === "yes" }).then(loadBots), "Save");
}

// ---------- dialogs ----------
function dialog(title, fields, ok, okLabel) {
  const f = $("#dlg-form");
  const inputs = {};
  f.replaceChildren(el("h3", { textContent: title }), ...fields.map(([key, label, node]) => { inputs[key] = node; return el("label", {}, label, node); }),
    el("div", { className: "btns" }, el("button", { value: "cancel", textContent: "Cancel", formNoValidate: true }), el("button", { className: "primary", value: "ok", textContent: okLabel || "OK" })));
  $("#dlg").onclose = async () => { if ($("#dlg").returnValue === "ok") { try { await ok(Object.fromEntries(Object.entries(inputs).map(([k, n]) => [k, n.value]))); } catch (e) { fail(e); } } };
  $("#dlg").showModal();
}
const recentDirs = () => [...new Set(agentsOf().map(a => a.cwd).concat(term.tabs.flatMap(t => t.panes.map(p => p.cwd))).filter(Boolean))].slice(0, 12);
$("#new-agent").onclick = () => {
  const space = el("select", {}, ...term.spaces.map(s => el("option", { value: s.id, textContent: cleanLabel(s.label) })), el("option", { value: "", textContent: "A new space" }));
  const kind = el("select", {}, ...tools.agents.map(k => el("option", { value: k, textContent: k })), el("option", { value: "", textContent: "just a shell" }));
  const dl = el("datalist", { id: "dirs" }, ...recentDirs().map(d => el("option", { value: d })));
  const cwd = el("input", { type: "text", value: recentDirs()[0] || "~" }); cwd.setAttribute("list", "dirs");
  dialog("Start an agent", [["space", "Where", space], ["kind", "Agent", kind], ["cwd", "Folder", cwd], ["label", "Name of the tab (optional)", el("input", { type: "text" })],
    ["prompt", "First message (optional)", el("textarea", { rows: 4, placeholder: "What should it do?" })]], async v => {
    toast("Starting " + (v.kind || "a shell") + "…");
    const r = await post("start", v); await refresh();
    const t = term.tabs.find(t => t.panes.some(p => p.id === r.pane)); if (t) openTerm(t.id, r.pane);
  }, "Start");
  $("#dlg-form").append(dl);
};
$("#ask").onclick = () => {
  const tool = el("select", {}, ...tools.tasks.map(t => el("option", { value: t, textContent: t })));
  dialog("Ask in the background", [["tool", "Tool", tool], ["cwd", "Folder", el("input", { type: "text", value: localStorage.getItem("mb-task-dir") || "~" })],
    ["prompt", "Question or small job", el("textarea", { rows: 5, placeholder: "Only the final answer comes back, as a note in your Inbox." })]], async v => {
    localStorage.setItem("mb-task-dir", v.cwd); await post("task", v); toast("Started. The answer arrives in your Inbox.");
  }, "Run");
};
$("#new-note").onclick = () => dialog("New note", [["title", "Title", el("input", { type: "text" })], ["folder", "Folder", el("input", { type: "text", value: "Notes" })]], async v => {
  if (!v.title.trim()) return; const r = await post("add", { title: v.title, folder: v.folder || "Notes", text: "" }); await loadFiles(); openNote(r.path);
}, "Create");
function addMemory() { dialog("Add a memory", [["title", "Title", el("input", { type: "text" })], ["text", "What to remember", el("textarea", { rows: 5 })]], async v => { if (!v.text.trim()) return; await post("remember", v); await loadFiles(); toast("Remembered"); if (active === "memory") activate("memory"); }, "Add"); }

// ---------- live updates ----------
async function refresh() {
  try {
    const t = await api("term");
    term = t; $("#conn").className = "dot on"; $("#herdr-state").textContent = "";
    if (t.seq !== undefined && t.seq !== seq) await events(t.seq);
  } catch (e) {
    if (e.status === 401) { fail(e); return; }
    term = { spaces: [], tabs: [], error: true }; $("#conn").className = "dot off";
  }
  renderSide(); renderTabs();
  const it = items.find(i => i.id === active);
  if (it && it.kind === "term") renderPanes();
  if (it && it.kind === "home" && !document.activeElement.closest("#v-home")) renderHome();
}
async function events(now) {
  const list = await api("events?since=" + seq); seq = now;
  if (firstEvents) { firstEvents = false; return; }   // only alerts that happen while the page is open
  for (const e of list) {
    const msg = e.bot ? e.what : e.kind === "needs-you" ? e.agent + " needs you: " + e.what : e.kind === "answer" ? "Answer ready: " + e.what : e.agent + " finished: " + e.what;
    toast(msg);
    if (document.hidden && "Notification" in window && Notification.permission === "granted") new Notification("Mindbook", { body: msg, tag: String(e.seq) });
  }
  loadFiles().catch(e => console.warn("notes not reloaded:", e));
  loadBots().catch(e => console.warn("bots not reloaded:", e));
}
document.addEventListener("click", () => { if ("Notification" in window && Notification.permission === "default") Notification.requestPermission(); }, { once: true });

async function boot() {
  try {
    [tools] = await Promise.all([api("tools"), loadFiles(), loadRoots()]);
  } catch (e) { fail(e); }
  await refresh();
  loadBots().catch(e => console.warn("bots not loaded:", e));
  activate("home");
  setInterval(() => { if (!document.hidden) loadBots().catch(e => console.warn("bots not reloaded:", e)); }, 5000);
  setInterval(() => { if (!document.hidden) refresh(); }, 2000);
  setInterval(() => { const it = items.find(i => i.id === active); if (!document.hidden && it && it.kind === "term") renderPanes(); }, 700);
}
boot();
