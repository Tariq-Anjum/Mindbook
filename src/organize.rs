//! The organizer: files and changes where an agent works, open to-dos across the notebook, add-only memory.
use serde_json::{Value, json};
use std::{
    fs, io,
    path::{Path, PathBuf},
    process::Command,
};

fn user_home() -> PathBuf {
    PathBuf::from(std::env::var_os("HOME").unwrap_or_else(|| "/".into()))
}

/// A folder or file the owner may look at: an absolute path or ~/..., resolved, and inside their home folder
/// (or a mount under /mnt or /media they work in). Never /etc, /proc and the like.
pub fn inside_home(p: &str) -> io::Result<PathBuf> {
    let home = user_home();
    let p = p.trim();
    let raw = match p {
        "" | "~" => home.clone(),
        _ => p
            .strip_prefix("~/")
            .map_or_else(|| PathBuf::from(p), |r| home.join(r)),
    };
    let real = raw.canonicalize()?;
    let ok = real.starts_with(home.canonicalize()?)
        || real.starts_with("/mnt")
        || real.starts_with("/media");
    ok.then_some(real)
        .ok_or_else(|| io::Error::other("only folders in your home or under /mnt and /media"))
}

/// Output of a git command in a folder; empty when git is missing or it is not a repository.
pub fn git(dir: &Path, args: &[&str]) -> String {
    Command::new("git")
        .arg("-C")
        .arg(dir)
        .args(args)
        .output()
        .map(|o| String::from_utf8_lossy(&o.stdout).into_owned())
        .unwrap_or_default()
}

/// git status and diff for the folder an agent works in.
pub fn changes(dir: &Path) -> io::Result<Value> {
    let git = |args: &[&str]| git(dir, args);
    let top = git(&["rev-parse", "--show-toplevel"]);
    if top.trim().is_empty() {
        return Ok(json!({"repo": null}));
    }
    let mut diff = git(&["diff", "--no-color", "HEAD"]);
    if diff.len() > 400_000 {
        diff.truncate(diff.floor_char_boundary(400_000));
        diff.push_str("\n... (cut: too long)\n");
    }
    Ok(json!({
        "repo": top.trim(), "branch": git(&["branch", "--show-current"]).trim(),
        "status": git(&["status", "--porcelain=v1"]), "diff": diff,
        "log": git(&["log", "--oneline", "-8"]),
    }))
}

pub fn dir(path: &Path) -> io::Result<Value> {
    let mut out: Vec<Value> = fs::read_dir(path)?
        .flatten()
        .filter_map(|e| {
            let m = e.metadata().ok()?;
            let name = e.file_name().to_string_lossy().into_owned();
            Some(json!({"name": name, "dir": m.is_dir(), "size": m.len()}))
        })
        .collect();
    out.sort_by_key(|v| {
        (
            !v["dir"].as_bool().unwrap_or(false),
            v["name"].as_str().unwrap_or("").to_lowercase(),
        )
    });
    out.truncate(2000);
    Ok(json!({"path": path, "entries": out}))
}

pub fn cat(path: &Path) -> io::Result<Vec<u8>> {
    let m = fs::metadata(path)?;
    if m.len() > 2 << 20 {
        return Err(io::Error::other("file is larger than 2 MB"));
    }
    fs::read(path)
}

/// Open and done to-dos ("- [ ] ..." lines) in every note, newest notes first.
pub fn todos(home: &Path) -> io::Result<Value> {
    let mut out = Vec::new();
    for e in crate::notes::list(home)? {
        if e.path.starts_with(".trash") {
            continue;
        }
        let Ok(text) = fs::read_to_string(home.join(&e.path)) else {
            continue;
        };
        for (i, l) in text.lines().enumerate() {
            let t = l.trim_start();
            let (done, rest) = if let Some(r) = t.strip_prefix("- [ ] ") {
                (false, r)
            } else if let Some(r) = t
                .strip_prefix("- [x] ")
                .or_else(|| t.strip_prefix("- [X] "))
            {
                (true, r)
            } else {
                continue;
            };
            out.push(json!({"path": e.path, "title": e.title, "line": i, "done": done, "text": rest, "mtime": e.mtime}));
        }
    }
    out.sort_by_key(|v| std::cmp::Reverse(v["mtime"].as_u64().unwrap_or(0)));
    Ok(Value::Array(out))
}

/// Tick or untick one to-do line, keeping everything else in the note as it was.
pub fn tick(home: &Path, path: &str, line: usize, done: bool) -> io::Result<()> {
    let file = crate::notes::resolve(home, path)?;
    let text = fs::read_to_string(&file)?;
    let mut lines: Vec<String> = text.split('\n').map(str::to_owned).collect();
    let l = lines
        .get_mut(line)
        .ok_or_else(|| io::Error::other("no such line"))?;
    let (from, to) = if done {
        ("- [ ] ", "- [x] ")
    } else {
        ("- [x] ", "- [ ] ")
    };
    let at = l
        .find(from)
        .ok_or_else(|| io::Error::other("that line is not a to-do any more"))?;
    l.replace_range(at..at + from.len(), to);
    let base = crate::notes::sha(text.as_bytes());
    crate::notes::write(home, path, lines.join("\n").as_bytes(), &base).map(drop)
}

/// Notes under Memory/ can be added, never changed or deleted.
pub fn add_only(path: &str) -> bool {
    let p = path.trim_start_matches('/');
    p == "Memory" || p.starts_with("Memory/")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn todos_tick_and_memory_rule() {
        let home = std::env::temp_dir().join(format!("mb-org-{}", std::process::id()));
        fs::create_dir_all(home.join("Notes")).unwrap();
        fs::write(
            home.join("Notes/plan.md"),
            "# Plan\n- [ ] buy seeds\n- [x] dig\ntext\n",
        )
        .unwrap();
        let t = todos(&home).unwrap();
        assert_eq!(t.as_array().unwrap().len(), 2);
        assert_eq!(t[0]["text"], "buy seeds");
        tick(&home, "Notes/plan.md", 1, true).unwrap();
        assert!(
            fs::read_to_string(home.join("Notes/plan.md"))
                .unwrap()
                .contains("- [x] buy seeds\n- [x] dig\ntext\n")
        );
        assert!(tick(&home, "Notes/plan.md", 3, true).is_err());
        assert!(add_only("Memory/x.md") && add_only("/Memory") && !add_only("Notes/Memory.md"));
        assert!(inside_home("/etc").is_err());
        let _ = fs::remove_dir_all(&home);
    }
}
