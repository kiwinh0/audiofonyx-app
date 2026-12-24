//! A signed-in session for the account and administration pages. It lives only
//! in memory: the token kept on the device can still do nothing but play music.
use super::signin::{accepted, bounded_body, post, session_cookie};
use super::*;
use reqwest::{Method, header};
use std::sync::Mutex;

/// Reading a whole queue can take longer than the rest, and so can a backup.
const ACTION_TIMEOUT: Duration = Duration::from_secs(120);

pub struct AccountSession {
    http: Client,
    endpoint: ServerEndpoint,
    cookie: Mutex<HeaderValue>,
    pub user: User,
}

/// What the server said. A refusal is an answer too: its code tells the reason.
#[derive(Debug, Eq, PartialEq)]
pub struct Reply {
    pub status: u16,
    pub code: String,
    pub body: Vec<u8>,
}

#[derive(Deserialize)]
struct SignedIn {
    user: User,
}

/// Only plain paths under the API: no other host, no way out of the prefix.
fn action_url(endpoint: &ServerEndpoint, path: &str) -> Result<Url, Error> {
    let (path, query) = match path.split_once('?') {
        Some((path, query)) => (path, Some(query)),
        None => (path, None),
    };
    let segments: Vec<&str> = path.split('/').collect();
    let plain = |segment: &&str| {
        !segment.is_empty()
            && *segment != "."
            && *segment != ".."
            && segment
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || b"-_.~:".contains(&byte))
    };
    if !segments.iter().all(plain) {
        return Err(Error::InvalidInput);
    }
    let mut url = api_url(endpoint, &segments)?;
    url.set_query(query);
    Ok(url)
}

impl AccountSession {
    pub async fn open(
        endpoint: &ServerEndpoint,
        username: &str,
        password: &SecretString,
        totp_code: &str,
    ) -> Result<Self, Error> {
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
        let SignedIn { user } = serde_json::from_slice(&bounded_body(login).await?)
            .map_err(|_| Error::InvalidResponse)?;
        Ok(Self {
            http,
            endpoint: endpoint.clone(),
            cookie: Mutex::new(cookie),
            user,
        })
    }

    fn cookie(&self) -> HeaderValue {
        self.cookie
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .clone()
    }

    pub async fn call(
        &self,
        method: &str,
        path: &str,
        content_type: &str,
        body: Vec<u8>,
    ) -> Result<Reply, Error> {
        let method = match method {
            "GET" => Method::GET,
            "POST" => Method::POST,
            "PUT" => Method::PUT,
            "DELETE" => Method::DELETE,
            _ => return Err(Error::InvalidInput),
        };
        // A profile picture is the largest thing sent: the server takes 2 MB.
        if body.len() > 2 * MAX_REQUEST_BYTES {
            return Err(Error::InvalidInput);
        }
        let mut request = self
            .http
            .request(method, action_url(&self.endpoint, path)?)
            .timeout(ACTION_TIMEOUT)
            .header(header::COOKIE, self.cookie());
        if !body.is_empty() {
            request = request
                .header(header::CONTENT_TYPE, content_type)
                .body(body);
        }
        let response = request.send().await.map_err(request_error)?;
        let status = response.status();
        // Changing the password ends every session and answers with a new one.
        if status.is_success()
            && let Ok(renewed) = session_cookie(&response)
        {
            *self
                .cookie
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner()) = renewed;
        }
        let body = bounded_body(response).await?;
        let code = if status.is_success() {
            String::new()
        } else {
            super::signin::failure_code(&body)
        };
        Ok(Reply {
            status: status.as_u16(),
            code,
            body,
        })
    }

    /// End the session on the server. If that fails it expires by itself.
    pub async fn close(&self) {
        if let Ok(url) = api_url(&self.endpoint, &["auth", "logout"]) {
            let _ = post(&self.http, url, Some(&self.cookie()), serde_json::json!({})).await;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_actions_inside_the_api() {
        let endpoint = ServerEndpoint::parse("http://127.0.0.1:9/music/").unwrap();
        let good = action_url(&endpoint, "acquisition/wanted/wt_1?limit=5").unwrap();
        assert_eq!(
            good.as_str(),
            "http://127.0.0.1:9/music/api/v1/acquisition/wanted/wt_1?limit=5"
        );
        for bad in [
            "",
            "/users",
            "users/",
            "../../rest",
            "users/%2e%2e",
            "https://example.org",
            "users/a b",
        ] {
            assert_eq!(
                action_url(&endpoint, bad).err(),
                Some(Error::InvalidInput),
                "{bad}"
            );
        }
    }
}
