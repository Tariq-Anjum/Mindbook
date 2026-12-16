//! Automatic AI review of policy changes. The owner lists folders in ~/.config/mindbook/review, one per line,
//! optionally followed by the tool: "~/agent-rules codex". When a listed folder (a git repo) changes and then
//! stays still for one look, one agent reviews the change read-only; the review goes to the Inbox.

use crate::organize::git;
use serde_json::{Value, json};
use std::collections::hash_map::DefaultHasher;
use std::fs;
use std::hash::{Hash, Hasher};
use std::io;
use std::path::{Path, PathBuf};

pub const PROMPT: &str = "You review a change to the owner's rules for AI agents (policy, instructions, skills). \
Do not edit any file. Compare the change with the other rules in this folder and report, most serious first: \
rules that now contradict each other, safety rules weakened or removed, new permissions that are risky, \
wording an agent could misread. Findings only, at most 15 short lines; if nothing is wrong, reply: No issues.\n\nTHE CHANGE:\n";

/// Folders to watch with their review tool (default: codex, which runs read-only; else the first tool found).
pub fn watched(conf: &Path) -> Vec<(PathBuf, String)> {
    let tools = crate::tasks::available();
    let default: &str = if tools.contains(&"codex") {
        "codex"
    } else {
        tools.first().copied().unwrap_or("")
    };
    fs::read_to_string(conf)
        .unwrap_or_default()
        .lines()
        .map(|l| l.split('#').next().unwrap_or("").trim())
        .filter(|l| !l.is_empty())
        .filter_map(|l| {
            let (dir, tool) = l
                .rsplit_once(' ')
                .filter(|(_, t)| crate::tasks::TOOLS.iter().any(|(n, _)| n == t))
                .unwrap_or((l, default));
            Some((
                crate::organize::inside_home(dir.trim()).ok()?,
                tool.to_string(),
            ))
        })
        .collect()
}

/// Where the folder stands: commit plus a hash of uncommitted changes. Empty when it is not a git repo.
pub fn fingerprint(dir: &Path) -> String {
    let head = git(dir, &["rev-parse", "HEAD"]);
    if head.trim().is_empty() {
        return String::new();
    }
    let mut h = DefaultHasher::new();
    git(dir, &["status", "--porcelain=v1", "--", "."]).hash(&mut h);
    git(dir, &["diff", "HEAD", "--", "."]).hash(&mut h);
    format!("{} {:x}", head.trim(), h.finish())
}

/// The change since the last reviewed commit (committed and not), only inside this folder, capped.
pub fn change_since(dir: &Path, last_head: &str) -> String {
    let base = if last_head.is_empty() {
        "HEAD"
    } else {
        last_head
    };
    let mut d = git(dir, &["diff", "--no-color", base, "--", "."]);
    let untracked = git(
        dir,
        &["ls-files", "--others", "--exclude-standard", "--", "."],
    );
    for f in untracked.lines().take(20) {
        if let Ok(t) = fs::read_to_string(dir.join(f)) {
            d.push_str(&format!("\nNEW FILE {f}:\n{t}\n"));
        }
    }
    if d.len() > 40_000 {
        d.truncate(d.floor_char_boundary(40_000));
        d.push_str("\n... (cut: too long)\n");
    }
    d
}

/// Reviewed state per folder: {"dir": {"fp": "...", "head": "..."}} in state/review.json.
pub fn load(state: &Path) -> Value {
    fs::read_to_string(state.join("review.json"))
        .ok()
        .and_then(|t| serde_json::from_str(&t).ok())
        .unwrap_or_else(|| json!({}))
}

pub fn save(state: &Path, v: &Value) -> io::Result<()> {
    fs::write(state.join("review.json"), v.to_string())
}

/// What to do with a folder this look: None, or Some(change text) to review now.
/// A first look only records where it stands; a change waits one look so half-saved edits are not reviewed.
pub fn decide(reviewed: &Value, seen_last: Option<&str>, fp: &str, dir: &Path) -> Option<String> {
    let done = reviewed["fp"].as_str()?;
    if fp.is_empty() || fp == done || seen_last != Some(fp) {
        return None;
    }
    let change = change_since(dir, reviewed["head"].as_str().unwrap_or(""));
    (!change.trim().is_empty()).then_some(change)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reviews_only_settled_new_changes() {
        let d = std::env::temp_dir();
        let r = json!({"fp": "a 1", "head": "a"});
        assert_eq!(
            decide(&json!({}), None, "a 1", &d),
            None,
            "first look records only"
        );
        assert_eq!(decide(&r, Some("a 1"), "a 1", &d), None, "unchanged");
        assert_eq!(
            decide(&r, Some("a 1"), "a 2", &d),
            None,
            "still moving: wait one look"
        );
    }
}
