//! Native AudioFonyx Server v1 client. No third-party provider protocol is used.
mod browse;
pub use browse::{Album, AlbumDetail, Artist, Collections, LibraryFacets, MusicOrder};
mod collections;
pub use collections::{
    FavoriteKind, HistoryEntry, MAX_PLAYLIST_TRACKS, Playlist, PlaylistDetail, PlaylistEntry,
};

mod community;
pub use community::{
    CatalogAlbum, CatalogArtist, CatalogMembership, CatalogSearch, CatalogTrack, DeviceQueue,
    Discover, MusicRequest, Notification, Notifications, PlaybackDevice, PlaybackDevices,
    QueueCopyResult,
};

mod media_quality;
pub use media_quality::SeekableMp3Capabilities;

mod extras;
pub use extras::{Lyrics, Podcast, PodcastEpisode};

mod manage;
pub use manage::{AccountSession, Reply};
mod signin;
pub use signin::issue_token;

use audiofonyx_auth::SecretString;
use audiofonyx_models::ServerEndpoint;
use reqwest::{
    Client, Method, StatusCode,
    header::{AUTHORIZATION, HeaderValue},
    redirect::Policy,
};
use serde::{Deserialize, de::DeserializeOwned};
use std::time::Duration;
use thiserror::Error;
use url::{Host, Url};

const MAX_JSON_BYTES: usize = 4 * 1024 * 1024;
/// Podcast, playlist and favorites answers carry every row at once.
const MAX_FULL_LIST_BYTES: usize = 32 * 1024 * 1024;
/// The server reads at most this much of a request.
const MAX_REQUEST_BYTES: usize = 1024 * 1024;
const MAX_PAGE: u32 = 100;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum Error {
    #[error("HTTP connections require a private IP address; use HTTPS for public hosts")]
    InsecureEndpoint,
    #[error("the endpoint is not a supported AudioFonyx server")]
    UnsupportedServer,
    #[error("the server must be set up before connecting")]
    SetupRequired,
    #[error("the AudioFonyx API token was rejected")]
    Unauthorized,
    #[error("the server refused access")]
    Forbidden,
    #[error("the username, password or code was rejected")]
    SignInRejected,
    #[error("the account needs a two-step verification code")]
    TotpRequired,
    #[error("too many sign-in attempts")]
    TooManyAttempts,
    #[error("could not reach the AudioFonyx server")]
    Unreachable,
    #[error("AudioFonyx transport failed")]
    Network,
    #[error("the AudioFonyx server returned HTTP {0}")]
    Http(u16),
    #[error("invalid AudioFonyx response")]
    InvalidResponse,
    #[error("the AudioFonyx response exceeded its size limit")]
    ResponseTooLarge,
    #[error("search query exceeds its size limit")]
    SearchTooLong,
    #[error("invalid collection input")]
    InvalidInput,
    #[error("the AudioFonyx server does not advertise safe playlist editing")]
    PlaylistEditingUnsupported,
    #[error("invalid track identifier")]
    InvalidTrackId,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct ServerInfo {
    pub name: String,
    pub version: String,
    pub api_version: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct User {
    pub id: String,
    pub username: String,
    pub role: String,
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq)]
pub struct Track {
    pub id: String,
    pub title: String,
    pub artist_id: String,
    pub artist: String,
    pub album_id: String,
    pub album: String,
    pub track_number: u32,
    pub disc_number: u32,
    pub year: String,
    pub duration_ms: u64,
    pub codec: String,
    pub has_cover: bool,
    #[serde(default)]
    pub media_kind: Option<String>,
    #[serde(default)]
    pub podcast_id: Option<String>,
    #[serde(default)]
    pub episode_id: Option<String>,
    #[serde(default)]
    pub podcast_title: Option<String>,
}

#[derive(Deserialize)]
struct Identity {
    setup_required: bool,
    authenticated: bool,
    user: Option<User>,
    instance_id: Option<String>,
}

#[derive(Deserialize)]
struct Tracks {
    tracks: Option<Vec<Track>>,
    #[serde(default)]
    paginated: bool,
}

fn valid_instance_id(value: &str) -> bool {
    value.len() == 36
        && value.bytes().enumerate().all(|(index, byte)| {
            if matches!(index, 8 | 13 | 18 | 23) {
                byte == b'-'
            } else {
                byte.is_ascii_hexdigit()
            }
        })
}

/// Plain HTTP is a supported private-network mode, not a certificate exception.
/// Numeric addresses prevent a DNS change from redirecting credentials outside
/// the chosen private origin. Carrier-grade NAT includes Tailscale's IPv4 range.
fn is_private_http_host(url: &Url) -> bool {
    fn private_v4(addr: std::net::Ipv4Addr) -> bool {
        let [first, second, _, _] = addr.octets();
        addr.is_loopback() || addr.is_private() || (first == 100 && (64..=127).contains(&second))
    }
    match url.host() {
        Some(Host::Ipv4(addr)) => private_v4(addr),
        Some(Host::Ipv6(addr)) => match addr.to_ipv4_mapped() {
            Some(mapped) => private_v4(mapped),
            None => addr.is_loopback() || (addr.octets()[0] & 0xfe) == 0xfc,
        },
        _ => false,
    }
}

fn transport(endpoint: &ServerEndpoint) -> Result<Client, Error> {
    let url = endpoint.as_url();
    // A deserialized endpoint must satisfy the same invariants as a parsed one.
    ServerEndpoint::parse(url.as_str()).map_err(|_| Error::UnsupportedServer)?;
    if url.scheme() != "https" && !is_private_http_host(url) {
        return Err(Error::InsecureEndpoint);
    }
    Client::builder()
        .no_proxy()
        .redirect(Policy::none())
        .connect_timeout(Duration::from_secs(8))
        .timeout(Duration::from_secs(15))
        .build()
        .map_err(|_| Error::Network)
}

fn api_url(endpoint: &ServerEndpoint, segments: &[&str]) -> Result<Url, Error> {
    let mut url = endpoint.as_url().clone();
    url.path_segments_mut()
        .map_err(|_| Error::UnsupportedServer)?
        .pop_if_empty()
        .extend(["api", "v1"])
        .extend(segments.iter().copied());
    Ok(url)
}

/// Ask for a cover no larger than the player shows. Servers that do not know the
/// parameter ignore it and answer with the original.
fn cover_size(mut url: Url) -> Url {
    url.query_pairs_mut().append_pair("size", "800");
    url
}

fn auth_header(secret: &SecretString) -> Result<HeaderValue, Error> {
    let value = secret.expose_secret();
    if value.is_empty() || !value.bytes().all(|byte| byte.is_ascii_graphic()) {
        return Err(Error::Unauthorized);
    }
    let bearer = SecretString::new(format!("Bearer {value}"));
    let mut header = HeaderValue::from_bytes(bearer.expose_secret().as_bytes())
        .map_err(|_| Error::Unauthorized)?;
    header.set_sensitive(true);
    Ok(header)
}

async fn get_json<T: DeserializeOwned>(
    http: &Client,
    url: Url,
    token: Option<&SecretString>,
) -> Result<T, Error> {
    request_json(http, Method::GET, url, token, None).await
}

// Only errors with unequivocal connectivity semantics may unlock a cached
// offline account. TLS/certificate, protocol and malformed body errors may not.
fn request_error(error: reqwest::Error) -> Error {
    use std::{error::Error as _, io::ErrorKind};
    if error.is_timeout() {
        return Error::Unreachable;
    }
    if error.is_connect() {
        let mut source = error.source();
        while let Some(cause) = source {
            if let Some(io_error) = cause.downcast_ref::<std::io::Error>() {
                if matches!(
                    io_error.kind(),
                    ErrorKind::ConnectionRefused
                        | ErrorKind::NetworkUnreachable
                        | ErrorKind::HostUnreachable
                        | ErrorKind::AddrNotAvailable
                        | ErrorKind::TimedOut
                ) {
                    return Error::Unreachable;
                }
            }
            // The lookup error has no public type; hyper-util names it like this.
            if cause.to_string() == "dns error" {
                return Error::Unreachable;
            }
            source = cause.source();
        }
    }
    Error::Network
}

async fn request_json<T: DeserializeOwned>(
    http: &Client,
    method: Method,
    url: Url,
    token: Option<&SecretString>,
    body: Option<String>,
) -> Result<T, Error> {
    request_json_up_to(MAX_JSON_BYTES, http, method, url, token, body).await
}

async fn request_json_up_to<T: DeserializeOwned>(
    max_bytes: usize,
    http: &Client,
    method: Method,
    url: Url,
    token: Option<&SecretString>,
    body: Option<String>,
) -> Result<T, Error> {
    let mut request = http.request(method, url);
    // A list of thousands of rows takes longer than any other answer.
    if max_bytes >= MAX_FULL_LIST_BYTES {
        request = request.timeout(Duration::from_secs(60));
    }
    if let Some(body) = body {
        if body.len() > MAX_REQUEST_BYTES {
            return Err(Error::InvalidInput);
        }
        request = request
            .header(reqwest::header::CONTENT_TYPE, "application/json")
            .body(body);
    }
    if let Some(token) = token {
        request = request.header(AUTHORIZATION, auth_header(token)?);
    }
    let mut response = request.send().await.map_err(request_error)?;
    let status = response.status();
    match status {
        StatusCode::UNAUTHORIZED => return Err(Error::Unauthorized),
        StatusCode::FORBIDDEN => return Err(Error::Forbidden),
        _ if !status.is_success() => return Err(Error::Http(status.as_u16())),
        _ => {}
    }
    if response
        .content_length()
        .is_some_and(|len| len > max_bytes as u64)
    {
        return Err(Error::ResponseTooLarge);
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| Error::Network)? {
        if chunk.len() > max_bytes - body.len() {
            return Err(Error::ResponseTooLarge);
        }
        body.extend_from_slice(&chunk);
    }
    serde_json::from_slice(&body).map_err(|_| Error::InvalidResponse)
}

async fn discover_on(http: &Client, endpoint: &ServerEndpoint) -> Result<ServerInfo, Error> {
    let info: ServerInfo = get_json(http, api_url(endpoint, &["system", "info"])?, None)
        .await
        .map_err(|error| match error {
            Error::Http(404) | Error::InvalidResponse => Error::UnsupportedServer,
            other => other,
        })?;
    if !info.name.eq_ignore_ascii_case("AudioFonyx")
        || info.api_version != "v1"
        || info.version.trim().is_empty()
    {
        return Err(Error::UnsupportedServer);
    }
    Ok(info)
}

/// Identify the server without using a credential.
pub async fn discover(endpoint: &ServerEndpoint) -> Result<ServerInfo, Error> {
    discover_on(&transport(endpoint)?, endpoint).await
}

pub struct AudioFonyxClient {
    http: Client,
    endpoint: ServerEndpoint,
    token: SecretString,
    pub server: ServerInfo,
    pub user: User,
    pub instance_id: Option<String>,
}

impl AudioFonyxClient {
    /// Check the product before presenting the token, then require server-confirmed identity.
    pub async fn connect(endpoint: ServerEndpoint, token: SecretString) -> Result<Self, Error> {
        let http = transport(&endpoint)?;
        let server = discover_on(&http, &endpoint).await?;
        let identity: Identity = get_json(
            &http,
            api_url(&endpoint, &["auth", "status"])?,
            Some(&token),
        )
        .await?;
        if identity.setup_required {
            return Err(Error::SetupRequired);
        }
        let user = identity
            .user
            .filter(|user| {
                identity.authenticated && !user.id.is_empty() && !user.username.is_empty()
            })
            .ok_or(Error::Unauthorized)?;
        Ok(Self {
            http,
            endpoint,
            token,
            server,
            user,
            instance_id: identity
                .instance_id
                .filter(|value| valid_instance_id(value)),
        })
    }

    /// Fetch one bounded library page. Use the returned row count to advance the offset.
    pub async fn tracks(&self, offset: u32, limit: u32) -> Result<Vec<Track>, Error> {
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "tracks"])?;
        url.query_pairs_mut()
            .append_pair("offset", &offset.to_string())
            .append_pair("limit", &limit.to_string());
        self.track_response(url, limit).await
    }

    pub async fn search(&self, query: &str, limit: u32) -> Result<Vec<Track>, Error> {
        let query = query.trim();
        if query.is_empty() {
            return Ok(Vec::new());
        }
        if query.len() > 1024 {
            return Err(Error::SearchTooLong);
        }
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "search"])?;
        url.query_pairs_mut()
            .append_pair("q", query)
            .append_pair("limit", &limit.to_string());
        self.track_response(url, limit).await
    }

    pub async fn search_page(
        &self,
        query: &str,
        offset: u32,
        limit: u32,
    ) -> Result<(Vec<Track>, Option<u32>), Error> {
        let query = query.trim();
        if query.is_empty() {
            return Ok((Vec::new(), None));
        }
        if query.len() > 1024 {
            return Err(Error::SearchTooLong);
        }
        let limit = limit.clamp(1, MAX_PAGE);
        let mut url = api_url(&self.endpoint, &["library", "search"])?;
        url.query_pairs_mut()
            .append_pair("q", query)
            .append_pair("offset", &offset.to_string())
            .append_pair("limit", &limit.to_string());
        let payload: Tracks = get_json(&self.http, url, Some(&self.token)).await?;
        if offset > 0 && !payload.paginated {
            return Ok((Vec::new(), None));
        }
        let rows = payload.tracks.unwrap_or_default();
        if rows.len() > limit as usize || rows.iter().any(|track| !valid_id(&track.id)) {
            return Err(Error::InvalidResponse);
        }
        let next = if payload.paginated && rows.len() == limit as usize {
            offset.checked_add(limit)
        } else {
            None
        };
        Ok((rows, next))
    }

    async fn track_response(&self, url: Url, limit: u32) -> Result<Vec<Track>, Error> {
        let payload: Tracks = get_json(&self.http, url, Some(&self.token)).await?;
        let tracks = payload.tracks.unwrap_or_default();
        if tracks.len() > limit as usize || tracks.iter().any(|track| !valid_id(&track.id)) {
            return Err(Error::InvalidResponse);
        }
        Ok(tracks)
    }

    pub fn stream(&self, track_id: &str) -> Result<MediaRequest, Error> {
        self.media(track_id, "stream")
    }

    pub fn cover(&self, track_id: &str) -> Result<MediaRequest, Error> {
        let mut request = self.media(track_id, "cover")?;
        request.url = cover_size(request.url);
        Ok(request)
    }

    fn media(&self, track_id: &str, action: &str) -> Result<MediaRequest, Error> {
        if !valid_id(track_id) {
            return Err(Error::InvalidTrackId);
        }
        Ok(MediaRequest {
            url: api_url(&self.endpoint, &["library", "tracks", track_id, action])?,
            authorization: auth_header(&self.token)?,
        })
    }
}

fn valid_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 256
        && id
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_'))
}

/// Send Authorization only to this URL. A consuming player must disable redirects
/// or separately enforce that redirected requests retain the exact same origin.
pub struct MediaRequest {
    url: Url,
    authorization: HeaderValue,
}

impl MediaRequest {
    pub fn url(&self) -> &Url {
        &self.url
    }

    pub fn authorization(&self) -> &HeaderValue {
        &self.authorization
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        io::{BufRead, BufReader, Read, Write},
        net::TcpListener,
        thread::{self, JoinHandle},
    };

    type Reply = (&'static str, u16, &'static str, bool);
    const INFO: &str = r#"{"name":"Audiofonyx","version":"0.1.0-beta.2","api_version":"v1"}"#;
    const AUTHENTICATED: &str = r#"{"authenticated":true,"setup_required":false,"user":{"id":"a","username":"pilot","role":"user"}}"#;
    const TRACKS: &str = r#"{"tracks":[{"id":"my-track","title":"Test song","artist_id":"a","artist":"Test artist","album_id":"alb","album":"Test album","track_number":2,"disc_number":1,"year":"2026","duration_ms":9000,"codec":"mp3","has_cover":true}]}"#;

    fn fixture(replies: Vec<Reply>) -> (ServerEndpoint, JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}/music/", listener.local_addr().unwrap());
        let worker = thread::spawn(move || {
            for (target, status, body, authenticated) in replies {
                let (mut socket, _) = listener.accept().unwrap();
                socket
                    .set_read_timeout(Some(Duration::from_secs(3)))
                    .unwrap();
                let mut reader = BufReader::new(&mut socket);
                let mut lines = reader.by_ref().lines();
                let first = lines.next().unwrap().unwrap();
                let request = if target.starts_with('/') {
                    format!("GET {target} HTTP/1.1")
                } else {
                    format!("{target} HTTP/1.1")
                };
                assert_eq!(first, request);
                let headers: Vec<String> = lines
                    .map(Result::unwrap)
                    .take_while(|line| !line.is_empty())
                    .collect();
                assert_eq!(
                    headers.iter().any(
                        |line| line.eq_ignore_ascii_case("authorization: Bearer fixture-token")
                    ),
                    authenticated
                );
                let content_len: usize = headers
                    .iter()
                    .find_map(|line| {
                        let (key, value) = line.split_once(':')?;
                        key.eq_ignore_ascii_case("content-length")
                            .then(|| value.trim().parse().unwrap())
                    })
                    .unwrap_or(0);
                let mut request_body = vec![0; content_len];
                reader.read_exact(&mut request_body).unwrap();
                if target == "POST /music/api/v1/playback/devices/copy" {
                    let request: serde_json::Value = serde_json::from_slice(&request_body).unwrap();
                    assert_eq!(request["account_id"], "a");
                    assert_eq!(request["source_device_id"], "car");
                    assert_eq!(
                        request["instance_id"],
                        "13418986-a499-4f82-b559-fe6bbf11c95b"
                    );
                    assert_eq!(request["source_revision"], 3);
                    assert_eq!(request["destination_device_id"], "phone");
                    assert_eq!(
                        request["destination_revision"],
                        if body.contains(r#""revision":1"#) || status == 409 {
                            0
                        } else {
                            1
                        }
                    );
                }
                if target == "POST /music/api/v1/auth/notifications/read" {
                    assert_eq!(
                        serde_json::from_slice::<serde_json::Value>(&request_body).unwrap(),
                        serde_json::json!({"id": 10})
                    );
                }
                write!(
                    socket,
                    "HTTP/1.1 {status} Fixture\r\nContent-Type: application/json\r\nContent-Length: {}\r\n{}Connection: close\r\n\r\n{body}",
                    body.len(),
                    if target == "POST /music/api/v1/auth/login" && status == 200 {
                        "Set-Cookie: audiofonyx_session=fixture; Path=/; HttpOnly\r\n"
                    } else {
                        ""
                    }
                )
                .unwrap();
            }
        });
        (ServerEndpoint::parse(&base).unwrap(), worker)
    }

    #[tokio::test]
    async fn seekable_mp3_requires_explicit_capability_and_current_instance() {
        const INSTANCE: &str = r#"{"authenticated":true,"setup_required":false,"instance_id":"c514f275-7287-4897-87bf-525b5b5063fe","user":{"id":"a","username":"pilot","role":"listener"}}"#;
        const CAP: &str = r#"{"original_byte_ranges":true,"mp3":{"bitrates_kbps":[64,96,128],"default_bitrate_kbps":128,"seekable":{"max_duration_ms":480000,"max_input_bytes":67108864,"max_output_bytes":20971520}}}"#;
        const TRACK: &str = r#"{"id":"my-track","title":"Test song","artist_id":"a","artist":"Test artist","album_id":"alb","album":"Test album","track_number":2,"disc_number":1,"year":"2026","duration_ms":9000,"codec":"flac","has_cover":true,"media_kind":"music"}"#;
        const PODCAST: &str = r#"{"id":"my-track","title":"Test episode","artist_id":"a","artist":"Test artist","album_id":"alb","album":"Test show","track_number":2,"disc_number":1,"year":"2026","duration_ms":9000,"codec":"mp3","has_cover":true,"media_kind":"podcast"}"#;
        let info = ("/music/api/v1/system/info", 200, INFO, false);
        let auth = ("/music/api/v1/auth/status", 200, INSTANCE, true);
        let cap = ("/music/api/v1/library/stream-capabilities", 200, CAP, true);
        let (endpoint, worker) = fixture(vec![
            info,
            auth,
            cap,
            auth,
            cap,
            ("/music/api/v1/library/tracks/my-track", 200, TRACK, true),
            auth,
            cap,
            ("/music/api/v1/library/tracks/my-track", 200, PODCAST, true),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        assert_eq!(
            client
                .seekable_mp3_capabilities()
                .await
                .unwrap()
                .unwrap()
                .bitrates_kbps,
            [64, 96, 128]
        );
        let request = client
            .prepare_seekable_mp3("my-track", 96)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(
            request.url().query(),
            Some("format=mp3&max_bitrate=96&seekable=1")
        );
        assert!(!request.url().as_str().contains("fixture-token"));
        assert!(request.authorization().is_sensitive());
        assert_eq!(client.stream("my-track").unwrap().url().query(), None);
        assert!(
            client
                .prepare_seekable_mp3("my-track", 96)
                .await
                .unwrap()
                .is_none()
        );
        assert!(matches!(
            client.prepare_seekable_mp3("my-track", 96).await,
            Err(Error::Unauthorized)
        ));
        worker.join().unwrap();

        let (endpoint, worker) = fixture(vec![
            info,
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        assert!(client.seekable_mp3_capabilities().await.unwrap().is_none());
        assert!(
            client
                .prepare_seekable_mp3("my-track", 96)
                .await
                .unwrap()
                .is_none()
        );
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn discovery_requests_and_notifications_are_bounded_and_authenticated() {
        const DISCOVER: &str = r#"{"top_tracks":[{"id":91,"title":"Track","artist_id":3,"artist":"Act","album_id":8,"album":"Release","duration_ms":9000,"explicit":false,"cover_medium":"https://cdn-images.dzcdn.net/example.jpg"}],"top_albums":[],"top_artists":null,"partial":["artists"],"stale":["tracks"],"library_membership":{"tracks":[91,999],"albums":[],"artists":[]}}"#;
        const SEARCH: &str = r#"{"query":"a & b","tracks":null,"artists":[],"albums":[],"partial":["tracks"],"stale":["albums"]}"#;
        const REQUEST: &str = r#"{"id":"req-a","requester_id":"a","requester_username":"pilot","title":"Fixture","artist":"Artist","album":"","status":"pending","created_at":"2026-01-01","source_url":"https://example.test/hidden"}"#;
        const NOTICES: &str = r#"{"notifications":[{"id":10,"kind":"request_available","title":"Ready","reference_id":"req-a","href":"/library/albums/al_42","created_at":"2026-01-01","read":false}],"unread":2,"next_cursor":10}"#;
        const FOREIGN: &str = r#"{"requests":[{"id":"req-b","requester_id":"b","requester_username":"other","title":"Other","artist":"","album":"","status":"pending","created_at":"2026-01-01"}]}"#;
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/catalog/discovery?limit=50",
                200,
                DISCOVER,
                true,
            ),
            (
                "/music/api/v1/catalog/search?q=a+%26+b&limit=5",
                200,
                SEARCH,
                true,
            ),
            (
                "/music/api/v1/acquisition/requests?limit=500",
                200,
                FOREIGN,
                true,
            ),
            (
                "POST /music/api/v1/acquisition/requests",
                201,
                REQUEST,
                true,
            ),
            (
                "/music/api/v1/auth/notifications?limit=5&before=11",
                200,
                NOTICES,
                true,
            ),
            (
                "POST /music/api/v1/auth/notifications/read",
                200,
                r#"{"ok":true}"#,
                true,
            ),
            ("/music/api/v1/auth/notifications?limit=5", 403, "{}", true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        let data = client.discover_catalog(1000).await.unwrap();
        assert_eq!(
            data.top_tracks[0].artwork_url().unwrap(),
            "https://cdn-images.dzcdn.net/example.jpg"
        );
        assert_eq!(data.library_membership.unwrap().tracks, [91]);
        assert_eq!(data.partial, ["artists"]);
        assert_eq!(data.stale, ["tracks"]);
        let search = client.search_catalog(" a & b ", 5).await.unwrap();
        assert!(search.tracks.is_empty());
        assert_eq!(search.partial, ["tracks"]);
        assert_eq!(search.stale, ["albums"]);
        assert!(client.music_requests(500).await.unwrap().is_empty());
        let request = client
            .create_music_request("Fixture", "Artist", "", 0)
            .await
            .unwrap();
        assert_eq!(request.status, "pending");
        let page = client.notifications(Some(11), 5).await.unwrap();
        assert_eq!(page.next_cursor, Some(10));
        assert_eq!(page.notifications[0].album_id().as_deref(), Some("al_42"));
        client.mark_notification_read(10).await.unwrap();
        assert!(matches!(
            client.notifications(None, 5).await,
            Err(Error::Forbidden)
        ));
        assert!(matches!(
            client.create_music_request(" ", "", "", 0).await,
            Err(Error::InvalidInput)
        ));
        assert!(matches!(
            client.mark_notification_read(0).await,
            Err(Error::InvalidInput)
        ));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn playback_resume_requires_current_revisions_and_rejects_nonpaused_results() {
        const DEVICES: &str = r#"{"devices":[{"device_id":"car","current_id":"tr_a","current_title":"Track","current_artist":"Artist","now_playing_id":"tr_a","position_ms":1200,"revision":3,"updated_at":"2026-01-01","track_count":1}],"copy_supported":true,"instance_guarded":true}"#;
        const EMPTY: &str = r#"{"device_id":"phone","track_ids":[],"current_id":"","now_playing_id":"","position_ms":0,"revision":0,"updated_at":""}"#;
        const COPIED: &str = r#"{"device_id":"phone","track_ids":["tr_a","tr_a"],"current_id":"tr_a","current_index":1,"now_playing_id":"","position_ms":1200,"revision":1,"updated_at":"2026-01-01"}"#;
        const PLAYING: &str = r#"{"device_id":"phone","track_ids":["tr_a"],"current_id":"tr_a","now_playing_id":"tr_a","position_ms":1200,"revision":2,"updated_at":"2026-01-01"}"#;
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            ("/music/api/v1/playback/devices", 200, DEVICES, true),
            (
                "/music/api/v1/library/tracks/my-track",
                200,
                r#"{"id":"my-track","title":"Test song","artist_id":"a","artist":"Test artist","album_id":"alb","album":"Test album","track_number":2,"disc_number":1,"year":"2026","duration_ms":9000,"codec":"mp3","has_cover":true}"#,
                true,
            ),
            (
                "/music/api/v1/playback/queue?device_id=phone",
                200,
                EMPTY,
                true,
            ),
            (
                "POST /music/api/v1/playback/devices/copy",
                200,
                COPIED,
                true,
            ),
            ("POST /music/api/v1/playback/devices/copy", 409, "{}", true),
            (
                "POST /music/api/v1/playback/devices/copy",
                200,
                PLAYING,
                true,
            ),
            ("POST /music/api/v1/playback/devices/copy", 404, "{}", true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        let capability = client.playback_devices().await.unwrap();
        assert!(capability.copy_supported && capability.instance_guarded);
        assert_eq!(client.track_by_id("my-track").await.unwrap().id, "my-track");
        assert_eq!(client.device_queue("phone").await.unwrap().revision, 0);
        let QueueCopyResult::Copied(data) = client
            .copy_device_queue(
                "car",
                3,
                "phone",
                0,
                Some("13418986-a499-4f82-b559-fe6bbf11c95b"),
            )
            .await
            .unwrap()
        else {
            panic!("did not copy")
        };
        assert_eq!(data.track_ids, ["tr_a", "tr_a"]);
        assert_eq!(data.current_index, Some(1));
        assert_eq!(data.position_ms, 1200);
        assert!(matches!(
            client
                .copy_device_queue(
                    "car",
                    3,
                    "phone",
                    0,
                    Some("13418986-a499-4f82-b559-fe6bbf11c95b")
                )
                .await,
            Ok(QueueCopyResult::Conflict)
        ));
        assert!(matches!(
            client
                .copy_device_queue(
                    "car",
                    3,
                    "phone",
                    1,
                    Some("13418986-a499-4f82-b559-fe6bbf11c95b")
                )
                .await,
            Err(Error::InvalidResponse)
        ));
        assert!(matches!(
            client
                .copy_device_queue(
                    "car",
                    3,
                    "phone",
                    1,
                    Some("13418986-a499-4f82-b559-fe6bbf11c95b")
                )
                .await,
            Ok(QueueCopyResult::Unsupported)
        ));
        assert!(matches!(
            client
                .copy_device_queue(
                    "car",
                    0,
                    "phone",
                    0,
                    Some("13418986-a499-4f82-b559-fe6bbf11c95b")
                )
                .await,
            Err(Error::InvalidInput)
        ));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn distinguishes_unreachable_origin_from_http_error() {
        let unused = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = unused.local_addr().unwrap();
        drop(unused);
        assert!(matches!(
            discover(&ServerEndpoint::parse(&format!("http://{address}")).unwrap()).await,
            Err(Error::Unreachable)
        ));
        let (endpoint, worker) = fixture(vec![("/music/api/v1/system/info", 503, "{}", false)]);
        assert!(matches!(discover(&endpoint).await, Err(Error::Http(503))));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn an_unknown_host_is_unreachable_but_a_tls_failure_is_not() {
        // Reserved by RFC 6761: the lookup fails with or without a network.
        let unknown = ServerEndpoint::parse("https://audiofonyx.invalid").unwrap();
        assert_eq!(discover(&unknown).await, Err(Error::Unreachable));

        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let worker = thread::spawn(move || {
            let (mut socket, _) = listener.accept().unwrap();
            socket.write_all(b"HTTP/1.1 400 Not TLS\r\n\r\n").unwrap();
            // Keep the socket open until the client gives up on the handshake.
            let _ = socket.read_to_end(&mut Vec::new());
        });
        let plain = ServerEndpoint::parse(&format!("https://{address}")).unwrap();
        assert_eq!(discover(&plain).await, Err(Error::Network));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn long_playlists_and_full_lists_fit_their_limits() {
        const ROWS: usize = 25_000;
        let track = r#"{"id":"tr_a","title":"A title long enough to look like a real one","artist_id":"a","artist":"Artist","album_id":"x","album":"Album","track_number":1,"disc_number":1,"year":"2026","duration_ms":1000,"codec":"mp3","has_cover":false}"#;
        let playlist = r#"{"id":"p1","name":"Long","description":"","track_count":10000,"duration_ms":0,"entries":[]}"#;
        let starred: &'static str =
            Box::leak(format!(r#"{{"tracks":[{}]}}"#, vec![track; ROWS].join(",")).into());
        let entries: &'static str = Box::leak(
            playlist
                .replace(
                    "[]",
                    &format!(
                        "[{}]",
                        vec![format!(r#"{{"entry_id":1,"track":{track}}}"#); ROWS].join(",")
                    ),
                )
                .into(),
        );
        let podcast: &'static str = Box::leak(
            format!(
                r#"{{"episodes":[{}]}}"#,
                vec![
                    format!(
                        r#"{{"id":"e","title":"T","description":"{}","duration_ms":1,"state":"ready","track_id":"tr_a"}}"#,
                        "d".repeat(4000)
                    );
                    1500
                ]
                .join(",")
            )
            .into(),
        );
        assert!(
            [starred, entries, podcast]
                .iter()
                .all(|body| body.len() > MAX_JSON_BYTES)
        );
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            ("POST /music/api/v1/playlists", 201, playlist, true),
            ("PUT /music/api/v1/playlists/p1/tracks", 200, playlist, true),
            ("/music/api/v1/library/starred", 200, starred, true),
            ("/music/api/v1/playlists/p1", 200, entries, true),
            ("/music/api/v1/podcasts/pd_a", 200, podcast, true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        // As long as the identifiers the server creates.
        let ids = vec!["tr_0123456789abcdef0123456789abcdef"; 10_001];
        let full = &ids[..10_000];
        let expected: Vec<i64> = (1_000_000..).take(full.len()).collect();
        client.create_playlist("Long", "", full).await.unwrap();
        client
            .reorder_playlist("p1", full, &expected)
            .await
            .unwrap();
        assert_eq!(
            client.create_playlist("Long", "", &ids).await,
            Err(Error::InvalidInput)
        );
        assert_eq!(client.favorite_tracks().await.unwrap().len(), ROWS);
        assert_eq!(client.playlist("p1").await.unwrap().entries.len(), ROWS);
        assert_eq!(
            client.ready_podcast_episodes("pd_a").await.unwrap().len(),
            1500
        );
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn own_requests_are_found_behind_those_of_others() {
        const INBOX: &str = r#"{"requests":[{"id":"req-b","requester_id":"b","requester_username":"other","title":"Other","artist":"","album":"","status":"pending","created_at":"2026-01-02"},{"id":"req-a","requester_id":"a","requester_username":"pilot","title":"Own","artist":"","album":"","status":"pending","created_at":"2026-01-01"},{"id":"req-c","requester_id":"a","requester_username":"pilot","title":"Older","artist":"","album":"","status":"pending","created_at":"2026-01-01"}]}"#;
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/acquisition/requests?limit=500",
                200,
                INBOX,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        let rows = client.music_requests(1).await.unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].id, "req-a");
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn real_pagination_does_not_double_skip_and_legacy_does_not_repeat_results() {
        const DIRECTORY: &str = r#"{"paginated":true,"artists":[{"id":"art2","name":"Second","album_count":1,"track_count":1}]}"#;
        const LEGACY: &str = r#"{"artists":[{"id":"art1","name":"First","album_count":1,"track_count":1},{"id":"art2","name":"Second","album_count":1,"track_count":1}]}"#;
        const PAGE: &str = r#"{"paginated":true,"tracks":[{"id":"my-track","title":"Test song","artist_id":"a","artist":"Test artist","album_id":"alb","album":"Test album","track_number":2,"disc_number":1,"year":"2026","duration_ms":9000,"codec":"mp3","has_cover":true,"media_kind":"music"}]}"#;
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/library/artists?offset=1&limit=1",
                200,
                DIRECTORY,
                true,
            ),
            (
                "/music/api/v1/library/artists?offset=1&limit=1",
                200,
                LEGACY,
                true,
            ),
            (
                "/music/api/v1/library/search?q=Test&offset=0&limit=1",
                200,
                PAGE,
                true,
            ),
            (
                "/music/api/v1/library/search?q=Test&offset=1&limit=1",
                200,
                TRACKS,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        for _ in 0..2 {
            assert_eq!(client.artists(1, 1).await.unwrap()[0].id, "art2");
        }
        let (tracks, next) = client.search_page("Test", 0, 1).await.unwrap();
        assert_eq!(tracks[0].media_kind.as_deref(), Some("music"));
        assert_eq!(next, Some(1));
        assert_eq!(
            client.search_page("Test", 1, 1).await.unwrap(),
            (Vec::new(), None)
        );
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn retains_legacy_history_cap_and_paginates_new_history() {
        let first = r#"{"history":[{"id":10,"track":{"id":"m1","title":"First","artist_id":"a","artist":"Artist","album_id":"x","album":"X","track_number":1,"disc_number":1,"year":"2026","duration_ms":1000,"codec":"mp3","has_cover":false},"played_at":"2026-01-01T00:00:00Z"}]}"#;
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/library/history?offset=0&limit=1",
                200,
                first,
                true,
            ),
            (
                "/music/api/v1/library/history?offset=1&limit=1",
                200,
                first,
                true,
            ),
            (
                "/music/api/v1/library/history?offset=0&limit=1",
                200,
                r#"{"paginated":true,"history":[{"id":9,"track":{"id":"m2","title":"Second","artist_id":"a","artist":"Artist","album_id":"x","album":"X","track_number":2,"disc_number":1,"year":"2026","duration_ms":1000,"codec":"mp3","has_cover":false},"played_at":"2026-01-01T00:00:00Z"}]}"#,
                true,
            ),
            (
                "/music/api/v1/library/history?offset=1&limit=1",
                200,
                r#"{"paginated":true,"history":[]}"#,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        let (legacy, next, capped) = client.history_page(0, 1).await.unwrap();
        assert_eq!(legacy[0].id, 10);
        assert!(next.is_none() && capped);
        assert!(client.history_page(1, 1).await.unwrap().0.is_empty());
        let (new, next, capped) = client.history_page(0, 1).await.unwrap();
        assert_eq!(new[0].id, 9);
        assert_eq!(next, Some(1));
        assert!(!capped);
        assert_eq!(
            client.history_page(1, 1).await.unwrap(),
            (Vec::new(), None, false)
        );
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn old_playlist_capability_prevents_destructive_requests() {
        let old = r#"{"id":"p1","name":"Legacy list","description":"","track_count":1,"duration_ms":1000,"entries":[]}"#;
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            ("/music/api/v1/playlists/p1", 200, old, true),
            ("/music/api/v1/playlists/p1", 200, old, true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        assert_eq!(
            client.delete_playlist("p1").await,
            Err(Error::PlaylistEditingUnsupported)
        );
        assert_eq!(
            client.remove_playlist_entry("p1", 7).await,
            Err(Error::PlaylistEditingUnsupported)
        );
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn checks_playlist_conflicts_and_collection_favorite_types() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "PUT /music/api/v1/playlists/p1/tracks",
                409,
                r#"{"error":{"code":"playlist_changed"}}"#,
                true,
            ),
            (
                "/music/api/v1/playlists/p1",
                200,
                r#"{"id":"p1","name":"Owned","description":"","track_count":1,"duration_ms":1000,"entries":[],"guarded_reorder":true}"#,
                true,
            ),
            (
                "DELETE /music/api/v1/playlists/p1",
                200,
                r#"{"deleted":true}"#,
                true,
            ),
            (
                "PUT /music/api/v1/library/starred/artist/a1",
                200,
                r#"{"starred":true}"#,
                true,
            ),
            (
                "PUT /music/api/v1/library/starred/album/al1",
                200,
                r#"{"starred":true}"#,
                true,
            ),
            (
                "/music/api/v1/library/starred",
                200,
                r#"{"artists":[{"id":"a1","name":"First","album_count":1,"track_count":1}],"albums":[{"id":"al1","title":"Release","artist_id":"a1","artist":"First","year":"2026","track_count":1,"has_cover":false,"is_compilation":false}]}"#,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        assert_eq!(
            client.reorder_playlist("p1", &["a", "b"], &[7, 8]).await,
            Err(Error::Http(409))
        );
        assert_eq!(client.delete_playlist("p1").await, Ok(()));
        client
            .set_favorite(FavoriteKind::Artist, "a1", true)
            .await
            .unwrap();
        client
            .set_favorite(FavoriteKind::Album, "al1", true)
            .await
            .unwrap();
        let favorites = client.favorite_collections().await.unwrap();
        assert_eq!(favorites.artists[0].id, "a1");
        assert_eq!(favorites.albums[0].id, "al1");
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn rejects_other_products_before_authentication() {
        let (endpoint, worker) = fixture(vec![(
            "/music/api/v1/system/info",
            200,
            r#"{"name":"Other","version":"1","api_version":"v1"}"#,
            false,
        )]);
        let result =
            AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into())).await;
        assert!(matches!(result, Err(Error::UnsupportedServer)));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn signs_in_with_a_password_and_ends_the_session() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("POST /music/api/v1/auth/login", 200, "{}", false),
            (
                "POST /music/api/v1/auth/tokens",
                201,
                r#"{"token":"afx_fixture"}"#,
                false,
            ),
            ("POST /music/api/v1/auth/logout", 200, "{}", false),
        ]);
        let password = SecretString::new("fixture-password".into());
        let token = issue_token(&endpoint, "pilot", &password, "", "Phone")
            .await
            .unwrap();
        assert_eq!(token.expose_secret(), "afx_fixture");
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn an_account_session_reports_why_the_server_refused() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            (
                "/music/api/v1/auth/status",
                200,
                r#"{"authenticated":true,"setup_required":false,"user":{"id":"u1","username":"pilot","role":"admin"}}"#,
                false,
            ),
            ("/music/api/v1/auth/avatar", 200, r#"{}"#, false),
            (
                "DELETE /music/api/v1/auth/avatar",
                404,
                r#"{"error":{"code":"not_found"}}"#,
                false,
            ),
            ("POST /music/api/v1/auth/logout", 200, "{}", false),
        ]);
        let token = SecretString::new("afx_fixture".into());
        let client = AudioFonyxClient::connect(endpoint, token).await.unwrap();
        let session = client.device_session().unwrap();
        assert_eq!(session.user.role, "admin");
        let rows = session
            .call("GET", "auth/avatar", "", Vec::new())
            .await
            .unwrap();
        assert_eq!((rows.status, rows.code.as_str()), (200, ""));
        assert_eq!(rows.body, br#"{}"#);
        let refused = session
            .call("DELETE", "auth/avatar", "", Vec::new())
            .await
            .unwrap();
        assert_eq!((refused.status, refused.code.as_str()), (404, "not_found"));
        session.sign_out_device().await.unwrap();
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn tells_a_missing_code_from_wrong_credentials() {
        for (body, status, expected) in [
            (
                r#"{"error":{"code":"totp_required"}}"#,
                401,
                Error::TotpRequired,
            ),
            (
                r#"{"error":{"code":"invalid_credentials"}}"#,
                401,
                Error::SignInRejected,
            ),
            ("{}", 429, Error::TooManyAttempts),
        ] {
            let (endpoint, worker) = fixture(vec![
                ("/music/api/v1/system/info", 200, INFO, false),
                ("POST /music/api/v1/auth/login", status, body, false),
            ]);
            let password = SecretString::new("fixture-password".into());
            let result = issue_token(&endpoint, "pilot", &password, "", "Phone").await;
            assert_eq!(result.err(), Some(expected));
            worker.join().unwrap();
        }
    }

    #[tokio::test]
    async fn rejects_unauthorized_token() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 401, "{}", true),
        ]);
        let result =
            AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into())).await;
        assert!(matches!(result, Err(Error::Unauthorized)));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn rejects_anonymous_status_even_when_http_succeeds() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            (
                "/music/api/v1/auth/status",
                200,
                r#"{"authenticated":false,"setup_required":false}"#,
                true,
            ),
        ]);
        let result =
            AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into())).await;
        assert!(matches!(result, Err(Error::Unauthorized)));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn maps_track_pages_and_supplies_sensitive_headers() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/library/tracks?offset=25&limit=100",
                200,
                TRACKS,
                true,
            ),
            (
                "/music/api/v1/library/search?q=A+%26+B&limit=10",
                200,
                TRACKS,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        assert_eq!(client.user.username, "pilot");
        let tracks = client.tracks(25, 1000).await.unwrap();
        assert_eq!(tracks[0].duration_ms, 9000);
        assert!(tracks[0].has_cover);
        assert_eq!(client.search(" A & B ", 10).await.unwrap(), tracks);
        let stream = client.stream(&tracks[0].id).unwrap();
        assert_eq!(
            stream.url().path(),
            "/music/api/v1/library/tracks/my-track/stream"
        );
        assert!(stream.url().query().is_none());
        assert_eq!(
            stream.authorization().to_str().unwrap(),
            "Bearer fixture-token"
        );
        assert!(stream.authorization().is_sensitive());
        assert!(!format!("{:?}", stream.authorization()).contains("fixture-token"));
        assert_eq!(
            client.cover(&tracks[0].id).unwrap().url().path(),
            "/music/api/v1/library/tracks/my-track/cover"
        );
        assert_eq!(
            client.cover(&tracks[0].id).unwrap().url().query(),
            Some("size=800")
        );
        assert!(matches!(
            client.stream("../other"),
            Err(Error::InvalidTrackId)
        ));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn recognizes_qualified_listen_support_and_accepts_replay_acknowledgement() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/library/history?limit=1",
                200,
                r#"{"history":[]}"#,
                true,
            ),
            (
                "/music/api/v1/library/history?limit=1",
                200,
                r#"{"history":[],"qualified_events":true}"#,
                true,
            ),
            (
                "POST /music/api/v1/library/history",
                201,
                r#"{"recorded":true}"#,
                true,
            ),
            (
                "POST /music/api/v1/library/history",
                200,
                r#"{"recorded":true}"#,
                true,
            ),
            ("POST /music/api/v1/library/history", 409, "{}", true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        assert!(!client.supports_qualified_listens().await.unwrap());
        assert!(client.supports_qualified_listens().await.unwrap());
        let uuid = "418e98e3-7d79-4304-aca3-e207638ad9f8";
        let time = "2026-12-22T00:00:00Z";
        client
            .record_qualified_listen("my-track", uuid, 4500, time, None)
            .await
            .unwrap();
        client
            .record_qualified_listen("my-track", uuid, 4500, time, None)
            .await
            .unwrap();
        assert_eq!(
            client
                .record_qualified_listen(
                    "my-track",
                    uuid,
                    5000,
                    time,
                    Some("fd6017ee-ac29-4141-9838-5671419d1c6b")
                )
                .await,
            Err(Error::Http(409))
        );
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn uses_account_collection_routes_and_surfaces_forbidden_writes() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            ("/music/api/v1/library/starred", 200, TRACKS, true),
            (
                "PUT /music/api/v1/library/starred/track/my-track",
                200,
                r#"{"starred":true}"#,
                true,
            ),
            (
                "DELETE /music/api/v1/library/starred/track/my-track",
                403,
                "{}",
                true,
            ),
            ("/music/api/v1/playlists", 200, r#"{"playlists":[]}"#, true),
            (
                "POST /music/api/v1/playlists",
                201,
                r#"{"id":"pl_a","name":"Trip","description":"","track_count":0,"duration_ms":0,"entries":[]}"#,
                true,
            ),
            (
                "/music/api/v1/library/history?limit=500",
                200,
                r#"{"history":[]}"#,
                true,
            ),
            (
                "POST /music/api/v1/library/tracks/my-track/played",
                201,
                r#"{"recorded":true}"#,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        assert_eq!(client.favorite_tracks().await.unwrap()[0].id, "my-track");
        client
            .set_favorite(FavoriteKind::Track, "my-track", true)
            .await
            .unwrap();
        assert_eq!(
            client
                .set_favorite(FavoriteKind::Track, "my-track", false)
                .await,
            Err(Error::Forbidden)
        );
        assert!(client.playlists().await.unwrap().is_empty());
        assert_eq!(
            client
                .create_playlist("Trip", "", &[])
                .await
                .unwrap()
                .playlist
                .id,
            "pl_a"
        );
        assert!(client.history(1000).await.unwrap().is_empty());
        client.record_listen("my-track").await.unwrap();
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn returns_only_ready_episodes_and_uses_native_track_id() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/podcasts/pd_a",
                200,
                r#"{"episodes":[{"id":"pe_a","title":"Ready","description":"","duration_ms":5000,"state":"ready","track_id":"tr_a","enclosure_url":"https://external.test/a.mp3"},{"id":"pe_c","title":"Removed","description":"","duration_ms":4000,"state":"ready"},{"id":"pe_d","title":"Emptied","description":"","duration_ms":4000,"state":"ready","track_id":""},{"id":"pe_b","title":"Pending","description":"","duration_ms":4000,"state":"pending"}]}"#,
                true,
            ),
            (
                "/music/api/v1/library/tracks/tr_a/lyrics",
                200,
                r#"{"plain_lyrics":"Example","synced_lyrics":"","source":"local"}"#,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        let episodes = client.ready_podcast_episodes("pd_a").await.unwrap();
        assert_eq!(episodes.len(), 1);
        assert_eq!(
            client.stream(&episodes[0].track_id).unwrap().url().path(),
            "/music/api/v1/library/tracks/tr_a/stream"
        );
        assert_eq!(client.lyrics("tr_a").await.unwrap().plain_lyrics, "Example");
        worker.join().unwrap();
    }

    #[test]
    fn permits_explicit_private_network_http_not_public_or_ambiguous_origins() {
        for address in [
            "http://127.0.0.1:8080",
            "http://10.33.0.1",
            "http://172.16.0.1",
            "http://172.31.255.254",
            "http://192.168.1.3:8080/music",
            "http://100.64.0.1",
            "http://100.127.255.254",
            "http://[::1]",
            "http://[fd7a:115c:a1e0::1234]",
            "http://[::ffff:192.168.1.3]",
            "https://music.example.com",
        ] {
            let endpoint = ServerEndpoint::parse(address).unwrap();
            assert!(transport(&endpoint).is_ok(), "{address}");
        }
        for address in [
            "http://8.8.8.8",
            "http://172.15.255.254",
            "http://172.32.0.1",
            "http://100.63.255.254",
            "http://100.128.0.1",
            "http://0.0.0.0",
            "http://169.254.169.254",
            "http://224.0.0.1",
            "http://[::]",
            "http://[2001:4860:4860::8888]",
            "http://[::ffff:8.8.8.8]",
            "http://music.example.com",
            "http://music.local",
        ] {
            let endpoint = ServerEndpoint::parse(address).unwrap();
            assert!(
                matches!(transport(&endpoint), Err(Error::InsecureEndpoint)),
                "{address}"
            );
        }
    }

    #[test]
    fn rejects_cleartext_remote_endpoints_and_injected_headers() {
        let endpoint = ServerEndpoint::parse("http://server.example.test").unwrap();
        assert!(matches!(transport(&endpoint), Err(Error::InsecureEndpoint)));
        assert!(matches!(
            auth_header(&SecretString::new("x\r\ny".into())),
            Err(Error::Unauthorized)
        ));
    }
    #[tokio::test]
    async fn guarded_publish_preserves_occurrence_and_treats_stale_revision_as_conflict() {
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "POST /music/api/v1/playback/queue",
                200,
                r#"{"device_id":"phone","track_ids":["tr_a","tr_a"],"current_id":"tr_a","current_index":1,"now_playing_id":"","position_ms":1200,"revision":3,"updated_at":"2026-01-01"}"#,
                true,
            ),
            ("POST /music/api/v1/playback/queue", 409, "{}", true),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        let tracks = vec!["tr_a".into(), "tr_a".into()];
        let scope = "13418986-a499-4f82-b559-fe6bbf11c95b";
        assert!(matches!(
            client
                .publish_device_queue("phone", 2, scope, (&tracks, "tr_a", None, 1200))
                .await,
            Err(Error::InvalidInput)
        ));
        let snapshot = (&tracks[..], "tr_a", Some(1), 1200);
        let QueueCopyResult::Copied(result) = client
            .publish_device_queue("phone", 2, scope, snapshot)
            .await
            .unwrap()
        else {
            panic!("publication did not produce a verified receipt");
        };
        assert_eq!(result.current_index, Some(1));
        assert!(matches!(
            client
                .publish_device_queue("phone", 2, scope, snapshot)
                .await,
            Ok(QueueCopyResult::Conflict)
        ));
        worker.join().unwrap();
    }

    #[tokio::test]
    async fn episode_progress_is_read_and_written() {
        const ROW: &str = r#"{"episode_id":"ep_a","position_ms":61000,"completed":false,"revision":2,"updated_at":"2026-12-23T10:00:00Z"}"#;
        let (endpoint, worker) = fixture(vec![
            ("/music/api/v1/system/info", 200, INFO, false),
            ("/music/api/v1/auth/status", 200, AUTHENTICATED, true),
            (
                "/music/api/v1/podcasts/progress",
                200,
                r#"{"progress":[{"episode_id":"ep_a","position_ms":61000,"completed":false,"revision":2,"updated_at":"2026-12-23T10:00:00Z"}]}"#,
                true,
            ),
            (
                "PUT /music/api/v1/podcasts/episodes/ep_a/progress",
                200,
                ROW,
                true,
            ),
        ]);
        let client = AudioFonyxClient::connect(endpoint, SecretString::new("fixture-token".into()))
            .await
            .unwrap();
        let rows = client.episode_progress().await.unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].position_ms, 61_000);
        let saved = client.save_episode_progress("ep_a", 61_000, false).await;
        assert_eq!(saved.unwrap(), rows[0]);
        assert_eq!(
            client.save_episode_progress("../x", 0, false).await,
            Err(Error::InvalidInput)
        );
        worker.join().unwrap();
    }
}
