use audiofonyx_ffi::{AudiofonyxCore, FfiProvider, FfiStreamRequest};
use std::io;

async fn fetch(http: &reqwest::Client, media: FfiStreamRequest, origin: &str, range: bool) {
    assert!(
        media
            .uri
            .starts_with(&format!("{origin}/api/v1/library/tracks/"))
    );
    let mut request = http.get(media.uri);
    if range {
        request = request.header("Range", "bytes=0-31");
    }
    for header in media.headers {
        request = request.header(header.name, Vec::<u8>::from(header.value));
    }
    let response = request.send().await.expect("media request failed");
    if range {
        assert_eq!(response.status().as_u16(), 206);
        assert!(
            response.headers()["content-range"]
                .to_str()
                .unwrap()
                .starts_with("bytes 0-31/")
        );
        assert_eq!(response.bytes().await.unwrap().len(), 32);
    } else {
        assert_eq!(response.status().as_u16(), 200);
        assert!(
            response.headers()["content-type"]
                .to_str()
                .unwrap()
                .starts_with("image/")
        );
    }
}

#[tokio::main]
async fn main() {
    let v: serde_json::Value =
        serde_json::from_reader(io::stdin().lock()).expect("invalid probe input");
    let field = |key: &str| v[key].as_str().expect("missing probe input");
    let endpoint = field("endpoint").to_owned();
    let admin_token = field("admin_token").as_bytes().to_vec();
    let user_token = field("user_token").as_bytes().to_vec();
    let core = AudiofonyxCore::new();
    let server = core
        .discover_audiofonyx(endpoint.clone())
        .await
        .expect("discovery failed");
    assert!(server.name.eq_ignore_ascii_case("audiofonyx"));
    let admin = core
        .identify_audiofonyx(endpoint.clone(), admin_token)
        .await
        .expect("admin identification failed");
    let user = core
        .identify_audiofonyx(endpoint.clone(), user_token.clone())
        .await
        .expect("account identification failed");
    assert_ne!(admin.id, user.id);
    let server_id = "fixture-server".to_owned();
    let account_id = "fixture-user".to_owned();
    core.activate_account(server_id.clone(), account_id.clone())
        .expect("account activation failed");
    let catalog = core
        .connect_audiofonyx(
            endpoint.clone(),
            user_token,
            server_id.clone(),
            account_id,
            Some(user.id),
            user.instance_id,
        )
        .await
        .expect("catalog connection failed");
    let mut tracks = catalog.tracks(0, 20).await.expect("catalog failed");
    assert_eq!(tracks.len(), 1);
    let track = tracks.pop().unwrap();
    assert_eq!(track.id, field("track_id"));
    assert_eq!(track.title, "QA Pulse");
    assert_eq!(track.provider, FfiProvider::Audiofonyx);
    let http = reqwest::Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .build()
        .unwrap();
    fetch(
        &http,
        catalog
            .stream(track.clone())
            .expect("stream descriptor failed"),
        &endpoint,
        true,
    )
    .await;
    fetch(
        &http,
        catalog
            .cover(track.clone())
            .expect("cover descriptor failed"),
        &endpoint,
        false,
    )
    .await;
    assert!(
        catalog
            .favorite_tracks()
            .await
            .expect("favorites read failed")
            .is_empty()
    );
    catalog
        .set_track_favorite(track.clone(), true)
        .await
        .expect("favorite write failed");
    let favorites = catalog
        .favorite_tracks()
        .await
        .expect("favorites refresh failed");
    assert_eq!(favorites.len(), 1);
    assert_eq!(favorites[0].id, track.id);
    catalog
        .record_listen(track.clone())
        .await
        .expect("history write failed");
    assert_eq!(
        catalog
            .history(20)
            .await
            .expect("history read failed")
            .len(),
        1
    );
    core.activate_account(server_id, "fixture-admin".to_owned())
        .expect("account switch failed");
    assert!(catalog.stream(track).is_err());
    println!(
        "PASS: Native Rust/UniFFI bridge discovery, distinct identities, catalog, stream, cover, favorites, history, stale scope rejection"
    );
}
