//! mindbook: the notebook for the owner and the agents.
use mindbook_lib::{
    backup, bots,
    config::{self, Config},
    herdr, notes, organize, review, search, server, tasks, update,
};
use std::{
    env, fs,
    io::{self, Read, Write},
    net::TcpStream,
    process::{Command, ExitCode, Stdio},
    thread,
    time::Duration,
};

const HELP: &str = "mindbook — notebook for you and your AI agents

  mindbook                 open the notebook in the browser (starts it if needed)
  mindbook serve [--listen ADDR]...
                           run the server (127.0.0.1:4142; extra ADDR only on Tailscale)
  mindbook search WORDS    search notes and the folders you share
  mindbook read PATH       print a note (PATH inside the notebook)
  mindbook add TITLE [TEXT|-]     new note in Notes/ (create-only; - reads stdin)
  mindbook notify TITLE [TEXT|-]  message the owner: new note in Inbox/, shown on the phone
  mindbook agents          list agents in Herdr: pane, kind, state, task
  mindbook ask TOOL WORDS  ask claude, codex, pi, opencode or agy once here; print only the answer
  mindbook remember TITLE [TEXT|-]  add a memory (Memory/ is add-only: never changed or deleted)
  mindbook todo            open to-dos (lines starting - [ ]) from all notes
  mindbook backup          encrypted (post-quantum) backup, copied to your clouds (rclone)
  mindbook restore FILE [DIR]     unpack a backup into a new folder
  mindbook review FOLDER [TOOL]   AI review of rule changes in FOLDER now (codex by default, read-only)
  mindbook bots            your bots, when they wake next, and suggestions waiting for your yes
  mindbook bot NAME        wake a bot now (its report arrives in the Inbox)
  mindbook bot NAME --facts       print what the bot would look at, without waking its agent
  mindbook url             print the private link for this computer
  mindbook pair            show a QR code that links your phone (needs Tailscale)
  mindbook status          is it running, where, and is there a newer version
  mindbook update          install the newest version from GitHub (goes back if it fails)
";

fn running(cfg: &Config) -> bool {
    TcpStream::connect_timeout(
        &([127, 0, 0, 1], cfg.port).into(),
        Duration::from_millis(300),
    )
    .is_ok()
}

/// The phone link as a QR code in the terminal (with qrencode), or as text to copy.
fn pair(cfg: &Config, out: &mut impl Write) -> io::Result<()> {
    let ip = config::tailscale_ip().ok_or_else(|| {
        io::Error::other(
            "your phone reaches this computer through Tailscale, and Tailscale is not connected here.\n\
             Install or connect it (bash install.sh --tailscale), then run: mindbook pair",
        )
    })?;
    let link = format!(
        "mindbook://pair?u=http://{ip}:{}&t={}",
        cfg.port,
        cfg.token()?
    );
    writeln!(
        out,
        "On the phone: open the camera and point it at this code, then open the link in Mindbook."
    )?;
    writeln!(
        out,
        "(The phone needs the Mindbook app and Tailscale, signed in to the same account.)\n"
    )?;
    out.flush()?;
    let shown = Command::new("qrencode")
        .args(["-t", "ansiutf8", &link])
        .status()
        .is_ok_and(|s| s.success());
    if !shown {
        writeln!(
            out,
            "No QR tool here (install qrencode to get one). Send this link to your phone instead:"
        )?;
    }
    writeln!(
        out,
        "\n{link}\n\nKeep it private: anyone with this link can read your notes."
    )
}

fn open(cfg: &Config) -> io::Result<()> {
    if !running(cfg) {
        let exe = env::current_exe()?;
        // The installed login service if there is one, else a transient user unit when systemd is there, so it shows in systemctl --user and stops cleanly.
        let installed = Command::new("systemctl")
            .args(["--user", "start", "mindbook.service"])
            .stderr(Stdio::null())
            .status()
            .is_ok_and(|s| s.success());
        let unit = if installed {
            Ok(std::process::ExitStatus::default())
        } else {
            Command::new("systemd-run")
                .args(["--user", "--unit=mindbook", "--collect", "--quiet"])
                .arg(&exe)
                .arg("serve")
                .status()
        };
        if !unit.is_ok_and(|s| s.success()) {
            Command::new(&exe)
                .arg("serve")
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .spawn()?;
        }
        for _ in 0..30 {
            if running(cfg) {
                break;
            }
            thread::sleep(Duration::from_millis(100));
        }
    }
    let url = cfg.url()?;
    let opener = if cfg!(target_os = "macos") {
        "open"
    } else if cfg!(windows) {
        "explorer"
    } else {
        "xdg-open"
    };
    Command::new(opener)
        .arg(&url)
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()?;
    Ok(())
}

fn text_arg(args: &[String]) -> io::Result<String> {
    match args.get(2).map(String::as_str) {
        Some("-") => {
            let mut s = String::new();
            io::stdin().read_to_string(&mut s)?;
            Ok(s)
        }
        _ => Ok(args.get(2..).map(|a| a.join(" ")).unwrap_or_default()),
    }
}

fn run(args: &[String]) -> io::Result<()> {
    let cfg = Config::load()?;
    let need = |n: usize| {
        if args.len() > n {
            Ok(())
        } else {
            Err(io::Error::other(HELP))
        }
    };
    let mut out = io::stdout().lock();
    match args.first().map(String::as_str) {
        None | Some("open") => open(&cfg)?,
        Some("serve") => {
            let extra: Vec<String> = args
                .windows(2)
                .filter(|w| w[0] == "--listen")
                .map(|w| w[1].clone())
                .collect();
            server::serve(cfg, &extra)?;
        }
        Some("search") => {
            need(1)?;
            for h in search::search(&args[1..].join(" "), &cfg.home, &cfg.roots, 40)? {
                writeln!(
                    out,
                    "{}:{}:{}  {}",
                    h["root"].as_str().unwrap_or(""),
                    h["path"].as_str().unwrap_or(""),
                    h["line"],
                    h["text"].as_str().unwrap_or("")
                )?;
            }
        }
        Some("read") => {
            need(1)?;
            out.write_all(&fs::read(notes::resolve(&cfg.home, &args[1])?)?)?;
        }
        Some(cmd @ ("add" | "notify")) => {
            need(1)?;
            let folder = if cmd == "add" { "Notes" } else { "Inbox" };
            let mut text = text_arg(args)?;
            if let (true, Ok(pane)) = (cmd == "notify", env::var("HERDR_PANE_ID")) {
                text.push_str(&format!("\n\n<!-- reply-to: {pane} -->"));
            }
            writeln!(out, "{}", notes::add(&cfg.home, folder, &args[1], &text)?)?;
        }
        Some("agents") => {
            let snap = herdr::snapshot()?;
            for t in snap["tabs"].as_array().into_iter().flatten() {
                for p in t["panes"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter(|p| p["agent"].is_string())
                {
                    writeln!(
                        out,
                        "{}  {}  {}  {}",
                        p["id"].as_str().unwrap_or(""),
                        p["agent"].as_str().unwrap_or(""),
                        p["status"].as_str().unwrap_or(""),
                        p["title"].as_str().or(t["label"].as_str()).unwrap_or("")
                    )?;
                }
            }
        }
        Some("remember") => {
            let title = args
                .get(1)
                .ok_or_else(|| io::Error::other("usage: mindbook remember TITLE [TEXT|-]"))?;
            writeln!(
                out,
                "{}",
                notes::add(&cfg.home, "Memory", title, &text_arg(args)?)?
            )?;
        }
        Some("backup") => {
            let conf = backup_config();
            let r = backup::run(&cfg.home, &cfg.state, &conf)?;
            writeln!(out, "Encrypted backup (post-quantum): {}", r.file.display())?;
            for c in &r.copied {
                writeln!(out, "  copied to {c}")?;
            }
            for (c, why) in &r.failed {
                writeln!(out, "  NOT copied to {c}: {why}")?;
            }
            if backup::remotes(&conf).is_empty() {
                writeln!(
                    out,
                    "  no clouds yet: list rclone remotes, one per line, in {}",
                    conf.display()
                )?;
            }
            writeln!(
                out,
                "Keep a copy of {} somewhere safe (a password manager or a USB stick): without it no backup opens.",
                cfg.state.join("backup-key.txt").display()
            )?;
        }
        Some("review") => {
            need(1)?;
            let dir = organize::inside_home(&args[1])?;
            let tool = args.get(2).map_or("codex", String::as_str);
            let state = review::load(&cfg.state);
            let change = review::change_since(
                &dir,
                state[dir.display().to_string()]["head"]
                    .as_str()
                    .unwrap_or(""),
            );
            if change.trim().is_empty() {
                writeln!(out, "No changes to review in {}", dir.display())?;
            } else {
                let (tx, rx) = std::sync::mpsc::channel();
                tasks::start(
                    tool,
                    &dir,
                    &format!("{}{change}", review::PROMPT),
                    move |rec| {
                        let _ = tx.send(rec);
                    },
                )?;
                let rec = rx.recv().map_err(io::Error::other)?;
                writeln!(out, "{}", rec["text"].as_str().unwrap_or(""))?;
            }
        }
        Some("restore") => {
            need(1)?;
            let into = args.get(2).map_or_else(
                || cfg.home.with_file_name("Mindbook-restored"),
                std::path::PathBuf::from,
            );
            backup::restore(&cfg.state, std::path::Path::new(&args[1]), &into)?;
            writeln!(out, "Restored into {}", into.display())?;
        }
        Some("todo") => {
            for t in organize::todos(&cfg.home)?
                .as_array()
                .into_iter()
                .flatten()
                .filter(|t| t["done"] == false)
            {
                writeln!(
                    out,
                    "[ ] {}  ({})",
                    t["text"].as_str().unwrap_or(""),
                    t["path"].as_str().unwrap_or("")
                )?;
            }
        }
        Some("ask") => {
            let tool = args
                .get(1)
                .ok_or_else(|| io::Error::other("usage: mindbook ask TOOL QUESTION"))?;
            let question = args.get(2..).map(|a| a.join(" ")).unwrap_or_default();
            let (tx, rx) = std::sync::mpsc::channel();
            tasks::start(tool, &std::env::current_dir()?, &question, move |rec| {
                let _ = tx.send(rec);
            })?;
            let rec = rx.recv().map_err(io::Error::other)?;
            writeln!(out, "{}", rec["text"].as_str().unwrap_or(""))?;
        }
        Some("bots") => {
            let v = bots::load(&cfg.state);
            let list = v["bots"].as_object().cloned().unwrap_or_default();
            if list.is_empty() {
                writeln!(out, "No bots yet. Add one in Mindbook: Bots, then +.")?;
            }
            for (id, b) in &list {
                let last = b["runs"]
                    .as_array()
                    .and_then(|r| r.last())
                    .map(|r| r["summary"].as_str().unwrap_or("").to_string())
                    .unwrap_or_default();
                writeln!(
                    out,
                    "{id}  {}  {} {}  {}{}{}  {}",
                    b["name"].as_str().unwrap_or(""),
                    b["every"].as_str().unwrap_or(""),
                    b["at"].as_str().unwrap_or(""),
                    b["tool"].as_str().unwrap_or(""),
                    b["model"]
                        .as_str()
                        .filter(|m| !m.is_empty())
                        .map(|m| format!(" ({m})"))
                        .unwrap_or_default(),
                    if b["on"] == true { "" } else { " (paused)" },
                    last
                )?;
            }
            for s in v["suggestions"]
                .as_array()
                .into_iter()
                .flatten()
                .filter(|s| s["state"] == "waiting")
            {
                writeln!(
                    out,
                    "  waiting #{} from {}: {} {}  ({})",
                    s["id"],
                    s["bot"].as_str().unwrap_or(""),
                    s["act"].as_str().unwrap_or(""),
                    s["target"].as_str().unwrap_or(""),
                    s["why"].as_str().unwrap_or("")
                )?;
            }
        }
        Some("bot") => {
            need(1)?;
            let id = args[1].to_lowercase();
            if args.get(2).map(String::as_str) == Some("--facts") {
                // What the bot would see now, without waking its agent: for checking a SOUL.md.
                let store = bots::load(&cfg.state);
                let bot = &store["bots"][&id];
                let soul = fs::read_to_string(cfg.home.join(bots::folder(bot)).join("SOUL.md"))
                    .map_err(|_| io::Error::other("no such bot"))?;
                let (facts, _) =
                    mindbook_lib::collect::facts(bot["kind"].as_str().unwrap_or(""), &soul, 0, &[]);
                write!(out, "{facts}")?;
                return Ok(());
            }
            if !running(&cfg) {
                return Err(io::Error::other(
                    "Mindbook is not running here; start it with: mindbook",
                ));
            }
            let body = serde_json::json!({"id": id, "run": true}).to_string();
            let mut s = TcpStream::connect(("127.0.0.1", cfg.port))?;
            write!(
                s,
                "POST /api/bot HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                cfg.token()?,
                body.len()
            )?;
            let mut reply = String::new();
            s.read_to_string(&mut reply)?;
            let text = reply.split("\r\n\r\n").nth(1).unwrap_or("");
            if reply.starts_with("HTTP/1.1 200") {
                writeln!(out, "{id} is awake; its report will arrive in the Inbox.")?;
            } else {
                return Err(io::Error::other(text.to_string()));
            }
        }
        Some("url") => writeln!(out, "{}", cfg.url()?)?,
        Some("pair") => pair(&cfg, &mut out)?,
        Some("update") => update::run(&mut out)?,
        Some("status") => {
            let here = env!("CARGO_PKG_VERSION");
            let state = if running(&cfg) {
                "running"
            } else {
                "not running"
            };
            writeln!(out, "Mindbook {here}: {state} on port {}", cfg.port)?;
            match config::tailscale_ip() {
                Some(ip) => writeln!(out, "Phone address: http://{ip}:{} (Tailscale)", cfg.port)?,
                None => writeln!(
                    out,
                    "Tailscale: not connected, so the phone cannot reach this computer"
                )?,
            }
            if let Some(v) = update::latest().filter(|v| update::newer(v, here)) {
                writeln!(out, "Mindbook {v} is available; run: mindbook update")?;
            }
        }
        _ => write!(out, "{HELP}")?,
    }
    Ok(())
}

fn main() -> ExitCode {
    crate::config::widen_path();
    let args: Vec<String> = env::args().skip(1).collect();
    match run(&args) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("mindbook: {e}");
            ExitCode::FAILURE
        }
    }
}

/// Cloud remotes for backups: one rclone remote per line, like "gdrive:Mindbook".
fn backup_config() -> std::path::PathBuf {
    std::path::PathBuf::from(env::var_os("HOME").unwrap_or_default())
        .join(".config/mindbook/backup")
}
