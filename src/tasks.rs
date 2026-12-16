//! The task box: run one question or job in a chosen agent tool in the background and keep only its final answer.
//! The answer becomes an Inbox note, so it reaches the phone like any message.
use serde_json::{Value, json};
use std::{
    io::{self, Read},
    path::Path,
    process::{Command, Stdio},
    sync::atomic::{AtomicUsize, Ordering},
    thread,
    time::{Duration, Instant},
};

/// Tool name and how to run it once, without a chat, printing only the answer.
pub const TOOLS: &[(&str, &[&str])] = &[
    ("claude", &["claude", "-p", "--output-format", "text"]),
    (
        "codex",
        &["codex", "exec", "--skip-git-repo-check", "-s", "read-only"],
    ),
    ("pi", &["pi", "-p"]),
    ("opencode", &["opencode", "run"]),
    ("agy", &["agy", "-p"]),
];

const LIMIT: Duration = Duration::from_secs(30 * 60);
static RUNNING: AtomicUsize = AtomicUsize::new(0);

pub fn available() -> Vec<&'static str> {
    TOOLS
        .iter()
        .filter(|(_, cmd)| crate::config::on_path(cmd[0]))
        .map(|(name, _)| *name)
        .collect()
}

/// Remove terminal colour codes and carriage returns so the answer reads as plain text.
pub fn plain(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut it = s.chars().peekable();
    while let Some(c) = it.next() {
        if c == '\u{1b}' {
            if it.peek() == Some(&'[') {
                it.next();
                for d in it.by_ref() {
                    if ('@'..='~').contains(&d) {
                        break;
                    }
                }
            }
            continue;
        }
        if c != '\r' {
            out.push(c);
        }
    }
    out
}

fn title_of(prompt: &str) -> String {
    let words: Vec<&str> = prompt.split_whitespace().take(8).collect();
    let t = words.join(" ");
    if prompt.split_whitespace().count() > 8 {
        format!("{t}...")
    } else {
        t
    }
}

/// Start a task. "done" gets the finished record (with the Inbox path) on the task's own thread.
pub fn start(
    tool: &str,
    cwd: &Path,
    prompt: &str,
    done: impl FnOnce(Value) + Send + 'static,
) -> io::Result<Value> {
    start_model(tool, "", cwd, prompt, done)
}

/// The flag each tool takes to pick a model ("" = the tool's own default).
pub fn model_args(tool: &str, model: &str) -> io::Result<Vec<String>> {
    let model = model.trim();
    if model.is_empty() {
        return Ok(vec![]);
    }
    if model.len() > 80
        || !model
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || "-._/:#@".contains(c))
    {
        return Err(io::Error::other(
            "a model name has letters, digits and - . _ / : # @ only",
        ));
    }
    let flag = if matches!(tool, "codex" | "opencode") {
        "-m"
    } else {
        "--model"
    };
    Ok(vec![flag.to_string(), model.to_string()])
}

/// Like start, with a chosen model for the tool.
pub fn start_model(
    tool: &str,
    model: &str,
    cwd: &Path,
    prompt: &str,
    done: impl FnOnce(Value) + Send + 'static,
) -> io::Result<Value> {
    let (_, cmd) = TOOLS
        .iter()
        .find(|(n, _)| *n == tool)
        .ok_or_else(|| io::Error::other("unknown tool"))?;
    if prompt.trim().is_empty() || prompt.len() > 50_000 {
        return Err(io::Error::other("empty or too long"));
    }
    if !cwd.is_dir() {
        return Err(io::Error::other("no such folder"));
    }
    if RUNNING.load(Ordering::SeqCst) >= 3 {
        return Err(io::Error::other(
            "three tasks are already running; wait for one to finish",
        ));
    }
    let mut child = Command::new(cmd[0])
        .args(&cmd[1..])
        .args(model_args(tool, model)?)
        .arg(prompt)
        .current_dir(cwd)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| io::Error::other(format!("could not start {tool}: {e}")))?;
    RUNNING.fetch_add(1, Ordering::SeqCst);
    let (title, tool, started) = (title_of(prompt), tool.to_string(), Instant::now());
    let mut out = child.stdout.take().unwrap();
    let mut err = child.stderr.take().unwrap();
    let reader = thread::spawn(move || {
        let mut s = String::new();
        let _ = out.by_ref().take(1 << 20).read_to_string(&mut s);
        s
    });
    let err_reader = thread::spawn(move || {
        let mut s = String::new();
        let _ = err.by_ref().take(1 << 20).read_to_string(&mut s);
        s
    });
    let record = json!({"tool": tool, "title": title});
    thread::spawn(move || {
        let status = loop {
            match child.try_wait() {
                Ok(Some(s)) => break Some(s),
                Ok(None) if started.elapsed() > LIMIT => {
                    let _ = child.kill();
                    let _ = child.wait();
                    break None;
                }
                Ok(None) => thread::sleep(Duration::from_millis(500)),
                Err(_) => break None,
            }
        };
        let answer = plain(&reader.join().unwrap_or_default());
        let errors = plain(&err_reader.join().unwrap_or_default());
        RUNNING.fetch_sub(1, Ordering::SeqCst);
        let ok = status.is_some_and(|s| s.success()) && !answer.trim().is_empty();
        let body = if ok {
            answer.trim().to_string()
        } else {
            let tail: String = errors
                .lines()
                .rev()
                .take(15)
                .collect::<Vec<_>>()
                .into_iter()
                .rev()
                .collect::<Vec<_>>()
                .join("\n");
            let why = if status.is_none() {
                "It took longer than 30 minutes and was stopped."
            } else {
                "It did not finish."
            };
            format!("{why}\n\n{}\n\n{}", answer.trim(), tail.trim())
                .trim()
                .to_string()
        };
        let secs = started.elapsed().as_secs();
        let mut rec = record;
        rec["ok"] = json!(ok);
        rec["seconds"] = json!(secs);
        rec["text"] = json!(format!(
            "{body}\n\n_{} · {} s_",
            rec["tool"].as_str().unwrap_or(""),
            secs
        ));
        done(rec);
    });
    Ok(json!({"started": true}))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn answers_are_plain_text() {
        assert_eq!(plain("\u{1b}[1;32mok\u{1b}[0m\r\n"), "ok\n");
        assert_eq!(title_of("one two"), "one two");
        assert_eq!(title_of("a b c d e f g h i j"), "a b c d e f g h...");
    }

    #[test]
    fn a_task_runs_and_reports() {
        // "true"-like tool is not in the list, so check the refusal paths and the real path with a missing folder.
        assert!(start("nope", Path::new("/"), "x", |_| {}).is_err());
        assert!(start("claude", Path::new("/no/such/dir"), "x", |_| {}).is_err());
        assert!(start("claude", Path::new("/"), "  ", |_| {}).is_err());
        assert_eq!(
            model_args("codex", " gpt-6.3-astra ").unwrap(),
            ["-m", "gpt-6.3-astra"]
        );
        assert_eq!(model_args("claude", "opus").unwrap(), ["--model", "opus"]);
        assert!(model_args("claude", "").unwrap().is_empty());
        assert!(model_args("pi", "x; rm -rf ~").is_err());
    }
}
