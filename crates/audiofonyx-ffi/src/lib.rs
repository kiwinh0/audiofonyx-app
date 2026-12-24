//! Narrow UniFFI boundary for Android. It returns safe metadata and queue
//! snapshots. Revocable credentials are held in zeroizing Rust secrets and are
//! never logged. Android supplies token bytes from its Keystore-backed store.

#[cfg(test)]
mod albums;
mod native;
use audiofonyx_auth::SecretString;
use audiofonyx_core::{CoreError as PlaybackError, PlaybackCoordinator, QueueItem};
use audiofonyx_models::{ProviderKind, RemoteRef, RepeatMode, ServerEndpoint, SourceScope, Track};
use native::{FfiAudiofonyxCatalog, FfiAudiofonyxIdentity, FfiAudiofonyxServer};
use std::sync::{
    Arc,
    atomic::{AtomicU64, Ordering},
};
use thiserror::Error;

uniffi::setup_scaffolding!();

/// Batch normalization keeps phone, car and desktop credit parsing identical.
#[uniffi::export]
pub fn split_artist_credits(values: Vec<String>) -> Vec<Vec<String>> {
    let mut credits = audiofonyx_core::music_search::Credits::default();
    for value in &values {
        credits.register(value);
    }
    values
        .iter()
        .map(|value| credits.names(value).to_vec())
        .collect()
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, uniffi::Enum)]
pub enum FfiProvider {
    Audiofonyx,
}

impl From<FfiProvider> for ProviderKind {
    fn from(provider: FfiProvider) -> Self {
        match provider {
            FfiProvider::Audiofonyx => Self::Audiofonyx,
        }
    }
}

impl From<ProviderKind> for FfiProvider {
    fn from(provider: ProviderKind) -> Self {
        match provider {
            ProviderKind::Audiofonyx => Self::Audiofonyx,
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiTrack {
    pub track_number: Option<u32>,
    pub disc_number: Option<u32>,
    pub year: Option<i32>,
    pub release_kind: String,
    pub server_id: String,
    pub account_id: String,
    pub provider: FfiProvider,
    pub id: String,
    pub title: String,
    pub artist: Option<String>,
    pub album: Option<String>,
    pub album_id: Option<String>,
    pub podcast_id: Option<String>,
    pub episode_id: Option<String>,
    pub podcast_title: Option<String>,
    pub has_cover: bool,
    pub duration_seconds: Option<f64>,
}

impl FfiTrack {
    fn remote_ref(&self) -> RemoteRef {
        RemoteRef {
            scope: SourceScope {
                server_id: self.server_id.clone(),
                account_id: self.account_id.clone(),
            },
            provider: self.provider.into(),
            id: self.id.clone(),
        }
    }

    fn from_parts(reference: &RemoteRef, metadata: &Track) -> Self {
        Self {
            server_id: reference.scope.server_id.clone(),
            account_id: reference.scope.account_id.clone(),
            provider: reference.provider.into(),
            id: reference.id.clone(),
            title: metadata.title.clone(),
            artist: metadata.artist.clone(),
            album: metadata.album.clone(),
            album_id: metadata.album_id.clone(),
            podcast_id: metadata.podcast_id.clone(),
            episode_id: metadata.episode_id.clone(),
            podcast_title: metadata.podcast_title.clone(),
            has_cover: metadata.has_cover,
            track_number: metadata.track_number,
            disc_number: metadata.disc_number,
            year: metadata.year,
            release_kind: metadata.release_kind.clone().unwrap_or_else(|| {
                audiofonyx_models::release_kind(None, metadata.album.as_deref().unwrap_or_default())
                    .into()
            }),
            duration_seconds: metadata.duration_seconds,
        }
    }
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct QueueSnapshot {
    pub items: Vec<FfiTrack>,
    pub current_index: Option<u32>,
    pub repeat_mode: FfiRepeatMode,
}

#[derive(Clone, Debug, Eq, PartialEq, uniffi::Record)]
pub struct FfiMusicLibrary {
    pub id: String,
    pub name: String,
}

#[derive(Clone, Debug, Eq, PartialEq, uniffi::Record)]
pub struct FfiMusicPlaylist {
    pub id: String,
    pub name: String,
    /// Native listings return summaries; fetch entries separately.
    pub track_ids: Vec<String>,
    /// Up to four tracks whose covers stand for the list.
    pub cover_track_ids: Vec<String>,
}

#[derive(uniffi::Record)]
pub struct FfiPlaylistEntry {
    pub track: FfiTrack,
    pub token: String,
    pub position: u32,
}

#[derive(uniffi::Record)]
pub struct FfiPlaylistEntries {
    pub entries: Vec<FfiPlaylistEntry>,
    pub next: Option<u32>,
}

#[derive(uniffi::Record)]
pub struct FfiPlaylistPermissions {
    pub edit_tracks: bool,
    pub rename: bool,
    pub reorder: bool,
}

#[derive(uniffi::Record)]
pub struct FfiPlaylistCreation {
    pub id: String,
    pub tracks_saved: bool,
}

#[derive(Clone, Debug, Eq, PartialEq, uniffi::Record)]
pub struct FfiMusicEntry {
    pub id: String,
    pub name: String,
}

#[derive(uniffi::Record)]
pub struct FfiCollectionPage {
    pub entries: Vec<FfiMusicEntry>,
    pub next: Option<u32>,
}

#[derive(uniffi::Record)]
pub struct FfiDiscographyPage {
    pub tracks: Vec<FfiTrack>,
    pub next: Option<u32>,
    pub collaborators: Vec<FfiMusicEntry>,
}

#[derive(Clone, Copy, Debug, uniffi::Enum)]
pub enum FfiMusicCollection {
    Artist,
    Album,
    Playlist,
}

/// Keep secret bytes zeroized when dropped before the FFI transfer.
pub struct FfiSecretBytes(zeroize::Zeroizing<Vec<u8>>);

impl From<Vec<u8>> for FfiSecretBytes {
    fn from(bytes: Vec<u8>) -> Self {
        Self(zeroize::Zeroizing::new(bytes))
    }
}

impl From<FfiSecretBytes> for Vec<u8> {
    fn from(mut secret: FfiSecretBytes) -> Self {
        std::mem::take(&mut *secret.0)
    }
}

uniffi::custom_type!(FfiSecretBytes, Vec<u8>);

#[derive(Clone, Debug, Eq, PartialEq, uniffi::Record)]
pub struct FfiAudioDirectPlayProfile {
    pub container: String,
    pub audio_codec: Option<String>,
}

#[derive(Clone, Debug, Eq, PartialEq, uniffi::Record)]
pub struct FfiAudioTranscodingProfile {
    pub container: String,
    pub audio_codec: String,
}

#[derive(Clone, Debug, PartialEq, uniffi::Record)]
pub struct FfiPreparedAudio {
    pub stream_id: String,
    /// Opaque URI for a native ResolvingDataSource; contains no server URL.
    pub media_uri: String,
    pub track: FfiTrack,
}

#[derive(uniffi::Record)]
pub struct FfiReplayGain {
    pub track_db: Option<f64>,
    pub album_db: Option<f64>,
}

#[derive(uniffi::Record)]
pub struct FfiTrackPage {
    pub album_artists: Vec<FfiMusicEntry>,
    pub tracks: Vec<FfiTrack>,
    pub next: Option<u32>,
}

#[derive(uniffi::Record)]
pub struct FfiLyricLine {
    pub text: String,
    pub start_ms: Option<u64>,
}

#[derive(uniffi::Record)]
pub struct FfiLyrics {
    pub lines: Vec<FfiLyricLine>,
    pub plain: Option<String>,
    pub lrc: Option<String>,
}

fn ffi_lines(lines: Vec<audiofonyx_core::lyrics::Line>) -> Vec<FfiLyricLine> {
    lines
        .into_iter()
        .map(|line| FfiLyricLine {
            text: line.text,
            start_ms: line.start_ms,
        })
        .collect()
}

#[derive(uniffi::Record)]
pub struct FfiHttpHeader {
    pub name: String,
    /// Secret header bytes, exposed only to the native player's data source.
    pub value: FfiSecretBytes,
}

#[derive(uniffi::Record)]
pub struct FfiStreamRequest {
    pub uri: String,
    pub headers: Vec<FfiHttpHeader>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, uniffi::Enum)]
pub enum FfiRepeatMode {
    Off,
    All,
    One,
}

impl From<RepeatMode> for FfiRepeatMode {
    fn from(mode: RepeatMode) -> Self {
        match mode {
            RepeatMode::Off => Self::Off,
            RepeatMode::All => Self::All,
            RepeatMode::One => Self::One,
        }
    }
}

#[derive(Clone, Debug, Eq, Error, PartialEq, uniffi::Error)]
pub enum CoreError {
    #[error("server address is invalid or unsafe")]
    InvalidEndpoint,
    #[error("no active account is selected")]
    NoActiveAccount,
    #[error("track does not belong to the active account")]
    WrongAccountScope,
    #[error("track ID and title must not be empty")]
    InvalidTrack,
    #[error("queue position is outside the queue")]
    InvalidQueuePosition,
    #[error("the AudioFonyx server is unreachable")]
    ServerUnreachable,
    #[error("provider request failed")]
    ProviderUnavailable,
    #[error("the playlist entries changed since they were viewed")]
    PlaylistChanged,
    #[error("this server does not support safe playlist editing")]
    PlaylistReorderUnsupported,
    #[error("the account does not have permission for this action")]
    PermissionDenied,
    #[error("The server does not match the selected provider")]
    UnexpectedServer,
    #[error("provider page size or library selection is invalid")]
    InvalidLibraryRequest,
    #[error("credential input is empty or invalid")]
    InvalidCredentialInput,
    #[error("the username, password or code was rejected")]
    SignInRejected,
    #[error("the account needs a two-step verification code")]
    TotpRequired,
    #[error("too many sign-in attempts")]
    TooManyAttempts,
}

impl From<PlaybackError> for CoreError {
    fn from(error: PlaybackError) -> Self {
        match error {
            PlaybackError::NoActiveAccount => Self::NoActiveAccount,
            PlaybackError::WrongAccountScope => Self::WrongAccountScope,
            PlaybackError::InvalidTrack => Self::InvalidTrack,
            PlaybackError::InvalidQueuePosition => Self::InvalidQueuePosition,
        }
    }
}

#[derive(uniffi::Object, Default)]
pub struct AudiofonyxCore {
    playback: Arc<PlaybackCoordinator>,
    native_account_generation: Arc<AtomicU64>,
}

#[uniffi::export(async_runtime = "tokio")]
impl AudiofonyxCore {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    /// Validate and normalize a server URL without returning user information,
    /// query strings, or fragments that could contain credentials.
    pub fn validate_server_endpoint(&self, value: String) -> Result<String, CoreError> {
        audiofonyx_models::ServerEndpoint::parse(&value)
            .map(|endpoint| endpoint.as_url().to_string())
            .map_err(|_| CoreError::InvalidEndpoint)
    }

    pub async fn discover_audiofonyx(
        &self,
        endpoint: String,
    ) -> Result<FfiAudiofonyxServer, CoreError> {
        native::discover(endpoint).await
    }

    /// Trade a username and password for a token for this device.
    pub async fn issue_audiofonyx_token(
        &self,
        endpoint: String,
        username: String,
        password: Vec<u8>,
        totp_code: String,
        label: String,
    ) -> Result<Vec<u8>, CoreError> {
        native::issue_token(endpoint, username, password, totp_code, label).await
    }

    /// Sign in for the account and administration pages.
    pub async fn open_account_session(
        &self,
        endpoint: String,
        username: String,
        password: Vec<u8>,
        totp_code: String,
        expected_user_id: String,
    ) -> Result<Arc<native::FfiAccountSession>, CoreError> {
        native::open_session(endpoint, username, password, totp_code, expected_user_id).await
    }

    pub async fn identify_audiofonyx(
        &self,
        endpoint: String,
        token: Vec<u8>,
    ) -> Result<FfiAudiofonyxIdentity, CoreError> {
        native::identify(endpoint, token).await
    }

    pub async fn connect_audiofonyx(
        &self,
        endpoint: String,
        token: Vec<u8>,
        server_id: String,
        account_id: String,
        expected_user_id: Option<String>,
        expected_instance_id: Option<String>,
    ) -> Result<Arc<FfiAudiofonyxCatalog>, CoreError> {
        native::connect(
            self.playback.clone(),
            self.native_account_generation.clone(),
            SourceScope {
                server_id,
                account_id,
            },
            endpoint,
            token,
            expected_user_id,
            expected_instance_id,
        )
        .await
    }

    pub async fn probe_server(
        &self,
        provider: FfiProvider,
        address: String,
    ) -> Result<String, CoreError> {
        match provider {
            FfiProvider::Audiofonyx => self
                .discover_audiofonyx(address)
                .await
                .map(|server| server.name),
        }
    }

    /// Switching or signing out of an account atomically clears its queue.
    pub fn activate_account(
        &self,
        server_id: String,
        account_id: String,
    ) -> Result<QueueSnapshot, CoreError> {
        if server_id.trim().is_empty() || account_id.trim().is_empty() {
            return Err(CoreError::NoActiveAccount);
        }
        self.native_account_generation
            .fetch_add(1, Ordering::SeqCst);
        let scope = SourceScope {
            server_id,
            account_id,
        };
        Ok(snapshot(self.playback.activate_account(scope)))
    }

    pub fn clear_active_account(&self) {
        self.native_account_generation
            .fetch_add(1, Ordering::SeqCst);
        self.playback.clear_active_account();
    }

    pub fn enqueue(&self, track: FfiTrack) -> Result<QueueSnapshot, CoreError> {
        self.playback
            .enqueue(core_item(track)?)
            .map(snapshot)
            .map_err(Into::into)
    }

    pub fn play_next(&self, track: FfiTrack) -> Result<QueueSnapshot, CoreError> {
        self.playback
            .play_next(core_item(track)?)
            .map(snapshot)
            .map_err(Into::into)
    }

    pub fn replace_queue(
        &self,
        tracks: Vec<FfiTrack>,
        current_index: u32,
    ) -> Result<QueueSnapshot, CoreError> {
        let tracks = tracks
            .into_iter()
            .map(core_item)
            .collect::<Result<Vec<_>, _>>()?;
        self.playback
            .replace_queue(tracks, current_index as usize)
            .map(snapshot)
            .map_err(Into::into)
    }

    pub fn select_queue_item(&self, position: u32) -> Result<QueueSnapshot, CoreError> {
        self.playback
            .select(position as usize)
            .map(snapshot)
            .map_err(Into::into)
    }

    pub fn next(&self) -> Result<QueueSnapshot, CoreError> {
        self.playback.next().map(snapshot).map_err(Into::into)
    }

    pub fn previous(&self) -> Result<QueueSnapshot, CoreError> {
        self.playback.previous().map(snapshot).map_err(Into::into)
    }

    pub fn remove(&self, position: u32) -> Result<QueueSnapshot, CoreError> {
        self.playback
            .remove(position as usize)
            .map(snapshot)
            .map_err(Into::into)
    }

    pub fn set_repeat_mode(&self, mode: FfiRepeatMode) -> QueueSnapshot {
        snapshot(self.playback.set_repeat_mode(match mode {
            FfiRepeatMode::Off => RepeatMode::Off,
            FfiRepeatMode::All => RepeatMode::All,
            FfiRepeatMode::One => RepeatMode::One,
        }))
    }

    pub fn queue_snapshot(&self) -> QueueSnapshot {
        snapshot(self.playback.snapshot())
    }
}

fn core_item(track: FfiTrack) -> Result<QueueItem, CoreError> {
    if track.server_id.trim().is_empty() || track.account_id.trim().is_empty() {
        return Err(CoreError::NoActiveAccount);
    }
    Ok(QueueItem {
        reference: track.remote_ref(),
        metadata: Track {
            id: track.id,
            title: track.title,
            artist: track.artist,
            album: track.album,
            duration_seconds: track.duration_seconds,
            track_number: track.track_number,
            disc_number: track.disc_number,
            year: track.year,
            album_id: track.album_id,
            has_cover: track.has_cover,
            release_kind: Some(track.release_kind),
            podcast_id: track.podcast_id,
            episode_id: track.episode_id,
            podcast_title: track.podcast_title,
        },
    })
}

fn snapshot(state: audiofonyx_core::QueueSnapshot) -> QueueSnapshot {
    let items = state
        .items
        .iter()
        .map(|item| FfiTrack::from_parts(&item.reference, &item.metadata))
        .collect();
    QueueSnapshot {
        items,
        current_index: state
            .current_index
            .and_then(|index| u32::try_from(index).ok()),
        repeat_mode: state.repeat_mode.into(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use albums::BrowseIndex;
    use std::collections::HashMap;

    fn track(server: &str, account: &str, id: &str) -> FfiTrack {
        FfiTrack {
            server_id: server.into(),
            account_id: account.into(),
            provider: FfiProvider::Audiofonyx,
            id: id.into(),
            title: format!("Track {id}"),
            artist: Some("Artist".into()),
            album: Some("Album".into()),
            album_id: None,
            podcast_id: None,
            episode_id: None,
            podcast_title: None,
            has_cover: false,
            duration_seconds: Some(180.0),
            track_number: None,
            disc_number: None,
            year: None,
            release_kind: "album".into(),
        }
    }

    #[test]
    fn native_queue_keeps_episode_identity_and_show_metadata() {
        let core = AudiofonyxCore::new();
        core.activate_account("server".into(), "account".into())
            .unwrap();
        let mut episode = track("server", "account", "stable-track");
        episode.release_kind = "podcast".into();
        episode.podcast_id = Some("show".into());
        episode.episode_id = Some("episode".into());
        episode.podcast_title = Some("Show name".into());
        let snapshot = core.replace_queue(vec![episode.clone()], 0).unwrap();
        assert_eq!(snapshot.items, vec![episode]);
    }

    #[test]
    fn indexed_artist_search_includes_guests_and_ranks_exact_titles() {
        let mut index = BrowseIndex::default();
        let mut tracks = HashMap::new();
        for (id, title, artist) in [
            ("a", "Mi canción", "Ana"),
            ("b", "Canción en vivo", "ANA & Luis"),
            ("c", "Canción", "Luis"),
            ("d", "Otra", "Ana y Los Otros"),
        ] {
            let mut item = track("srv", "acct", id);
            item.provider = FfiProvider::Audiofonyx;
            item.title = title.into();
            item.artist = Some(artist.into());
            if matches!(id, "a" | "b") {
                item.album = Some("Dúos".into());
                item.album_id = Some("shared".into());
            }
            index.push(&item);
            tracks.insert(id.to_owned(), item);
        }
        index.finish(&tracks);
        assert_eq!(
            index
                .album_artists("id:shared")
                .iter()
                .map(|a| a.name.as_str())
                .collect::<Vec<_>>(),
            ["Ana", "Luis"]
        );
        assert!(index.album_artists("missing").is_empty());
        assert_eq!(
            index
                .artist_songs("ana")
                .map(String::as_str)
                .collect::<Vec<_>>(),
            ["a", "b"]
        );
        assert_eq!(
            index
                .artist_songs("Luis")
                .map(String::as_str)
                .collect::<Vec<_>>(),
            ["b", "c"]
        );
        assert_eq!(
            index
                .collaborators("ANA")
                .iter()
                .map(|e| e.name.as_str())
                .collect::<Vec<_>>(),
            ["Luis"]
        );
        assert!(index.collaborators("Ana y Los Otros").is_empty());
        assert_eq!(
            index.search("vivo ana cancion").next().map(String::as_str),
            Some("b")
        );
        assert_eq!(
            index
                .voice_songs("cancion", 2)
                .into_iter()
                .map(String::as_str)
                .collect::<Vec<_>>(),
            ["c", "b"]
        );
    }

    #[test]
    fn album_index_keeps_order_collaborations_and_first_available_cover() {
        let mut first = track("srv", "acct", "first");
        first.provider = FfiProvider::Audiofonyx;
        first.album_id = Some("remote".into());
        let mut second = first.clone();
        second.artist = Some("Guest".into());
        second.has_cover = true;
        second.id = "second".into();
        let mut index = BrowseIndex::default();
        index.push(&first);
        index.push(&second);
        assert_eq!(index.albums.len(), 1);
        assert_eq!(index.cover("id:remote"), Some(&second.id));
        assert_eq!(
            index.songs("id:remote").collect::<Vec<_>>(),
            [&first.id, &second.id]
        );
        first.album_id = None;
        first.id = "third".into();
        second.album_id = None;
        second.id = "fourth".into();
        index.push(&first);
        index.push(&second);
        assert_eq!(index.albums.len(), 3);
        assert_eq!(index.cover("metadata:album\0guest"), Some(&second.id));
        assert!(index.cover("metadata:album\0artist").is_none());
        first.album = None;
        first.id = "single".into();
        index.push(&first);
        assert_eq!(index.order.len(), 5);
        assert_eq!(index.albums.len(), 3);
    }

    #[test]
    fn endpoint_validation_rejects_embedded_credentials_and_query() {
        let core = AudiofonyxCore::new();
        assert!(
            core.validate_server_endpoint("https://user:pw@example.org".into())
                .is_err()
        );
        assert!(
            core.validate_server_endpoint("https://music.example.org/?token=secret".into())
                .is_err()
        );
        assert_eq!(
            core.validate_server_endpoint("https://music.example.org/library/".into())
                .unwrap(),
            "https://music.example.org/library/"
        );
    }

    #[test]
    fn switching_accounts_clears_the_shared_queue_and_blocks_old_items() {
        let core = AudiofonyxCore::new();
        core.activate_account("server-a".into(), "account-a".into())
            .unwrap();
        core.enqueue(track("server-a", "account-a", "track-a"))
            .unwrap();

        let switched = core
            .activate_account("server-b".into(), "account-b".into())
            .unwrap();
        assert!(switched.items.is_empty());
        assert!(matches!(
            core.enqueue(track("server-a", "account-a", "track-b")),
            Err(CoreError::WrongAccountScope)
        ));
    }

    #[test]
    fn queue_operations_return_scoped_metadata() {
        let core = AudiofonyxCore::new();
        core.activate_account("server-a".into(), "account-a".into())
            .unwrap();
        core.enqueue(track("server-a", "account-a", "one")).unwrap();
        let queue = core.enqueue(track("server-a", "account-a", "two")).unwrap();
        assert_eq!(queue.current_index, Some(0));
        assert_eq!(queue.items[1].id, "two");
        assert_eq!(core.next().unwrap().current_index, Some(1));
        assert_eq!(core.remove(1).unwrap().items.len(), 1);
    }

    #[test]
    fn replacing_and_selecting_queue_preserve_account_boundary() {
        let core = AudiofonyxCore::new();
        core.activate_account("server-a".into(), "account-a".into())
            .unwrap();
        let queue = core
            .replace_queue(
                vec![
                    track("server-a", "account-a", "one"),
                    track("server-a", "account-a", "two"),
                ],
                1,
            )
            .unwrap();
        assert_eq!(queue.current_index, Some(1));
        assert_eq!(core.select_queue_item(0).unwrap().current_index, Some(0));
        assert!(
            core.replace_queue(vec![track("server-b", "account-b", "foreign")], 0)
                .is_err()
        );
        assert_eq!(core.queue_snapshot().items[0].server_id, "server-a");
    }
}
