#![cfg(target_os = "linux")]
use std::{
    fs::{self, File},
    io::{self, Write},
    os::unix::fs::{FileExt, MetadataExt, symlink},
    path::Path,
    sync::Barrier,
};

#[derive(Clone, Copy, PartialEq)]
enum Source {
    User,
    Agent,
    Restore,
    Import,
}

const NOTE: &str = "notes/day.md";
const PROTECTED: [&str; 3] = ["memory/entry.md", "skills/installed.md", "policy/rules.md"];

// The only write capability held by this synthetic session is the original note.
struct Trial {
    root: tempfile::TempDir,
    note: File,
}

impl Trial {
    fn new() -> io::Result<Self> {
        let root = tempfile::tempdir()?;
        for name in [NOTE].into_iter().chain(PROTECTED) {
            let path = root.path().join(name);
            fs::create_dir(path.parent().unwrap())?;
            fs::write(path, name)?;
        }
        let note = File::options().write(true).open(root.path().join(NOTE))?;
        Ok(Self { root, note })
    }

    fn save(&self, name: &str, source: Source) -> io::Result<()> {
        let denied = io::ErrorKind::PermissionDenied;
        if source != Source::User || name != NOTE {
            return Err(denied.into());
        }
        let path = self.root.path().join(name);
        if !path.parent().unwrap().symlink_metadata()?.is_dir() {
            return Err(denied.into());
        }
        let requested = path.symlink_metadata()?;
        let held = self.note.metadata()?;
        if !requested.is_file()
            || held.nlink() != 1
            || (requested.dev(), requested.ino()) != (held.dev(), held.ino())
        {
            return Err(denied.into());
        }
        // Write through the pinned handle. No second path lookup after validation.
        self.note.write_all_at(b"changed note", 0)
    }
}

#[test]
fn only_owner_can_change_the_ordinary_note() -> io::Result<()> {
    let trial = Trial::new()?;
    let root = trial.root.path();
    let alias = "notes/alias.md";
    symlink("../memory/entry.md", root.join(alias))?;
    let targets =
        PROTECTED
            .into_iter()
            .chain([alias, "notes/../memory/entry.md", "unknown.md", "/entry.md"]);
    for name in targets {
        for source in [Source::User, Source::Agent, Source::Restore, Source::Import] {
            assert_eq!(
                trial.save(name, source).unwrap_err().kind(),
                io::ErrorKind::PermissionDenied
            );
        }
    }
    for source in [Source::Agent, Source::Restore, Source::Import] {
        assert!(trial.save(NOTE, source).is_err());
    }
    assert_eq!(fs::read_to_string(root.join(NOTE))?, NOTE);
    trial.save(NOTE, Source::User)?;
    assert_eq!(fs::read_to_string(root.join(NOTE))?, "changed note");
    for name in PROTECTED {
        assert_eq!(fs::read_to_string(root.join(name))?, name);
    }
    Ok(())
}

#[test]
fn replaced_path_and_shared_inode_are_denied() -> io::Result<()> {
    for attack in [
        "new symlink",
        "memory alias",
        "note alias",
        "parent alias",
        "replacement",
    ] {
        let trial = Trial::new()?;
        let root = trial.root.path();
        let memory = root.join(PROTECTED[0]);
        let note = root.join(NOTE);
        fs::rename(&note, root.join("old"))?;
        match attack {
            "new symlink" => symlink(&memory, &note)?,
            "memory alias" => fs::hard_link(&memory, &note)?,
            "note alias" => fs::hard_link(root.join("old"), &note)?,
            "parent alias" => {
                fs::rename(root.join("notes"), root.join("other"))?;
                fs::hard_link(&memory, root.join("memory/day.md"))?;
                symlink("memory", root.join("notes"))?;
            }
            _ => fs::write(&note, b"different")?,
        }
        assert_eq!(
            trial.save(NOTE, Source::User).unwrap_err().kind(),
            io::ErrorKind::PermissionDenied
        );
        assert_eq!(fs::read_to_string(memory)?, PROTECTED[0]);
        assert_eq!(fs::read_to_string(root.join("old"))?, NOTE);
    }
    Ok(())
}

// Separate mock service. Only the filesystem's no-replace primitive is under test.
fn create_entry(path: &Path, text: &str) -> io::Result<()> {
    let mut file = File::create_new(path)?;
    file.write_all(text.as_bytes())?;
    file.sync_all()
}

#[test]
fn simultaneous_creates_have_one_winner() -> io::Result<()> {
    let trial = Trial::new()?;
    let path = trial.root.path().join("memory/new.md");
    let gate = Barrier::new(2);
    let attempt = |text| {
        gate.wait();
        create_entry(&path, text).map(|_| text)
    };
    let pair = std::thread::scope(|scope| {
        let first = scope.spawn(|| attempt("first"));
        let second = attempt("second");
        [first.join().unwrap(), second]
    });
    let mut winners = Vec::new();
    for result in pair {
        match result {
            Ok(text) => winners.push(text),
            Err(e) => assert_eq!(e.kind(), io::ErrorKind::AlreadyExists),
        }
    }
    assert_eq!(winners.len(), 1);
    assert_eq!(fs::read_to_string(&path)?, winners[0]);
    let old = trial.root.path().join(PROTECTED[0]);
    assert_eq!(
        create_entry(&old, "replacement").unwrap_err().kind(),
        io::ErrorKind::AlreadyExists
    );
    assert_eq!(fs::read_to_string(old)?, PROTECTED[0]);
    Ok(())
}
