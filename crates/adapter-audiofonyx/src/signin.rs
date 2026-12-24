//! Signing in with a username and password. The password is used once, to have
//! the server issue a media token for this device; only the token is kept.
use super::*;
use reqwest::{Response, header};

const SESSION_COOKIE: &str = "audiofonyx_session=";
const TOKEN_DAYS: u32 = 365;

#[derive(Deserialize)]
struct Failure {
    error: FailureCode,
}

#[derive(Deserialize)]
struct FailureCode {
    code: String,
}

#[derive(Deserialize)]
struct Issued {
    token: String,
}

pub(crate) async fn post(
    http: &Client,
    url: Url,
    cookie: Option<&HeaderValue>,
    body: serde_json::Value,
) -> Result<Response, Error> {
    let body = body.to_string();
    if body.len() > MAX_REQUEST_BYTES {
        return Err(Error::InvalidInput);
    }
    let mut request = http
        .post(url)
        .header(header::CONTENT_TYPE, "application/json")
        .body(body);
    if let Some(cookie) = cookie {
        request = request.header(header::COOKIE, cookie.clone());
    }
    request.send().await.map_err(request_error)
}

pub(crate) async fn bounded_body(mut response: Response) -> Result<Vec<u8>, Error> {
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| Error::Network)? {
        if chunk.len() > MAX_JSON_BYTES - body.len() {
            return Err(Error::ResponseTooLarge);
        }
        body.extend_from_slice(&chunk);
    }
    Ok(body)
}

/// The reason the server gives for a refusal, if it gave one.
pub(crate) fn failure_code(body: &[u8]) -> String {
    serde_json::from_slice::<Failure>(body)
        .map(|failure| failure.error.code)
        .unwrap_or_default()
}

pub(crate) async fn accepted(response: Response) -> Result<Response, Error> {
    let status = response.status();
    if status.is_success() {
        return Ok(response);
    }
    let code = failure_code(&bounded_body(response).await?);
    Err(match (status, code.as_str()) {
        (StatusCode::UNAUTHORIZED, "totp_required") => Error::TotpRequired,
        (StatusCode::UNAUTHORIZED, _) => Error::SignInRejected,
        (StatusCode::TOO_MANY_REQUESTS, _) => Error::TooManyAttempts,
        (StatusCode::FORBIDDEN, _) => Error::Forbidden,
        _ => Error::Http(status.as_u16()),
    })
}

pub(crate) fn session_cookie(response: &Response) -> Result<HeaderValue, Error> {
    let pair = response
        .headers()
        .get_all(header::SET_COOKIE)
        .iter()
        .filter_map(|value| value.to_str().ok())
        .filter_map(|value| value.split(';').next())
        .find(|pair| pair.starts_with(SESSION_COOKIE))
        .ok_or(Error::InvalidResponse)?;
    let mut cookie = HeaderValue::from_str(pair).map_err(|_| Error::InvalidResponse)?;
    cookie.set_sensitive(true);
    Ok(cookie)
}

/// Exchange account credentials for a media token labelled for this device.
pub async fn issue_token(
    endpoint: &ServerEndpoint,
    username: &str,
    password: &SecretString,
    totp_code: &str,
    label: &str,
) -> Result<SecretString, Error> {
    let http = transport(endpoint)?;
    discover_on(&http, endpoint).await?;
    let login = accepted(
        post(
            &http,
            api_url(endpoint, &["auth", "login"])?,
            None,
            serde_json::json!({
                "username": username,
                "password": password.expose_secret(),
                "totp_code": totp_code,
            }),
        )
        .await?,
    )
    .await?;
    let cookie = session_cookie(&login)?;
    let issued = async {
        let response = post(
            &http,
            api_url(endpoint, &["auth", "tokens"])?,
            Some(&cookie),
            serde_json::json!({
                "label": label,
                "scope": "media",
                "expires_in_days": TOKEN_DAYS,
                "password": password.expose_secret(),
                "totp_code": totp_code,
            }),
        )
        .await?;
        let body = bounded_body(accepted(response).await?).await?;
        serde_json::from_slice::<Issued>(&body).map_err(|_| Error::InvalidResponse)
    }
    .await;
    // The session was only the way to the token, so it ends either way. A
    // failure here leaves it to expire on the server.
    let _ = post(
        &http,
        api_url(endpoint, &["auth", "logout"])?,
        Some(&cookie),
        serde_json::json!({}),
    )
    .await;
    Ok(SecretString::new(issued?.token))
}
