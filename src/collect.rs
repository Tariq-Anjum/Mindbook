//! What a bot looks at before it thinks: facts gathered by plain commands with time limits, so the agent
//! only reads and judges. Every command here only reads (no installs, no writes, no sudo).
use crate::bots::{folders, section};
use std::{
    collections::HashMap,
    fs,
    io::Read,
    path::{Path, PathBuf},
    process::{Command, Stdio},
    thread,
    time::{Duration, Instant, UNIX_EPOCH},
};

const MOST: usize = 40_000;

/// Run a command with a time limit; stdout and stderr together, at most 64 KB. Empty if it cannot start.
pub fn sh(cmd: &str, args: &[&str], cwd: Option<&Path>, secs: u64) -> String {
    let mut c = Command::new(cmd);
    c.args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    if let Some(d) = cwd {
        c.current_dir(d);
    }
    let Ok(mut child) = c.spawn() else {
        return String::new();
    };
    let (mut out, mut err) = (child.stdout.take().unwrap(), child.stderr.take().unwrap());
    let a = thread::spawn(move || {
        let mut s = Vec::new();
        let _ = out.by_ref().take(64 << 10).read_to_end(&mut s);
        s
    });
    let b = thread::spawn(move || {
        let mut s = Vec::new();
        let _ = err.by_ref().take(16 << 10).read_to_end(&mut s);
        s
    });
    let end = Instant::now() + Duration::from_secs(secs);
    loop {
        match child.try_wait() {
            Ok(Some(_)) => break,
            Ok(None) if Instant::now() > end => {
                let _ = child.kill();
                let _ = child.wait();
                break;
            }
            Ok(None) => thread::sleep(Duration::from_millis(100)),
            Err(_) => break,
        }
    }
    let mut s = a.join().unwrap_or_default();
    s.extend(b.join().unwrap_or_default());
    String::from_utf8_lossy(&s).into_owned()
}

fn on(cmd: &str) -> bool {
    crate::config::on_path(cmd)
}

fn block(title: &str, body: &str) -> String {
    let body = body.trim();
    if body.is_empty() {
        format!("### {title}\n(nothing)\n\n")
    } else {
        format!("### {title}\n{body}\n\n")
    }
}

fn first_lines(s: &str, n: usize) -> String {
    let lines: Vec<&str> = s.lines().filter(|l| !l.trim().is_empty()).collect();
    let mut out = lines.iter().take(n).copied().collect::<Vec<_>>().join("\n");
    if lines.len() > n {
        out.push_str(&format!("\n... and {} more", lines.len() - n));
    }
    out
}

fn cap(mut s: String) -> String {
    if s.len() > MOST {
        let mut cut = MOST;
        while !s.is_char_boundary(cut) {
            cut -= 1;
        }
        s.truncate(cut);
        s.push_str("\n... (cut: too long)");
    }
    s
}

/// The facts for one kind of bot, and new feed item ids it has now seen.
pub fn facts(kind: &str, soul: &str, since: u64, seen: &[String]) -> (String, Vec<String>) {
    let hours = if since == 0 {
        24
    } else {
        (crate::bots::now().saturating_sub(since) / 3600).clamp(1, 24 * 8)
    };
    let dirs = folders(soul);
    match kind {
        "watcher" | "updater" => (cap(projects(&dirs, hours)), vec![]),
        "keeper" => (cap(system()), vec![]),
        "tidy" => (cap(tidy(&dirs)), vec![]),
        "scout" => {
            let (s, new) = news(soul, &dirs, seen);
            (cap(s), new)
        }
        _ => (
            format!(
                "Folders: {}\n",
                dirs.iter()
                    .map(|d| d.display().to_string())
                    .collect::<Vec<_>>()
                    .join(", ")
            ),
            vec![],
        ),
    }
}

/// Git repositories in the folders: the folder itself, or up to two levels below it (at most 40).
pub fn repos(dirs: &[PathBuf]) -> Vec<PathBuf> {
    let mut out = Vec::new();
    fn visit(d: &Path, depth: u8, out: &mut Vec<PathBuf>) {
        if out.len() >= 40 {
            return;
        }
        if d.join(".git").exists() {
            out.push(d.to_path_buf());
            return;
        }
        if depth == 0 {
            return;
        }
        let Ok(rd) = fs::read_dir(d) else { return };
        let mut kids: Vec<PathBuf> = rd
            .flatten()
            .filter(|e| e.file_type().is_ok_and(|t| t.is_dir()))
            .filter(|e| !e.file_name().to_string_lossy().starts_with('.'))
            .map(|e| e.path())
            .collect();
        kids.sort();
        for k in kids {
            visit(&k, depth - 1, out);
        }
    }
    for d in dirs {
        visit(d, 2, &mut out);
    }
    out.dedup();
    out
}

fn projects(dirs: &[PathBuf], hours: u64) -> String {
    let git = |d: &Path, a: &[&str]| {
        sh(
            "git",
            &[&["-C", &d.display().to_string()][..], a].concat(),
            None,
            20,
        )
    };
    let mut s = String::from("## Projects\n");
    let list = repos(dirs);
    if list.is_empty() {
        s.push_str("No git projects found in the folders.\n");
    }
    for d in &list {
        let name = d
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default();
        let mut p = format!("Folder: {}\n", d.display());
        p.push_str(&format!(
            "Branch: {}",
            first_lines(&git(d, &["status", "-sb", "--porcelain"]), 12)
        ));
        p.push_str(&format!(
            "\nLast commit: {}",
            git(d, &["log", "-1", "--format=%cr: %s"]).trim()
        ));
        let remote = git(d, &["remote", "get-url", "origin"]);
        if on("gh") && remote.contains("github.com") {
            let runs = sh(
                "gh",
                &[
                    "run",
                    "list",
                    "-L",
                    "5",
                    "--json",
                    "conclusion,workflowName,headBranch,createdAt",
                    "--jq",
                    ".[] | \"\\(.createdAt) \\(.workflowName) \\(.headBranch): \\(.conclusion)\"",
                ],
                Some(d),
                25,
            );
            p.push_str(&format!(
                "\nGitHub checks (newest first):\n{}",
                first_lines(&runs, 5)
            ));
        }
        if d.join("Cargo.toml").exists() && on("cargo") {
            let up = sh("cargo", &["update", "--dry-run", "--verbose"], Some(d), 120);
            let lines: Vec<&str> = up
                .lines()
                .filter(|l| l.contains("Updating") || l.contains("available:"))
                .collect();
            p.push_str(&format!(
                "\nRust libraries with newer versions:\n{}",
                first_lines(&lines.join("\n"), 30)
            ));
        }
        if d.join("package.json").exists() && on("npm") {
            let out = sh("npm", &["outdated", "--json"], Some(d), 90);
            let v: serde_json::Value = serde_json::from_str(&out).unwrap_or_default();
            let lines: Vec<String> = v
                .as_object()
                .into_iter()
                .flatten()
                .map(|(k, x)| {
                    format!(
                        "{k}: {} -> wanted {}, latest {}",
                        x["current"].as_str().unwrap_or("not installed"),
                        x["wanted"].as_str().unwrap_or("?"),
                        x["latest"].as_str().unwrap_or("?")
                    )
                })
                .collect();
            p.push_str(&format!(
                "\nnpm packages with newer versions:\n{}",
                first_lines(&lines.join("\n"), 30)
            ));
        }
        for f in [
            "requirements.txt",
            "pyproject.toml",
            "build.gradle",
            "build.gradle.kts",
            "go.mod",
        ] {
            if d.join(f).exists() {
                p.push_str(&format!(
                    "\n{f}: present (not checked automatically; look only if it matters)"
                ));
            }
        }
        s.push_str(&block(&name, &p));
    }
    let since = format!("-{hours}h");
    s.push_str(&block(
        "Errors in your login session's log",
        &first_lines(
            &sh(
                "journalctl",
                &[
                    "--user",
                    "-p",
                    "err",
                    "--since",
                    &since,
                    "--no-pager",
                    "-o",
                    "short",
                    "-n",
                    "60",
                ],
                None,
                20,
            ),
            40,
        ),
    ));
    s
}

fn system() -> String {
    let mut s = String::from("## This computer\n");
    s.push_str(&block(
        "System",
        &format!(
            "{}{}",
            sh("uname", &["-sr"], None, 5),
            sh("uptime", &["-p"], None, 5)
        ),
    ));
    let running = sh("uname", &["-r"], None, 5).trim().to_string();
    if !running.is_empty()
        && Path::new("/usr/lib/modules").is_dir()
        && !Path::new("/usr/lib/modules").join(&running).exists()
    {
        s.push_str(&block(
            "Restart needed",
            "The running kernel was replaced by an update: a restart is needed to use the new one.",
        ));
    }
    if on("checkupdates") {
        let u = sh("checkupdates", &[], None, 180);
        s.push_str(&block(
            &format!(
                "System updates waiting: {}",
                u.lines().filter(|l| l.contains("->")).count()
            ),
            &first_lines(&u, 60),
        ));
    }
    for helper in ["yay", "paru"] {
        if on(helper) {
            let u = sh(helper, &["-Qua"], None, 180);
            s.push_str(&block(
                &format!(
                    "AUR updates waiting ({helper}): {}",
                    u.lines().filter(|l| l.contains("->")).count()
                ),
                &first_lines(&u, 30),
            ));
            break;
        }
    }
    if on("flatpak") {
        s.push_str(&block(
            "Flatpak updates waiting",
            &first_lines(
                &sh(
                    "flatpak",
                    &["remote-ls", "--updates", "--columns=application,version"],
                    None,
                    90,
                ),
                30,
            ),
        ));
    }
    if on("rustup") {
        s.push_str(&block(
            "Rust toolchains",
            &first_lines(&sh("rustup", &["check"], None, 60), 10),
        ));
    }
    s.push_str(&block(
        "Failed system services",
        &sh(
            "systemctl",
            &["--failed", "--no-legend", "--plain"],
            None,
            10,
        ),
    ));
    s.push_str(&block(
        "Failed services of your login",
        &sh(
            "systemctl",
            &["--user", "--failed", "--no-legend", "--plain"],
            None,
            10,
        ),
    ));
    s.push_str(&block(
        "Disks",
        &sh(
            "df",
            &[
                "-h",
                "--output=target,size,used,avail,pcent",
                "-x",
                "tmpfs",
                "-x",
                "devtmpfs",
                "-x",
                "efivarfs",
                "-x",
                "overlay",
            ],
            None,
            10,
        ),
    ));
    s.push_str(&block(
        "Errors since this start (system log)",
        &first_lines(
            &sh(
                "journalctl",
                &["-p", "err", "-b", "--no-pager", "-o", "short", "-n", "80"],
                None,
                20,
            ),
            50,
        ),
    ));
    s
}

/// Folders of build output: safe to bin when old, because they can be made again.
const BUILD: &[&str] = &[
    "target",
    "node_modules",
    "build",
    "dist",
    ".gradle",
    "__pycache__",
    ".venv",
    "venv",
    ".next",
    ".turbo",
    ".pytest_cache",
    ".mypy_cache",
    ".parcel-cache",
    "out",
];

/// Never looked into: container and snapshot storage belongs to its tools.
const SKIP: &[&str] = &[
    "overlay",
    "overlay-containers",
    "overlay-images",
    "snapshots",
    "lost+found",
];

fn tidy(dirs: &[PathBuf]) -> String {
    let now = crate::bots::now();
    let mut builds = Vec::new();
    let mut big = Vec::new();
    let mut by_size: HashMap<u64, Vec<PathBuf>> = HashMap::new();
    let mut count = 0usize;
    fn walk(
        d: &Path,
        depth: u8,
        count: &mut usize,
        builds: &mut Vec<PathBuf>,
        files: &mut Vec<(PathBuf, u64, u64)>,
    ) {
        if depth == 0 || *count > 300_000 {
            return;
        }
        let Ok(rd) = fs::read_dir(d) else { return };
        for e in rd.flatten() {
            *count += 1;
            let name = e.file_name().to_string_lossy().into_owned();
            let Ok(t) = e.file_type() else { continue };
            if t.is_symlink() {
                continue;
            }
            if t.is_dir() {
                if BUILD.contains(&name.as_str()) {
                    builds.push(e.path());
                } else if !name.starts_with('.') && !SKIP.contains(&name.as_str()) {
                    walk(&e.path(), depth - 1, count, builds, files);
                }
            } else if let Ok(m) = e.metadata()
                && m.len() >= 5 << 20
            {
                let age = m
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
                    .map_or(0, |d| d.as_secs());
                files.push((e.path(), m.len(), age));
            }
        }
    }
    let mut files = Vec::new();
    for d in dirs {
        walk(d, 8, &mut count, &mut builds, &mut files);
    }
    // Build folders: size and newest change, from du, 50 folders per call (at most 500 folders).
    let mut rows = Vec::new();
    for chunk in builds.chunks(50).take(10) {
        let mut args = vec![
            "-sk".to_string(),
            "--time".into(),
            "--time-style=+%s".into(),
        ];
        args.extend(chunk.iter().map(|b| b.display().to_string()));
        let refs: Vec<&str> = args.iter().map(String::as_str).collect();
        for line in sh("du", &refs, None, 180).lines() {
            let mut it = line.splitn(3, '\t');
            let kb: u64 = it.next().and_then(|x| x.trim().parse().ok()).unwrap_or(0);
            let t: u64 = it.next().and_then(|x| x.trim().parse().ok()).unwrap_or(now);
            if let Some(p) = it.next()
                && kb >= 50 * 1024
            {
                rows.push((kb, now.saturating_sub(t) / 86400, PathBuf::from(p)));
            }
        }
    }
    rows.sort_by_key(|r| std::cmp::Reverse(r.0));
    let build_text: Vec<String> = rows
        .iter()
        .map(|(kb, days, p)| {
            format!(
                "{}  {} MB, last changed {days} days ago",
                p.display(),
                kb / 1024
            )
        })
        .collect();
    for (p, len, t) in &files {
        let days = now.saturating_sub(*t) / 86400;
        if *len >= 200 << 20 && days >= 120 {
            big.push(format!(
                "{}  {} MB, untouched for {days} days",
                p.display(),
                len >> 20
            ));
        }
        by_size.entry(*len).or_default().push(p.clone());
    }
    // Duplicates: same size first, then the same SHA-256 (at most 150 files read).
    let mut dupes = Vec::new();
    let (mut read, mut read_bytes) = (0, 0u64);
    let mut groups: Vec<_> = by_size.into_iter().filter(|(_, v)| v.len() > 1).collect();
    groups.sort_by_key(|g| std::cmp::Reverse(g.0));
    for (len, paths) in groups {
        // Files over 2 GB are left out; in all at most 150 files and 8 GB are read.
        if len > 2 << 30 {
            continue;
        }
        if read > 150 || read_bytes > 8 << 30 {
            break;
        }
        let mut by_hash: HashMap<String, Vec<&PathBuf>> = HashMap::new();
        for p in &paths {
            read += 1;
            read_bytes += len;
            if let Some(h) = file_sha(p) {
                by_hash.entry(h).or_default().push(p);
            }
        }
        for same in by_hash.values().filter(|v| v.len() > 1) {
            dupes.push(format!(
                "{} MB each:\n{}",
                len >> 20,
                same.iter()
                    .map(|p| format!("  {}", p.display()))
                    .collect::<Vec<_>>()
                    .join("\n")
            ));
        }
    }
    let mut s = format!(
        "## Folders looked at\n{}\n({count} entries)\n\n",
        dirs.iter()
            .map(|d| d.display().to_string())
            .collect::<Vec<_>>()
            .join("\n")
    );
    s.push_str(&block(
        "Build output over 50 MB (can be rebuilt)",
        &first_lines(&build_text.join("\n"), 40),
    ));
    s.push_str(&block(
        "Big files untouched for 4 months or more",
        &first_lines(&big.join("\n"), 30),
    ));
    s.push_str(&block(
        "Duplicate files (same content)",
        &first_lines(&dupes.join("\n"), 60),
    ));
    s
}

/// SHA-256 of a file, read 1 MB at a time.
fn file_sha(p: &Path) -> Option<String> {
    use sha2::{Digest, Sha256};
    let mut f = fs::File::open(p).ok()?;
    let mut h = Sha256::new();
    let mut buf = vec![0u8; 1 << 20];
    loop {
        let n = f.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        h.update(&buf[..n]);
    }
    Some(crate::notes::hex(&h.finalize()))
}

/// One item of a feed: (id, title, link, date).
pub fn items(xml: &str) -> Vec<(String, String, String, String)> {
    let tag = |s: &str, name: &str| -> String {
        let open = format!("<{name}");
        let Some(i) = s.find(&open) else {
            return String::new();
        };
        let Some(gt) = s[i..].find('>') else {
            return String::new();
        };
        let head = &s[i..i + gt];
        if name == "link" && head.contains("href=") {
            let h = head.split("href=").nth(1).unwrap_or("");
            let q = h.chars().next().unwrap_or('"');
            return h
                .trim_start_matches(q)
                .split(q)
                .next()
                .unwrap_or("")
                .to_string();
        }
        let rest = &s[i + gt + 1..];
        let end = rest.find(&format!("</{name}>")).unwrap_or(0);
        let raw = rest[..end]
            .trim()
            .trim_start_matches("<![CDATA[")
            .trim_end_matches("]]>");
        let mut text = String::new();
        let mut inside = false;
        for c in raw.chars() {
            match c {
                '<' => inside = true,
                '>' => inside = false,
                c if !inside => text.push(c),
                _ => {}
            }
        }
        text.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .trim()
            .to_string()
    };
    let splitter = if xml.contains("<entry") {
        "<entry"
    } else {
        "<item"
    };
    xml.split(splitter)
        .skip(1)
        .take(60)
        .map(|chunk| {
            let title = tag(chunk, "title");
            let link = tag(chunk, "link");
            let date = [
                tag(chunk, "updated"),
                tag(chunk, "pubDate"),
                tag(chunk, "published"),
            ]
            .into_iter()
            .find(|d| !d.is_empty())
            .unwrap_or_default();
            let id = crate::notes::sha(format!("{link}{title}").as_bytes())[..16].to_string();
            (id, title, link, date)
        })
        .filter(|(_, t, l, _)| !t.is_empty() && !l.is_empty())
        .collect()
}

fn news(soul: &str, dirs: &[PathBuf], seen: &[String]) -> (String, Vec<String>) {
    let mut s = String::from("## The owner's projects\n");
    for r in repos(dirs).iter().take(30) {
        let name = r
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default();
        let about = fs::read_to_string(r.join("README.md")).unwrap_or_default();
        let line = about
            .lines()
            .map(str::trim)
            .find(|l| {
                !l.is_empty()
                    && !l.starts_with('#')
                    && !l.starts_with('<')
                    && !l.starts_with('!')
                    && !l.starts_with('[')
            })
            .unwrap_or("")
            .chars()
            .take(140)
            .collect::<String>();
        s.push_str(&format!("- {name}: {line}\n"));
    }
    s.push_str(&format!(
        "\n## Topics the owner cares about\n{}\n\n## New items since last time\n",
        section(soul, "Topics")
            .iter()
            .map(|t| format!("- {t}"))
            .collect::<Vec<_>>()
            .join("\n")
    ));
    let mut new = Vec::new();
    let mut failed = Vec::new();
    for url in section(soul, "Feeds")
        .iter()
        .filter(|u| u.starts_with("https://"))
        .take(40)
    {
        let Ok(body) = crate::update::fetch(url, 3 << 20, None) else {
            failed.push(url.clone());
            continue;
        };
        let xml = String::from_utf8_lossy(&body);
        let fresh: Vec<_> = items(&xml)
            .into_iter()
            .filter(|(id, ..)| !seen.contains(id) && !new.contains(id))
            .take(25)
            .collect();
        if fresh.is_empty() {
            continue;
        }
        s.push_str(&format!("### {url}\n"));
        for (id, title, link, date) in fresh {
            s.push_str(&format!("- {title} ({date}) {link}\n"));
            new.push(id);
        }
        s.push('\n');
    }
    if new.is_empty() {
        s.push_str("(no new items)\n");
    }
    if !failed.is_empty() {
        s.push_str(&format!(
            "\nFeeds that could not be read: {}\n",
            failed.join(", ")
        ));
    }
    (s, new)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn feeds_give_items_in_both_formats() {
        let rss = "<rss><channel><title>x</title><item><title>Rust 1.99 &amp; more</title><link>https://a/1</link><pubDate>Mon</pubDate></item><item><title><![CDATA[Two]]></title><link>https://a/2</link></item></channel></rss>";
        let it = items(rss);
        assert_eq!(it.len(), 2);
        assert_eq!(it[0].1, "Rust 1.99 & more");
        assert_eq!(it[0].2, "https://a/1");
        assert_eq!(it[1].1, "Two");
        let atom = "<feed><title>f</title><entry><title type=\"html\">v2.0</title><link rel=\"alternate\" href=\"https://g/r/2\"/><updated>2026-12-01</updated></entry></feed>";
        let it = items(atom);
        assert_eq!(it[0].1, "v2.0");
        assert_eq!(it[0].2, "https://g/r/2");
        assert_eq!(it[0].3, "2026-12-01");
    }

    #[test]
    fn commands_have_time_limits() {
        let t = Instant::now();
        assert_eq!(sh("sleep", &["5"], None, 1), "");
        assert!(t.elapsed() < Duration::from_secs(3));
        assert_eq!(sh("echo", &["hi"], None, 5), "hi\n");
        assert_eq!(sh("no-such-command-here", &[], None, 5), "");
    }

    #[test]
    fn tidy_finds_builds_and_duplicates() {
        let d = tempfile::tempdir().unwrap();
        let p = d.path();
        fs::create_dir_all(p.join("app/target/debug")).unwrap();
        fs::write(p.join("app/target/debug/big"), vec![1u8; 51 << 20]).unwrap();
        fs::write(p.join("a.iso"), vec![7u8; 6 << 20]).unwrap();
        fs::write(p.join("b.iso"), vec![7u8; 6 << 20]).unwrap();
        fs::create_dir_all(p.join("x/.git")).unwrap();
        let out = tidy(&[p.to_path_buf()]);
        assert!(out.contains("app/target"), "{out}");
        assert!(out.contains("a.iso") && out.contains("b.iso"), "{out}");
        assert_eq!(repos(&[p.to_path_buf()]), vec![p.join("x")]);
    }
}
