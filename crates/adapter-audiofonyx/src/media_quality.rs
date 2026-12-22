use super::{AudioFonyxClient, Error, Identity, MediaRequest, api_url, get_json};
use serde::Deserialize;

const PROFILES: [u32; 14] = [
    32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320,
];

#[derive(Deserialize)]
struct Capabilities {
    original_byte_ranges: bool,
    mp3: Option<Mp3>,
}

#[derive(Deserialize)]
struct Mp3 {
    bitrates_kbps: Vec<u32>,
    default_bitrate_kbps: u32,
    seekable: Option<Limits>,
}

#[derive(Deserialize)]
struct Limits {
    max_duration_ms: u64,
    max_input_bytes: u64,
    max_output_bytes: u64,
}

pub struct SeekableMp3Capabilities {
    pub bitrates_kbps: Vec<u32>,
    pub max_duration_ms: u64,
    pub max_input_bytes: u64,
    pub max_output_bytes: u64,
}

impl AudioFonyxClient {
    pub async fn seekable_mp3_capabilities(
        &self,
    ) -> Result<Option<SeekableMp3Capabilities>, Error> {
        if self.instance_id.is_none() {
            return Ok(None);
        }
        let capabilities: Capabilities = match get_json(
            &self.http,
            api_url(&self.endpoint, &["library", "stream-capabilities"])?,
            Some(&self.token),
        )
        .await
        {
            Ok(data) => data,
            Err(Error::Http(404 | 405)) => return Ok(None),
            Err(error) => return Err(error),
        };
        let Some(mp3) = capabilities.mp3 else {
            return Ok(None);
        };
        let Some(limits) = mp3.seekable else {
            return Ok(None);
        };
        if !capabilities.original_byte_ranges
            || mp3.bitrates_kbps.is_empty()
            || mp3.bitrates_kbps.len() > PROFILES.len()
            || !mp3.bitrates_kbps.windows(2).all(|pair| pair[0] < pair[1])
            || !mp3
                .bitrates_kbps
                .iter()
                .all(|bitrate| PROFILES.contains(bitrate))
            || !mp3.bitrates_kbps.contains(&mp3.default_bitrate_kbps)
            || limits.max_duration_ms == 0
            || limits.max_input_bytes == 0
            || limits.max_output_bytes == 0
        {
            return Err(Error::InvalidResponse);
        }
        Ok(Some(SeekableMp3Capabilities {
            bitrates_kbps: mp3.bitrates_kbps,
            max_duration_ms: limits.max_duration_ms.min(480_000),
            max_input_bytes: limits.max_input_bytes.min(64 << 20),
            max_output_bytes: limits.max_output_bytes.min(20 << 20),
        }))
    }

    pub async fn prepare_seekable_mp3(
        &self,
        id: &str,
        bitrate: u32,
    ) -> Result<Option<MediaRequest>, Error> {
        if !PROFILES.contains(&bitrate) {
            return Err(Error::InvalidInput);
        }
        if self.instance_id.is_none() {
            return Ok(None);
        }
        let identity: Identity = get_json(
            &self.http,
            api_url(&self.endpoint, &["auth", "status"])?,
            Some(&self.token),
        )
        .await?;
        if identity.setup_required
            || !identity.authenticated
            || identity.instance_id != self.instance_id
            || identity.user.map(|user| user.id).as_deref() != Some(self.user.id.as_str())
        {
            return Err(Error::Unauthorized);
        }
        let Some(cap) = self.seekable_mp3_capabilities().await? else {
            return Ok(None);
        };
        if !cap.bitrates_kbps.contains(&bitrate) {
            return Ok(None);
        }
        let track = self.track_by_id(id).await?;
        if track.media_kind.as_deref() != Some("music")
            || track.duration_ms == 0
            || track.duration_ms > cap.max_duration_ms
        {
            return Ok(None);
        }
        let mut request = self.stream(id)?;
        request
            .url
            .query_pairs_mut()
            .append_pair("format", "mp3")
            .append_pair("max_bitrate", &bitrate.to_string())
            .append_pair("seekable", "1");
        Ok(Some(request))
    }
}
