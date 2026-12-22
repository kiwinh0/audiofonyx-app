//! Credential storage contracts and platform secret-store implementations.
//! Access tokens belong in a system vault, never in the SQLite database.

use async_trait::async_trait;
use std::fmt;
use thiserror::Error;
use zeroize::Zeroize;

#[derive(Clone, Eq, Hash, PartialEq)]
pub struct CredentialKey(String);

impl CredentialKey {
    pub fn new(reference: impl Into<String>) -> Result<Self, CredentialError> {
        let reference = reference.into();
        if reference.trim().is_empty() {
            return Err(CredentialError::InvalidKey);
        }
        Ok(Self(reference))
    }

    pub fn as_str(&self) -> &str {
        &self.0
    }
}

impl fmt::Debug for CredentialKey {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_tuple("CredentialKey").field(&"[redacted]").finish()
    }
}

/// Short-lived secret material with best-effort memory zeroization and a
/// redacted Debug representation. This does not replace the OS secret store.
pub struct SecretString(String);

impl SecretString {
    pub fn new(value: String) -> Self {
        Self(value)
    }

    pub fn expose_secret(&self) -> &str {
        &self.0
    }
}

impl Clone for SecretString {
    fn clone(&self) -> Self {
        Self(self.0.clone())
    }
}

impl Drop for SecretString {
    fn drop(&mut self) {
        self.0.zeroize();
    }
}

impl fmt::Debug for SecretString {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("SecretString([redacted])")
    }
}

#[derive(Debug, Error)]
pub enum CredentialError {
    #[error("credential reference is empty")]
    InvalidKey,
    #[error("platform credential store is unavailable or rejected the request")]
    BackendUnavailable,
    #[error("stored credential is not valid UTF-8")]
    InvalidEncoding,
}

#[async_trait]
pub trait CredentialStore: Send + Sync {
    async fn store(&self, key: &CredentialKey, value: &SecretString)
    -> Result<(), CredentialError>;
    async fn retrieve(&self, key: &CredentialKey) -> Result<Option<SecretString>, CredentialError>;
    /// Delete a reference. Removing an already-absent entry should succeed so
    /// durable cleanup jobs can be retried after a crash.
    async fn delete(&self, key: &CredentialKey) -> Result<(), CredentialError>;
}

#[cfg(target_os = "linux")]
mod linux {
    use super::*;
    use secret_service::{EncryptionType, SecretService};
    use std::collections::HashMap;

    const APPLICATION_ATTRIBUTE: &str = "application";
    const CREDENTIAL_ATTRIBUTE: &str = "credential_ref";
    const APPLICATION_ID: &str = "org.audiofonyx.Audiofonyx";

    /// Secret Service client backed by the desktop's default collection
    /// (GNOME Keyring, KWallet, or another Secret Service implementation).
    #[derive(Clone, Copy, Debug, Default)]
    pub struct LinuxCredentialStore;

    impl LinuxCredentialStore {
        async fn matching_items<'a>(
            service: &'a SecretService<'_>,
            key: &'a CredentialKey,
        ) -> Result<Vec<secret_service::Item<'a>>, CredentialError> {
            let attributes = HashMap::from([
                (APPLICATION_ATTRIBUTE, APPLICATION_ID),
                (CREDENTIAL_ATTRIBUTE, key.as_str()),
            ]);
            let results = service
                .search_items(attributes)
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?;
            let mut items = results.unlocked;
            for item in results.locked {
                item.unlock()
                    .await
                    .map_err(|_| CredentialError::BackendUnavailable)?;
                items.push(item);
            }
            Ok(items)
        }
    }

    #[async_trait]
    impl CredentialStore for LinuxCredentialStore {
        async fn store(
            &self,
            key: &CredentialKey,
            value: &SecretString,
        ) -> Result<(), CredentialError> {
            let service = SecretService::connect(EncryptionType::Dh)
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?;
            let collection = service
                .get_default_collection()
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?;
            if collection
                .is_locked()
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?
            {
                collection
                    .unlock()
                    .await
                    .map_err(|_| CredentialError::BackendUnavailable)?;
            }
            let attributes = HashMap::from([
                (APPLICATION_ATTRIBUTE, APPLICATION_ID),
                (CREDENTIAL_ATTRIBUTE, key.as_str()),
            ]);
            let label = format!("Audiofonyx credential {}", key.as_str());
            collection
                .create_item(
                    &label,
                    attributes,
                    value.expose_secret().as_bytes(),
                    true,
                    "text/plain",
                )
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?;
            Ok(())
        }

        async fn retrieve(
            &self,
            key: &CredentialKey,
        ) -> Result<Option<SecretString>, CredentialError> {
            let service = SecretService::connect(EncryptionType::Dh)
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?;
            let mut items = Self::matching_items(&service, key).await?;
            let Some(item) = items.pop() else {
                return Ok(None);
            };
            let bytes = item
                .get_secret()
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?;
            let mut text = match String::from_utf8(bytes) {
                Ok(text) => text,
                Err(error) => {
                    let mut raw = error.into_bytes();
                    raw.zeroize();
                    return Err(CredentialError::InvalidEncoding);
                }
            };
            let value = SecretString::new(text.clone());
            text.zeroize();
            Ok(Some(value))
        }

        async fn delete(&self, key: &CredentialKey) -> Result<(), CredentialError> {
            let service = SecretService::connect(EncryptionType::Dh)
                .await
                .map_err(|_| CredentialError::BackendUnavailable)?;
            for item in Self::matching_items(&service, key).await? {
                item.delete()
                    .await
                    .map_err(|_| CredentialError::BackendUnavailable)?;
            }
            Ok(())
        }
    }
}

#[cfg(target_os = "linux")]
pub use linux::LinuxCredentialStore;

#[cfg(test)]
mod tests {
    use super::*;
    use std::{collections::HashMap, sync::Mutex};

    #[derive(Default)]
    struct MemoryStore(Mutex<HashMap<CredentialKey, String>>);

    #[async_trait]
    impl CredentialStore for MemoryStore {
        async fn store(
            &self,
            key: &CredentialKey,
            value: &SecretString,
        ) -> Result<(), CredentialError> {
            self.0
                .lock()
                .unwrap()
                .insert(key.clone(), value.expose_secret().to_owned());
            Ok(())
        }

        async fn retrieve(
            &self,
            key: &CredentialKey,
        ) -> Result<Option<SecretString>, CredentialError> {
            Ok(self
                .0
                .lock()
                .unwrap()
                .get(key)
                .cloned()
                .map(SecretString::new))
        }

        async fn delete(&self, key: &CredentialKey) -> Result<(), CredentialError> {
            self.0.lock().unwrap().remove(key);
            Ok(())
        }
    }

    #[tokio::test]
    async fn credential_round_trip_and_delete() {
        let store = MemoryStore::default();
        let key = CredentialKey::new("account-reference-1").unwrap();
        let value = SecretString::new("sensitive-token".into());
        store.store(&key, &value).await.unwrap();
        assert_eq!(
            store.retrieve(&key).await.unwrap().unwrap().expose_secret(),
            "sensitive-token"
        );
        store.delete(&key).await.unwrap();
        assert!(store.retrieve(&key).await.unwrap().is_none());
    }

    #[test]
    fn secret_debug_output_never_contains_secret_contents() {
        let secret = SecretString::new("do-not-print-me".into());
        assert!(!format!("{secret:?}").contains("do-not-print-me"));
    }
}
