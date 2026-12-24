use super::{
    AudioFonyxClient, Error, MAX_FULL_LIST_BYTES, Method, Track, api_url, request_json,
    request_json_up_to, valid_id,
};
use crate::browse::{Album, Artist, Collections};
use serde::Deserialize;
use serde_json::json;

pub const MAX_PLAYLIST_TRACKS: usize = 10_000;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FavoriteKind {
    Track,
    Album,
    Artist,
}

impl FavoriteKind {
    fn path(self) -> &'static str {
        match self {
            Self::Track => "track",
            Self::Album => "album",
            Self::Artist => "artist",
        }
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct Playlist {
    pub id: String,
    pub name: String,
    pub description: String,
    pub track_count: u32,
    pub duration_ms: u64,
    /// One track for each of up to four records in the list; newer servers only.
    #[serde(default)]
    pub cover_track_ids: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct PlaylistEntry {
    pub entry_id: i64,
    pub track: Track,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct PlaylistDetail {
    #[serde(flatten)]
    pub playlist: Playlist,
    pub entries: Vec<PlaylistEntry>,
    #[serde(default)]
    pub guarded_reorder: bool,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct HistoryEntry {
    pub id: i64,
    pub track: Track,
    /// RFC 3339 timestamp from the server.
    pub played_at: String,
}

#[derive(Deserialize)]
struct StarredTracks {
    tracks: Option<Vec<Track>>,
    albums: Option<Vec<Album>>,
    artists: Option<Vec<Artist>>,
}

#[derive(Deserialize)]
struct StarredResult {
    starred: bool,
}

#[derive(Deserialize)]
struct Playlists {
    playlists: Option<Vec<Playlist>>,
}

#[derive(Deserialize)]
struct History {
    history: Option<Vec<HistoryEntry>>,
    #[serde(default)]
    paginated: bool,
    #[serde(default)]
    qualified_events: bool,
}

#[derive(Deserialize)]
struct Recorded {
    recorded: bool,
}

impl AudioFonyxClient {
    pub async fn favorite_tracks(&self) -> Result<Vec<Track>, Error> {
        let response: StarredTracks = self
            .collection(Method::GET, &["library", "starred"], None)
            .await?;
        Ok(response.tracks.unwrap_or_default())
    }

    pub async fn favorite_collections(&self) -> Result<Collections, Error> {
        let response: StarredTracks = self
            .collection(Method::GET, &["library", "starred"], None)
            .await?;
        let artists = response.artists.unwrap_or_default();
        let albums = response.albums.unwrap_or_default();
        if artists.iter().any(|entry| !valid_id(&entry.id))
            || albums.iter().any(|entry| !valid_id(&entry.id))
        {
            return Err(Error::InvalidResponse);
        }
        Ok(Collections {
            artists,
            albums,
            paginated: false,
        })
    }

    pub async fn set_favorite(
        &self,
        kind: FavoriteKind,
        id: &str,
        starred: bool,
    ) -> Result<(), Error> {
        validate_id(id)?;
        let method = if starred { Method::PUT } else { Method::DELETE };
        let response: StarredResult = self
            .collection(method, &["library", "starred", kind.path(), id], None)
            .await?;
        if response.starred != starred {
            return Err(Error::InvalidResponse);
        }
        Ok(())
    }

    pub async fn playlists(&self) -> Result<Vec<Playlist>, Error> {
        let response: Playlists = self.collection(Method::GET, &["playlists"], None).await?;
        Ok(response.playlists.unwrap_or_default())
    }

    pub async fn playlist(&self, id: &str) -> Result<PlaylistDetail, Error> {
        validate_id(id)?;
        self.collection(Method::GET, &["playlists", id], None).await
    }

    pub async fn create_playlist(
        &self,
        name: &str,
        description: &str,
        ids: &[&str],
    ) -> Result<PlaylistDetail, Error> {
        if name.trim().is_empty() {
            return Err(Error::InvalidInput);
        }
        validate_track_ids(ids)?;
        self.collection(
            Method::POST,
            &["playlists"],
            Some(
                json!({
                    "name": name, "description": description, "track_ids": ids,
                })
                .to_string(),
            ),
        )
        .await
    }

    pub async fn update_playlist(
        &self,
        id: &str,
        name: &str,
        description: &str,
    ) -> Result<PlaylistDetail, Error> {
        validate_id(id)?;
        if name.trim().is_empty() {
            return Err(Error::InvalidInput);
        }
        self.collection(
            Method::PUT,
            &["playlists", id],
            Some(
                json!({
                    "name": name, "description": description,
                })
                .to_string(),
            ),
        )
        .await
    }

    pub async fn add_playlist_tracks(
        &self,
        id: &str,
        ids: &[&str],
    ) -> Result<PlaylistDetail, Error> {
        validate_id(id)?;
        if ids.is_empty() {
            return Err(Error::InvalidInput);
        }
        validate_track_ids(ids)?;
        self.collection(
            Method::POST,
            &["playlists", id, "tracks"],
            Some(
                json!({
                    "track_ids": ids,
                })
                .to_string(),
            ),
        )
        .await
    }

    async fn require_guarded_playlist(&self, id: &str) -> Result<(), Error> {
        let detail = self.playlist(id).await?;
        if detail.playlist.id != id {
            return Err(Error::InvalidResponse);
        }
        if !detail.guarded_reorder {
            return Err(Error::PlaylistEditingUnsupported);
        }
        Ok(())
    }

    pub async fn delete_playlist(&self, id: &str) -> Result<(), Error> {
        self.require_guarded_playlist(id).await?;
        #[derive(Deserialize)]
        struct Deleted {
            deleted: bool,
        }
        let result: Deleted = self
            .collection(Method::DELETE, &["playlists", id], None)
            .await?;
        if !result.deleted {
            return Err(Error::InvalidResponse);
        }
        Ok(())
    }

    pub async fn remove_playlist_entry(
        &self,
        id: &str,
        entry: i64,
    ) -> Result<PlaylistDetail, Error> {
        self.require_guarded_playlist(id).await?;
        if entry <= 0 {
            return Err(Error::InvalidInput);
        }
        self.collection(
            Method::DELETE,
            &["playlists", id, "entries", &entry.to_string()],
            None,
        )
        .await
    }

    pub async fn reorder_playlist(
        &self,
        id: &str,
        ids: &[&str],
        expected: &[i64],
    ) -> Result<PlaylistDetail, Error> {
        validate_id(id)?;
        validate_track_ids(ids)?;
        if ids.len() != expected.len() || expected.iter().any(|entry| *entry <= 0) {
            return Err(Error::InvalidInput);
        }
        self.collection(
            Method::PUT,
            &["playlists", id, "tracks"],
            Some(json!({"track_ids":ids, "expected_entry_ids":expected}).to_string()),
        )
        .await
    }

    pub async fn history_page(
        &self,
        offset: u32,
        limit: u32,
    ) -> Result<(Vec<HistoryEntry>, Option<u32>, bool), Error> {
        let limit = limit.clamp(1, 100);
        let mut url = api_url(&self.endpoint, &["library", "history"])?;
        url.query_pairs_mut()
            .append_pair("offset", &offset.to_string())
            .append_pair("limit", &limit.to_string());
        let response: History =
            request_json(&self.http, Method::GET, url, Some(&self.token), None).await?;
        if offset > 0 && !response.paginated {
            return Ok((Vec::new(), None, true));
        }
        let rows = response.history.unwrap_or_default();
        if rows.len() > limit as usize
            || rows
                .iter()
                .any(|row| row.id <= 0 || !valid_id(&row.track.id))
        {
            return Err(Error::InvalidResponse);
        }
        let next = if response.paginated && rows.len() == limit as usize {
            offset.checked_add(limit)
        } else {
            None
        };
        let capped = !response.paginated && limit as usize == rows.len();
        Ok((rows, next, capped))
    }

    pub async fn history(&self, limit: u32) -> Result<Vec<HistoryEntry>, Error> {
        let limit = limit.clamp(1, 500);
        let mut url = api_url(&self.endpoint, &["library", "history"])?;
        url.query_pairs_mut()
            .append_pair("limit", &limit.to_string());
        let response: History =
            request_json(&self.http, Method::GET, url, Some(&self.token), None).await?;
        let entries = response.history.unwrap_or_default();
        if entries.len() > limit as usize {
            return Err(Error::InvalidResponse);
        }
        Ok(entries)
    }

    pub async fn supports_qualified_listens(&self) -> Result<bool, Error> {
        let mut url = api_url(&self.endpoint, &["library", "history"])?;
        url.query_pairs_mut().append_pair("limit", "1");
        let response: History =
            request_json(&self.http, Method::GET, url, Some(&self.token), None).await?;
        Ok(response.qualified_events)
    }

    pub async fn record_qualified_listen(
        &self,
        id: &str,
        event_id: &str,
        played_ms: u64,
        occurred_at: &str,
        instance_id: Option<&str>,
    ) -> Result<(), Error> {
        validate_id(id)?;
        let response: Recorded = self
            .collection(
                Method::POST,
                &["library", "history"],
                Some(
                    json!({
                        "track_id": id,
                        "account_id": self.user.id,
                    "instance_id": instance_id,
                        "event_id": event_id,
                        "played_ms": played_ms,
                        "occurred_at": occurred_at
                    })
                    .to_string(),
                ),
            )
            .await?;
        if !response.recorded {
            return Err(Error::InvalidResponse);
        }
        Ok(())
    }

    /// Call once after the app's listened threshold, not on every player refresh.
    pub async fn record_listen(&self, id: &str) -> Result<(), Error> {
        validate_id(id)?;
        let response: Recorded = self
            .collection(Method::POST, &["library", "tracks", id, "played"], None)
            .await?;
        if !response.recorded {
            return Err(Error::InvalidResponse);
        }
        Ok(())
    }

    async fn collection<T: serde::de::DeserializeOwned>(
        &self,
        method: Method,
        path: &[&str],
        body: Option<String>,
    ) -> Result<T, Error> {
        request_json_up_to(
            MAX_FULL_LIST_BYTES,
            &self.http,
            method,
            api_url(&self.endpoint, path)?,
            Some(&self.token),
            body,
        )
        .await
    }
}

fn validate_track_ids(ids: &[&str]) -> Result<(), Error> {
    if ids.len() > MAX_PLAYLIST_TRACKS || ids.iter().any(|id| !valid_id(id)) {
        return Err(Error::InvalidInput);
    }
    Ok(())
}

fn validate_id(id: &str) -> Result<(), Error> {
    if !valid_id(id) {
        return Err(Error::InvalidInput);
    }
    Ok(())
}
