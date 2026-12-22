use super::{
    CoreError, FfiAudiofonyxCatalog, FfiStreamRequest, FfiTrack, public_error, stream_request,
};

#[derive(uniffi::Record)]
pub struct FfiAudiofonyxSeekableMp3Capabilities {
    pub bitrates_kbps: Vec<u32>,
    pub max_duration_ms: u64,
    pub max_input_bytes: u64,
    pub max_output_bytes: u64,
}

#[uniffi::export(async_runtime = "tokio")]
impl FfiAudiofonyxCatalog {
    pub async fn seekable_mp3_capabilities(
        &self,
    ) -> Result<Option<FfiAudiofonyxSeekableMp3Capabilities>, CoreError> {
        self.require_scope()?;
        let data = self
            .client
            .seekable_mp3_capabilities()
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(data.map(|cap| FfiAudiofonyxSeekableMp3Capabilities {
            bitrates_kbps: cap.bitrates_kbps,
            max_duration_ms: cap.max_duration_ms,
            max_input_bytes: cap.max_input_bytes,
            max_output_bytes: cap.max_output_bytes,
        }))
    }

    pub async fn prepare_seekable_mp3(
        &self,
        track: FfiTrack,
        bitrate_kbps: u32,
    ) -> Result<Option<FfiStreamRequest>, CoreError> {
        self.require_track(&track)?;
        let result = self
            .client
            .prepare_seekable_mp3(&track.id, bitrate_kbps)
            .await
            .map_err(public_error)?;
        self.require_scope()?;
        Ok(result.map(stream_request))
    }
}
