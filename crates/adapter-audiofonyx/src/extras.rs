use super::{
    AudioFonyxClient, Error, MAX_FULL_LIST_BYTES, Method, api_url, get_json, request_json_up_to,
    valid_id,
};
use serde::Deserialize;

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct Podcast {
    pub id: String,
    pub title: String,
    pub author: String,
    pub description: String,
    pub episode_count: u32,
    pub ready_count: u32,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct PodcastEpisode {
    pub id: String,
    pub title: String,
    pub description: String,
    pub duration_ms: u64,
    pub published_at: Option<String>,
    /// Imported AudioFonyx track; use the normal authenticated media route.
    pub track_id: String,
    pub podcast_id: String,
    pub podcast_title: Option<String>,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct Lyrics {
    pub plain_lyrics: String,
    pub synced_lyrics: String,
    pub source: String,
    #[serde(default)]
    pub custom: bool,
}

#[derive(Deserialize)]
struct PodcastList {
    podcasts: Option<Vec<Podcast>>,
}

#[derive(Deserialize)]
struct PodcastDetail {
    title: Option<String>,
    episodes: Option<Vec<Episode>>,
}

#[derive(Deserialize)]
struct Episode {
    id: String,
    title: String,
    description: String,
    duration_ms: u64,
    published_at: Option<String>,
    state: String,
    track_id: Option<String>,
}

impl AudioFonyxClient {
    pub async fn podcasts(&self) -> Result<Vec<Podcast>, Error> {
        let response: PodcastList = get_json(
            &self.http,
            api_url(&self.endpoint, &["podcasts"])?,
            Some(&self.token),
        )
        .await?;
        Ok(response.podcasts.unwrap_or_default())
    }

    pub async fn ready_podcast_episodes(
        &self,
        podcast_id: &str,
    ) -> Result<Vec<PodcastEpisode>, Error> {
        if !valid_id(podcast_id) {
            return Err(Error::InvalidInput);
        }
        let response: PodcastDetail = request_json_up_to(
            MAX_FULL_LIST_BYTES,
            &self.http,
            Method::GET,
            api_url(&self.endpoint, &["podcasts", podcast_id])?,
            Some(&self.token),
            None,
        )
        .await?;
        response
            .episodes
            .unwrap_or_default()
            .into_iter()
            .filter(|episode| episode.state == "ready")
            // The audio of a ready episode can be gone from the library.
            .filter_map(|episode| {
                let track_id = episode.track_id.filter(|id| valid_id(id))?;
                if !valid_id(&episode.id) {
                    return Some(Err(Error::InvalidResponse));
                }
                Some(Ok(PodcastEpisode {
                    id: episode.id,
                    title: episode.title,
                    description: episode.description,
                    duration_ms: episode.duration_ms,
                    published_at: episode.published_at,
                    track_id,
                    podcast_id: podcast_id.to_owned(),
                    podcast_title: response.title.clone(),
                }))
            })
            .collect()
    }

    pub async fn lyrics(&self, track_id: &str) -> Result<Lyrics, Error> {
        if !valid_id(track_id) {
            return Err(Error::InvalidTrackId);
        }
        get_json(
            &self.http,
            api_url(&self.endpoint, &["library", "tracks", track_id, "lyrics"])?,
            Some(&self.token),
        )
        .await
    }
}
