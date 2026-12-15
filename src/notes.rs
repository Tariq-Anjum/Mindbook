//! The notebook on disk: plain files under one folder. Nothing here deletes or overwrites a change it has not seen.
use crate::config::stamp;
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::{self, ErrorKind, Write},
    path::{Component, Path, PathBuf},
    time::UNIX_EPOCH,
};

pub fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

pub fn sha(b: &[u8]) -> String {
    hex(&Sha256::digest(b))
}

fn bad(m: &str) -> io::Error {
    io::Error::new(ErrorKind::InvalidInput, m)
}

/// A path inside the notebook: relative, no "..", no hidden parts, no symlink on the way.
pub fn resolve(home: &Path, path: &str) -> io::Result<PathBuf> {
    let rel = Path::new(path);
    let plain =
        |c: Component| matches!(c, Component::Normal(s) if !s.to_string_lossy().starts_with('.'));
    if path.is_empty() || path.len() > 400 || !rel.components().all(plain) {
        return Err(bad("bad path"));
    }
    let mut full = home.to_path_buf();
    for c in rel.components() {
        full.push(c);
        if fs::symlink_metadata(&full).is_ok_and(|m| m.file_type().is_symlink()) {
            return Err(bad("links are not followed"));
        }
    }
    Ok(full)
}

pub struct Entry {
    pub path: String,
    /// First "# " heading, so lists can show what a note is about instead of its file name.
    pub title: String,
    pub size: u64,
    pub mtime: u64,
    pub sha: String,
}

pub fn list(home: &Path) -> io::Result<Vec<Entry>> {
    let mut out = Vec::new();
    walk(home, home, &mut out)?;
    out.sort_by(|a, b| a.path.cmp(&b.path));
    Ok(out)
}

fn walk(home: &Path, dir: &Path, out: &mut Vec<Entry>) -> io::Result<()> {
    for e in fs::read_dir(dir)? {
        let e = e?;
        if e.file_name().to_string_lossy().starts_with('.') {
            continue;
        }
        let (kind, path) = (e.file_type()?, e.path());
        if kind.is_dir() {
            walk(home, &path, out)?;
        } else if kind.is_file() {
            let meta = e.metadata()?;
            let data = fs::read(&path)?;
            let title = String::from_utf8_lossy(&data[..data.len().min(400)])
                .lines()
                .find_map(|l| l.strip_prefix("# "))
                .unwrap_or("")
                .trim()
                .to_string();
            out.push(Entry {
                title,
                path: path
                    .strip_prefix(home)
                    .unwrap_or(&path)
                    .to_string_lossy()
                    .replace('\\', "/"),
                size: meta.len(),
                mtime: meta
                    .modified()?
                    .duration_since(UNIX_EPOCH)
                    .map_or(0, |d| d.as_secs()),
                sha: sha(&data),
            });
        }
    }
    Ok(())
}

fn current(full: &Path) -> io::Result<Option<String>> {
    match fs::read(full) {
        Ok(d) => Ok(Some(sha(&d))),
        Err(e) if e.kind() == ErrorKind::NotFound => Ok(None),
        Err(e) => Err(e),
    }
}

pub struct Saved {
    pub sha: String,
    /// Set when the file changed since the writer last saw it: the new text went to this side file instead.
    pub conflict: Option<String>,
}

/// Save `data` if the file still has the content the writer started from (`base`, empty = new file).
/// Otherwise keep both: the incoming text is written next to it as a conflict copy.
pub fn write(home: &Path, path: &str, data: &[u8], base: &str) -> io::Result<Saved> {
    let full = resolve(home, path)?;
    let new = sha(data);
    let now = current(&full)?;
    if now.as_deref() == Some(new.as_str()) {
        return Ok(Saved {
            sha: new,
            conflict: None,
        });
    }
    if now.as_deref().unwrap_or("") != base {
        let (stem, ext) = split_ext(path);
        for n in 1.. {
            let alt = format!(
                "{stem}.conflict-{}{}{ext}",
                stamp(),
                if n > 1 {
                    format!("-{n}")
                } else {
                    String::new()
                }
            );
            match create(&resolve(home, &alt)?, data) {
                Err(e) if e.kind() == ErrorKind::AlreadyExists => continue,
                r => {
                    return r.map(|_| Saved {
                        sha: new,
                        conflict: Some(alt),
                    });
                }
            }
        }
    }
    replace(&full, data)?;
    Ok(Saved {
        sha: new,
        conflict: None,
    })
}

/// Move a file to .trash if it is still the version the caller saw.
pub fn remove(home: &Path, path: &str, base: &str) -> io::Result<()> {
    let full = resolve(home, path)?;
    if current(&full)?.as_deref() != Some(base) {
        return Err(io::Error::other("changed since you last saw it"));
    }
    let trash = home.join(".trash");
    fs::create_dir_all(&trash)?;
    fs::rename(
        &full,
        trash.join(format!("{}-{}", stamp(), path.replace('/', "~"))),
    )
}

/// Create-only: a new dated file in `folder`; never touches an existing one.
pub fn add(home: &Path, folder: &str, title: &str, text: &str) -> io::Result<String> {
    let slug: String = title
        .to_lowercase()
        .split(|c: char| !c.is_alphanumeric())
        .filter(|w| !w.is_empty())
        .collect::<Vec<_>>()
        .join("-")
        .chars()
        .take(60)
        .collect();
    let body = format!("# {}\n\n{}\n", title.trim(), text.trim_end());
    for n in 1.. {
        let suffix = if n > 1 {
            format!("-{n}")
        } else {
            String::new()
        };
        let path = format!(
            "{folder}/{}-{}{suffix}.md",
            stamp(),
            if slug.is_empty() { "note" } else { &slug }
        );
        match create(&resolve(home, &path)?, body.as_bytes()) {
            Err(e) if e.kind() == ErrorKind::AlreadyExists => continue,
            r => return r.map(|_| path),
        }
    }
    unreachable!()
}

fn split_ext(path: &str) -> (&str, &str) {
    match path.rfind('.') {
        Some(i) if i > path.rfind('/').map_or(0, |s| s + 1) => path.split_at(i),
        _ => (path, ""),
    }
}

fn create(full: &Path, data: &[u8]) -> io::Result<()> {
    fs::create_dir_all(full.parent().ok_or_else(|| bad("no folder"))?)?;
    let mut f = fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(full)?;
    f.write_all(data)?;
    f.sync_all()
}

/// Same-folder temporary file, flushed, then renamed over the old one, so a crash leaves old or new, never half.
fn replace(full: &Path, data: &[u8]) -> io::Result<()> {
    let dir = full.parent().ok_or_else(|| bad("no folder"))?;
    fs::create_dir_all(dir)?;
    let tmp = dir.join(format!(".mindbook-{}-{}.tmp", std::process::id(), stamp()));
    let mut f = fs::File::create(&tmp)?;
    if let Ok(meta) = fs::metadata(full) {
        f.set_permissions(meta.permissions())?;
    }
    f.write_all(data)?;
    f.sync_all()?;
    fs::rename(&tmp, full)?;
    fs::File::open(dir)?.sync_all()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stale_writes_keep_both_and_never_escape() {
        let home = tempfile::tempdir().unwrap();
        let h = home.path();
        let first = write(h, "a/note.md", b"one", "").unwrap();
        assert!(first.conflict.is_none());
        // a second device that never saw "one" must not overwrite it
        let late = write(h, "a/note.md", b"two", "").unwrap();
        let side = late.conflict.expect("conflict copy");
        assert_eq!(fs::read(h.join("a/note.md")).unwrap(), b"one");
        assert_eq!(fs::read(h.join(&side)).unwrap(), b"two");
        // shorter text after a proper base leaves no trailing bytes
        write(h, "a/note.md", b"x", &first.sha).unwrap();
        assert_eq!(fs::read(h.join("a/note.md")).unwrap(), b"x");
        for p in ["../x", "/etc/passwd", ".trash/x", "a/../../x", ""] {
            assert!(write(h, p, b"z", "").is_err(), "{p}");
        }
        #[cfg(unix)]
        {
            std::os::unix::fs::symlink("/tmp", h.join("out")).unwrap();
            assert!(write(h, "out/x.md", b"z", "").is_err());
        }
        assert!(remove(h, "a/note.md", "wrong").is_err());
        remove(h, "a/note.md", &sha(b"x")).unwrap();
        assert!(!h.join("a/note.md").exists());
        let added = add(h, "Inbox", "Need you: approve?", "text").unwrap();
        assert!(added.starts_with("Inbox/") && added.ends_with("-need-you-approve.md"));
        assert_ne!(add(h, "Inbox", "Need you: approve?", "t").unwrap(), added);
    }
}
