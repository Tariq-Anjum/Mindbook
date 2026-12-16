//! The terminal side: Herdr runs the shells and agents; Mindbook shows them, types into them and starts new ones.
//! Every call goes through the herdr CLI (about 2 ms each), so Mindbook needs no Herdr library and survives its updates.
use serde_json::{Value, json};
use std::{
    collections::{HashMap, VecDeque},
    io,
    path::Path,
    process::Command,
};

fn herdr(args: &[&str]) -> io::Result<String> {
    let out = Command::new("herdr").args(args).output().map_err(|e| match e.kind() {
        io::ErrorKind::NotFound => io::Error::other("Herdr is not installed on this computer: agents and terminals need it (https://herdr.dev)"),
        _ => e,
    })?;
    let text = String::from_utf8_lossy(&out.stdout).into_owned();
    if out.status.success() {
        return Ok(text);
    }
    // Herdr reports errors as {"error":{"code","message"}}: pass on just the message.
    let said = format!("{text}{}", String::from_utf8_lossy(&out.stderr));
    let message = serde_json::from_str::<Value>(said.trim())
        .ok()
        .and_then(|v| v["error"]["message"].as_str().map(str::to_owned));
    Err(io::Error::other(message.unwrap_or(said)))
}

fn json_of(args: &[&str]) -> io::Result<Value> {
    let v: Value = serde_json::from_str(&herdr(args)?).map_err(io::Error::other)?;
    Ok(v["result"].clone())
}

/// Ids look like "wV", "wV:t9C" or "wV:pJX"; refuse anything else so it can never be read as an option.
pub fn id(s: &str) -> io::Result<&str> {
    let ok = !s.is_empty()
        && s.len() < 40
        && !s.starts_with('-')
        && s.chars()
            .all(|c| c.is_ascii_alphanumeric() || ":_-".contains(c));
    ok.then_some(s).ok_or_else(|| io::Error::other("bad id"))
}

/// Agents Herdr can start and that Mindbook offers.
pub const KINDS: &[&str] = &[
    "claude", "codex", "pi", "opencode", "agy", "gemini", "cursor", "copilot", "amp", "grok",
    "hermes", "qwen", "kimi", "kiro", "droid", "cline", "omp",
];

/// Everything the screens need in one call: spaces, their tabs, panes with their place on screen, and who needs you.
pub fn snapshot() -> io::Result<Value> {
    let s = json_of(&["api", "snapshot"])?["snapshot"].take();
    let arr = |k: &str| s[k].as_array().cloned().unwrap_or_default();
    let (panes, layouts) = (arr("panes"), arr("layouts"));
    let pane = |p: &Value| {
        json!({
            "id": p["pane_id"], "tab": p["tab_id"], "agent": p["agent"], "status": p["agent_status"],
            "title": p["terminal_title_stripped"], "label": p["label"], "cwd": p["foreground_cwd"].as_str().or(p["cwd"].as_str()),
            "rev": p["revision"], "focused": p["focused"],
            "context": p["tokens"]["context"], "limit": p["tokens"]["limit"],
        })
    };
    let tabs: Vec<Value> = arr("tabs")
        .iter()
        .map(|t| {
            let tid = &t["tab_id"];
            let layout = layouts.iter().find(|l| &l["tab_id"] == tid);
            json!({
                "id": tid, "space": t["workspace_id"], "label": t["label"], "status": t["agent_status"], "focused": t["focused"],
                "panes": panes.iter().filter(|p| &p["tab_id"] == tid).map(pane).collect::<Vec<_>>(),
                "layout": layout.map(|l| json!({"area": l["area"], "panes": l["panes"], "zoomed": l["zoomed"]})),
            })
        })
        .collect();
    let spaces: Vec<Value> = arr("workspaces")
        .iter()
        .map(|w| json!({"id": w["workspace_id"], "label": w["label"], "status": w["agent_status"], "focused": w["focused"]}))
        .collect();
    Ok(json!({"version": s["version"], "spaces": spaces, "tabs": tabs}))
}

/// What a pane shows: the screen plus up to "lines" rows of history, with colours when asked.
pub fn read(pane: &str, lines: usize, ansi: bool) -> io::Result<String> {
    let lines = lines.clamp(10, 2000).to_string();
    let mut args = vec![
        "pane",
        "read",
        id(pane)?,
        "--source",
        "recent",
        "--lines",
        &lines,
    ];
    if ansi {
        args.extend(["--format", "ansi"]);
    }
    herdr(&args)
}

/// Key names Herdr understands; anything else is refused so a page cannot send arbitrary escape sequences.
fn key(k: &str) -> io::Result<&str> {
    let ok = !k.is_empty()
        && k.len() <= 16
        && !k.starts_with('-')
        && k.chars()
            .all(|c| c.is_ascii_alphanumeric() || "+-".contains(c));
    ok.then_some(k).ok_or_else(|| io::Error::other("bad key"))
}

pub fn keys(pane: &str, keys: &[&str]) -> io::Result<()> {
    if keys.is_empty() || keys.len() > 32 {
        return Err(io::Error::other("1 to 32 keys"));
    }
    let mut args = vec!["pane", "send-keys", id(pane)?];
    for k in keys {
        args.push(key(k)?);
    }
    herdr(&args).map(drop)
}

/// Type text into a pane. To an agent this is a prompt (text and Enter as one submission); to a shell, a command.
pub fn type_text(pane: &str, text: &str, enter: bool) -> io::Result<()> {
    if text.is_empty() || text.len() > 20_000 {
        return Err(io::Error::other("empty or too long"));
    }
    let pane = id(pane)?;
    if !enter {
        return herdr(&["pane", "send-text", pane, text]).map(drop);
    }
    let agent = json_of(&["pane", "get", pane])
        .ok()
        .and_then(|v| v["pane"]["agent"].as_str().map(str::to_owned));
    if agent.is_some() {
        herdr(&["agent", "prompt", pane, text]).map(drop)
    } else {
        herdr(&["pane", "run", pane, text]).map(drop)
    }
}

fn pane_of(v: &Value) -> Option<String> {
    v["root_pane"]["pane_id"]
        .as_str()
        .or(v["pane"]["pane_id"].as_str())
        .map(str::to_owned)
}

/// A new tab (in a new space when none is given) with a shell, then the chosen agent in it, then the first prompt.
pub fn start(space: &str, cwd: &str, kind: &str, label: &str, prompt: &str) -> io::Result<Value> {
    start_with(space, cwd, kind, label, prompt, &[])
}

/// Like start, passing extra arguments to the agent (its model, how much it may do on its own).
pub fn start_with(
    space: &str,
    cwd: &str,
    kind: &str,
    label: &str,
    prompt: &str,
    agent_args: &[String],
) -> io::Result<Value> {
    if !Path::new(cwd).is_dir() {
        return Err(io::Error::other(format!("no such folder: {cwd}")));
    }
    if !kind.is_empty() && !KINDS.contains(&kind) {
        return Err(io::Error::other("unknown agent"));
    }
    let label = match label.trim() {
        "" if kind.is_empty() => "shell",
        "" => kind,
        l => l,
    };
    let made = if space.is_empty() {
        json_of(&[
            "workspace",
            "create",
            "--cwd",
            cwd,
            "--label",
            label,
            "--no-focus",
        ])?
    } else {
        json_of(&[
            "tab",
            "create",
            "--workspace",
            id(space)?,
            "--cwd",
            cwd,
            "--label",
            label,
            "--no-focus",
        ])?
    };
    let pane =
        pane_of(&made).ok_or_else(|| io::Error::other("Herdr did not say which pane it made"))?;
    if !kind.is_empty() {
        // Herdr agent names: lowercase letters, digits, - or _, at most 32 characters.
        let name: String = format!("{kind}-{}", pane.to_lowercase().replace(':', "-"))
            .chars()
            .take(32)
            .collect();
        let mut args = vec![
            "agent",
            "start",
            &name,
            "--kind",
            kind,
            "--pane",
            &pane,
            "--timeout",
            "60000",
        ];
        if !agent_args.is_empty() {
            args.push("--");
            args.extend(agent_args.iter().map(String::as_str));
        }
        let started = herdr(&args).and_then(|_| {
            if prompt.trim().is_empty() {
                return Ok(String::new());
            }
            herdr(&["agent", "prompt", &pane, prompt.trim()])
        });
        if let Err(e) = started {
            // Do not leave an empty space or tab behind when the agent did not start.
            let _ = if space.is_empty() {
                close_space(&pane)
            } else {
                close_tab(&made_tab(&pane))
            };
            return Err(e);
        }
    }
    Ok(json!({"pane": pane}))
}

/// "w12:p1" -> "w12:t1"? Herdr names a new tab's first pane p1 in tab t1.
fn made_tab(pane: &str) -> String {
    pane.split_once(':')
        .map_or(String::new(), |(w, _)| format!("{w}:t1"))
}

/// Close the whole space a pane lives in (bot jobs get a space of their own).
pub fn close_space(pane: &str) -> io::Result<()> {
    let ws = pane.split_once(':').map_or(pane, |(w, _)| w);
    herdr(&["workspace", "close", id(ws)?]).map(drop)
}

pub fn close_tab(tab: &str) -> io::Result<()> {
    herdr(&["tab", "close", id(tab)?]).map(drop)
}

/// Remembers each agent's last state and turns changes into "needs you" and "finished" alerts.
#[derive(Default)]
pub struct Watch {
    last: HashMap<String, String>,
    pub seq: u64,
    pub events: VecDeque<Value>,
}

impl Watch {
    /// Returns true when a new alert was added.
    pub fn update(&mut self, snap: &Value, now: u64) -> bool {
        let mut added = false;
        let mut seen = HashMap::new();
        for t in snap["tabs"].as_array().into_iter().flatten() {
            for p in t["panes"].as_array().into_iter().flatten() {
                let (Some(pid), Some(agent)) = (p["id"].as_str(), p["agent"].as_str()) else {
                    continue;
                };
                let status = p["status"].as_str().unwrap_or("unknown").to_string();
                let kind = match (self.last.get(pid).map(String::as_str), status.as_str()) {
                    (Some(b), "blocked") if b != "blocked" => Some("needs-you"),
                    (Some("working"), "done" | "idle") => Some("finished"),
                    (Some(b), "done") if b != "done" => Some("finished"), // quick jobs can finish between two looks
                    _ => None,
                };
                if let Some(kind) = kind {
                    self.seq += 1;
                    let what = p["title"]
                        .as_str()
                        .filter(|s| !s.is_empty())
                        .or(t["label"].as_str())
                        .unwrap_or(agent);
                    self.events.push_back(json!({
                        "seq": self.seq, "kind": kind, "pane": pid, "tab": t["id"], "agent": agent, "what": what, "at": now,
                    }));
                    if self.events.len() > 100 {
                        self.events.pop_front();
                    }
                    added = true;
                }
                seen.insert(pid.to_string(), status);
            }
        }
        self.last = seen;
        added
    }

    pub fn since(&self, seq: u64) -> Vec<Value> {
        self.events
            .iter()
            .filter(|e| e["seq"].as_u64().unwrap_or(0) > seq)
            .cloned()
            .collect()
    }
}

/// A screen as a note: no scrollbar column at the right edge, no trailing blanks, runs of empty lines cut to one.
pub fn transcript(screen: &str) -> String {
    let mut out = String::new();
    let mut blank = 0;
    for line in screen.lines() {
        let line = line
            .trim_end()
            .trim_end_matches(['┃', '│', '▐', '█'])
            .trim_end();
        if line.is_empty() {
            blank += 1;
            if blank > 1 {
                continue;
            }
        } else {
            blank = 0;
        }
        out.push_str(line);
        out.push('\n');
    }
    out.trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn snap(status: &str) -> Value {
        json!({"tabs": [{"id": "w:t1", "label": "fix", "panes": [{"id": "w:p1", "agent": "claude", "status": status, "title": "Fix login"}]}]})
    }

    #[test]
    fn alerts_only_on_changes_that_matter() {
        let mut w = Watch::default();
        assert!(!w.update(&snap("working"), 1)); // first sight is not a change
        assert!(!w.update(&snap("working"), 2));
        assert!(w.update(&snap("blocked"), 3));
        assert!(!w.update(&snap("blocked"), 4));
        assert!(!w.update(&snap("working"), 5));
        assert!(w.update(&snap("done"), 6));
        assert_eq!(w.since(0).len(), 2);
        assert_eq!(w.since(1)[0]["kind"], "finished");
        assert_eq!(w.since(0)[0]["what"], "Fix login");
    }

    #[test]
    fn transcripts_drop_scrollbars_and_padding() {
        assert_eq!(
            transcript("  hello   ┃\n\n\n\nworld │\n   ┃\n"),
            "hello\n\nworld"
        );
    }

    #[test]
    fn quick_jobs_still_count_as_finished() {
        let pane = |s: &str| json!({"tabs": [{"id": "w:t1", "panes": [{"id": "w:p1", "agent": "pi", "status": s}]}]});
        let mut w = Watch::default();
        w.update(&pane("idle"), 1);
        assert!(w.update(&pane("done"), 2));
    }

    #[test]
    fn ids_and_keys_are_checked() {
        assert!(
            id("wV:pJX").is_ok() && id("--help").is_err() && id("a b").is_err() && id("").is_err()
        );
        assert!(key("ctrl+c").is_ok() && key("shift+tab").is_ok() && key("esc").is_ok());
        assert!(key("-x").is_err() && key("a;b").is_err() && key("").is_err());
    }
}
