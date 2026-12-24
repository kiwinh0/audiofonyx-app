use super::{
    AudioFonyxClient, Error, MAX_PAGE, MediaRequest, Track, api_url, auth_header, get_json,
    valid_id,
};
use serde::Deserialize;

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct Artist {
    pub id: String,
    pub name: String,
    pub album_count: u32,
    pub track_count: u32,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct Album {
    pub id: String,
    pub title: String,
    pub artist_id: String,
    pub artist: String,
    pub year: String,
    pub track_count: u32,
    pub has_cover: bool,
    #[serde(rename = "is_compilation")]
    pub is_compilation: bool,
}

#[derive(Clone, Debug, Default, Deserialize, Eq, PartialEq)]
pub struct Collections {
    pub artists: Vec<Artist>,
    pub albums: Vec<Album>,
    pub paginated: bool,
}

#[derive(Clone, Debug, Default, Deserialize, Eq, PartialEq)]
pub struct LibraryFacets {
    pub genres: Vec<String>,
    pub years: Vec<String>,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum MusicOrder {
    #[default]
    Library,
    Title,
    Year,
    MostTracks,
    RecentlyAdded,
    Duration,
}

impl MusicOrder {
    fn query(self, albums: bool) -> Result<&'static str, Error> {
        match (self, albums) {
            (Self::Library, _) => Ok(""),
            (Self::Title, _) => Ok("title"),
            (Self::Year, _) => Ok("year"),
            (Self::MostTracks, true) => Ok("tracks"),
            (Self::RecentlyAdded, false) => Ok("recent"),
            (Self::Duration, false) => Ok("duration"),
            _ => Err(Error::InvalidInput),
        }
    }
}

fn append_music_filters(
    url: &mut reqwest::Url,
    genre: Option<&str>,
    year: Option<&str>,
    order: MusicOrder,
    albums: bool,
) -> Result<(), Error> {
    let order = order.query(albums)?;
    let mut params = url.query_pairs_mut();
    for (name, value) in [("genre", genre), ("year", year), ("sort", Some(order))] {
        if let Some(value) = value.map(str::trim).filter(|value| !value.is_empty()) {
            if value.len() > 256 || value.chars().any(char::is_control) {
                return Err(Error::InvalidInput);
            }
            params.append_pair(name, value);
        }
    }
    Ok(())
}

#[derive(Deserialize)]
struct Albums {
    albums: Option<Vec<Album>>,
}

#[derive(Deserialize)]
struct Artists {
    artists: Option<Vec<Artist>>,
    #[serde(default)]
    paginated: bool,
}

#[derive(Deserialize)]
struct SearchCollections {
    artists: Option<Vec<Artist>>,
    albums: Option<Vec<Album>>,
    #[serde(default)]
    paginated: bool,
}

#[derive(Deserialize)]
pub struct AlbumDetail {
    #[serde(flatten)]
    pub album: Album,
    pub tracks: Vec<Track>,
}

fn validate_id(id: &str) -> Result<(), Error> {
    if !valid_id(id) {
        return Err(Error::InvalidInput);
    }
    Ok(())
}

fn checked_artists(rows: &[Artist]) -> Result<(), Error> {
    if rows.iter().any(|row| !valid_id(&row.id)) {
        return Err(Error::InvalidResponse);
    }
    Ok(())
}

fn checked_albums(rows: &[Album]) -> Result<(), Error> {
    if rows.iter().any(|row| !valid_id(&row.id)) {
        return Err(Error::InvalidResponse);
    }
    Ok(())
}

impl AudioFonyxClient {
    /// Legacy servers ignore these query parameters and return the entire
    /// directory. A server marker distinguishes even a short final real page.
    pub async fn artists(&self, offset: u32, limit: u32) -> Result<Vec<Artist>, Error> {
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "artists"])?;
        url.query_pairs_mut()
            .append_pair("offset", &offset.to_string())
            .append_pair("limit", &limit.to_string());
        let response: Artists = get_json(&self.http, url, Some(&self.token)).await?;
        let rows = response.artists.unwrap_or_default();
        checked_artists(&rows)?;
        if response.paginated {
            if rows.len() > limit as usize {
                return Err(Error::InvalidResponse);
            }
            return Ok(rows);
        }
        Ok(rows
            .into_iter()
            .skip(offset as usize)
            .take(limit as usize)
            .collect())
    }

    pub async fn albums(
        &self,
        offset: u32,
        limit: u32,
        artist_id: Option<&str>,
    ) -> Result<Vec<Album>, Error> {
        self.filtered_albums(offset, limit, artist_id, None, None, MusicOrder::Library)
            .await
    }

    pub async fn filtered_albums(
        &self,
        offset: u32,
        limit: u32,
        artist_id: Option<&str>,
        genre: Option<&str>,
        year: Option<&str>,
        order: MusicOrder,
    ) -> Result<Vec<Album>, Error> {
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "albums"])?;
        url.query_pairs_mut()
            .append_pair("offset", &offset.to_string())
            .append_pair("limit", &limit.to_string());
        if let Some(id) = artist_id {
            validate_id(id)?;
            url.query_pairs_mut().append_pair("artist_id", id);
        }
        append_music_filters(&mut url, genre, year, order, true)?;
        let response: Albums = get_json(&self.http, url, Some(&self.token)).await?;
        let rows = response.albums.unwrap_or_default();
        if rows.len() > limit as usize {
            return Err(Error::InvalidResponse);
        }
        checked_albums(&rows)?;
        Ok(rows)
    }

    pub async fn filtered_tracks(
        &self,
        offset: u32,
        limit: u32,
        genre: Option<&str>,
        year: Option<&str>,
        order: MusicOrder,
    ) -> Result<Vec<Track>, Error> {
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "tracks"])?;
        url.query_pairs_mut()
            .append_pair("offset", &offset.to_string())
            .append_pair("limit", &limit.to_string());
        append_music_filters(&mut url, genre, year, order, false)?;
        self.track_response(url, limit).await
    }

    pub async fn library_facets(&self) -> Result<LibraryFacets, Error> {
        let mut facets: LibraryFacets = get_json(
            &self.http,
            api_url(&self.endpoint, &["library", "facets"])?,
            Some(&self.token),
        )
        .await?;
        for entries in [&mut facets.genres, &mut facets.years] {
            entries.retain(|entry| {
                !entry.trim().is_empty()
                    && entry.len() <= 256
                    && !entry.chars().any(char::is_control)
            });
        }
        Ok(facets)
    }

    pub async fn album(&self, id: &str) -> Result<AlbumDetail, Error> {
        validate_id(id)?;
        let response: AlbumDetail = get_json(
            &self.http,
            api_url(&self.endpoint, &["library", "albums", id])?,
            Some(&self.token),
        )
        .await?;
        if response.album.id != id
            || response
                .tracks
                .iter()
                .any(|track| !valid_id(&track.id) || track.album_id != id)
        {
            return Err(Error::InvalidResponse);
        }
        Ok(response)
    }

    pub async fn artist_tracks(
        &self,
        id: &str,
        offset: u32,
        limit: u32,
    ) -> Result<Vec<Track>, Error> {
        validate_id(id)?;
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "tracks"])?;
        url.query_pairs_mut()
            .append_pair("offset", &offset.to_string())
            .append_pair("limit", &limit.to_string())
            .append_pair("artist_id", id);
        self.track_response(url, limit).await
    }

    pub async fn search_collections(&self, query: &str, limit: u32) -> Result<Collections, Error> {
        self.search_collection_page(query, None, limit).await
    }

    pub async fn search_collection_page(
        &self,
        query: &str,
        offset: Option<u32>,
        limit: u32,
    ) -> Result<Collections, Error> {
        let query = query.trim();
        if query.is_empty() {
            return Ok(Collections::default());
        }
        if query.len() > 1024 {
            return Err(Error::SearchTooLong);
        }
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "search"])?;
        url.query_pairs_mut()
            .append_pair("q", query)
            .append_pair("limit", &limit.to_string());
        if let Some(offset) = offset {
            url.query_pairs_mut()
                .append_pair("offset", &offset.to_string());
        }
        let response: SearchCollections = get_json(&self.http, url, Some(&self.token)).await?;
        if offset.unwrap_or_default() > 0 && !response.paginated {
            return Ok(Collections::default());
        }
        let artists = response.artists.unwrap_or_default();
        let albums = response.albums.unwrap_or_default();
        if artists.len() > limit as usize || albums.len() > limit as usize {
            return Err(Error::InvalidResponse);
        }
        checked_artists(&artists)?;
        checked_albums(&albums)?;
        Ok(Collections {
            artists,
            albums,
            paginated: response.paginated,
        })
    }

    /// The photo of an artist; the server answers 404 when it has none.
    pub fn artist_image(&self, id: &str) -> Result<MediaRequest, Error> {
        validate_id(id)?;
        Ok(MediaRequest {
            url: super::cover_size(api_url(
                &self.endpoint,
                &["library", "artists", id, "image"],
            )?),
            authorization: auth_header(&self.token)?,
        })
    }

    pub fn cover_album(&self, id: &str) -> Result<MediaRequest, Error> {
        validate_id(id)?;
        Ok(MediaRequest {
            url: super::cover_size(api_url(
                &self.endpoint,
                &["library", "albums", id, "cover"],
            )?),
            authorization: auth_header(&self.token)?,
        })
    }
}

#[cfg(test)]
mod filter_tests {
    use super::*;

    #[test]
    fn music_refinement_keeps_pagination_and_round_trips_filters() {
        let mut url =
            reqwest::Url::parse("https://music.example/api/v1/library/albums?offset=60&limit=60")
                .unwrap();
        append_music_filters(
            &mut url,
            Some(" R&B / Soul "),
            Some("2024"),
            MusicOrder::MostTracks,
            true,
        )
        .unwrap();
        let pairs = url
            .query_pairs()
            .collect::<std::collections::BTreeMap<_, _>>();
        assert_eq!(pairs["offset"], "60");
        assert_eq!(pairs["limit"], "60");
        assert_eq!(pairs["genre"], "R&B / Soul");
        assert_eq!(pairs["year"], "2024");
        assert_eq!(pairs["sort"], "tracks");
    }

    #[test]
    fn album_and_song_orders_are_not_interchangeable() {
        assert!(MusicOrder::RecentlyAdded.query(true).is_err());
        assert!(MusicOrder::MostTracks.query(false).is_err());
        assert_eq!(MusicOrder::RecentlyAdded.query(false).unwrap(), "recent");
        assert_eq!(MusicOrder::Library.query(true).unwrap(), "");
        let mut url = reqwest::Url::parse("https://music.example/api/v1/library/tracks").unwrap();
        assert!(
            append_music_filters(
                &mut url,
                Some("genre\nname"),
                None,
                MusicOrder::Library,
                false
            )
            .is_err()
        );
    }
}
