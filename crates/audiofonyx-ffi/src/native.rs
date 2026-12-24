#[path = "community.rs"]
mod community;
#[path = "media_quality.rs"]
mod media_quality;

use super::{
    CoreError, FfiHttpHeader, FfiLyrics, FfiMusicPlaylist, FfiPlaylistEntry, FfiProvider,
    FfiStreamRequest, FfiTrack, PlaybackCoordinator, SecretString, ServerEndpoint, SourceScope,
    ffi_lines,
};
use adapter_audiofonyx::{
    Album, Artist, AudioFonyxClient, Error as NativeError, FavoriteKind, MAX_PLAYLIST_TRACKS,
    MediaRequest, MusicOrder, Playlist, Track,
};
use std::sync::{
    Arc,
    atomic::{AtomicU64, Ordering},
};

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxServer {
    pub name: String,
    pub version: String,
    pub api_version: String,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxIdentity {
    pub id: String,
    pub username: String,
    pub role: String,
    pub instance_id: Option<String>,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxHistoryEntry {
    pub id: i64,
    pub track: FfiTrack,
    pub played_at: String,
}

#[derive(uniffi::Enum)]
pub enum FfiListenResult {
    Recorded,
    Rejected,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxHistoryPage {
    pub entries: Vec<FfiAudiofonyxHistoryEntry>,
    pub next: Option<u32>,
    pub capped: bool,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxPodcast {
    pub id: String,
    pub title: String,
    pub author: String,
    pub description: String,
    pub episode_count: u32,
    pub ready_count: u32,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxPodcastEpisode {
    pub id: String,
    pub track: FfiTrack,
    pub description: String,
    pub published_at: Option<String>,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxEpisodeProgress {
    pub episode_id: String,
    pub position_ms: u64,
    pub completed: bool,
    pub updated_at: String,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxLibraryFacets {
    pub genres: Vec<String>,
    pub years: Vec<String>,
}

#[derive(uniffi::Enum)]
pub enum FfiAudiofonyxMusicOrder {
    Library,
    Title,
    Year,
    MostTracks,
    RecentlyAdded,
    Duration,
}

impl From<FfiAudiofonyxMusicOrder> for MusicOrder {
    fn from(order: FfiAudiofonyxMusicOrder) -> Self {
        match order {
            FfiAudiofonyxMusicOrder::Library => Self::Library,
            FfiAudiofonyxMusicOrder::Title => Self::Title,
            FfiAudiofonyxMusicOrder::Year => Self::Year,
            FfiAudiofonyxMusicOrder::MostTracks => Self::MostTracks,
            FfiAudiofonyxMusicOrder::RecentlyAdded => Self::RecentlyAdded,
            FfiAudiofonyxMusicOrder::Duration => Self::Duration,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxArtist {
    pub id: String,
    pub name: String,
    pub album_count: u32,
    pub track_count: u32,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxAlbum {
    pub id: String,
    pub title: String,
    pub artist_id: String,
    pub artist: String,
    pub year: String,
    pub track_count: u32,
    pub has_cover: bool,
    pub is_compilation: bool,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxAlbumDetail {
    pub album: FfiAudiofonyxAlbum,
    pub tracks: Vec<FfiTrack>,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxCollections {
    pub artists: Vec<FfiAudiofonyxArtist>,
    pub albums: Vec<FfiAudiofonyxAlbum>,
    pub paginated: bool,
}

fn artist_record(artist: Artist) -> FfiAudiofonyxArtist {
    FfiAudiofonyxArtist {
        id: artist.id,
        name: artist.name,
        album_count: artist.album_count,
        track_count: artist.track_count,
    }
}

fn album_record(album: Album) -> FfiAudiofonyxAlbum {
    FfiAudiofonyxAlbum {
        id: album.id,
        title: album.title,
        artist_id: album.artist_id,
        artist: album.artist,
        year: album.year,
        track_count: album.track_count,
        has_cover: album.has_cover,
        is_compilation: album.is_compilation,
    }
}

#[derive(uniffi::Object)]
pub struct FfiAudiofonyxCatalog {
    client: AudioFonyxClient,
    playback: Arc<PlaybackCoordinator>,
    generation: Arc<AtomicU64>,
    expected_generation: u64,
    scope: SourceScope,
}

fn public_error(error: NativeError) -> CoreError {
    match error {
        NativeError::InsecureEndpoint => CoreError::InvalidEndpoint,
        NativeError::UnsupportedServer => CoreError::UnexpectedServer,
        // A proxy answering for a server that is down is the same as not reaching it.
        NativeError::Unreachable | NativeError::Http(502..=504) => CoreError::ServerUnreachable,
        NativeError::PlaylistEditingUnsupported => CoreError::PlaylistReorderUnsupported,
        NativeError::Unauthorized => CoreError::InvalidCredentialInput,
        NativeError::SignInRejected => CoreError::SignInRejected,
        NativeError::TotpRequired => CoreError::TotpRequired,
        NativeError::TooManyAttempts => CoreError::TooManyAttempts,
        NativeError::InvalidTrackId => CoreError::InvalidTrack,
        NativeError::Forbidden => CoreError::PermissionDenied,
        NativeError::SearchTooLong | NativeError::InvalidInput => CoreError::InvalidLibraryRequest,
        _ => CoreError::ProviderUnavailable,
    }
}

fn endpoint(address: &str) -> Result<ServerEndpoint, CoreError> {
    ServerEndpoint::parse(address.trim()).map_err(|_| CoreError::InvalidEndpoint)
}

fn credential(bytes: Vec<u8>) -> Result<SecretString, CoreError> {
    match String::from_utf8(bytes) {
        Ok(value) if !value.is_empty() => Ok(SecretString::new(value)),
        Ok(_) => Err(CoreError::InvalidCredentialInput),
        Err(error) => {
            use zeroize::Zeroize;
            error.into_bytes().zeroize();
            Err(CoreError::InvalidCredentialInput)
        }
    }
}

fn identity(client: &AudioFonyxClient) -> FfiAudiofonyxIdentity {
    FfiAudiofonyxIdentity {
        id: client.user.id.clone(),
        username: client.user.username.clone(),
        role: client.user.role.clone(),
        instance_id: client.instance_id.clone(),
    }
}

pub(super) async fn discover(address: String) -> Result<FfiAudiofonyxServer, CoreError> {
    let endpoint = endpoint(&address)?;
    let server = adapter_audiofonyx::discover(&endpoint)
        .await
        .map_err(public_error)?;
    Ok(FfiAudiofonyxServer {
        name: server.name,
        version: server.version,
        api_version: server.api_version,
    })
}

pub(super) async fn issue_token(
    address: String,
    username: String,
    password: Vec<u8>,
    totp_code: String,
    label: String,
) -> Result<Vec<u8>, CoreError> {
    let password = credential(password)?;
    let token = adapter_audiofonyx::issue_token(
        &endpoint(&address)?,
        username.trim(),
        &password,
        totp_code.trim(),
        &label,
    )
    .await
    .map_err(public_error)?;
    Ok(token.expose_secret().as_bytes().to_vec())
}

/// A session opened with the password, kept only while the app runs.
#[derive(uniffi::Object)]
pub struct FfiAccountSession(adapter_audiofonyx::AccountSession);

#[derive(uniffi::Record)]
pub struct FfiServerReply {
    pub status: u16,
    pub code: String,
    pub body: Vec<u8>,
}

#[uniffi::export(async_runtime = "tokio")]
impl FfiAccountSession {
    pub fn username(&self) -> String {
        self.0.user.username.clone()
    }

    pub fn role(&self) -> String {
        self.0.user.role.clone()
    }

    pub async fn call(
        &self,
        method: String,
        path: String,
        content_type: String,
        body: Vec<u8>,
    ) -> Result<FfiServerReply, CoreError> {
        let reply = self
            .0
            .call(&method, &path, &content_type, body)
            .await
            .map_err(public_error)?;
        Ok(FfiServerReply {
            status: reply.status,
            code: reply.code,
            body: reply.body,
        })
    }

    pub async fn close_session(&self) {
        self.0.close().await;
    }
}

pub(super) async fn open_session(
    address: String,
    username: String,
    password: Vec<u8>,
    totp_code: String,
    expected_user_id: String,
) -> Result<Arc<FfiAccountSession>, CoreError> {
    let password = credential(password)?;
    let session = adapter_audiofonyx::AccountSession::open(
        &endpoint(&address)?,
        username.trim(),
        &password,
        totp_code.trim(),
    )
    .await
    .map_err(public_error)?;
    if session.user.id != expected_user_id {
        session.close().await;
        return Err(CoreError::WrongAccountScope);
    }
    Ok(Arc::new(FfiAccountSession(session)))
}

pub(super) async fn identify(
    address: String,
    token: Vec<u8>,
) -> Result<FfiAudiofonyxIdentity, CoreError> {
    let token = credential(token)?;
    let client = AudioFonyxClient::connect(endpoint(&address)?, token)
        .await
        .map_err(public_error)?;
    Ok(identity(&client))
}

pub(super) async fn connect(
    playback: Arc<PlaybackCoordinator>,
    generation: Arc<AtomicU64>,
    scope: SourceScope,
    address: String,
    token: Vec<u8>,
    expected_user_id: Option<String>,
    expected_instance_id: Option<String>,
) -> Result<Arc<FfiAudiofonyxCatalog>, CoreError> {
    let token = credential(token)?;
    let expected_generation = generation.load(Ordering::SeqCst);
    if !playback.is_active_scope(&scope) {
        return Err(CoreError::WrongAccountScope);
    }
    let client = AudioFonyxClient::connect(endpoint(&address)?, token)
        .await
        .map_err(public_error)?;
    if expected_user_id
        .as_ref()
        .is_some_and(|id| id != &client.user.id)
        || expected_instance_id
            .as_deref()
            .is_some_and(|id| client.instance_id.as_deref() != Some(id))
    {
        return Err(CoreError::WrongAccountScope);
    }
    let catalog = FfiAudiofonyxCatalog {
        client,
        playback,
        generation,
        expected_generation,
        scope,
    };
    catalog.require_scope()?;
    Ok(Arc::new(catalog))
}

impl FfiAudiofonyxCatalog {
    fn require_scope(&self) -> Result<(), CoreError> {
        if self.generation.load(Ordering::SeqCst) != self.expected_generation
            || !self.playback.is_active_scope(&self.scope)
        {
            return Err(CoreError::WrongAccountScope);
        }
        Ok(())
    }

    fn require_track(&self, track: &FfiTrack) -> Result<(), CoreError> {
        self.require_scope()?;
        if track.provider != FfiProvider::Audiofonyx
            || track.server_id != self.scope.server_id
            || track.account_id != self.scope.account_id
        {
            return Err(CoreError::WrongAccountScope);
        }
        Ok(())
    }

    fn media(&self, track: FfiTrack, cover: bool) -> Result<FfiStreamRequest, CoreError> {
        self.require_track(&track)?;
        let request = if cover {
            self.client.cover(&track.id)
        } else {
            self.client.stream(&track.id)
        }
        .map_err(public_error)?;
        self.require_scope()?;
        Ok(stream_request(request))
    }

    fn scoped_track_ids<'a>(&self, tracks: &'a [FfiTrack]) -> Result<Vec<&'a str>, CoreError> {
        self.require_scope()?;
        if tracks.len() > MAX_PLAYLIST_TRACKS {
            return Err(CoreError::InvalidLibraryRequest);
        }
        tracks
            .iter()
            .map(|track| {
                self.require_track(track)?;
                Ok(track.id.as_str())
            })
            .collect()
    }

    fn scoped_track(&self, track: Track) -> FfiTrack {
        let optional = |value: String| (!value.is_empty()).then_some(value);
        let release_kind = if track.media_kind.as_deref() == Some("podcast") {
            "podcast".into()
        } else {
            audiofonyx_models::release_kind(None, &track.album).into()
        };
        FfiTrack {
            track_number: (track.track_number > 0).then_some(track.track_number),
            disc_number: (track.disc_number > 0).then_some(track.disc_number),
            year: track.year.parse::<i32>().ok().filter(|year| *year > 0),
            release_kind,
            server_id: self.scope.server_id.clone(),
            account_id: self.scope.account_id.clone(),
            provider: FfiProvider::Audiofonyx,
            id: track.id,
            title: track.title,
            artist: optional(track.artist),
            album: optional(track.album),
            album_id: optional(track.album_id),
            podcast_id: track.podcast_id,
            episode_id: track.episode_id,
            podcast_title: track.podcast_title,
            has_cover: track.has_cover,
            duration_seconds: (track.duration_ms > 0).then_some(track.duration_ms as f64 / 1000.0),
        }
    }
}

#[uniffi::export(async_runtime = "tokio")]
impl FfiAudiofonyxCatalog {
    pub fn identity(&self) -> Result<FfiAudiofonyxIdentity, CoreError> {
        self.require_scope()?;
        Ok(identity(&self.client))
    }

    pub async fn tracks(&self, offset: u32, limit: u32) -> Result<Vec<FfiTrack>, CoreError> {
        self.require_scope()?;
        let tracks = self
            .client
            .tracks(offset, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(tracks
            .into_iter()
            .map(|track| self.scoped_track(track))
            .collect())
    }

    pub async fn search(&self, query: String, limit: u32) -> Result<Vec<FfiTrack>, CoreError> {
        self.require_scope()?;
        let tracks = self
            .client
            .search(&query, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(tracks
            .into_iter()
            .map(|track| self.scoped_track(track))
            .collect())
    }

    pub async fn search_page(
        &self,
        query: String,
        offset: u32,
        limit: u32,
    ) -> Result<super::FfiTrackPage, CoreError> {
        self.require_scope()?;
        let (tracks, next) = self
            .client
            .search_page(&query, offset, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(super::FfiTrackPage {
            album_artists: Vec::new(),
            tracks: tracks
                .into_iter()
                .filter(|track| track.media_kind.as_deref() != Some("podcast"))
                .map(|track| self.scoped_track(track))
                .collect(),
            next,
        })
    }

    pub async fn favorite_tracks(&self) -> Result<Vec<FfiTrack>, CoreError> {
        self.require_scope()?;
        let tracks = self.client.favorite_tracks().await.map_err(public_error)?;
        self.require_scope()?;
        Ok(tracks
            .into_iter()
            .map(|track| self.scoped_track(track))
            .collect())
    }

    pub async fn favorite_collections(&self) -> Result<FfiAudiofonyxCollections, CoreError> {
        self.require_scope()?;
        let result = self
            .client
            .favorite_collections()
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(FfiAudiofonyxCollections {
            artists: result.artists.into_iter().map(artist_record).collect(),
            albums: result.albums.into_iter().map(album_record).collect(),
            paginated: false,
        })
    }

    pub async fn set_collection_favorite(
        &self,
        kind: super::FfiMusicCollection,
        id: String,
        starred: bool,
    ) -> Result<(), CoreError> {
        self.require_scope()?;
        let kind = match kind {
            super::FfiMusicCollection::Album => adapter_audiofonyx::FavoriteKind::Album,
            super::FfiMusicCollection::Artist => adapter_audiofonyx::FavoriteKind::Artist,
            super::FfiMusicCollection::Playlist => return Err(CoreError::InvalidLibraryRequest),
        };
        self.client
            .set_favorite(kind, &id, starred)
            .await
            .map_err(public_error)?;
        self.require_scope()
    }

    pub async fn playlist_can_reorder(&self, playlist_id: String) -> Result<bool, CoreError> {
        self.require_scope()?;
        let current = self
            .client
            .playlist(&playlist_id)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        if current.playlist.id != playlist_id {
            return Err(CoreError::InvalidLibraryRequest);
        }
        Ok(current.guarded_reorder)
    }

    pub async fn delete_playlist(&self, playlist_id: String) -> Result<(), CoreError> {
        self.require_scope()?;
        self.client
            .delete_playlist(&playlist_id)
            .await
            .map_err(public_error)?;
        self.require_scope()
    }

    pub async fn remove_playlist_entry(
        &self,
        playlist_id: String,
        token: String,
    ) -> Result<(), CoreError> {
        self.require_scope()?;
        let entry = token
            .parse::<i64>()
            .map_err(|_| CoreError::InvalidLibraryRequest)?;
        let result = self
            .client
            .remove_playlist_entry(&playlist_id, entry)
            .await
            .map_err(|error| {
                if matches!(error, NativeError::Http(404 | 409)) {
                    CoreError::PlaylistChanged
                } else {
                    public_error(error)
                }
            })?;
        self.require_scope()?;
        if result.playlist.id != playlist_id
            || result.entries.iter().any(|row| row.entry_id == entry)
        {
            return Err(CoreError::PlaylistChanged);
        }
        Ok(())
    }

    pub async fn reorder_playlist(
        &self,
        playlist_id: String,
        expected_tokens: Vec<String>,
        from: u32,
        to: u32,
    ) -> Result<(), CoreError> {
        self.require_scope()?;
        let expected = expected_tokens
            .into_iter()
            .map(|token| token.parse::<i64>())
            .collect::<Result<Vec<_>, _>>()
            .map_err(|_| CoreError::InvalidLibraryRequest)?;
        let current = self
            .client
            .playlist(&playlist_id)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        if current.playlist.id != playlist_id {
            return Err(CoreError::InvalidLibraryRequest);
        }
        if !current.guarded_reorder {
            return Err(CoreError::PlaylistReorderUnsupported);
        }
        if !current
            .entries
            .iter()
            .map(|row| row.entry_id)
            .eq(expected.iter().copied())
        {
            return Err(CoreError::PlaylistChanged);
        }
        let mut ids = current
            .entries
            .iter()
            .map(|row| row.track.id.as_str())
            .collect::<Vec<_>>();
        let (from, to) = (from as usize, to as usize);
        if from >= ids.len() || to >= ids.len() {
            return Err(CoreError::InvalidLibraryRequest);
        }
        if from == to {
            return Ok(());
        }
        let track = ids.remove(from);
        ids.insert(to, track);
        let result = self
            .client
            .reorder_playlist(&playlist_id, &ids, &expected)
            .await
            .map_err(|error| {
                if matches!(error, NativeError::Http(404 | 409)) {
                    CoreError::PlaylistChanged
                } else {
                    public_error(error)
                }
            })?;
        self.require_scope()?;
        if result.playlist.id != playlist_id
            || !result
                .entries
                .iter()
                .map(|row| row.track.id.as_str())
                .eq(ids)
        {
            return Err(CoreError::PlaylistChanged);
        }
        Ok(())
    }

    pub async fn playlists(&self) -> Result<Vec<FfiMusicPlaylist>, CoreError> {
        self.require_scope()?;
        let playlists = self.client.playlists().await.map_err(public_error)?;
        self.require_scope()?;
        Ok(playlists.into_iter().map(playlist_metadata).collect())
    }

    pub async fn playlist_entries(
        &self,
        playlist_id: String,
    ) -> Result<Vec<FfiPlaylistEntry>, CoreError> {
        self.require_scope()?;
        let playlist = self
            .client
            .playlist(&playlist_id)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        if playlist.playlist.id != playlist_id {
            return Err(CoreError::InvalidLibraryRequest);
        }
        playlist
            .entries
            .into_iter()
            .enumerate()
            .map(|(position, entry)| {
                Ok(FfiPlaylistEntry {
                    track: self.scoped_track(entry.track),
                    token: entry.entry_id.to_string(),
                    position: u32::try_from(position)
                        .map_err(|_| CoreError::InvalidLibraryRequest)?,
                })
            })
            .collect()
    }

    pub async fn history(&self, limit: u32) -> Result<Vec<FfiAudiofonyxHistoryEntry>, CoreError> {
        self.require_scope()?;
        let entries = self.client.history(limit).await.map_err(public_error)?;
        self.require_scope()?;
        Ok(entries
            .into_iter()
            .map(|entry| FfiAudiofonyxHistoryEntry {
                id: entry.id,
                track: self.scoped_track(entry.track),
                played_at: entry.played_at,
            })
            .collect())
    }

    pub async fn history_page(
        &self,
        offset: u32,
        limit: u32,
    ) -> Result<FfiAudiofonyxHistoryPage, CoreError> {
        self.require_scope()?;
        let (entries, next, capped) = self
            .client
            .history_page(offset, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(FfiAudiofonyxHistoryPage {
            entries: entries
                .into_iter()
                .map(|entry| FfiAudiofonyxHistoryEntry {
                    id: entry.id,
                    track: self.scoped_track(entry.track),
                    played_at: entry.played_at,
                })
                .collect(),
            next,
            capped,
        })
    }

    pub async fn set_track_favorite(
        &self,
        track: FfiTrack,
        starred: bool,
    ) -> Result<(), CoreError> {
        self.require_track(&track)?;
        self.client
            .set_favorite(FavoriteKind::Track, &track.id, starred)
            .await
            .map_err(public_error)?;
        self.require_scope()
    }

    pub async fn supports_qualified_listens(&self) -> Result<bool, CoreError> {
        self.require_scope()?;
        let supported = self
            .client
            .supports_qualified_listens()
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(supported)
    }

    pub async fn submit_qualified_listen(
        &self,
        track_id: String,
        event_id: String,
        played_ms: u64,
        occurred_at: String,
        instance_id: Option<String>,
    ) -> Result<FfiListenResult, CoreError> {
        self.require_scope()?;
        let result = self
            .client
            .record_qualified_listen(
                &track_id,
                &event_id,
                played_ms,
                &occurred_at,
                instance_id.as_deref(),
            )
            .await;
        self.require_scope()?;
        match result {
            Ok(()) => Ok(FfiListenResult::Recorded),
            Err(NativeError::Http(400 | 404 | 409 | 422) | NativeError::InvalidTrackId) => {
                Ok(FfiListenResult::Rejected)
            }
            Err(error) => Err(public_error(error)),
        }
    }

    pub async fn record_listen(&self, track: FfiTrack) -> Result<(), CoreError> {
        self.require_track(&track)?;
        self.client
            .record_listen(&track.id)
            .await
            .map_err(public_error)?;
        self.require_scope()
    }

    pub async fn lyrics(&self, track: FfiTrack) -> Result<FfiLyrics, CoreError> {
        self.require_track(&track)?;
        let lyrics = self.client.lyrics(&track.id).await.map_err(public_error)?;
        self.require_scope()?;
        let plain = (!lyrics.plain_lyrics.trim().is_empty()).then_some(lyrics.plain_lyrics);
        let lrc = (!lyrics.synced_lyrics.trim().is_empty()).then_some(lyrics.synced_lyrics);
        Ok(FfiLyrics {
            lines: ffi_lines(audiofonyx_core::lyrics::from_text(
                plain.as_deref(),
                lrc.as_deref(),
            )),
            plain,
            lrc,
        })
    }

    pub async fn podcasts(&self) -> Result<Vec<FfiAudiofonyxPodcast>, CoreError> {
        self.require_scope()?;
        let podcasts = self.client.podcasts().await.map_err(public_error)?;
        self.require_scope()?;
        Ok(podcasts
            .into_iter()
            .map(|podcast| FfiAudiofonyxPodcast {
                id: podcast.id,
                title: podcast.title,
                author: podcast.author,
                description: podcast.description,
                episode_count: podcast.episode_count,
                ready_count: podcast.ready_count,
            })
            .collect())
    }

    pub async fn episode_progress(&self) -> Result<Vec<FfiAudiofonyxEpisodeProgress>, CoreError> {
        self.require_scope()?;
        let rows = self.client.episode_progress().await.map_err(public_error)?;
        self.require_scope()?;
        Ok(rows
            .into_iter()
            .map(|row| FfiAudiofonyxEpisodeProgress {
                episode_id: row.episode_id,
                position_ms: row.position_ms,
                completed: row.completed,
                updated_at: row.updated_at,
            })
            .collect())
    }

    /// False means the server no longer has the episode, so there is nothing to retry.
    pub async fn save_episode_progress(
        &self,
        episode_id: String,
        position_ms: u64,
        completed: bool,
    ) -> Result<bool, CoreError> {
        self.require_scope()?;
        match self
            .client
            .save_episode_progress(&episode_id, position_ms, completed)
            .await
        {
            Ok(_) => Ok(true),
            Err(NativeError::Http(404)) => Ok(false),
            Err(error) => Err(public_error(error)),
        }
    }

    pub async fn ready_podcast_episodes(
        &self,
        podcast_id: String,
    ) -> Result<Vec<FfiAudiofonyxPodcastEpisode>, CoreError> {
        self.require_scope()?;
        let episodes = self
            .client
            .ready_podcast_episodes(&podcast_id)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(episodes
            .into_iter()
            .map(|episode| FfiAudiofonyxPodcastEpisode {
                id: episode.id.clone(),
                track: FfiTrack {
                    server_id: self.scope.server_id.clone(),
                    account_id: self.scope.account_id.clone(),
                    provider: FfiProvider::Audiofonyx,
                    id: episode.track_id,
                    title: episode.title,
                    release_kind: "podcast".into(),
                    track_number: None,
                    disc_number: None,
                    year: None,
                    artist: episode.podcast_title.clone(),
                    album: None,
                    album_id: None,
                    podcast_id: Some(episode.podcast_id),
                    episode_id: Some(episode.id),
                    podcast_title: episode.podcast_title,
                    has_cover: false,
                    duration_seconds: (episode.duration_ms > 0)
                        .then_some(episode.duration_ms as f64 / 1000.0),
                },
                description: episode.description,
                published_at: episode.published_at,
            })
            .collect())
    }

    pub async fn create_playlist(
        &self,
        name: String,
        description: String,
        tracks: Vec<FfiTrack>,
    ) -> Result<FfiMusicPlaylist, CoreError> {
        let ids = self.scoped_track_ids(&tracks)?;
        let result = self
            .client
            .create_playlist(&name, &description, &ids)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(playlist_metadata(result.playlist))
    }

    pub async fn append_playlist_tracks(
        &self,
        playlist_id: String,
        tracks: Vec<FfiTrack>,
    ) -> Result<FfiMusicPlaylist, CoreError> {
        let ids = self.scoped_track_ids(&tracks)?;
        let result = self
            .client
            .add_playlist_tracks(&playlist_id, &ids)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        if result.playlist.id != playlist_id {
            return Err(CoreError::InvalidLibraryRequest);
        }
        Ok(playlist_metadata(result.playlist))
    }

    pub async fn rename_playlist(
        &self,
        playlist_id: String,
        name: String,
    ) -> Result<FfiMusicPlaylist, CoreError> {
        self.require_scope()?;
        let previous = self
            .client
            .playlist(&playlist_id)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        if previous.playlist.id != playlist_id {
            return Err(CoreError::InvalidLibraryRequest);
        }
        let result = self
            .client
            .update_playlist(&playlist_id, &name, &previous.playlist.description)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        if result.playlist.id != playlist_id {
            return Err(CoreError::InvalidLibraryRequest);
        }
        Ok(playlist_metadata(result.playlist))
    }

    pub async fn library_facets(&self) -> Result<FfiAudiofonyxLibraryFacets, CoreError> {
        self.require_scope()?;
        let facets = self.client.library_facets().await.map_err(public_error)?;
        self.require_scope()?;
        Ok(FfiAudiofonyxLibraryFacets {
            genres: facets.genres,
            years: facets.years,
        })
    }

    pub async fn filtered_albums(
        &self,
        offset: u32,
        limit: u32,
        genre: Option<String>,
        year: Option<String>,
        order: FfiAudiofonyxMusicOrder,
    ) -> Result<Vec<FfiAudiofonyxAlbum>, CoreError> {
        self.require_scope()?;
        let rows = self
            .client
            .filtered_albums(
                offset,
                limit,
                None,
                genre.as_deref(),
                year.as_deref(),
                order.into(),
            )
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(rows.into_iter().map(album_record).collect())
    }

    pub async fn filtered_tracks(
        &self,
        offset: u32,
        limit: u32,
        genre: Option<String>,
        year: Option<String>,
        order: FfiAudiofonyxMusicOrder,
    ) -> Result<Vec<FfiTrack>, CoreError> {
        self.require_scope()?;
        let tracks = self
            .client
            .filtered_tracks(
                offset,
                limit,
                genre.as_deref(),
                year.as_deref(),
                order.into(),
            )
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(tracks
            .into_iter()
            .map(|track| self.scoped_track(track))
            .collect())
    }

    pub async fn artists(
        &self,
        offset: u32,
        limit: u32,
    ) -> Result<Vec<FfiAudiofonyxArtist>, CoreError> {
        self.require_scope()?;
        let rows = self
            .client
            .artists(offset, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(rows.into_iter().map(artist_record).collect())
    }

    pub async fn albums(
        &self,
        offset: u32,
        limit: u32,
        artist_id: Option<String>,
    ) -> Result<Vec<FfiAudiofonyxAlbum>, CoreError> {
        self.require_scope()?;
        let rows = self
            .client
            .albums(offset, limit, artist_id.as_deref())
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(rows.into_iter().map(album_record).collect())
    }

    pub async fn album(&self, id: String) -> Result<FfiAudiofonyxAlbumDetail, CoreError> {
        self.require_scope()?;
        let detail = self.client.album(&id).await.map_err(public_error)?;
        self.require_scope()?;
        Ok(FfiAudiofonyxAlbumDetail {
            album: album_record(detail.album),
            tracks: detail
                .tracks
                .into_iter()
                .map(|track| self.scoped_track(track))
                .collect(),
        })
    }

    pub async fn artist_tracks(
        &self,
        id: String,
        offset: u32,
        limit: u32,
    ) -> Result<Vec<FfiTrack>, CoreError> {
        self.require_scope()?;
        let rows = self
            .client
            .artist_tracks(&id, offset, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(rows
            .into_iter()
            .map(|track| self.scoped_track(track))
            .collect())
    }

    pub async fn search_collections(
        &self,
        query: String,
        limit: u32,
    ) -> Result<FfiAudiofonyxCollections, CoreError> {
        self.require_scope()?;
        let result = self
            .client
            .search_collections(&query, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(FfiAudiofonyxCollections {
            artists: result.artists.into_iter().map(artist_record).collect(),
            albums: result.albums.into_iter().map(album_record).collect(),
            paginated: result.paginated,
        })
    }

    pub async fn search_collection_page(
        &self,
        query: String,
        offset: u32,
        limit: u32,
    ) -> Result<FfiAudiofonyxCollections, CoreError> {
        self.require_scope()?;
        let result = self
            .client
            .search_collection_page(&query, Some(offset), limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(FfiAudiofonyxCollections {
            artists: result.artists.into_iter().map(artist_record).collect(),
            albums: result.albums.into_iter().map(album_record).collect(),
            paginated: result.paginated,
        })
    }

    pub fn cover_album(&self, id: String) -> Result<FfiStreamRequest, CoreError> {
        self.require_scope()?;
        let request = self.client.cover_album(&id).map_err(public_error)?;
        self.require_scope()?;
        Ok(stream_request(request))
    }

    pub fn artist_image(&self, id: String) -> Result<FfiStreamRequest, CoreError> {
        self.require_scope()?;
        let request = self.client.artist_image(&id).map_err(public_error)?;
        self.require_scope()?;
        Ok(stream_request(request))
    }

    pub fn stream(&self, track: FfiTrack) -> Result<FfiStreamRequest, CoreError> {
        self.media(track, false)
    }

    pub fn cover(&self, track: FfiTrack) -> Result<FfiStreamRequest, CoreError> {
        self.media(track, true)
    }
}

fn playlist_metadata(playlist: Playlist) -> FfiMusicPlaylist {
    FfiMusicPlaylist {
        id: playlist.id,
        name: playlist.name,
        track_ids: Vec::new(),
        cover_track_ids: playlist.cover_track_ids,
    }
}

fn stream_request(request: MediaRequest) -> FfiStreamRequest {
    FfiStreamRequest {
        uri: request.url().as_str().to_owned(),
        headers: vec![FfiHttpHeader {
            name: "Authorization".into(),
            value: request.authorization().as_bytes().to_vec().into(),
        }],
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::AudiofonyxCore;
    use std::{
        io::{BufRead, BufReader, Read, Write},
        net::TcpListener,
    };

    #[test]
    fn a_gateway_without_its_server_counts_as_unreachable() {
        for status in [502, 503, 504] {
            assert!(matches!(
                public_error(NativeError::Http(status)),
                CoreError::ServerUnreachable
            ));
        }
        assert!(matches!(
            public_error(NativeError::Http(500)),
            CoreError::ProviderUnavailable
        ));
    }

    #[test]
    fn native_account_uses_scoped_tracks_and_revokes_stale_catalog() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}/music", listener.local_addr().unwrap());
        let server = std::thread::spawn(move || {
            const TRACK: &str = r#"{"id":"tr_example","title":"Test song","artist_id":"ar1","artist":"Test artist","album_id":"al1","album":"Test album","track_number":1,"disc_number":1,"year":"2025","duration_ms":9000,"codec":"mp3","has_cover":true}"#;
            const PLAYLIST: &str =
                r#"{"id":"pl1","name":"Mix","description":"","track_count":1,"duration_ms":9000}"#;
            const ARTIST: &str =
                r#"{"id":"ar1","name":"Test artist","album_count":1,"track_count":1}"#;
            const ARTIST_OTHER: &str =
                r#"{"id":"ar2","name":"Other artist","album_count":3,"track_count":4}"#;
            const ALBUM: &str = r#"{"id":"al1","title":"Test album","artist_id":"ar1","artist":"Test artist","year":"2025","track_count":1,"has_cover":true,"is_compilation":false}"#;
            let album_fields = ALBUM.trim_matches(['{', '}']);
            let playlist_fields = PLAYLIST.trim_matches(['{', '}']);
            let named_playlist = |name| {
                format!(
                    r#"{{"id":"pl1","name":"{name}","description":"keep me","track_count":1,"duration_ms":9000,"entries":[{{"entry_id":7,"track":{TRACK}}}]}}"#
                )
            };
            for (method, route, response, authenticated, status) in [
                ("GET", "system/info", r#"{"name":"Audiofonyx","version":"0.1.0-beta.2","api_version":"v1"}"#.to_owned(), false, 200),
                ("GET", "auth/status", r#"{"setup_required":false,"authenticated":true,"instance_id":"1935764b-c032-4a2d-b6f8-0c92a7a26528","user":{"id":"remote","username":"pilot","role":"user"}}"#.to_owned(), true, 200),
                ("GET", "system/info", r#"{"name":"Audiofonyx","version":"0.1.0-beta.2","api_version":"v1"}"#.to_owned(), false, 200),
                ("GET", "auth/status", r#"{"setup_required":false,"authenticated":true,"instance_id":"1935764b-c032-4a2d-b6f8-0c92a7a26528","user":{"id":"remote","username":"pilot","role":"user"}}"#.to_owned(), true, 200),
                ("GET", "library/tracks?offset=0&limit=1", format!(r#"{{"tracks":[{TRACK}]}}"#), true, 200),
                ("GET", "library/artists?offset=1&limit=1", format!(r#"{{"artists":[{ARTIST},{ARTIST_OTHER}]}}"#), true, 200),
                ("GET", "library/albums?offset=0&limit=2&artist_id=ar1", format!(r#"{{"albums":[{ALBUM}]}}"#), true, 200),
                ("GET", "library/albums/al1", format!(r#"{{{album_fields},"tracks":[{TRACK}]}}"#), true, 200),
                ("GET", "library/tracks?offset=1&limit=2&artist_id=ar1", format!(r#"{{"tracks":[{TRACK}]}}"#), true, 200),
                ("GET", "library/search?q=Test&limit=2", format!(r#"{{"artists":[{ARTIST}],"albums":[{ALBUM}]}}"#), true, 200),
                ("GET", "library/starred", format!(r#"{{"tracks":[{TRACK}]}}"#), true, 200),
                ("GET", "playlists", format!(r#"{{"playlists":[{PLAYLIST}]}}"#), true, 200),
                ("GET", "playlists/pl1", format!(r#"{{{playlist_fields},"entries":[{{"entry_id":7,"track":{TRACK}}}]}}"#), true, 200),
                ("GET", "library/history?limit=1", format!(r#"{{"history":[{{"id":5,"played_at":"2025-01-01T00:00:00Z","track":{TRACK}}}]}}"#), true, 200),
                ("PUT", "library/starred/track/tr_example", r#"{"starred":true}"#.to_owned(), true, 200),
                ("DELETE", "library/starred/track/tr_example", "{}".to_owned(), true, 403),
                ("POST", "library/tracks/tr_example/played", r#"{"recorded":true}"#.to_owned(), true, 200),
                ("GET", "library/tracks/tr_example/lyrics", r#"{"plain_lyrics":"Intro","synced_lyrics":"[00:02.30]Intro","source":"local"}"#.to_owned(), true, 200),
                ("GET", "podcasts", r#"{"podcasts":[{"id":"pd1","title":"Interviews","author":"Host","description":"Show","episode_count":2,"ready_count":1}]}"#.to_owned(), true, 200),
                ("GET", "podcasts/pd1", r#"{"episodes":[{"id":"ep1","title":"Ready episode","description":"Notes","duration_ms":9000,"state":"ready","track_id":"tr_podcast"},{"id":"ep2","title":"Pending episode","description":"","duration_ms":0,"state":"pending","track_id":null}]}"#.to_owned(), true, 200),
                ("POST", "playlists", named_playlist("Create"), true, 201),
                ("POST", "playlists/pl1/tracks", named_playlist("Create"), true, 200),
                ("GET", "playlists/pl1", named_playlist("Create"), true, 200),
                ("PUT", "playlists/pl1", named_playlist("Renamed"), true, 200),
            ] {
                let (mut socket, _) = listener.accept().unwrap();
                socket
                    .set_read_timeout(Some(std::time::Duration::from_secs(5)))
                    .unwrap();
                let mut reader = BufReader::new(&socket);
                let mut first = String::new();
                reader.read_line(&mut first).unwrap();
                assert!(first.starts_with(&format!("{method} /music/api/v1/{route} ")));
                let mut authorization = false;
                let mut length = 0;
                loop {
                    let mut line = String::new();
                    if reader.read_line(&mut line).unwrap() == 0 || line == "\r\n" {
                        break;
                    }
                    if let Some((name, value)) = line.split_once(':') {
                        if name.eq_ignore_ascii_case("content-length") {
                            length = value.trim().parse::<usize>().unwrap();
                        }
                    }
                    authorization |=
                        line.eq_ignore_ascii_case("authorization: Bearer fixture-token\r\n");
                }
                assert_eq!(authorization, authenticated);
                let mut body = vec![0; length];
                reader.read_exact(&mut body).unwrap();
                let body = String::from_utf8(body).unwrap();
                if method == "PUT" && route == "playlists/pl1" {
                    assert!(body.contains(r#""name":"Renamed""#));
                    assert!(body.contains(r#""description":"keep me""#));
                }
                if method == "POST" && route.starts_with("playlists") {
                    assert!(body.contains(r#""track_ids":["tr_example"]"#));
                }
                write!(socket, "HTTP/1.1 {status} Fixture\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}", response.len(), response).unwrap();
            }
        });
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(async {
                let engine = AudiofonyxCore::new();
                engine
                    .activate_account("local-server".into(), "local-account".into())
                    .unwrap();
                let mismatch = engine
                    .connect_audiofonyx(
                        base.clone(),
                        b"fixture-token".to_vec(),
                        "local-server".into(),
                        "local-account".into(),
                        Some("remote".into()),
                        Some("ac3cb892-2422-4e31-b3c8-1cb50e9d8b8a".into()),
                    )
                    .await;
                assert!(matches!(mismatch, Err(CoreError::WrongAccountScope)));
                let catalog = engine
                    .connect_audiofonyx(
                        base,
                        b"fixture-token".to_vec(),
                        "local-server".into(),
                        "local-account".into(),
                        Some("remote".into()),
                        Some("1935764b-c032-4a2d-b6f8-0c92a7a26528".into()),
                    )
                    .await
                    .unwrap();
                assert_eq!(catalog.identity().unwrap().id, "remote");
                let track = catalog.tracks(0, 1).await.unwrap().pop().unwrap();
                assert_eq!(track.provider, FfiProvider::Audiofonyx);
                assert_eq!(track.server_id, "local-server");
                assert_eq!(track.account_id, "local-account");
                assert!(
                    catalog
                        .stream(track.clone())
                        .unwrap()
                        .uri
                        .ends_with("/tr_example/stream")
                );
                assert!(
                    catalog
                        .cover(track.clone())
                        .unwrap()
                        .uri
                        .ends_with("/tr_example/cover?size=800")
                );
                let mut other = track.clone();
                other.account_id = "another-account".into();
                assert!(matches!(
                    catalog.stream(other),
                    Err(CoreError::WrongAccountScope)
                ));
                let artists = catalog.artists(1, 1).await.unwrap();
                assert_eq!(artists.len(), 1);
                assert_eq!(artists[0].id, "ar2");
                assert_eq!(artists[0].album_count, 3);
                let albums = catalog.albums(0, 2, Some("ar1".into())).await.unwrap();
                assert_eq!(albums[0].id, "al1");
                assert_eq!(albums[0].artist_id, "ar1");
                let detail = catalog.album(albums[0].id.clone()).await.unwrap();
                assert_eq!(detail.album.title, "Test album");
                assert_eq!(detail.tracks, vec![track.clone()]);
                assert_eq!(
                    catalog.artist_tracks("ar1".into(), 1, 2).await.unwrap(),
                    vec![track.clone()]
                );
                let matches = catalog.search_collections("Test".into(), 2).await.unwrap();
                assert_eq!(matches.artists[0].id, "ar1");
                assert_eq!(matches.albums[0].id, "al1");
                let cover = catalog.cover_album("al1".into()).unwrap();
                assert!(cover.uri.ends_with("/library/albums/al1/cover?size=800"));
                assert_eq!(cover.headers[0].name, "Authorization");
                assert!(matches!(
                    catalog.cover_album("../outside".into()),
                    Err(CoreError::InvalidLibraryRequest)
                ));
                assert_eq!(
                    catalog.favorite_tracks().await.unwrap(),
                    vec![track.clone()]
                );
                assert_eq!(catalog.playlists().await.unwrap()[0].id, "pl1");
                let entries = catalog.playlist_entries("pl1".into()).await.unwrap();
                assert_eq!(entries[0].track, track);
                assert_eq!((entries[0].position, entries[0].token.as_str()), (0, "7"));
                let history = catalog.history(1).await.unwrap();
                assert_eq!((history[0].id, &history[0].track), (5, &track));
                catalog
                    .set_track_favorite(track.clone(), true)
                    .await
                    .unwrap();
                assert_eq!(
                    catalog.set_track_favorite(track.clone(), false).await,
                    Err(CoreError::PermissionDenied)
                );
                catalog.record_listen(track.clone()).await.unwrap();
                let lyrics = catalog.lyrics(track.clone()).await.unwrap();
                assert_eq!(lyrics.lines[0].start_ms, Some(2300));
                assert_eq!(lyrics.lines[0].text, "Intro");
                let shows = catalog.podcasts().await.unwrap();
                assert_eq!((shows[0].episode_count, shows[0].ready_count), (2, 1));
                let episodes = catalog
                    .ready_podcast_episodes(shows[0].id.clone())
                    .await
                    .unwrap();
                assert_eq!(episodes.len(), 1);
                assert_eq!(episodes[0].track.release_kind, "podcast");
                assert!(
                    catalog
                        .stream(episodes[0].track.clone())
                        .unwrap()
                        .uri
                        .ends_with("tr_podcast/stream")
                );
                let mut wrong = track.clone();
                wrong.account_id = "different-account".into();
                assert!(matches!(
                    catalog
                        .create_playlist("Create".into(), "".into(), vec![wrong])
                        .await,
                    Err(CoreError::WrongAccountScope)
                ));
                let playlist = catalog
                    .create_playlist("Create".into(), "keep me".into(), vec![track.clone()])
                    .await
                    .unwrap();
                assert_eq!(playlist.name, "Create");
                catalog
                    .append_playlist_tracks(playlist.id.clone(), vec![track.clone()])
                    .await
                    .unwrap();
                let renamed = catalog
                    .rename_playlist(playlist.id, "Renamed".into())
                    .await
                    .unwrap();
                assert_eq!(renamed.name, "Renamed");
                engine.enqueue(track.clone()).unwrap();
                // The same scope may be reopened with different credentials. An old handle must not survive it.
                engine
                    .activate_account("local-server".into(), "local-account".into())
                    .unwrap();
                assert!(matches!(
                    catalog.stream(track.clone()),
                    Err(CoreError::WrongAccountScope)
                ));
                assert_eq!(
                    catalog.record_listen(track).await,
                    Err(CoreError::WrongAccountScope)
                );
            });
        server.join().unwrap();
    }
}
