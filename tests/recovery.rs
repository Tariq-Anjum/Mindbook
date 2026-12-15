use age::{pq::Identity, secrecy::ExposeSecret};
use mindbook_lib::recovery::{Checkpoint, Refusal, Snapshot};
use ml_dsa::{Generate, Keypair, MlDsa65, SigningKey, VerifyingKey};
use sha2::{Digest, Sha256};
use std::{
    fs,
    io::{self, BufRead, Write},
    process::{Command, Stdio},
};

const TRUSTED: Checkpoint = Checkpoint {
    vault: [1; 16],
    device: [2; 16],
    parent: [3; 32],
    generation: 7,
};

#[test]
fn reject_untrusted_backups() {
    let device = Identity::generate();
    let keys = [
        device.to_public(),
        Identity::generate().to_public(),
        Identity::generate().to_public(),
    ];
    let signer = SigningKey::<MlDsa65>::generate();
    let mut copy = TRUSTED.seal(b"sample", &keys, &signer).unwrap();
    let verify = |checkpoint: &Checkpoint, item: &Snapshot| {
        checkpoint.recover(item, &device, &signer.verifying_key())
    };
    assert_eq!(
        TRUSTED.recover(&copy, &Identity::generate(), &signer.verifying_key()),
        Err(Refusal::CannotOpen)
    );
    let forged = TRUSTED
        .seal(b"substitute", &keys, &SigningKey::generate())
        .unwrap();
    assert_eq!(verify(&TRUSTED, &forged), Err(Refusal::BadSignature));
    for checkpoint in [
        Checkpoint {
            generation: 8,
            ..TRUSTED
        },
        Checkpoint {
            parent: [0; 32],
            ..TRUSTED
        },
        Checkpoint {
            vault: [0; 16],
            ..TRUSTED
        },
        Checkpoint {
            device: [0; 16],
            ..TRUSTED
        },
    ] {
        assert_eq!(verify(&checkpoint, &copy), Err(Refusal::CheckpointOrObject));
    }
    copy.object[0] ^= 1;
    assert_eq!(verify(&TRUSTED, &copy), Err(Refusal::CheckpointOrObject));
    copy.object[0] ^= 1;
    copy.manifest.pop();
    assert_eq!(verify(&TRUSTED, &copy), Err(Refusal::CannotOpen));
    #[allow(deprecated)] // Exercise rejection of a real legacy recipient.
    let legacy = age::x25519::Identity::generate().to_public().to_string();
    assert!(legacy.parse::<age::pq::Recipient>().is_err());
}

#[test]
fn offline_recovery() {
    if std::env::var_os("MINDBOOK_CHILD").is_some() {
        verify_in_child();
        return;
    }
    let dir = tempfile::tempdir().unwrap();
    let desktop = Identity::generate();
    let phone = Identity::generate();
    let offline = Identity::generate();
    let signer = SigningKey::generate();
    let pin = signer.verifying_key();
    let keys = [desktop.to_public(), phone.to_public(), offline.to_public()];
    let marker = format!(
        "Private sample {}\r\n",
        dir.path().file_name().unwrap().to_string_lossy()
    );
    let copy = TRUSTED.seal(marker.as_bytes(), &keys, &signer).unwrap();
    for key in [&desktop, &phone] {
        assert!(TRUSTED.recover(&copy, key, &pin).unwrap() == marker.as_bytes());
    }
    fs::write(dir.path().join("object"), copy.object).unwrap();
    fs::write(dir.path().join("manifest"), copy.manifest).unwrap();
    drop((signer, desktop, phone));
    let out = recover_in_child(dir.path(), &offline, &pin);
    assert!(out.status.success());
    let digest = format!("{:02x?}", Sha256::digest(marker.as_bytes()).as_slice());
    assert!(String::from_utf8_lossy(&out.stdout).contains(&digest));
    let clean = |data: &[u8]| {
        !data
            .windows(marker.trim_end().len())
            .any(|w| w == marker.trim_end().as_bytes())
    };
    assert!(clean(&out.stdout) && clean(&out.stderr));
    for entry in fs::read_dir(dir.path()).unwrap() {
        assert!(clean(&fs::read(entry.unwrap().path()).unwrap()));
    }
}

fn verify_in_child() {
    let mut lines = io::stdin().lock().lines();
    let identity = lines.next().unwrap().unwrap().parse::<Identity>().unwrap();
    let pin: Vec<u8> = serde_json::from_str(&lines.next().unwrap().unwrap()).unwrap();
    let key = VerifyingKey::decode(pin.as_slice().try_into().unwrap());
    let copy = Snapshot {
        object: fs::read("object").unwrap(),
        manifest: fs::read("manifest").unwrap(),
    };
    let bytes = TRUSTED.recover(&copy, &identity, &key).unwrap();
    println!("{:02x?}", Sha256::digest(bytes).as_slice());
}

fn recover_in_child(
    dir: &std::path::Path,
    offline: &Identity,
    pin: &VerifyingKey<MlDsa65>,
) -> std::process::Output {
    let mut child = Command::new(std::env::current_exe().unwrap())
        .args(["--exact", "offline_recovery", "--nocapture"])
        .current_dir(dir)
        .env_clear()
        .env("MINDBOOK_CHILD", "1")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    let mut pipe = child.stdin.take().unwrap();
    writeln!(pipe, "{}", offline.to_string().expose_secret()).unwrap();
    writeln!(
        pipe,
        "{}",
        serde_json::to_string(pin.encode().as_slice()).unwrap()
    )
    .unwrap();
    drop(pipe);
    child.wait_with_output().unwrap()
}
