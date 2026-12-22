//! Native authenticated discovery and personal account operations.

use super::{CoreError, FfiAudiofonyxCatalog, FfiTrack, public_error};
use adapter_audiofonyx as native;

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxCatalogArtist {
    pub id: i64,
    pub name: String,
    pub album_count: u32,
    pub artwork_url: Option<String>,
}

impl From<native::CatalogArtist> for FfiAudiofonyxCatalogArtist {
    fn from(row: native::CatalogArtist) -> Self {
        let artwork_url = row.artwork_url();
        Self {
            id: row.id,
            name: row.name,
            album_count: row.album_count,
            artwork_url,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxCatalogAlbum {
    pub id: i64,
    pub title: String,
    pub artist_id: i64,
    pub artist: String,
    pub release_date: Option<String>,
    pub year: Option<String>,
    pub record_type: String,
    pub track_count: u32,
    pub artwork_url: Option<String>,
}

impl From<native::CatalogAlbum> for FfiAudiofonyxCatalogAlbum {
    fn from(row: native::CatalogAlbum) -> Self {
        let artwork_url = row.artwork_url();
        Self {
            id: row.id,
            title: row.title,
            artist_id: row.artist_id,
            artist: row.artist,
            release_date: row.release_date,
            year: row.year,
            record_type: row.record_type,
            track_count: row.track_count,
            artwork_url,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxCatalogTrack {
    pub id: i64,
    pub title: String,
    pub artist_id: i64,
    pub artist: String,
    pub album_id: i64,
    pub album: String,
    pub duration_ms: u64,
    pub explicit: bool,
    pub artwork_url: Option<String>,
}

impl From<native::CatalogTrack> for FfiAudiofonyxCatalogTrack {
    fn from(row: native::CatalogTrack) -> Self {
        let artwork_url = row.artwork_url();
        Self {
            id: row.id,
            title: row.title,
            artist_id: row.artist_id,
            artist: row.artist,
            album_id: row.album_id,
            album: row.album,
            duration_ms: row.duration_ms,
            explicit: row.explicit,
            artwork_url,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxCatalogMembership {
    pub tracks: Vec<i64>,
    pub albums: Vec<i64>,
    pub artists: Vec<i64>,
}

impl From<native::CatalogMembership> for FfiAudiofonyxCatalogMembership {
    fn from(row: native::CatalogMembership) -> Self {
        Self {
            tracks: row.tracks,
            albums: row.albums,
            artists: row.artists,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxDiscover {
    pub top_tracks: Vec<FfiAudiofonyxCatalogTrack>,
    pub top_albums: Vec<FfiAudiofonyxCatalogAlbum>,
    pub top_artists: Vec<FfiAudiofonyxCatalogArtist>,
    pub library_membership: Option<FfiAudiofonyxCatalogMembership>,
    pub partial: Vec<String>,
    pub stale: Vec<String>,
}

impl From<native::Discover> for FfiAudiofonyxDiscover {
    fn from(row: native::Discover) -> Self {
        Self {
            top_tracks: row.top_tracks.into_iter().map(Into::into).collect(),
            top_albums: row.top_albums.into_iter().map(Into::into).collect(),
            top_artists: row.top_artists.into_iter().map(Into::into).collect(),
            library_membership: row.library_membership.map(Into::into),
            partial: row.partial,
            stale: row.stale,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxCatalogSearch {
    pub query: String,
    pub tracks: Vec<FfiAudiofonyxCatalogTrack>,
    pub albums: Vec<FfiAudiofonyxCatalogAlbum>,
    pub artists: Vec<FfiAudiofonyxCatalogArtist>,
    pub partial: Vec<String>,
    pub stale: Vec<String>,
}

impl From<native::CatalogSearch> for FfiAudiofonyxCatalogSearch {
    fn from(row: native::CatalogSearch) -> Self {
        Self {
            query: row.query,
            tracks: row.tracks.into_iter().map(Into::into).collect(),
            albums: row.albums.into_iter().map(Into::into).collect(),
            artists: row.artists.into_iter().map(Into::into).collect(),
            partial: row.partial,
            stale: row.stale,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxMusicRequest {
    pub id: String,
    pub requester_id: String,
    pub requester_username: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub status: String,
    pub wanted_id: Option<String>,
    pub created_at: String,
    pub reviewed_at: Option<String>,
}

impl From<native::MusicRequest> for FfiAudiofonyxMusicRequest {
    fn from(row: native::MusicRequest) -> Self {
        Self {
            id: row.id,
            requester_id: row.requester_id,
            requester_username: row.requester_username,
            title: row.title,
            artist: row.artist,
            album: row.album,
            status: row.status,
            wanted_id: row.wanted_id,
            created_at: row.created_at,
            reviewed_at: row.reviewed_at,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxNotification {
    pub id: i64,
    pub kind: String,
    pub title: String,
    pub reference_id: String,
    pub album_id: Option<String>,
    pub created_at: String,
    pub read: bool,
}

impl From<native::Notification> for FfiAudiofonyxNotification {
    fn from(row: native::Notification) -> Self {
        let album_id = row.album_id();
        Self {
            id: row.id,
            kind: row.kind,
            title: row.title,
            reference_id: row.reference_id,
            album_id,
            created_at: row.created_at,
            read: row.read,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxNotifications {
    pub notifications: Vec<FfiAudiofonyxNotification>,
    pub unread: u32,
    pub pending_requests: Option<u32>,
    pub next_cursor: Option<i64>,
}

impl From<native::Notifications> for FfiAudiofonyxNotifications {
    fn from(row: native::Notifications) -> Self {
        Self {
            notifications: row.notifications.into_iter().map(Into::into).collect(),
            unread: row.unread,
            pending_requests: row.pending_requests,
            next_cursor: row.next_cursor,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxPlaybackDevice {
    pub device_id: String,
    pub current_id: String,
    pub current_title: String,
    pub current_artist: String,
    pub now_playing_id: String,
    pub position_ms: u64,
    pub revision: i64,
    pub updated_at: String,
    pub track_count: u32,
}

impl From<native::PlaybackDevice> for FfiAudiofonyxPlaybackDevice {
    fn from(row: native::PlaybackDevice) -> Self {
        Self {
            device_id: row.device_id,
            current_id: row.current_id,
            current_title: row.current_title,
            current_artist: row.current_artist,
            now_playing_id: row.now_playing_id,
            position_ms: row.position_ms,
            revision: row.revision,
            updated_at: row.updated_at,
            track_count: row.track_count,
        }
    }
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxPlaybackDevices {
    pub devices: Vec<FfiAudiofonyxPlaybackDevice>,
    pub copy_supported: bool,
    pub instance_guarded: bool,
    pub publish_guarded: bool,
}

impl From<native::PlaybackDevices> for FfiAudiofonyxPlaybackDevices {
    fn from(row: native::PlaybackDevices) -> Self {
        Self {
            devices: row.devices.into_iter().map(Into::into).collect(),
            copy_supported: row.copy_supported,
            instance_guarded: row.instance_guarded,
            publish_guarded: row.publish_guarded,
        }
    }
}

#[derive(uniffi::Enum)]
pub enum FfiAudiofonyxQueuePublishResult {
    Published { queue: FfiAudiofonyxDeviceQueue },
    Conflict,
    Unsupported,
}

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxDeviceQueue {
    pub device_id: String,
    pub track_ids: Vec<String>,
    pub current_id: String,
    pub current_index: Option<u32>,
    pub now_playing_id: String,
    pub position_ms: u64,
    pub revision: i64,
    pub updated_at: String,
}

impl From<native::DeviceQueue> for FfiAudiofonyxDeviceQueue {
    fn from(row: native::DeviceQueue) -> Self {
        Self {
            device_id: row.device_id,
            track_ids: row.track_ids,
            current_id: row.current_id,
            current_index: row.current_index,
            now_playing_id: row.now_playing_id,
            position_ms: row.position_ms,
            revision: row.revision,
            updated_at: row.updated_at,
        }
    }
}

#[derive(uniffi::Enum)]
pub enum FfiAudiofonyxQueueCopyResult {
    Copied { queue: FfiAudiofonyxDeviceQueue },
    Conflict,
    Unsupported,
}

#[uniffi::export(async_runtime = "tokio")]
impl FfiAudiofonyxCatalog {
    pub async fn discover(&self, limit: u32) -> Result<FfiAudiofonyxDiscover, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .discover_catalog(limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(data.into())
    }

    pub async fn search_catalog(
        &self,
        query: String,
        limit: u32,
    ) -> Result<FfiAudiofonyxCatalogSearch, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .search_catalog(&query, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(data.into())
    }

    pub async fn music_requests(
        &self,
        limit: u32,
    ) -> Result<Vec<FfiAudiofonyxMusicRequest>, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .music_requests(limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(data.into_iter().map(Into::into).collect())
    }

    pub async fn create_music_request(
        &self,
        title: String,
        artist: String,
        album: String,
        duration_ms: u64,
    ) -> Result<FfiAudiofonyxMusicRequest, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .create_music_request(&title, &artist, &album, duration_ms)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(data.into())
    }

    pub async fn notifications(
        &self,
        before: Option<i64>,
        limit: u32,
    ) -> Result<FfiAudiofonyxNotifications, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .notifications(before, limit)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(data.into())
    }

    pub async fn mark_notification_read(&self, id: i64) -> Result<(), CoreError> {
        self.require_scope()?;
        self.client
            .mark_notification_read(id)
            .await
            .map_err(public_error)?;
        self.require_scope()
    }

    pub async fn playback_devices(&self) -> Result<FfiAudiofonyxPlaybackDevices, CoreError> {
        self.require_scope()?;
        let data = self.client.playback_devices().await.map_err(public_error)?;
        self.require_scope()?;
        Ok(data.into())
    }

    pub async fn track_by_id(&self, track_id: String) -> Result<FfiTrack, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .track_by_id(&track_id)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(self.scoped_track(data))
    }

    pub async fn device_queue(
        &self,
        device_id: String,
    ) -> Result<FfiAudiofonyxDeviceQueue, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .device_queue(&device_id)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(data.into())
    }

    /// Called only after explicit user confirmation. Copies on the server
    /// into a paused snapshot; does not mutate or start the local player.
    pub async fn copy_device_queue(
        &self,
        source: String,
        source_revision: i64,
        target: String,
        target_revision: i64,
        instance_id: Option<String>,
    ) -> Result<FfiAudiofonyxQueueCopyResult, CoreError> {
        self.require_scope()?;
        let result = self
            .client
            .copy_device_queue(
                &source,
                source_revision,
                &target,
                target_revision,
                instance_id.as_deref(),
            )
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(match result {
            native::QueueCopyResult::Conflict => FfiAudiofonyxQueueCopyResult::Conflict,
            native::QueueCopyResult::Unsupported => FfiAudiofonyxQueueCopyResult::Unsupported,
            native::QueueCopyResult::Copied(data) => {
                FfiAudiofonyxQueueCopyResult::Copied { queue: data.into() }
            }
        })
    }
    /// Publish an explicitly selected paused queue snapshot.
    #[allow(clippy::too_many_arguments)]
    pub async fn publish_device_queue(
        &self,
        target: String,
        target_revision: i64,
        instance_id: String,
        track_ids: Vec<String>,
        current_id: String,
        current_index: Option<u32>,
        position_ms: u64,
    ) -> Result<FfiAudiofonyxQueuePublishResult, CoreError> {
        self.require_scope()?;
        let result = self
            .client
            .publish_device_queue(
                &target,
                target_revision,
                &instance_id,
                (&track_ids, &current_id, current_index, position_ms),
            )
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(match result {
            native::QueueCopyResult::Conflict => FfiAudiofonyxQueuePublishResult::Conflict,
            native::QueueCopyResult::Unsupported => FfiAudiofonyxQueuePublishResult::Unsupported,
            native::QueueCopyResult::Copied(queue) => FfiAudiofonyxQueuePublishResult::Published {
                queue: queue.into(),
            },
        })
    }
}
