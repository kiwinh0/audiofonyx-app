use super::{AudioFonyxClient, Error, Method, Track, Url, api_url, request_json, valid_id};
use serde::Deserialize;
use serde_json::json;

const MAX_CATALOG: u32 = 50;
const MAX_REQUESTS: u32 = 500;
const MAX_NOTIFICATIONS: u32 = 100;
const MAX_DEVICES: usize = 32;
const MAX_QUEUE: usize = 10_000;

fn public_artwork<'a>(urls: impl IntoIterator<Item = &'a str>) -> Option<String> {
    urls.into_iter().find_map(|value| {
        let url = Url::parse(value).ok()?;
        let host = url.domain()?;
        (url.scheme() == "https"
            && url.username().is_empty()
            && url.password().is_none()
            && url.port().is_none()
            && matches!(host, "cdn-images.dzcdn.net" | "e-cdns-images.dzcdn.net"))
        .then(|| url.to_string())
    })
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct CatalogArtist {
    pub id: i64,
    pub name: String,
    #[serde(default)]
    picture_small: String,
    #[serde(default)]
    picture_medium: String,
    #[serde(default)]
    picture_big: String,
    pub album_count: u32,
}

impl CatalogArtist {
    pub fn artwork_url(&self) -> Option<String> {
        public_artwork([
            self.picture_medium.as_str(),
            &self.picture_big,
            &self.picture_small,
        ])
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct CatalogAlbum {
    pub id: i64,
    pub title: String,
    pub artist_id: i64,
    pub artist: String,
    #[serde(default)]
    cover_small: String,
    #[serde(default)]
    cover_medium: String,
    #[serde(default)]
    cover_big: String,
    pub release_date: Option<String>,
    pub year: Option<String>,
    pub record_type: String,
    pub track_count: u32,
}

impl CatalogAlbum {
    pub fn artwork_url(&self) -> Option<String> {
        public_artwork([
            self.cover_medium.as_str(),
            &self.cover_big,
            &self.cover_small,
        ])
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct CatalogTrack {
    pub id: i64,
    pub title: String,
    pub artist_id: i64,
    pub artist: String,
    pub album_id: i64,
    pub album: String,
    pub duration_ms: u64,
    pub explicit: bool,
    #[serde(default)]
    cover_medium: String,
}

impl CatalogTrack {
    pub fn artwork_url(&self) -> Option<String> {
        public_artwork([self.cover_medium.as_str()])
    }
}

fn nullable_list<'de, D, T>(d: D) -> Result<Vec<T>, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Deserialize<'de>,
{
    Ok(Option::<Vec<T>>::deserialize(d)?.unwrap_or_default())
}

#[derive(Debug, Deserialize)]
pub struct CatalogMembership {
    pub tracks: Vec<i64>,
    pub artists: Vec<i64>,
    pub albums: Vec<i64>,
}

#[derive(Debug, Deserialize)]
pub struct Discover {
    #[serde(deserialize_with = "nullable_list")]
    pub top_tracks: Vec<CatalogTrack>,
    #[serde(deserialize_with = "nullable_list")]
    pub top_albums: Vec<CatalogAlbum>,
    #[serde(deserialize_with = "nullable_list")]
    pub top_artists: Vec<CatalogArtist>,
    pub library_membership: Option<CatalogMembership>,
    #[serde(default, deserialize_with = "nullable_list")]
    pub partial: Vec<String>,
    #[serde(default, deserialize_with = "nullable_list")]
    pub stale: Vec<String>,
}

#[derive(Debug, Deserialize)]
pub struct CatalogSearch {
    pub query: String,
    #[serde(deserialize_with = "nullable_list")]
    pub tracks: Vec<CatalogTrack>,
    #[serde(deserialize_with = "nullable_list")]
    pub albums: Vec<CatalogAlbum>,
    #[serde(deserialize_with = "nullable_list")]
    pub artists: Vec<CatalogArtist>,
    #[serde(default, deserialize_with = "nullable_list")]
    pub partial: Vec<String>,
    #[serde(default, deserialize_with = "nullable_list")]
    pub stale: Vec<String>,
}

#[derive(Debug, Deserialize)]
pub struct MusicRequest {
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

#[derive(Debug, Deserialize)]
pub struct Notification {
    pub id: i64,
    pub kind: String,
    pub title: String,
    pub reference_id: String,
    href: Option<String>,
    pub created_at: String,
    pub read: bool,
}

impl Notification {
    pub fn album_id(&self) -> Option<String> {
        if self.kind != "request_available" {
            return None;
        }
        let id = self.href.as_deref()?.strip_prefix("/library/albums/")?;
        valid_id(id).then(|| id.to_owned())
    }
}

#[derive(Debug, Deserialize)]
pub struct Notifications {
    pub notifications: Vec<Notification>,
    pub unread: u32,
    pub pending_requests: Option<u32>,
    pub next_cursor: Option<i64>,
}

#[derive(Debug, Deserialize)]
pub struct PlaybackDevice {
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

#[derive(Debug, Deserialize)]
pub struct PlaybackDevices {
    pub devices: Vec<PlaybackDevice>,
    #[serde(default)]
    pub copy_supported: bool,
    #[serde(default)]
    pub instance_guarded: bool,
    #[serde(default)]
    pub publish_guarded: bool,
}

#[derive(Debug, Deserialize)]
pub struct DeviceQueue {
    pub device_id: String,
    pub track_ids: Vec<String>,
    pub current_id: String,
    pub current_index: Option<u32>,
    pub now_playing_id: String,
    pub position_ms: u64,
    pub revision: i64,
    pub updated_at: String,
}

#[derive(Debug)]
pub enum QueueCopyResult {
    Copied(DeviceQueue),
    Conflict,
    Unsupported,
}

#[derive(Deserialize)]
struct MusicRequests {
    requests: Vec<MusicRequest>,
}

#[derive(Deserialize)]
struct OperationStatus {
    ok: bool,
}

fn validate_queue(queue: &DeviceQueue, target: &str) -> bool {
    queue.device_id == target
        && queue.revision >= 0
        && queue.track_ids.len() <= MAX_QUEUE
        && queue.track_ids.iter().all(|id| valid_id(id))
        && (queue.current_id.is_empty() || queue.track_ids.contains(&queue.current_id))
        && queue
            .current_index
            .is_none_or(|index| queue.track_ids.get(index as usize) == Some(&queue.current_id))
        && (queue.now_playing_id.is_empty() || valid_id(&queue.now_playing_id))
}

fn valid_device_id(id: &str) -> bool {
    id.len() <= 96 && valid_id(id)
}

impl AudioFonyxClient {
    pub async fn discover_catalog(&self, limit: u32) -> Result<Discover, Error> {
        let limit = limit.clamp(1, MAX_CATALOG);
        let mut url = api_url(&self.endpoint, &["catalog", "discovery"])?;
        url.query_pairs_mut()
            .append_pair("limit", &limit.to_string());
        let mut result: Discover = self.community_get(url).await?;
        result.top_tracks.truncate(limit as usize);
        result.top_albums.truncate(limit as usize);
        result.top_artists.truncate(limit as usize);
        if let Some(matches) = result.library_membership.as_mut() {
            matches
                .tracks
                .retain(|id| result.top_tracks.iter().any(|row| row.id == *id));
            matches
                .albums
                .retain(|id| result.top_albums.iter().any(|row| row.id == *id));
            matches
                .artists
                .retain(|id| result.top_artists.iter().any(|row| row.id == *id));
        }
        Ok(result)
    }

    pub async fn search_catalog(&self, query: &str, limit: u32) -> Result<CatalogSearch, Error> {
        let query = query.trim();
        if query.is_empty() {
            return Err(Error::InvalidInput);
        }
        if query.len() > 1024 {
            return Err(Error::SearchTooLong);
        }
        let limit = limit.clamp(1, MAX_CATALOG);
        let mut url = api_url(&self.endpoint, &["catalog", "search"])?;
        url.query_pairs_mut()
            .append_pair("q", query)
            .append_pair("limit", &limit.to_string());
        let mut result: CatalogSearch = self.community_get(url).await?;
        result.tracks.truncate(limit as usize);
        result.albums.truncate(limit as usize);
        result.artists.truncate(limit as usize);
        Ok(result)
    }

    pub async fn music_requests(&self, limit: u32) -> Result<Vec<MusicRequest>, Error> {
        let limit = limit.clamp(1, MAX_REQUESTS);
        let mut url = api_url(&self.endpoint, &["acquisition", "requests"])?;
        url.query_pairs_mut()
            .append_pair("limit", &MAX_REQUESTS.to_string());
        let mut result: MusicRequests = self.community_get(url).await?;
        // Administrators get everyone's requests; this view is personal, so the
        // limit only applies after leaving out the others.
        result
            .requests
            .retain(|row| row.requester_id == self.user.id);
        result.requests.truncate(limit as usize);
        Ok(result.requests)
    }

    pub async fn create_music_request(
        &self,
        title: &str,
        artist: &str,
        album: &str,
        duration_ms: u64,
    ) -> Result<MusicRequest, Error> {
        let [title, artist, album] = [title.trim(), artist.trim(), album.trim()];
        if title.is_empty()
            || [title, artist, album]
                .iter()
                .any(|value| value.len() > 2048)
            || duration_ms > i64::MAX as u64
        {
            return Err(Error::InvalidInput);
        }
        let row: MusicRequest = self
            .community_post(
                &["acquisition", "requests"],
                json!({
                    "title": title, "artist": artist, "album": album, "duration_ms": duration_ms,
                }),
            )
            .await?;
        if row.requester_id != self.user.id {
            return Err(Error::InvalidResponse);
        }
        Ok(row)
    }

    pub async fn notifications(
        &self,
        before: Option<i64>,
        limit: u32,
    ) -> Result<Notifications, Error> {
        if before.is_some_and(|id| id <= 0) {
            return Err(Error::InvalidInput);
        }
        let limit = limit.clamp(1, MAX_NOTIFICATIONS);
        let mut url = api_url(&self.endpoint, &["auth", "notifications"])?;
        url.query_pairs_mut()
            .append_pair("limit", &limit.to_string());
        if let Some(id) = before {
            url.query_pairs_mut().append_pair("before", &id.to_string());
        }
        let result: Notifications = self.community_get(url).await?;
        if result.notifications.len() > limit as usize
            || result
                .notifications
                .iter()
                .any(|row| row.id <= 0 || before.is_some_and(|id| row.id >= id))
            || result
                .next_cursor
                .is_some_and(|cursor| result.notifications.last().map(|row| row.id) != Some(cursor))
        {
            return Err(Error::InvalidResponse);
        }
        Ok(result)
    }

    pub async fn mark_notification_read(&self, id: i64) -> Result<(), Error> {
        if id <= 0 {
            return Err(Error::InvalidInput);
        }
        let status: OperationStatus = self
            .community_post(&["auth", "notifications", "read"], json!({"id": id}))
            .await?;
        if !status.ok {
            return Err(Error::InvalidResponse);
        }
        Ok(())
    }

    pub async fn playback_devices(&self) -> Result<PlaybackDevices, Error> {
        self.community_get(api_url(&self.endpoint, &["playback", "devices"])?)
            .await
            .and_then(|result: PlaybackDevices| {
                if result.devices.len() > MAX_DEVICES
                    || result.devices.iter().any(|device| {
                        !valid_device_id(&device.device_id)
                            || device.revision <= 0
                            || !valid_id(&device.current_id)
                            || device.track_count as usize > MAX_QUEUE
                    })
                {
                    return Err(Error::InvalidResponse);
                }
                Ok(result)
            })
    }

    pub async fn track_by_id(&self, id: &str) -> Result<Track, Error> {
        if !valid_id(id) {
            return Err(Error::InvalidTrackId);
        }
        let track: Track = self
            .community_get(api_url(&self.endpoint, &["library", "tracks", id])?)
            .await?;
        if track.id != id {
            return Err(Error::InvalidResponse);
        }
        Ok(track)
    }

    pub async fn device_queue(&self, device_id: &str) -> Result<DeviceQueue, Error> {
        if !valid_device_id(device_id) {
            return Err(Error::InvalidInput);
        }
        let mut url = api_url(&self.endpoint, &["playback", "queue"])?;
        url.query_pairs_mut().append_pair("device_id", device_id);
        let queue: DeviceQueue = self.community_get(url).await?;
        if !validate_queue(&queue, device_id) {
            return Err(Error::InvalidResponse);
        }
        Ok(queue)
    }

    // Only call after explicit confirmation. Both revisions are mandatory;
    // a stale/missing queue is never retried automatically.
    pub async fn copy_device_queue(
        &self,
        source: &str,
        source_revision: i64,
        target: &str,
        target_revision: i64,
        instance_id: Option<&str>,
    ) -> Result<QueueCopyResult, Error> {
        if !valid_device_id(source)
            || !valid_device_id(target)
            || source == target
            || source_revision <= 0
            || target_revision < 0
        {
            return Err(Error::InvalidInput);
        }
        match self
            .community_post::<DeviceQueue>(
                &["playback", "devices", "copy"],
                json!({
                    "account_id": self.user.id,
                    "instance_id": instance_id,
                    "source_device_id": source, "source_revision": source_revision,
                    "destination_device_id": target, "destination_revision": target_revision,
                }),
            )
            .await
        {
            Ok(queue)
                if validate_queue(&queue, target)
                    && queue.now_playing_id.is_empty()
                    && !queue.current_id.is_empty()
                    && queue.revision > target_revision =>
            {
                Ok(QueueCopyResult::Copied(queue))
            }
            Ok(_) => Err(Error::InvalidResponse),
            Err(Error::Http(409)) => Ok(QueueCopyResult::Conflict),
            Err(Error::Http(404 | 405)) => Ok(QueueCopyResult::Unsupported),
            Err(other) => Err(other),
        }
    }

    pub async fn publish_device_queue(
        &self,
        target: &str,
        target_revision: i64,
        instance_id: &str,
        snapshot: (&[String], &str, Option<u32>, u64),
    ) -> Result<QueueCopyResult, Error> {
        let (tracks, current, index, position) = snapshot;
        if !valid_device_id(target)
            || target_revision < 0
            || instance_id.is_empty()
            || tracks.len() > MAX_QUEUE
            || !tracks.iter().all(|id| valid_id(id))
            || if current.is_empty() {
                index.is_some() || position != 0
            } else {
                index
                    .and_then(|i| tracks.get(i as usize))
                    .map(String::as_str)
                    != Some(current)
            }
        {
            return Err(Error::InvalidInput);
        }
        match self
            .community_post::<DeviceQueue>(
                &["playback", "queue"],
                json!({
                    "account_id": self.user.id, "instance_id": instance_id,
                    "device_id": target, "revision": target_revision,
                    "track_ids": tracks, "current_id": current, "current_index": index,
                    "position_ms": position,
                }),
            )
            .await
        {
            Ok(queue)
                if validate_queue(&queue, target)
                    && target_revision.checked_add(1) == Some(queue.revision)
                    && queue.now_playing_id.is_empty()
                    && queue.track_ids == tracks
                    && queue.current_id == current
                    && queue.current_index == index
                    && queue.position_ms == position =>
            {
                Ok(QueueCopyResult::Copied(queue))
            }
            Ok(_) => Err(Error::InvalidResponse),
            Err(Error::Http(409)) => Ok(QueueCopyResult::Conflict),
            Err(Error::Http(404 | 405)) => Ok(QueueCopyResult::Unsupported),
            Err(other) => Err(other),
        }
    }

    async fn community_get<T: serde::de::DeserializeOwned>(&self, url: Url) -> Result<T, Error> {
        request_json(&self.http, Method::GET, url, Some(&self.token), None).await
    }

    async fn community_post<T: serde::de::DeserializeOwned>(
        &self,
        segments: &[&str],
        body: serde_json::Value,
    ) -> Result<T, Error> {
        request_json(
            &self.http,
            Method::POST,
            api_url(&self.endpoint, segments)?,
            Some(&self.token),
            Some(body.to_string()),
        )
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_provider_https_artwork_and_safe_library_links_are_exposed() {
        let insecure = [
            "http://cdn-images.dzcdn.net/a",
            "https://127.0.0.1/a",
            "https://user:password@cdn-images.dzcdn.net/a",
            "https://cdn-images.dzcdn.net.evil.example/a",
            "https://cdn-images.dzcdn.net:446/a",
        ];
        assert!(public_artwork(insecure).is_none());
        assert!(public_artwork(["https://e-cdns-images.dzcdn.net/a"]).is_some());
        let mut row = Notification {
            id: 1,
            kind: "request_available".into(),
            title: String::new(),
            reference_id: String::new(),
            href: Some("/library/albums/../secret".into()),
            created_at: String::new(),
            read: false,
        };
        assert!(row.album_id().is_none());
        row.href = Some("https://bad.example/library/albums/al_1".into());
        assert!(row.album_id().is_none());
        row.href = Some("/library/albums/al_1".into());
        assert_eq!(row.album_id().as_deref(), Some("al_1"));
    }
}
