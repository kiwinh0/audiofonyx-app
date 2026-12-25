//! The pages of the account. The server lets the saved token manage its own
//! account and nothing of the administration.
use super::signin::{accepted, bounded_body};
use super::*;
use reqwest::{Method, header};

/// Reading a whole queue can take longer than the rest, and so can a backup.
const ACTION_TIMEOUT: Duration = Duration::from_secs(120);

pub struct AccountSession {
    http: Client,
    endpoint: ServerEndpoint,
    bearer: HeaderValue,
    pub user: User,
}

/// What the server said. A refusal is an answer too: its code tells the reason.
#[derive(Debug, Eq, PartialEq)]
pub struct Reply {
    pub status: u16,
    pub code: String,
    pub body: Vec<u8>,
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
            .header(header::AUTHORIZATION, self.bearer.clone());
        if !body.is_empty() {
            request = request
                .header(header::CONTENT_TYPE, content_type)
                .body(body);
        }
        let response = request.send().await.map_err(request_error)?;
        let status = response.status();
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
}

impl AccountSession {
    /// Ask the server to forget the saved token. A device is signing out.
    pub async fn sign_out_device(&self) -> Result<(), Error> {
        let response = self
            .http
            .post(api_url(&self.endpoint, &["auth", "logout"])?)
            .timeout(Duration::from_secs(5))
            .header(header::AUTHORIZATION, self.bearer.clone())
            .header(header::CONTENT_TYPE, "application/json")
            .body("{}")
            .send()
            .await
            .map_err(request_error)?;
        accepted(response).await.map(|_| ())
    }
}

impl AudioFonyxClient {
    /// The account as the saved token may manage it, without a password.
    pub fn device_session(&self) -> Result<AccountSession, Error> {
        let mut bearer = HeaderValue::from_str(&format!("Bearer {}", self.token.expose_secret()))
            .map_err(|_| Error::InvalidInput)?;
        bearer.set_sensitive(true);
        Ok(AccountSession {
            http: self.http.clone(),
            endpoint: self.endpoint.clone(),
            bearer,
            user: self.user.clone(),
        })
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
