//! The agent connector: Herdr already runs the agents; Mindbook lists, reads and prompts them through its CLI.
use serde_json::{Value, json};
use std::{io, process::Command};

fn herdr(args: &[&str]) -> io::Result<String> {
    let out = Command::new("herdr").args(args).output()?;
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

/// Pane ids look like "wV:pJX"; refuse anything else so it can never be read as an option.
fn pane(id: &str) -> io::Result<&str> {
    let ok = !id.is_empty()
        && id.len() < 40
        && !id.starts_with('-')
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || ":_-".contains(c));
    if ok {
        Ok(id)
    } else {
        Err(io::Error::other("bad pane id"))
    }
}

pub fn list() -> io::Result<Value> {
    let v: Value = serde_json::from_str(&herdr(&["agent", "list"])?).map_err(io::Error::other)?;
    let agents = v["result"]["agents"]
        .as_array()
        .cloned()
        .unwrap_or_default();
    Ok(agents
        .iter()
        .map(|a| {
            json!({
                "pane": a["pane_id"], "agent": a["agent"], "status": a["agent_status"],
                "title": a["tokens"]["title"].as_str().or(a["terminal_title_stripped"].as_str()),
                "task": a["terminal_title_stripped"],
            })
        })
        .collect())
}

/// What the agent's screen shows now. Only "visible": the history sources make Herdr scroll the pane to capture it,
/// which moves the owner's own terminal and fails while the agent works.
pub fn read(id: &str) -> io::Result<String> {
    herdr(&["agent", "read", pane(id)?, "--source", "visible"])
}

pub fn send(id: &str, text: &str) -> io::Result<()> {
    if text.trim().is_empty() || text.len() > 20_000 {
        return Err(io::Error::other("empty or too long"));
    }
    herdr(&["agent", "prompt", pane(id)?, text]).map(drop)
}
