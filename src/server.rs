//! A small HTTP server for the browser page and the phone app. Loopback, or a Tailscale address; every API call needs the token.
use crate::{bots, config::Config, herdr, notes, organize, search, tasks};
use serde_json::{Value, json};
use std::{
    collections::HashMap,
    fs,
    io::{self, BufRead, BufReader, Read, Write},
    net::{IpAddr, TcpListener, TcpStream},
    sync::{Arc, Condvar, Mutex},
    thread,
    time::{Duration, Instant, UNIX_EPOCH},
};

const PAGE: &[(&str, &str, &str)] = &[
    (
        "/",
        "text/html; charset=utf-8",
        include_str!("../ui/index.html"),
    ),
    ("/app.css", "text/css", include_str!("../ui/app.css")),
    ("/app.js", "text/javascript", include_str!("../ui/app.js")),
    (
        "/tokens.css",
        "text/css",
        include_str!("../ui/verre/tokens.css"),
    ),
    (
        "/components.css",
        "text/css",
        include_str!("../ui/verre/components.css"),
    ),
    ("/icon.svg", "image/svg+xml", include_str!("../ui/icon.svg")),
    (
        "/wallpaper.svg",
        "image/svg+xml",
        include_str!("../ui/wallpaper.svg"),
    ),
];

struct App {
    cfg: Config,
    token: String,
    /// Bumped on every change made through the server; phones long-poll on it.
    changes: Mutex<u64>,
    changed: Condvar,
    /// One writer at a time, so two devices saving the same note are compared in order.
    writing: Mutex<()>,
    /// A newer release on GitHub, if the daily check found one.
    update: Mutex<Option<String>>,
    /// The latest Herdr picture (refreshed every 2 s by the watcher) and the alerts made from its changes.
    term: Mutex<Value>,
    watch: Mutex<herdr::Watch>,
}

fn now_secs() -> u64 {
    std::time::SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

/// A day since the newest backup (or none yet).
fn backup_due(state: &std::path::Path) -> bool {
    let newest = fs::read_dir(state.join("backups"))
        .into_iter()
        .flatten()
        .filter_map(|e| e.ok()?.metadata().ok()?.modified().ok())
        .max();
    newest.is_none_or(|t| {
        t.elapsed()
            .is_ok_and(|d| d > Duration::from_secs(23 * 3600))
    })
}

/// Record an alert (agent finished, needs you, task answered) for the phone and the page.
fn alert(app: &App, mut e: Value) {
    let mut w = app.watch.lock().unwrap();
    w.seq += 1;
    e["seq"] = json!(w.seq);
    e["at"] = json!(now_secs());
    w.events.push_back(e);
    if w.events.len() > 100 {
        w.events.pop_front();
    }
    drop(w);
    bump(app);
}

/// The bot now working, if any: one at a time keeps the computer and the agent plans calm.
static WORKING: Mutex<Option<String>> = Mutex::new(None);

fn working() -> Option<String> {
    WORKING.lock().unwrap().clone()
}

/// Start one bot run in the background; its report becomes an Inbox note and an alert.
fn start_bot(app: &Arc<App>, id: &str) -> io::Result<()> {
    {
        let mut w = WORKING.lock().unwrap();
        if let Some(b) = w.as_ref() {
            return Err(io::Error::other(format!(
                "{b} is working; try again when it is done"
            )));
        }
        *w = Some(id.to_string());
    }
    bump(app);
    let (a, home, state) = (app.clone(), app.cfg.home.clone(), app.cfg.state.clone());
    let id2 = id.to_string();
    let a2 = app.clone();
    // Collecting facts can take minutes (updates, sizes), so it runs on its own thread too.
    thread::spawn(move || {
        let r = bots::run(&home, &state, &id2, move |out| {
            *WORKING.lock().unwrap() = None;
            match out {
                Ok((name, body, waiting, ok)) => {
                    let title = format!("{name} report");
                    let path = notes::add(&a.cfg.home, "Inbox", &title, &body).unwrap_or_default();
                    let kind = if waiting > 0 { "needs" } else { "answer" };
                    let what = if waiting > 0 {
                        format!("{name} has {waiting} suggestion(s) for you")
                    } else {
                        title
                    };
                    alert(
                        &a,
                        json!({"kind": kind, "what": what, "path": path, "agent": name, "ok": ok, "bot": true}),
                    );
                }
                Err(e) => {
                    let _ = notes::add(&a.cfg.home, "Inbox", "A bot run failed", &e.to_string());
                    bump(&a);
                }
            }
        });
        if let Err(e) = r {
            *WORKING.lock().unwrap() = None;
            let _ = notes::add(
                &a2.cfg.home,
                "Inbox",
                "A bot could not start",
                &e.to_string(),
            );
            bump(&a2);
        }
    });
    Ok(())
}

/// Bot jobs end on their own: when a job's agent finishes, its last screen is saved in Jobs/ and its space is
/// closed, so finished agents do not pile up. Jobs whose space is already gone are forgotten.
fn finish_bot_jobs(app: &Arc<App>, snap: &Value, finished: &[String]) {
    let store = bots::load(&app.cfg.state);
    let jobs = store["jobs"].as_array().cloned().unwrap_or_default();
    if jobs.is_empty() {
        return;
    }
    let alive: Vec<&str> = snap["tabs"]
        .as_array()
        .into_iter()
        .flatten()
        .flat_map(|t| t["panes"].as_array().into_iter().flatten())
        .filter_map(|p| p["id"].as_str())
        .collect();
    let mut gone = Vec::new();
    for j in &jobs {
        let pane = j["pane"].as_str().unwrap_or("");
        if !alive.contains(&pane) {
            gone.push(pane.to_string());
        } else if finished.iter().any(|f| f == pane)
            || settled(snap, pane, j["at"].as_u64().unwrap_or(0))
        {
            let text = herdr::read(pane, 400, false)
                .map(|t| herdr::transcript(&tasks::plain(&t)))
                .unwrap_or_default();
            let title = format!(
                "{} job: {}",
                j["bot"].as_str().unwrap_or("bot"),
                j["why"]
                    .as_str()
                    .unwrap_or("")
                    .chars()
                    .take(60)
                    .collect::<String>()
            );
            if notes::add(
                &app.cfg.home,
                "Jobs",
                &title,
                &format!(
                    "~~~text
{}
~~~
",
                    text.trim_end()
                ),
            )
            .is_ok()
                && herdr::close_space(pane).is_ok()
            {
                gone.push(pane.to_string());
            }
        }
    }
    if !gone.is_empty() {
        let _ = bots::change(&app.cfg.state, |v| {
            if let Some(l) = v["jobs"].as_array_mut() {
                l.retain(|j| !gone.iter().any(|g| j["pane"] == g.as_str()));
            }
            Ok(())
        });
        bump(app);
    }
}

/// A job already finished before Mindbook looked (for example across a restart): done or idle, started over 3 minutes ago.
fn settled(snap: &Value, pane: &str, at: u64) -> bool {
    bots::now().saturating_sub(at) > 180
        && snap["tabs"]
            .as_array()
            .into_iter()
            .flatten()
            .flat_map(|t| t["panes"].as_array().into_iter().flatten())
            .any(|p| p["id"] == pane && matches!(p["status"].as_str(), Some("done" | "idle")))
}

/// Bots for the page and the phone: settings, state, last runs, and the suggestions waiting for a yes.
fn bots_view(app: &App) -> Value {
    let store = bots::load(&app.cfg.state);
    let busy = working();
    let off = bots::offset();
    let waiting: Vec<Value> = store["suggestions"]
        .as_array()
        .into_iter()
        .flatten()
        .filter(|s| s["state"] == "waiting")
        .cloned()
        .collect();
    let list: Vec<Value> = store["bots"]
        .as_object()
        .into_iter()
        .flatten()
        .map(|(id, b)| {
            let mut b = b.clone();
            let n = waiting.iter().filter(|s| s["bot"] == id.as_str()).count();
            b["id"] = json!(id);
            b["waiting"] = json!(n);
            b["state"] = json!(if busy.as_deref() == Some(id) {
                "working"
            } else if b["on"] != true {
                "paused"
            } else if n > 0 {
                "needs"
            } else {
                "idle"
            });
            b["folder"] = json!(bots::folder(&b));
            // The next moment it will wake: the next slot after now (looked up a day at a time, a week at most).
            let now = bots::now();
            let next = (1..=8 * 24).map(|h| now + h * 3600).find_map(|t| {
                bots::slot(
                    b["every"].as_str().unwrap_or(""),
                    b["at"].as_str().unwrap_or(""),
                    b["day"].as_u64().unwrap_or(0),
                    t,
                    off,
                )
                .filter(|s| *s > now)
            });
            b["next"] = json!(next);
            b
        })
        .collect();
    let kinds: Vec<Value> = bots::KINDS
        .iter()
        .map(
            |k| json!({"id": k.id, "name": k.name, "blurb": k.blurb, "every": k.every, "at": k.at}),
        )
        .collect();
    json!({"bots": list, "kinds": kinds, "suggestions": waiting, "tools": tasks::available(), "working": busy, "archive": bots::archive_dir()})
}

/// Loopback, Tailscale IPv4 (100.64.0.0/10) or Tailscale IPv6 (fd7a:115c:a1e0::/48). Never a LAN or public address.
pub fn allowed(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => v.is_loopback() || (v.octets()[0] == 100 && v.octets()[1] & 0xC0 == 64),
        IpAddr::V6(v) => v.is_loopback() || v.segments()[..3] == [0xfd7a, 0x115c, 0xa1e0],
    }
}

pub fn serve(cfg: Config, extra: &[String]) -> io::Result<()> {
    let token = cfg.token()?;
    let app = Arc::new(App {
        cfg,
        token,
        changes: Mutex::new(0),
        changed: Condvar::new(),
        writing: Mutex::new(()),
        update: Mutex::new(None),
        term: Mutex::new(Value::Null),
        watch: Mutex::new(herdr::Watch::default()),
    });
    // Watch Herdr: keeps the picture fresh for every screen and turns state changes into alerts. Costs ~2 ms per look.
    if crate::config::on_path("herdr") {
        let w = app.clone();
        thread::spawn(move || {
            let mut handled = 0;
            loop {
                if let Ok(snap) = herdr::snapshot() {
                    let added = w.watch.lock().unwrap().update(&snap, now_secs());
                    let done: Vec<String> = {
                        let watch = w.watch.lock().unwrap();
                        let new = watch.since(handled);
                        handled = watch.seq;
                        new.iter()
                            .filter(|e| e["kind"] == "finished")
                            .filter_map(|e| e["pane"].as_str().map(String::from))
                            .collect()
                    };
                    finish_bot_jobs(&w, &snap, &done);
                    *w.term.lock().unwrap() = snap;
                    if added {
                        bump(&w);
                    }
                }
                thread::sleep(Duration::from_secs(2));
            }
        });
    }
    // Policy review: listed folders are looked at every 10 minutes; a settled change gets one read-only review.
    let rv = app.clone();
    thread::spawn(move || {
        let conf = std::path::PathBuf::from(std::env::var_os("HOME").unwrap_or_default())
            .join(".config/mindbook/review");
        let mut seen: HashMap<std::path::PathBuf, String> = HashMap::new();
        loop {
            let every = std::env::var("MINDBOOK_REVIEW_SECS")
                .ok()
                .and_then(|s| s.parse().ok())
                .unwrap_or(600);
            thread::sleep(Duration::from_secs(every));
            let mut state = crate::review::load(&rv.cfg.state);
            for (dir, tool) in crate::review::watched(&conf) {
                let key = dir.display().to_string();
                let fp = crate::review::fingerprint(&dir);
                let head = fp.split(' ').next().unwrap_or("").to_string();
                if state[&key].is_null() {
                    state[&key] = json!({"fp": fp, "head": head}); // first look: where it stands now
                } else if let Some(change) = crate::review::decide(
                    &state[&key],
                    seen.get(&dir).map(String::as_str),
                    &fp,
                    &dir,
                ) {
                    state[&key] = json!({"fp": fp, "head": head});
                    let (a, name) = (
                        rv.clone(),
                        dir.file_name()
                            .map(|n| n.to_string_lossy().into_owned())
                            .unwrap_or_default(),
                    );
                    let prompt = format!("{}{change}", crate::review::PROMPT);
                    let _ = tasks::start(&tool, &dir, &prompt, move |rec| {
                        let title = format!("Policy review: {name}");
                        let path = notes::add(
                            &a.cfg.home,
                            "Inbox",
                            &title,
                            rec["text"].as_str().unwrap_or(""),
                        )
                        .unwrap_or_default();
                        alert(
                            &a,
                            json!({"kind": "answer", "what": title, "path": path, "agent": rec["tool"], "ok": rec["ok"]}),
                        );
                    });
                }
                seen.insert(dir, fp);
            }
            let _ = crate::review::save(&rv.cfg.state, &state);
        }
    });
    // Daily encrypted backup, only once the owner listed clouds in ~/.config/mindbook/backup. Failures go to the Inbox.
    let b = app.clone();
    thread::spawn(move || {
        let conf = std::path::PathBuf::from(std::env::var_os("HOME").unwrap_or_default())
            .join(".config/mindbook/backup");
        loop {
            thread::sleep(Duration::from_secs(15 * 60));
            if crate::backup::remotes(&conf).is_empty() || !backup_due(&b.cfg.state) {
                continue;
            }
            match crate::backup::run(&b.cfg.home, &b.cfg.state, &conf) {
                Ok(r) if r.failed.is_empty() => {}
                Ok(r) => {
                    let why: Vec<String> = r
                        .failed
                        .iter()
                        .map(|(c, w)| format!("- {c}: {w}"))
                        .collect();
                    let _ = notes::add(
                        &b.cfg.home,
                        "Inbox",
                        "Backup not copied everywhere",
                        &why.join("\n"),
                    );
                    bump(&b);
                }
                Err(e) => {
                    let _ = notes::add(&b.cfg.home, "Inbox", "Backup failed", &e.to_string());
                    bump(&b);
                }
            }
        }
    });
    // Bots: once a minute, start the first one that is due (one at a time). Their reports go to the Inbox.
    let sched = app.clone();
    thread::spawn(move || {
        thread::sleep(Duration::from_secs(90));
        loop {
            let off = bots::offset();
            let store = bots::load(&sched.cfg.state);
            let due = store["bots"].as_object().and_then(|m| {
                m.iter()
                    .find(|(_, b)| bots::due(b, bots::now(), off))
                    .map(|(id, _)| id.clone())
            });
            if let Some(id) = due {
                let _ = start_bot(&sched, &id);
            }
            thread::sleep(Duration::from_secs(60));
        }
    });
    // Tell, never install: at most one check a day; the user runs `mindbook update`.
    let checker = app.clone();
    thread::spawn(move || {
        thread::sleep(Duration::from_secs(60));
        loop {
            if let Some(v) = crate::update::latest()
                .filter(|v| crate::update::newer(v, env!("CARGO_PKG_VERSION")))
            {
                eprintln!("mindbook: Mindbook {v} is available; run: mindbook update");
                *checker.update.lock().unwrap() = Some(v);
            }
            thread::sleep(Duration::from_secs(24 * 3600));
        }
    });
    let port = app.cfg.port;
    let mut addrs = vec![format!("127.0.0.1:{port}")];
    addrs.extend(extra.iter().cloned());
    let mut threads = Vec::new();
    for addr in addrs {
        threads.push(listen(&app, &addr)?);
    }
    if extra.is_empty() {
        // Reachable from your other devices over Tailscale, never from the local network or the internet.
        // Tailscale may come up after Mindbook (at login), so keep looking until its address can be used.
        let app = app.clone();
        threads.push(thread::spawn(move || {
            loop {
                if let Some(ip) = crate::config::tailscale_ip()
                    && listen(&app, &format!("{ip}:{port}")).is_ok()
                {
                    return;
                }
                thread::sleep(std::time::Duration::from_secs(15));
            }
        }));
    }
    for t in threads {
        let _ = t.join();
    }
    Ok(())
}

/// Bind one allowed address and answer it on its own thread.
fn listen(app: &Arc<App>, addr: &str) -> io::Result<thread::JoinHandle<()>> {
    let listener = TcpListener::bind(addr)?;
    if !allowed(listener.local_addr()?.ip()) {
        return Err(io::Error::other(format!(
            "{addr}: only loopback or Tailscale addresses"
        )));
    }
    eprintln!("mindbook: listening on http://{addr}");
    let app = app.clone();
    Ok(thread::spawn(move || {
        for stream in listener.incoming().flatten() {
            let app = app.clone();
            thread::spawn(move || {
                let _ = handle(&app, stream); // a client that hangs up mid-request only ends its own thread
            });
        }
    }))
}

struct Req {
    method: String,
    path: String,
    query: HashMap<String, String>,
    auth: String,
    body: Vec<u8>,
}

fn decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match b[i] {
            b'+' => out.push(b' '),
            b'%' if i + 2 < b.len() => {
                let digit = |x: u8| (x as char).to_digit(16);
                match (digit(b[i + 1]), digit(b[i + 2])) {
                    (Some(h), Some(l)) => {
                        out.push((h * 16 + l) as u8);
                        i += 2;
                    }
                    _ => out.push(b'%'),
                }
            }
            c => out.push(c),
        }
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn read_req(stream: &TcpStream) -> io::Result<Req> {
    stream.set_read_timeout(Some(Duration::from_secs(30)))?;
    let mut r = BufReader::new(stream);
    let mut line = String::new();
    r.read_line(&mut line)?;
    let mut it = line.split_whitespace();
    let (method, target) = (
        it.next().unwrap_or("").to_string(),
        it.next().unwrap_or("/"),
    );
    let (path, qs) = target.split_once('?').unwrap_or((target, ""));
    let query = qs
        .split('&')
        .filter_map(|kv| kv.split_once('='))
        .map(|(k, v)| (decode(k), decode(v)))
        .collect();
    let (mut len, mut auth) = (0usize, String::new());
    loop {
        let mut h = String::new();
        if r.read_line(&mut h)? == 0 || h.trim().is_empty() {
            break;
        }
        if let Some((k, v)) = h.split_once(':') {
            match k.trim().to_ascii_lowercase().as_str() {
                "content-length" => len = v.trim().parse().unwrap_or(0),
                "authorization" => auth = v.trim().trim_start_matches("Bearer ").to_string(),
                _ => {}
            }
        }
    }
    if len > 8 << 20 {
        return Err(io::Error::other("body too large"));
    }
    let mut body = vec![0; len];
    r.read_exact(&mut body)?;
    Ok(Req {
        method,
        path: decode(path),
        query,
        auth,
        body,
    })
}

fn reply(mut s: &TcpStream, code: u16, kind: &str, body: &[u8]) -> io::Result<()> {
    let reason = match code {
        200 => "OK",
        401 => "Unauthorized",
        404 => "Not Found",
        409 => "Conflict",
        _ => "Error",
    };
    write!(
        s,
        "HTTP/1.1 {code} {reason}\r\nContent-Type: {kind}\r\nContent-Length: {}\r\nConnection: close\r\nCache-Control: no-store\r\n\
         X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\n\
         Content-Security-Policy: default-src 'self'; img-src 'self' data: blob:; style-src 'self'; script-src 'self'; frame-ancestors 'none'; form-action 'none'\r\n\r\n",
        body.len()
    )?;
    s.write_all(body)
}

fn same(a: &str, b: &str) -> bool {
    a.len() == b.len()
        && a.bytes()
            .zip(b.bytes())
            .fold(0, |acc, (x, y)| acc | (x ^ y))
            == 0
}

fn handle(app: &Arc<App>, stream: TcpStream) -> io::Result<()> {
    let req = read_req(&stream)?;
    if let Some((_, kind, body)) = PAGE.iter().find(|(p, _, _)| *p == req.path) {
        return reply(&stream, 200, kind, body.as_bytes());
    }
    if !req.path.starts_with("/api/") {
        return reply(&stream, 404, "text/plain", b"not found");
    }
    if !same(&req.auth, &app.token) {
        return reply(
            &stream,
            401,
            "application/json",
            br#"{"error":"open Mindbook from its launcher or the link it prints"}"#,
        );
    }
    match api(app, &req) {
        Ok(Reply::Json(v)) => reply(&stream, 200, "application/json", v.to_string().as_bytes()),
        Ok(Reply::Raw(b)) => reply(&stream, 200, "text/plain; charset=utf-8", &b),
        Err(e) => {
            let code = if e.kind() == io::ErrorKind::NotFound {
                404
            } else if e.to_string().contains("changed since") {
                409
            } else {
                400
            };
            reply(
                &stream,
                code,
                "application/json",
                json!({"error": e.to_string()}).to_string().as_bytes(),
            )
        }
    }
}

enum Reply {
    Json(Value),
    Raw(Vec<u8>),
}

fn bump(app: &App) {
    *app.changes.lock().unwrap() += 1;
    app.changed.notify_all();
}

/// Inbox notes may also be written by `mindbook notify` without the server, so the change mark includes the Inbox folder.
fn mark(app: &App) -> String {
    let inbox = fs::read_dir(app.cfg.home.join("Inbox")).map(|d| {
        d.flatten()
            .filter_map(|e| {
                e.metadata()
                    .ok()?
                    .modified()
                    .ok()?
                    .duration_since(UNIX_EPOCH)
                    .ok()
            })
            .fold((0u64, 0u128), |(n, t), m| (n + 1, t.max(m.as_nanos())))
    });
    let (n, t) = inbox.unwrap_or_default();
    format!("{}-{n}-{t}", app.changes.lock().unwrap())
}

fn q<'a>(req: &'a Req, k: &str) -> &'a str {
    req.query.get(k).map_or("", String::as_str)
}

fn api(app: &Arc<App>, req: &Req) -> io::Result<Reply> {
    let home = &app.cfg.home;
    let body =
        || -> io::Result<Value> { serde_json::from_slice(&req.body).map_err(io::Error::other) };
    Ok(match (req.method.as_str(), req.path.as_str()) {
        ("GET", "/api/info") => Reply::Json(json!({
            "name": "Mindbook", "version": env!("CARGO_PKG_VERSION"), "home": home,
            "roots": app.cfg.roots.iter().map(|(k, _)| k).collect::<Vec<_>>(), "mark": mark(app),
            "update": *app.update.lock().unwrap(),
        })),
        ("GET", "/api/files") => Reply::Json(
            notes::list(home)?.iter().map(|e| json!({"path": e.path, "title": e.title, "size": e.size, "mtime": e.mtime, "sha": e.sha})).collect(),
        ),
        ("GET", "/api/file") => Reply::Raw(fs::read(notes::resolve(home, q(req, "path"))?)?),
        ("PUT" | "DELETE", "/api/file") if organize::add_only(q(req, "path")) && !(req.method == "PUT" && q(req, "base").is_empty()) => {
            return Err(io::Error::other("Memory is add-only: write a new memory instead of changing or deleting one"));
        }
        ("PUT", "/api/file") => {
            let _one = app.writing.lock().unwrap();
            let saved = notes::write(home, q(req, "path"), &req.body, q(req, "base"))?;
            bump(app);
            Reply::Json(json!({"sha": saved.sha, "conflict": saved.conflict}))
        }
        ("DELETE", "/api/file") => {
            let _one = app.writing.lock().unwrap();
            notes::remove(home, q(req, "path"), q(req, "base"))?;
            bump(app);
            Reply::Json(json!({"ok": true}))
        }
        ("POST", "/api/add") => {
            let b = body()?;
            let s = |k: &str| b[k].as_str().unwrap_or("").to_string();
            let folder = if s("folder").is_empty() { "Notes".into() } else { s("folder") };
            let path = notes::add(home, &folder, &s("title"), &s("text"))?;
            bump(app);
            Reply::Json(json!({"path": path}))
        }
        ("GET", "/api/search") => {
            let scope = if q(req, "scope") == "notes" { &[][..] } else { &app.cfg.roots[..] };
            Reply::Json(Value::Array(search::search(q(req, "q"), home, scope, 80)?))
        }
        ("GET", "/api/excerpt") => {
            Reply::Raw(search::excerpt(&app.cfg.roots, q(req, "root"), q(req, "path"), q(req, "line").parse().unwrap_or(0))?.into_bytes())
        }
        ("GET", "/api/tree") => Reply::Json(Value::Array(search::tree(&app.cfg.roots, q(req, "root"), q(req, "path"))?)),
        ("GET", "/api/read") => Reply::Raw(search::read(&app.cfg.roots, q(req, "root"), q(req, "path"))?),
        // Terminals and agents (Herdr)
        ("GET", "/api/term") => {
            let mut t = app.term.lock().unwrap().clone();
            if t.is_null() {
                t = herdr::snapshot()?;
            }
            t["seq"] = json!(app.watch.lock().unwrap().seq);
            Reply::Json(t)
        }
        ("GET", "/api/pane") => {
            let lines = q(req, "lines").parse().unwrap_or(200);
            Reply::Raw(herdr::read(q(req, "id"), lines, q(req, "ansi") == "1")?.into_bytes())
        }
        ("POST", "/api/keys") => {
            let b = body()?;
            let keys: Vec<&str> = b["keys"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
            herdr::keys(b["pane"].as_str().unwrap_or(""), &keys)?;
            Reply::Json(json!({"ok": true}))
        }
        ("POST", "/api/type") => {
            let b = body()?;
            herdr::type_text(b["pane"].as_str().unwrap_or(""), b["text"].as_str().unwrap_or(""), b["enter"].as_bool().unwrap_or(true))?;
            Reply::Json(json!({"ok": true}))
        }
        ("POST", "/api/start") => {
            let b = body()?;
            let s = |k: &str| b[k].as_str().unwrap_or("").to_string();
            let cwd = organize::inside_home(&s("cwd"))?;
            Reply::Json(herdr::start(&s("space"), &cwd.to_string_lossy(), &s("kind"), &s("label"), &s("prompt"))?)
        }
        ("POST", "/api/close") => {
            herdr::close_tab(body()?["tab"].as_str().unwrap_or(""))?;
            Reply::Json(json!({"ok": true}))
        }
        ("POST", "/api/finish") => {
            // Job lifecycle: keep the agent's last screen as a note in Jobs/, then close its tab.
            let b = body()?;
            let (pane, tab) = (b["pane"].as_str().unwrap_or(""), b["tab"].as_str().unwrap_or(""));
            let text = herdr::transcript(&tasks::plain(&herdr::read(pane, 400, false)?));
            let title = b["title"].as_str().filter(|t| !t.trim().is_empty()).unwrap_or("Finished job");
            let path = notes::add(home, "Jobs", title, &format!("~~~text
{}
~~~
", text.trim_end()))?;
            if b["close"].as_bool().unwrap_or(true) {
                herdr::close_tab(tab)?;
            }
            bump(app);
            Reply::Json(json!({"path": path}))
        }
        // Phones on 0.3 answer agents and list them through the old calls.
        ("POST", "/api/agent") => {
            let b = body()?;
            herdr::type_text(b["pane"].as_str().unwrap_or(""), b["text"].as_str().unwrap_or(""), true)?;
            Reply::Json(json!({"ok": true}))
        }
        ("GET", "/api/events") => Reply::Json(Value::Array(app.watch.lock().unwrap().since(q(req, "since").parse().unwrap_or(0)))),
        ("GET", "/api/tools") => Reply::Json(json!({
            "tasks": tasks::available(), "agents": herdr::KINDS.iter().filter(|k| crate::config::on_path(k)).collect::<Vec<_>>(),
            "home": std::env::var("HOME").unwrap_or_default(),
        })),
        ("POST", "/api/task") => {
            let b = body()?;
            let cwd = organize::inside_home(b["cwd"].as_str().unwrap_or("~"))?;
            let a = app.clone();
            let started = tasks::start(b["tool"].as_str().unwrap_or(""), &cwd, b["prompt"].as_str().unwrap_or(""), move |rec| {
                let title = format!("Answer: {}", rec["title"].as_str().unwrap_or("task"));
                let path = notes::add(&a.cfg.home, "Inbox", &title, rec["text"].as_str().unwrap_or("")).unwrap_or_default();
                alert(&a, json!({"kind": "answer", "what": title, "path": path, "agent": rec["tool"], "ok": rec["ok"]}));
            })?;
            Reply::Json(started)
        }
        // Bots: list, make, change, run now, remove; and the owner's yes or no to a suggestion
        ("GET", "/api/bots") => Reply::Json(bots_view(app)),
        ("POST", "/api/bot") => {
            let b = body()?;
            let id = b["id"].as_str().unwrap_or("").to_string();
            if let Some(kind) = b["make"].as_str() {
                let folders: Vec<String> = b["folders"].as_array().into_iter().flatten().filter_map(|f| f.as_str().map(String::from)).collect();
                let id = bots::make(home, &app.cfg.state, kind, b["name"].as_str().unwrap_or(""), &folders, b["tool"].as_str().unwrap_or(""))?;
                bump(app);
                return Ok(Reply::Json(json!({"id": id})));
            }
            if b["run"] == true {
                start_bot(app, &id)?;
                return Ok(Reply::Json(json!({"started": true})));
            }
            bots::change(&app.cfg.state, |v| {
                if !v["bots"][&id].is_object() {
                    return Err(io::Error::new(io::ErrorKind::NotFound, "no such bot"));
                }
                if b["remove"] == true {
                    v["bots"].as_object_mut().map(|m| m.remove(&id));
                    return Ok(());
                }
                if let Some(m) = b["model"].as_str() {
                    tasks::model_args("", m)?;
                }
                for k in ["on", "every", "at", "day", "tool", "model", "auto"] {
                    if !b[k].is_null() {
                        v["bots"][&id][k] = b[k].clone();
                    }
                }
                let bot = &v["bots"][&id];
                if bots::slot(bot["every"].as_str().unwrap_or(""), bot["at"].as_str().unwrap_or(""), 0, bots::now(), 0).is_none() {
                    return Err(io::Error::other("schedule: hourly, daily, weekdays or weekly, at HH:MM"));
                }
                Ok(())
            })?;
            bump(app);
            Reply::Json(json!({"ok": true}))
        }
        ("POST", "/api/suggestion") => {
            let b = body()?;
            let n = b["id"].as_u64().unwrap_or(0);
            let yes = b["approve"] == true;
            // Take it out of "waiting" first, so two taps (page and phone) never act twice.
            let s = bots::change(&app.cfg.state, |v| {
                let s = v["suggestions"].as_array_mut().into_iter().flatten().find(|s| s["id"] == n && s["state"] == "waiting")
                    .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "already answered"))?;
                s["state"] = json!(if yes { "doing" } else { "dismissed" });
                Ok(s.clone())
            })?;
            let bot = bots::load(&app.cfg.state)["bots"][s["bot"].as_str().unwrap_or("")].clone();
            let tool = bot["tool"].as_str().unwrap_or("claude").to_string();
            let model = bot["model"].as_str().unwrap_or("").to_string();
            let result = if yes {
                bots::recheck(home, &app.cfg.state, &s).and_then(|_| bots::act(&s, &app.cfg.state, &bots::archive_dir(), &tool, &model))
            } else {
                Ok("Dismissed".into())
            };
            let (state, text) = match &result {
                Ok(t) => (if yes { "done" } else { "dismissed" }, t.clone()),
                Err(e) => ("failed", e.to_string()),
            };
            bots::change(&app.cfg.state, |v| {
                if let Some(s) = v["suggestions"].as_array_mut().into_iter().flatten().find(|s| s["id"] == n) {
                    s["state"] = json!(state);
                    s["result"] = json!(text);
                }
                Ok(())
            })?;
            bump(app);
            Reply::Json(json!({"state": state, "result": text}))
        }
        // Organizer: what an agent changed, files near it, open to-dos, add-only memory
        ("GET", "/api/changes") => Reply::Json(organize::changes(&organize::inside_home(q(req, "cwd"))?)?),
        ("GET", "/api/dir") => Reply::Json(organize::dir(&organize::inside_home(q(req, "path"))?)?),
        ("GET", "/api/cat") => Reply::Raw(organize::cat(&organize::inside_home(q(req, "path"))?)?),
        ("GET", "/api/todo") => Reply::Json(organize::todos(home)?),
        ("POST", "/api/todo") => {
            let b = body()?;
            let _one = app.writing.lock().unwrap();
            organize::tick(home, b["path"].as_str().unwrap_or(""), b["line"].as_u64().unwrap_or(0) as usize, b["done"].as_bool().unwrap_or(true))?;
            bump(app);
            Reply::Json(json!({"ok": true}))
        }
        ("POST", "/api/remember") => {
            let b = body()?;
            let path = notes::add(home, "Memory", b["title"].as_str().unwrap_or("Memory"), b["text"].as_str().unwrap_or(""))?;
            bump(app);
            Reply::Json(json!({"path": path}))
        }
        ("GET", "/api/wait") => {
            // Long-poll: answer as soon as something changed, or after 25 s. Checks once a second only while a phone waits.
            let since = q(req, "since");
            let end = Instant::now() + Duration::from_secs(25);
            let mut now = mark(app);
            while now == since && Instant::now() < end {
                let guard = app.changes.lock().unwrap();
                drop(app.changed.wait_timeout(guard, Duration::from_secs(1)).unwrap());
                now = mark(app);
            }
            Reply::Json(json!({"mark": now}))
        }
        _ => return Err(io::Error::new(io::ErrorKind::NotFound, "no such call")),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_loopback_and_tailscale_may_listen() {
        for ok in [
            "127.0.0.1",
            "::1",
            "100.64.0.1",
            "100.127.255.254",
            "fd7a:115c:a1e0::1",
        ] {
            assert!(allowed(ok.parse().unwrap()), "{ok}");
        }
        for no in [
            "0.0.0.0",
            "192.168.1.5",
            "10.0.0.7",
            "100.128.0.1",
            "100.63.0.1",
            "::",
            "fd00::1",
        ] {
            assert!(!allowed(no.parse().unwrap()), "{no}");
        }
        assert_eq!(decode("a%2Fb+c%"), "a/b c%");
        assert!(same("abc", "abc") && !same("abc", "abd") && !same("abc", "ab"));
    }
}
