use sso_profile_jfr::archive;
use wasm_bindgen::prelude::*;

#[wasm_bindgen]
pub fn is_zstd(header: &[u8]) -> bool {
    archive::is_zstd(header)
}

#[wasm_bindgen]
pub fn archive_raw_size(header: &[u8]) -> Result<f64, JsValue> {
    Ok(archive::archive_raw_size(header)? as f64)
}

#[wasm_bindgen]
pub fn archive_payload_size(header: &[u8], remaining: f64) -> Result<usize, JsValue> {
    Ok(archive::archive_payload_size(header, remaining as u64)?)
}

#[wasm_bindgen]
pub fn decode_archive_block(
    header: &[u8],
    payload: &[u8],
    remaining: f64,
) -> Result<Vec<u8>, JsValue> {
    Ok(archive::decode_archive_block(
        header,
        payload,
        remaining as u64,
    )?)
}

#[wasm_bindgen]
#[derive(Default)]
pub struct ZstdStream(archive::ZstdStream);

#[wasm_bindgen]
impl ZstdStream {
    #[wasm_bindgen(constructor)]
    pub fn new() -> Self {
        Self::default()
    }

    #[wasm_bindgen(getter)]
    pub fn consumed(&self) -> usize {
        self.0.consumed()
    }

    pub fn push(&mut self, data: &[u8], eof: bool) -> Result<Vec<u8>, JsValue> {
        Ok(self.0.push(data, eof)?)
    }

    pub fn finish(&self) -> Result<(), JsValue> {
        Ok(self.0.finish()?)
    }
}
