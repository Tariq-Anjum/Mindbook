//! Updates from Mindbook's GitHub releases. The server only tells (at most once a day); `mindbook update`, run by
//! the user, installs a checked release and goes back to the old version if the new one does not start.
use crate::notes::sha;
use std::{
    env, fs, io,
    path::Path,
    process::{Command, ExitStatus},
};

pub const REPO: &str = "Tariq-Anjum/Mindbook";
const BUNDLE: &str = "mindbook-linux-x86_64.tar.gz";

/// The system curl, https only (after redirects too), TLS 1.2 or newer, at most 5 redirects, with a size cap.
pub(crate) fn fetch(url: &str, most: u64, to: Option<&Path>) -> io::Result<Vec<u8>> {
    let mut c = Command::new("curl");
    c.args([
        "--proto",
        "=https",
        "--proto-redir",
        "=https",
        "--tlsv1.2",
        "--max-redirs",
        "5",
    ])
    .args([
        "--max-filesize",
        &most.to_string(),
        "--connect-timeout",
        "10",
        "--max-time",
        "600",
    ])
    .args(["-fsSL", "-A", "Mindbook"]);
    if let Some(p) = to {
        c.arg("-o").arg(p);
    }
    let out = c.arg(url).output()?;
    if !out.status.success() {
        return Err(io::Error::other(format!("could not download {url}")));
    }
    Ok(out.stdout)
}

/// The newest published version ("0.4.0"); None without releases or without internet.
pub fn latest() -> Option<String> {
    let body = fetch(
        &format!("https://api.github.com/repos/{REPO}/releases/latest"),
        500_000,
        None,
    )
    .ok()?;
    let v: serde_json::Value = serde_json::from_slice(&body).ok()?;
    if v["draft"] == true || v["prerelease"] == true {
        return None;
    }
    Some(
        v["tag_name"]
            .as_str()?
            .trim_start_matches(['v', 'V'])
            .to_string(),
    )
}

/// "0.10" is newer than "0.9.1"; "1.0" equals "1.0.0"; anything unreadable is not newer.
pub fn newer(latest: &str, mine: &str) -> bool {
    let parse = |s: &str| {
        let mut v: Vec<u64> = s
            .split('.')
            .map(|p| p.parse().ok())
            .collect::<Option<_>>()?;
        while v.last() == Some(&0) {
            v.pop();
        }
        Some(v)
    };
    matches!((parse(latest), parse(mine)), (Some(a), Some(b)) if a > b)
}

fn ok(s: ExitStatus, what: &str) -> io::Result<()> {
    if s.success() {
        Ok(())
    } else {
        Err(io::Error::other(what.to_string()))
    }
}

/// `mindbook update`: download the newest bundle, check its SHA-256, let its installer swap the program (with rollback).
pub fn run(out: &mut impl io::Write) -> io::Result<()> {
    let mine = env!("CARGO_PKG_VERSION");
    let installed = env::var_os("HOME").map(|h| Path::new(&h).join(".local/bin/mindbook"));
    let exe = env::current_exe()?;
    if installed.as_deref() != Some(exe.as_path()) {
        return Err(io::Error::other(format!(
            "this copy ({}) is not the installed one. Update a source copy with: git pull && bash install.sh",
            exe.display()
        )));
    }
    if env::consts::ARCH != "x86_64" {
        return Err(io::Error::other(
            "there is no ready-made build for this computer yet; build it from the source",
        ));
    }
    let v = latest().ok_or_else(|| io::Error::other("could not reach GitHub; try again later"))?;
    if !newer(&v, mine) {
        writeln!(out, "You have the newest Mindbook ({mine}).")?;
        return Ok(());
    }
    writeln!(out, "Downloading Mindbook {v}...")?;
    let dir = env::temp_dir().join(format!("mindbook-update-{}", std::process::id()));
    fs::create_dir_all(&dir)?;
    let result = (|| {
        let base = format!("https://github.com/{REPO}/releases/download/v{v}/");
        let sums = String::from_utf8_lossy(&fetch(&format!("{base}SHA256SUMS"), 100_000, None)?)
            .into_owned();
        let want = sums
            .lines()
            .filter_map(|l| l.split_once(char::is_whitespace))
            .find(|(h, n)| n.trim().trim_start_matches('*') == BUNDLE && h.len() == 64)
            .map(|(h, _)| h.to_ascii_lowercase())
            .ok_or_else(|| {
                io::Error::other("the release lists no checksum; nothing was changed")
            })?;
        let tar = dir.join(BUNDLE);
        fetch(&format!("{base}{BUNDLE}"), 60_000_000, Some(&tar))?;
        if sha(&fs::read(&tar)?) != want {
            return Err(io::Error::other(
                "the download is damaged; nothing was changed",
            ));
        }
        ok(
            Command::new("tar")
                .arg("-xzf")
                .arg(&tar)
                .arg("-C")
                .arg(&dir)
                .status()?,
            "could not unpack the download",
        )?;
        ok(
            Command::new("bash")
                .arg(dir.join("mindbook/install.sh"))
                .arg("--update")
                .status()?,
            "the update did not finish",
        )
    })();
    let _ = fs::remove_dir_all(&dir);
    result
}

#[cfg(test)]
mod tests {
    #[test]
    fn compares_versions() {
        use super::newer;
        assert!(newer("0.10.0", "0.9.1") && newer("1", "0.9") && newer("0.3.1", "0.3"));
        assert!(
            !newer("1.0", "1.0.0")
                && !newer("0.3.0", "0.3.0")
                && !newer("x", "0.1")
                && !newer("0.2", "0.3")
        );
    }
}
