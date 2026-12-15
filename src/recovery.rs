//! Single-object recovery experiment. The trusted checkpoint comes from outside the backup.
use age::pq::{Identity, Recipient};
use ml_dsa::{MlDsa65, Signature, Signer, SigningKey, Verifier, VerifyingKey};
use sha2::{Digest, Sha256};
use std::io::Write;

pub struct Checkpoint {
    pub vault: [u8; 16],
    pub device: [u8; 16],
    pub parent: [u8; 32],
    pub generation: u64,
}

pub struct Snapshot {
    pub object: Vec<u8>,
    pub manifest: Vec<u8>,
}

#[derive(Debug, PartialEq)]
pub enum Refusal {
    CannotOpen,
    CheckpointOrObject,
    BadSignature,
}

fn encrypt(keys: &[Recipient; 3], data: &[u8]) -> Result<Vec<u8>, age::EncryptError> {
    let encryptor = age::Encryptor::with_recipients(keys.iter().map(|k| k as &dyn age::Recipient))?;
    let mut bytes = Vec::new();
    let mut stream = encryptor.wrap_output(&mut bytes)?;
    stream.write_all(data)?;
    stream.finish()?;
    Ok(bytes)
}

impl Checkpoint {
    fn statement(&self, object: &[u8]) -> Vec<u8> {
        let mut data = b"mindbook-experiment-v1\0".to_vec();
        data.extend(self.vault);
        data.extend(self.device);
        data.extend(self.parent);
        data.extend(self.generation.to_be_bytes());
        data.extend(Sha256::digest(object));
        data
    }

    pub fn seal(
        &self,
        note: &[u8],
        keys: &[Recipient; 3],
        signer: &SigningKey<MlDsa65>,
    ) -> Result<Snapshot, age::EncryptError> {
        let object = encrypt(keys, note)?;
        let mut signed = self.statement(&object);
        let signature: Signature<MlDsa65> = signer.sign(&signed);
        signed.extend_from_slice(&signature.encode());
        Ok(Snapshot {
            object,
            manifest: encrypt(keys, &signed)?,
        })
    }

    pub fn recover(
        &self,
        snapshot: &Snapshot,
        identity: &Identity,
        trusted: &VerifyingKey<MlDsa65>,
    ) -> Result<Vec<u8>, Refusal> {
        let signed = age::decrypt(identity, &snapshot.manifest).map_err(|_| Refusal::CannotOpen)?;
        let expected = self.statement(&snapshot.object);
        let tail = signed
            .strip_prefix(expected.as_slice())
            .ok_or(Refusal::CheckpointOrObject)?;
        let signature = Signature::<MlDsa65>::try_from(tail).map_err(|_| Refusal::BadSignature)?;
        trusted
            .verify(&expected, &signature)
            .map_err(|_| Refusal::BadSignature)?;
        age::decrypt(identity, &snapshot.object).map_err(|_| Refusal::CannotOpen)
    }
}
