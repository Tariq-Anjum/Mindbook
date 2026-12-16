//! One search over the notebook and every read-only root (memory, policy, docs, agent sessions), using ripgrep.
use serde_json::{Value, json};
use std::{
    io::{self, BufRead, BufReader},
    path::{Path, PathBuf},
    process::{Command, Stdio},
};

const SEP: char = '\u{1f}';

/// ripgrep regex for the words with up to 90 characters around them, so huge one-line session files give a short excerpt.
fn pattern(q: &str) -> String {
    let words: String = q
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || c == ' ' {
                c.to_string()
            } else {
                format!("\\{c}")
            }
        })
        .collect();
    format!(
        ".{{0,90}}{}.{{0,90}}",
        words.split_whitespace().collect::<Vec<_>>().join(r"\s+")
    )
}

fn run(
    q: &str,
    roots: &[(String, PathBuf)],
    limit: usize,
    hits: &mut Vec<Value>,
) -> io::Result<()> {
    if roots.is_empty() || hits.len() >= limit {
        return Ok(());
    }
    if !crate::config::on_path("rg") {
        return plain_search(q, roots, limit, hits);
    }
    let mut child = Command::new("rg")
        .args([
            "-o",
            "-i",
            "-n",
            "--with-filename",
            "--no-heading",
            "--color=never",
            "-m",
            "3",
        ])
        .args([
            "--max-filesize",
            "64M",
            "-g",
            "!*.sqlite*",
            "-g",
            "!*.db",
            "-g",
            "!.trash",
        ])
        .arg(format!("--field-match-separator={SEP}"))
        .arg("-e")
        .arg(pattern(q))
        .arg("--")
        .args(roots.iter().map(|(_, p)| p))
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()?;
    for line in BufReader::new(child.stdout.take().expect("piped")).lines() {
        let line = line?;
        let mut parts = line.splitn(3, SEP);
        let (Some(file), Some(n), Some(text)) = (parts.next(), parts.next(), parts.next()) else {
            continue;
        };
        let (root, base) = roots
            .iter()
            .filter(|(_, p)| Path::new(file).starts_with(p))
            .max_by_key(|(_, p)| p.as_os_str().len())
            .expect("rg only prints files under the given roots");
        let rel = Path::new(file)
            .strip_prefix(base)
            .unwrap_or(Path::new(file));
        let text = text.replace("\\n", " ").replace("\\\"", "\"");
        let (path, line) = (rel.to_string_lossy(), n.parse::<u64>().unwrap_or(0));
        if hits
            .last()
            .is_some_and(|h: &Value| h["path"] == *path && h["line"] == line)
        {
            continue; // several matches on one line: keep the first
        }
        hits.push(json!({"root": root, "path": path, "line": line, "text": text.trim()}));
        if hits.len() >= limit {
            break;
        }
    }
    let _ = child.kill(); // shortcut: stop early once we have enough; results are then not ranked, only first found.
    child.wait()?;
    Ok(())
}

/// Without ripgrep (a fresh computer): a plain walk over text files, words in order, case ignored. Slower, same results shape.
fn plain_search(
    q: &str,
    roots: &[(String, PathBuf)],
    limit: usize,
    hits: &mut Vec<Value>,
) -> io::Result<()> {
    let words: Vec<String> = q.split_whitespace().map(str::to_lowercase).collect();
    let found = |l: &str| {
        let l = l.to_lowercase();
        let mut at = 0;
        words.iter().all(|w| {
            l[at..]
                .find(w.as_str())
                .map(|i| at += i + w.len())
                .is_some()
        })
    };
    for (root, base) in roots {
        let mut stack = vec![base.clone()];
        while let Some(dir) = stack.pop() {
            let Ok(entries) = std::fs::read_dir(&dir) else {
                continue;
            };
            for e in entries.flatten() {
                let p = e.path();
                let name = e.file_name().to_string_lossy().into_owned();
                if name.starts_with('.') || name.ends_with(".db") || name.contains(".sqlite") {
                    continue;
                }
                let Ok(meta) = e.metadata() else { continue };
                if meta.is_dir() {
                    stack.push(p);
                    continue;
                }
                if meta.len() > 64 << 20 {
                    continue;
                }
                let Ok(f) = std::fs::File::open(&p) else {
                    continue;
                };
                let mut in_file = 0;
                for (n, line) in BufReader::new(f).lines().enumerate() {
                    let Ok(line) = line else { break }; // not text
                    if !found(&line) {
                        continue;
                    }
                    let text: String = line.trim().chars().take(200).collect();
                    let rel = p
                        .strip_prefix(base)
                        .unwrap_or(&p)
                        .to_string_lossy()
                        .into_owned();
                    hits.push(json!({"root": root, "path": rel, "line": n + 1, "text": text}));
                    in_file += 1;
                    if hits.len() >= limit {
                        return Ok(());
                    }
                    if in_file == 3 {
                        break;
                    }
                }
            }
        }
    }
    Ok(())
}

/// Notebook hits first (complete), then the read-only roots, at most `limit` in total.
pub fn search(
    q: &str,
    home: &Path,
    roots: &[(String, PathBuf)],
    limit: usize,
) -> io::Result<Vec<Value>> {
    let mut hits = Vec::new();
    if q.trim().is_empty() {
        return Ok(hits);
    }
    run(q, &[("notes".into(), home.to_path_buf())], limit, &mut hits)?;
    run(q, roots, limit, &mut hits)?;
    Ok(hits)
}

/// Lines around `line` of a file inside a read-only root, for opening a search hit.
pub fn excerpt(
    roots: &[(String, PathBuf)],
    root: &str,
    path: &str,
    line: usize,
) -> io::Result<String> {
    let full = place(roots, root, path)?;
    let first = line.saturating_sub(15);
    let mut out = String::new();
    for l in BufReader::new(std::fs::File::open(full)?)
        .lines()
        .skip(first)
        .take(60)
    {
        let l = l?;
        out.push_str(&l.chars().take(4000).collect::<String>());
        out.push('\n');
    }
    Ok(out)
}

/// A path inside one read-only root, after links are resolved; nothing outside it.
fn place(roots: &[(String, PathBuf)], root: &str, path: &str) -> io::Result<PathBuf> {
    let base = &roots
        .iter()
        .find(|(r, _)| r == root)
        .ok_or_else(|| io::Error::other("unknown root"))?
        .1;
    let full = base.join(path).canonicalize()?;
    if !full.starts_with(base.canonicalize()?) {
        return Err(io::Error::other("outside root"));
    }
    Ok(full)
}

/// One folder of a read-only root: folders first, then files, hidden names left out.
pub fn tree(roots: &[(String, PathBuf)], root: &str, path: &str) -> io::Result<Vec<Value>> {
    let mut out: Vec<(bool, String, Value)> = std::fs::read_dir(place(roots, root, path)?)?
        .flatten()
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            let meta = e.metadata().ok()?;
            (!name.starts_with('.')).then(|| {
                let mtime = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                    .map_or(0, |d| d.as_secs());
                (
                    !meta.is_dir(),
                    name.to_lowercase(),
                    json!({"name": name, "dir": meta.is_dir(), "size": meta.len(), "mtime": mtime}),
                )
            })
        })
        .collect();
    out.sort_by(|a, b| (a.0, &a.1).cmp(&(b.0, &b.1)));
    Ok(out.into_iter().map(|(_, _, v)| v).collect())
}

/// A whole file from a read-only root, up to 2 MB.
pub fn read(roots: &[(String, PathBuf)], root: &str, path: &str) -> io::Result<Vec<u8>> {
    let full = place(roots, root, path)?;
    if full.metadata()?.len() > 2 << 20 {
        return Err(io::Error::other("file too large to show (over 2 MB)"));
    }
    std::fs::read(full)
}

#[cfg(test)]
mod tests {
    #[test]
    fn plain_search_matches_words_in_order_without_ripgrep() {
        let home = tempfile::tempdir().unwrap();
        std::fs::create_dir(home.path().join(".trash")).unwrap();
        std::fs::write(
            home.path().join("a.md"),
            "one\nThe Mindbook   PLAN is here\n",
        )
        .unwrap();
        std::fs::write(home.path().join(".trash/b.md"), "mindbook plan").unwrap();
        let mut hits = vec![];
        super::plain_search(
            "mindbook plan",
            &[("notes".into(), home.path().to_path_buf())],
            10,
            &mut hits,
        )
        .unwrap();
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0]["line"], 2);
        assert_eq!(hits[0]["path"], "a.md");
    }

    #[test]
    fn finds_words_across_spacing_and_skips_trash() {
        let home = tempfile::tempdir().unwrap();
        std::fs::write(
            home.path().join("a.md"),
            "x Folio  renamed to Mindbook (today) y",
        )
        .unwrap();
        std::fs::create_dir(home.path().join(".trash")).unwrap();
        std::fs::write(home.path().join(".trash/b.md"), "folio renamed").unwrap();
        let hits = super::search("folio renamed", home.path(), &[], 10).unwrap();
        assert_eq!(hits.len(), 1, "{hits:?}");
        assert_eq!(hits[0]["path"], "a.md");
        assert_eq!(
            super::search("(today)", home.path(), &[], 10)
                .unwrap()
                .len(),
            1
        );
    }
}
