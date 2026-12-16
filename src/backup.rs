//! Encrypted backups of the notebook: one file per run, encrypted with age's post-quantum hybrid key
//! (ML-KEM-768 + X25519), kept here and copied to every cloud remote listed in ~/.config/mindbook/backup
//! (rclone remotes, e.g. "gdrive:Mindbook" and "onedrive:Mindbook"). Clouds only ever see the encrypted file.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

const KEEP: usize = 7;

fn fail(msg: impl Into<String>) -> io::Error {
    io::Error::other(msg.into())
}

/// The secret key, made on first use. Without it no backup can be opened: keep a copy off this computer.
pub fn key(state: &Path) -> io::Result<PathBuf> {
    let k = state.join("backup-key.txt");
    if !k.exists() {
        let out = Command::new("age-keygen").args(["-pq", "-o"]).arg(&k).output()
            .map_err(|_| fail("age is not installed (it encrypts the backups): install the 'age' package, version 1.3 or newer"))?;
        if !out.status.success() {
            return Err(fail(format!(
                "age-keygen -pq failed (age 1.3 or newer is needed): {}",
                String::from_utf8_lossy(&out.stderr).trim()
            )));
        }
    }
    Ok(k)
}

/// Remotes from the config file: one per line, "#" starts a comment.
pub fn remotes(config: &Path) -> Vec<String> {
    fs::read_to_string(config)
        .unwrap_or_default()
        .lines()
        .map(|l| l.split('#').next().unwrap_or("").trim().to_string())
        .filter(|l| l.contains(':') && !l.starts_with('-'))
        .collect()
}

pub struct Report {
    pub file: PathBuf,
    pub copied: Vec<String>,
    pub failed: Vec<(String, String)>,
}

/// Make one encrypted backup of the notebook, keep the newest few in state/backups, copy it to each remote.
pub fn run(home: &Path, state: &Path, config: &Path) -> io::Result<Report> {
    let k = key(state)?;
    let recipient = Command::new("age-keygen").arg("-y").arg(&k).output()?;
    let recipient = String::from_utf8_lossy(&recipient.stdout)
        .trim()
        .to_string();
    if !recipient.starts_with("age1") {
        return Err(fail("could not read the backup key"));
    }
    let dir = state.join("backups");
    fs::create_dir_all(&dir)?;
    let stamp = Command::new("date").arg("+%Y%m%d-%H%M%S").output()?;
    let stamp = String::from_utf8_lossy(&stamp.stdout).trim().to_string();
    let file = dir.join(format!("mindbook-{stamp}.tar.age"));
    let partial = dir.join(format!(".mindbook-{stamp}.partial"));
    let mut tar = Command::new("tar")
        .arg("-C")
        .arg(home)
        .args(["-cf", "-", "."])
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()?;
    let age = Command::new("age")
        .args(["-r", &recipient, "-o"])
        .arg(&partial)
        .stdin(
            tar.stdout
                .take()
                .ok_or_else(|| fail("tar gave no output"))?,
        )
        .output()?;
    let tar_ok = tar.wait()?.success();
    if !tar_ok || !age.status.success() {
        let _ = fs::remove_file(&partial);
        return Err(fail(format!(
            "backup failed: {}",
            String::from_utf8_lossy(&age.stderr).trim()
        )));
    }
    fs::rename(&partial, &file)?;
    prune(&dir)?;
    let (mut copied, mut failed) = (vec![], vec![]);
    for r in remotes(config) {
        match Command::new("rclone")
            .arg("copy")
            .arg(&file)
            .arg(&r)
            .output()
        {
            Ok(o) if o.status.success() => copied.push(r),
            Ok(o) => failed.push((
                r,
                String::from_utf8_lossy(&o.stderr)
                    .lines()
                    .last()
                    .unwrap_or("failed")
                    .to_string(),
            )),
            Err(_) => failed.push((r, "rclone is not installed".into())),
        }
    }
    Ok(Report {
        file,
        copied,
        failed,
    })
}

fn prune(dir: &Path) -> io::Result<()> {
    let mut all: Vec<PathBuf> = fs::read_dir(dir)?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| p.extension().is_some_and(|x| x == "age"))
        .collect();
    all.sort();
    let extra = all.len().saturating_sub(KEEP);
    for p in all.into_iter().take(extra) {
        fs::remove_file(p)?;
    }
    Ok(())
}

/// Unpack a backup into a new folder; never over existing notes.
pub fn restore(state: &Path, file: &Path, into: &Path) -> io::Result<()> {
    if into.exists() && fs::read_dir(into)?.next().is_some() {
        return Err(fail(format!(
            "{} is not empty: pick a new folder",
            into.display()
        )));
    }
    fs::create_dir_all(into)?;
    let mut age = Command::new("age")
        .args(["-d", "-i"])
        .arg(state.join("backup-key.txt"))
        .arg(file)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()?;
    let tar = Command::new("tar")
        .arg("-C")
        .arg(into)
        .args(["-xf", "-"])
        .stdin(
            age.stdout
                .take()
                .ok_or_else(|| fail("age gave no output"))?,
        )
        .output()?;
    let age = age.wait_with_output()?;
    if !age.status.success() || !tar.status.success() {
        return Err(fail(format!(
            "restore failed: {}{}",
            String::from_utf8_lossy(&age.stderr).trim(),
            String::from_utf8_lossy(&tar.stderr).trim()
        )));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remotes_skip_comments_and_options() {
        let d = std::env::temp_dir().join(format!("mb-remotes-{}", std::process::id()));
        fs::write(
            &d,
            "# two clouds\ngdrive:Mindbook\n\nonedrive:Backups # second\n--dry-run\nnot-a-remote\n",
        )
        .unwrap();
        assert_eq!(remotes(&d), ["gdrive:Mindbook", "onedrive:Backups"]);
        fs::remove_file(d).unwrap();
    }
}
