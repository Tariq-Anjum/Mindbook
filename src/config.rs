use std::{
    env, fs,
    io::{self, Read, Write},
    path::PathBuf,
    time::{SystemTime, UNIX_EPOCH},
};

/// The usual port; a second person on the same computer gets the next free one from the installer
/// (~/.config/mindbook/port, or MINDBOOK_PORT).
pub const PORT: u16 = 4142;

/// Read-only folders shown beside the notebook: agent sessions, when those agents are installed. Add your own
/// (memory, policy, docs) one per line as NAME=FOLDER in ~/.config/mindbook/roots.
const DEFAULT_ROOTS: &str = "claude=~/.claude/projects
codex=~/.codex/sessions
pi=~/.pi/agent/sessions
";

pub struct Config {
    /// The notebook: plain folders the owner and agents may change.
    pub home: PathBuf,
    pub state: PathBuf,
    pub roots: Vec<(String, PathBuf)>,
    pub port: u16,
}

fn user_home() -> PathBuf {
    PathBuf::from(env::var_os("HOME").unwrap_or_else(|| ".".into()))
}

impl Config {
    pub fn load() -> io::Result<Config> {
        let h = user_home();
        let var = |k: &str, d: PathBuf| env::var_os(k).map(PathBuf::from).unwrap_or(d);
        let home = var("MINDBOOK_HOME", h.join("Mindbook"));
        let state = var("MINDBOOK_STATE", h.join(".local/state/mindbook"));
        fs::create_dir_all(&home)?;
        fs::create_dir_all(&state)?;
        let text = fs::read_to_string(h.join(".config/mindbook/roots"))
            .unwrap_or_else(|_| DEFAULT_ROOTS.into());
        let roots = text
            .lines()
            .filter(|l| !l.trim().is_empty() && !l.trim_start().starts_with('#'))
            .filter_map(|l| l.split_once('='))
            .map(|(k, v)| {
                let v = v.trim();
                let p = v
                    .strip_prefix("~/")
                    .map_or_else(|| PathBuf::from(v), |r| h.join(r));
                (k.trim().to_string(), p)
            })
            .filter(|(_, p)| p.is_dir())
            .collect();
        let port = env::var("MINDBOOK_PORT")
            .ok()
            .or_else(|| fs::read_to_string(h.join(".config/mindbook/port")).ok())
            .and_then(|p| p.trim().parse().ok())
            .unwrap_or(PORT);
        Ok(Config {
            home,
            state,
            roots,
            port,
        })
    }

    /// The key every API call must carry; created once, readable only by this user.
    pub fn token(&self) -> io::Result<String> {
        let path = self.state.join("token");
        if let Ok(t) = fs::read_to_string(&path) {
            return Ok(t.trim().to_string());
        }
        let mut raw = [0u8; 24];
        fs::File::open("/dev/urandom")?.read_exact(&mut raw)?;
        let token = crate::notes::hex(&raw);
        let mut opts = fs::OpenOptions::new();
        opts.write(true).create_new(true);
        #[cfg(unix)]
        std::os::unix::fs::OpenOptionsExt::mode(&mut opts, 0o600);
        opts.open(&path)?.write_all(token.as_bytes())?;
        Ok(token)
    }

    /// The link to open Mindbook: on the Tailscale address when this computer has one (so the phone can use it anywhere).
    pub fn url(&self) -> io::Result<String> {
        let host = tailscale_ip().unwrap_or_else(|| "127.0.0.1".into());
        Ok(format!("http://{host}:{}/#t={}", self.port, self.token()?))
    }
}

/// Is a program installed (on PATH)?
/// Agent CLIs often install into their own folders (~/.pi/agent/bin, ~/.opencode/bin …), which a login service's
/// PATH lacks. Adds the ones that exist. Call once at start, before any thread.
pub fn widen_path() {
    let Some(home) = std::env::var_os("HOME").map(PathBuf::from) else {
        return;
    };
    let mut dirs: Vec<PathBuf> = std::env::var_os("PATH")
        .map(|p| std::env::split_paths(&p).collect())
        .unwrap_or_default();
    for extra in [
        ".local/bin",
        ".cargo/bin",
        ".pi/agent/bin",
        ".opencode/bin",
        ".bun/bin",
        ".npm-global/bin",
        ".deno/bin",
    ] {
        let d = home.join(extra);
        if d.is_dir() && !dirs.contains(&d) {
            dirs.push(d);
        }
    }
    if let Ok(p) = std::env::join_paths(dirs) {
        // SAFETY: called first thing in main, before any other thread exists.
        unsafe { std::env::set_var("PATH", p) };
    }
}

pub fn on_path(name: &str) -> bool {
    std::env::var_os("PATH")
        .is_some_and(|p| std::env::split_paths(&p).any(|d| d.join(name).is_file()))
}

/// This computer's Tailscale IPv4 address, if Tailscale is installed and connected.
pub fn tailscale_ip() -> Option<String> {
    let out = std::process::Command::new("tailscale")
        .args(["ip", "-4"])
        .output()
        .ok()?;
    let ip: std::net::Ipv4Addr = String::from_utf8_lossy(&out.stdout)
        .lines()
        .next()?
        .trim()
        .parse()
        .ok()?;
    let [a, b, ..] = ip.octets();
    (out.status.success() && a == 100 && (64..128).contains(&b)).then(|| ip.to_string())
}

/// UTC "YYYYMMDD-HHMMSS" without a date library (days-to-civil, Howard Hinnant).
pub fn stamp() -> String {
    let s = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs()) as i64;
    let (days, rem) = (s.div_euclid(86400), s.rem_euclid(86400));
    let z = days + 719468;
    let era = z.div_euclid(146097);
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!(
        "{y:04}{m:02}{d:02}-{:02}{:02}{:02}",
        rem / 3600,
        rem / 60 % 60,
        rem % 60
    )
}
