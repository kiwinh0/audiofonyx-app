//! Provider-neutral types shared by the Audiofonyx clients and adapters.
//!
//! Remote identifiers are deliberately opaque. Callers must retain the source
//! context (server and account) when storing or looking them up.

use serde::{Deserialize, Serialize};
use std::fmt;
use url::Url;

/// A remote media identifier. Its meaning is defined by a provider and server.
pub type RemoteId = String;

/// Stable local identity for a configured server.
pub type ServerId = String;

/// Stable local identity for an account on a configured server.
pub type AccountId = String;

/// Identifies a server family. Provider-specific IDs must never be compared
/// across providers even if their textual representation happens to match.
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ProviderKind {
    Audiofonyx,
}

/// A checked server address. Credentials and tokens are deliberately excluded.
#[derive(Clone, Eq, PartialEq, Serialize, Deserialize)]
pub struct ServerEndpoint(Url);

impl ServerEndpoint {
    /// Parse an absolute HTTP(S) URL suitable as an API base address.
    ///
    /// User information, query strings, and fragments are rejected so a
    /// credential cannot accidentally be embedded in a server URL.
    pub fn parse(input: &str) -> Result<Self, EndpointError> {
        let url = Url::parse(input).map_err(|_| EndpointError::InvalidUrl)?;
        if !matches!(url.scheme(), "http" | "https")
            || url.host_str().is_none()
            || !url.username().is_empty()
            || url.password().is_some()
            || url.query().is_some()
            || url.fragment().is_some()
        {
            return Err(EndpointError::UnsupportedOrUnsafeUrl);
        }
        Ok(Self(url))
    }

    pub fn as_url(&self) -> &Url {
        &self.0
    }
}

impl fmt::Debug for ServerEndpoint {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_tuple("ServerEndpoint")
            .field(&self.0.as_str())
            .finish()
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EndpointError {
    InvalidUrl,
    UnsupportedOrUnsafeUrl,
}

impl fmt::Display for EndpointError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidUrl => f.write_str("server address is not a valid absolute URL"),
            Self::UnsupportedOrUnsafeUrl => {
                f.write_str("server address must use HTTP or HTTPS and contain no credentials, query, or fragment")
            }
        }
    }
}

impl std::error::Error for EndpointError {}

/// Locally configured server. Account secrets are stored by a platform vault,
/// never in this serializable record.
#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct ServerConfig {
    pub id: ServerId,
    pub provider: ProviderKind,
    pub display_name: String,
    pub endpoint: ServerEndpoint,
}

/// A provider item together with the account namespace that owns its ID.
#[derive(Clone, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
pub struct RemoteRef {
    pub scope: SourceScope,
    pub provider: ProviderKind,
    pub id: RemoteId,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum RepeatMode {
    #[default]
    Off,
    All,
    One,
}

/// Ordered playback queue state, independent of any platform media engine.
#[derive(Clone, Debug, Default, Eq, PartialEq, Serialize, Deserialize)]
pub struct PlaybackQueue {
    items: Vec<RemoteRef>,
    current: Option<usize>,
    repeat: RepeatMode,
}

impl PlaybackQueue {
    pub fn items(&self) -> &[RemoteRef] {
        &self.items
    }

    pub fn current(&self) -> Option<&RemoteRef> {
        self.current.and_then(|index| self.items.get(index))
    }

    pub fn current_index(&self) -> Option<usize> {
        self.current
    }

    /// Move one occurrence and follow the selected entry across the shift.
    pub fn move_entry(&mut self, from: usize, to: usize) -> bool {
        if from >= self.items.len() || to >= self.items.len() {
            return false;
        }
        let entry = self.items.remove(from);
        self.items.insert(to, entry);
        self.current = self.current.map(|i| match i {
            i if i == from => to,
            i if from < i && i <= to => i - 1,
            i if to <= i && i < from => i + 1,
            i => i,
        });
        true
    }

    /// Select a queue entry by zero-based position.
    pub fn select(&mut self, index: usize) -> bool {
        if index >= self.items.len() {
            return false;
        }
        self.current = Some(index);
        true
    }

    pub fn repeat_mode(&self) -> RepeatMode {
        self.repeat
    }

    pub fn set_repeat_mode(&mut self, mode: RepeatMode) {
        self.repeat = mode;
    }

    /// Append an item and select it if the queue was empty.
    pub fn enqueue(&mut self, item: RemoteRef) {
        self.items.push(item);
        if self.current.is_none() {
            self.current = Some(0);
        }
    }

    /// Insert after the current item; if there is no selection, select the new
    /// item. Existing next items retain their order after the insertion.
    pub fn play_next(&mut self, item: RemoteRef) {
        let insertion = self.current.map_or(0, |index| index + 1);
        self.items.insert(insertion, item);
        if self.current.is_none() {
            self.current = Some(0);
        }
    }

    /// Remove an item by queue position and keep the selection valid.
    pub fn remove(&mut self, index: usize) -> Option<RemoteRef> {
        if index >= self.items.len() {
            return None;
        }
        let removed = self.items.remove(index);
        self.current = match self.current {
            Some(_current) if self.items.is_empty() => None,
            Some(current) if index < current => Some(current - 1),
            Some(current) if index == current => Some(current.min(self.items.len() - 1)),
            other => other,
        };
        Some(removed)
    }

    /// Advance according to repeat mode. Repeat-one intentionally keeps the
    /// current item; the player decides whether to restart its media position.
    pub fn advance(&mut self) -> Option<&RemoteRef> {
        let current = self.current?;
        if self.repeat == RepeatMode::One {
            return self.items.get(current);
        }
        if current + 1 < self.items.len() {
            self.current = Some(current + 1);
        } else if self.repeat == RepeatMode::All && !self.items.is_empty() {
            self.current = Some(0);
        } else {
            return None;
        }
        self.current()
    }

    pub fn previous(&mut self) -> Option<&RemoteRef> {
        let current = self.current?;
        if current > 0 {
            self.current = Some(current - 1);
        } else if self.repeat == RepeatMode::All && !self.items.is_empty() {
            self.current = Some(self.items.len() - 1);
        }
        self.current()
    }
}

/// Source namespace required to safely interpret a remote identifier.
#[derive(Clone, Debug, Eq, Hash, PartialEq, Serialize, Deserialize)]
pub struct SourceScope {
    pub server_id: ServerId,
    pub account_id: AccountId,
}

/// Provider feature support is explicit and may differ by server version/user.
#[derive(Clone, Debug, Default, Eq, PartialEq, Serialize, Deserialize)]
pub struct Capabilities {
    pub library_sync: bool,
    pub playlists_read: bool,
    pub playlists_edit: bool,
    pub favorites_read: bool,
    pub favorites_edit: bool,
    pub search: bool,
    pub stream_original: bool,
    pub stream_transcode: bool,
    pub websocket_events: bool,
}

/// Common audio metadata. Provider IDs remain attached as opaque strings.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Track {
    pub id: RemoteId,
    pub title: String,
    pub artist: Option<String>,
    pub album: Option<String>,
    pub duration_seconds: Option<f64>,
    pub track_number: Option<u32>,
    #[serde(default)]
    pub disc_number: Option<u32>,
    pub year: Option<i32>,
    #[serde(default)]
    pub album_id: Option<String>,
    #[serde(default)]
    pub has_cover: bool,
    #[serde(default)]
    pub release_kind: Option<String>,
    #[serde(default)]
    pub podcast_id: Option<String>,
    #[serde(default)]
    pub episode_id: Option<String>,
    #[serde(default)]
    pub podcast_title: Option<String>,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn item(id: &str) -> RemoteRef {
        RemoteRef {
            scope: SourceScope {
                server_id: "server-a".into(),
                account_id: "account-a".into(),
            },
            provider: ProviderKind::Audiofonyx,
            id: id.into(),
        }
    }

    #[test]
    fn endpoint_rejects_embedded_secrets_and_non_http_schemes() {
        assert!(ServerEndpoint::parse("https://user:pass@example.org").is_err());
        assert!(ServerEndpoint::parse("file:///tmp/server").is_err());
        assert!(ServerEndpoint::parse("https://example.org/api?token=secret").is_err());
        assert!(ServerEndpoint::parse("https://example.org/music/").is_ok());
    }

    #[test]
    fn queue_selection_tracks_insertion_and_removal() {
        let mut queue = PlaybackQueue::default();
        queue.enqueue(item("a"));
        queue.enqueue(item("c"));
        queue.play_next(item("b"));
        assert_eq!(
            queue
                .items()
                .iter()
                .map(|x| x.id.as_str())
                .collect::<Vec<_>>(),
            ["a", "b", "c"]
        );
        assert_eq!(queue.advance().map(|x| x.id.as_str()), Some("b"));
        queue.remove(0);
        assert_eq!(queue.current_index(), Some(0));
        assert_eq!(queue.current().map(|x| x.id.as_str()), Some("b"));
        queue.remove(0);
        assert_eq!(queue.current().map(|x| x.id.as_str()), Some("c"));
        queue.remove(0);
        assert_eq!(queue.current(), None);
    }

    #[test]
    fn queue_selection_rejects_out_of_range_positions() {
        let mut queue = PlaybackQueue::default();
        queue.enqueue(item("a"));
        queue.enqueue(item("b"));
        assert!(queue.select(1));
        assert_eq!(queue.current().unwrap().id, "b");
        assert!(!queue.select(2));
        assert_eq!(queue.current_index(), Some(1));
    }

    #[test]
    fn repeat_modes_have_distinct_end_of_queue_behavior() {
        let mut queue = PlaybackQueue::default();
        queue.enqueue(item("a"));
        queue.enqueue(item("b"));
        queue.set_repeat_mode(RepeatMode::One);
        assert_eq!(queue.advance().map(|x| x.id.as_str()), Some("a"));
        queue.set_repeat_mode(RepeatMode::All);
        assert_eq!(queue.advance().map(|x| x.id.as_str()), Some("b"));
        assert_eq!(queue.advance().map(|x| x.id.as_str()), Some("a"));
        assert_eq!(queue.previous().map(|x| x.id.as_str()), Some("b"));
        queue.set_repeat_mode(RepeatMode::Off);
        assert_eq!(queue.previous().map(|x| x.id.as_str()), Some("a"));
        assert_eq!(queue.advance().map(|x| x.id.as_str()), Some("b"));
        assert_eq!(queue.advance(), None);
    }
}

/// Resolve explicit release metadata before considering title suffixes.
/// A page of artist credits is never evidence of the full album's track count.
pub fn release_kind(tag: Option<&str>, title: &str) -> &'static str {
    let kind = |value: &str| match value {
        "single" | "sencillo" => Some("single"),
        "ep" | "extended play" => Some("ep"),
        "compilation" | "recopilación" | "recopilatorio" | "anthology" => Some("compilation"),
        "live" | "en vivo" | "en directo" => Some("live"),
        "album" | "álbum" => Some("album"),
        _ => None,
    };
    if let Some(tag) = tag {
        let tags = tag.to_lowercase();
        let mut types = tags
            .split([';', ',', '+', '/'])
            .filter_map(|s| kind(s.trim()));
        if let Some(specific) = types.clone().find(|t| *t != "album") {
            return specific;
        }
        if let Some(primary) = types.next() {
            return primary;
        }
    }
    let name = title.trim().to_lowercase();
    for (open, close) in [(" (", ")"), (" [", "]"), (" - ", ""), (" – ", "")] {
        if let Some((_, label)) = name.rsplit_once(open)
            && let Some(result) = label.strip_suffix(close).and_then(kind)
        {
            return result;
        }
    }
    "album"
}

#[test]
fn explicit_release_types_win_over_title_markers() {
    assert_eq!(release_kind(Some("Album; Compilation"), "X"), "compilation");
    assert_eq!(release_kind(Some("album"), "X - Single"), "album");
    assert_eq!(release_kind(None, "X (EP)"), "ep");
    assert_eq!(release_kind(None, "X - Single"), "single");
    assert_eq!(release_kind(None, "Live Forever"), "album");
}
