//! A small HTTP server for the browser page and the phone app. Loopback, or a Tailscale address; every API call needs the token.
use crate::{agents, config::Config, notes, search};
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

fn handle(app: &App, stream: TcpStream) -> io::Result<()> {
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

fn api(app: &App, req: &Req) -> io::Result<Reply> {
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
        ("GET", "/api/agents") => Reply::Json(agents::list()?),
        ("GET", "/api/agent") => Reply::Raw(agents::read(q(req, "pane"))?.into_bytes()),
        ("POST", "/api/agent") => {
            let b = body()?;
            agents::send(b["pane"].as_str().unwrap_or(""), b["text"].as_str().unwrap_or(""))?;
            Reply::Json(json!({"ok": true}))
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
