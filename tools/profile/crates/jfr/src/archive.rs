//! 标准 Zstd 流与实验性 SSOJFR 的共用解码器。只依赖纯 Rust，供原生工具和 WASM 使用。
use crate::{DecodeBudget, DecodeError, HEADER_SIZE, StreamingJfrDecoder, inspect_chunk_header};
use ruzstd::decoding::{BlockDecodingStrategy, FrameDecoder};
use sso_profile_core::model::Recording;
use std::io::Read;

const BLOCK: usize = 4 << 20;
const MAGIC: &[u8; 8] = b"SSOJFR\0\x01";
const ZSTD_MAGIC: &[u8; 4] = &[0x28, 0xb5, 0x2f, 0xfd];

pub fn is_zstd(data: &[u8]) -> bool {
    data.starts_with(ZSTD_MAGIC)
}

pub fn archive_raw_size(header: &[u8]) -> Result<u64, String> {
    if !header.starts_with(b"SSOJFR") {
        return Ok(0);
    }
    if header.len() < 16 || !header.starts_with(MAGIC) {
        return Err("unsupported or truncated SSOJFR header".into());
    }
    let size = u64::from_be_bytes(header[8..16].try_into().unwrap());
    if !(HEADER_SIZE as u64..=9_007_199_254_740_991).contains(&size) {
        return Err("invalid SSOJFR original size".into());
    }
    Ok(size)
}

/// 每次仅处理完整的 Zstd block。调用方保留未消费的输入，最后一批必须标记 EOF。
#[derive(Default)]
pub struct ZstdStream {
    decoder: FrameDecoder,
    emitted: u64,
    started: bool,
    consumed: usize,
}

impl ZstdStream {
    pub fn consumed(&self) -> usize {
        self.consumed
    }

    pub fn push(&mut self, data: &[u8], eof: bool) -> Result<Vec<u8>, String> {
        let mut input = data;
        let mut output = Vec::new();
        // 非末段至少留出 Zstd 单块、帧头和校验和所需的最大输入。
        while !input.is_empty() && (eof || input.len() >= 131_104) && output.len() < BLOCK {
            if self.decoder.is_finished() {
                self.decoder.set_max_window_size(16 << 20);
                self.decoder
                    .reset(&mut input)
                    .map_err(|e| format!("Zstd header: {e}"))?;
                self.emitted = 0;
                self.started = true;
            }
            self.decoder
                .decode_blocks(&mut input, BlockDecodingStrategy::UptoBlocks(1))
                .map_err(|e| format!("Zstd block: {e}"))?;
            self.emitted += self
                .decoder
                .collect_to_writer(&mut output)
                .map_err(|e| e.to_string())? as u64;
            if self.decoder.is_finished() {
                check_frame(&self.decoder, self.emitted)?;
            }
        }
        self.consumed = data.len() - input.len();
        Ok(output)
    }

    pub fn finish(&self) -> Result<(), String> {
        if !self.started || !self.decoder.is_finished() {
            return Err("truncated Zstd frame".into());
        }
        Ok(())
    }
}

fn check_frame(decoder: &FrameDecoder, emitted: u64) -> Result<(), String> {
    if decoder.content_size() != 0 && decoder.content_size() != emitted {
        return Err("Zstd content size mismatch".into());
    }
    if decoder
        .get_checksum_from_data()
        .is_some_and(|crc| Some(crc) != decoder.get_calculated_checksum())
    {
        return Err("Zstd checksum mismatch".into());
    }
    Ok(())
}

struct BlockHeader {
    raw: usize,
    packed: usize,
    size: usize,
    crc: u32,
}

impl BlockHeader {
    fn parse(data: &[u8], remaining: u64) -> Result<Self, String> {
        if data.len() != 16 {
            return Err("truncated SSOJFR block header".into());
        }
        let word = |i: usize| u32::from_be_bytes(data[i..i + 4].try_into().unwrap());
        let raw = word(0) as usize;
        let packed = word(4) as usize;
        let size = word(8) as usize;
        if raw == 0
            || raw > BLOCK
            || raw as u64 > remaining
            || !(raw..=3 * BLOCK).contains(&packed)
            || !(1..=3 * BLOCK + 65536).contains(&size)
        {
            return Err("invalid SSOJFR block size".into());
        }
        Ok(Self {
            raw,
            packed,
            size,
            crc: word(12),
        })
    }
}

pub fn archive_payload_size(header: &[u8], remaining: u64) -> Result<usize, String> {
    Ok(BlockHeader::parse(header, remaining)?.size)
}

pub fn decode_archive_block(
    header: &[u8],
    mut payload: &[u8],
    remaining: u64,
) -> Result<Vec<u8>, String> {
    let h = BlockHeader::parse(header, remaining)?;
    if payload.len() != h.size {
        return Err("truncated SSOJFR payload".into());
    }
    let mut decoder = FrameDecoder::new();
    decoder.set_max_window_size((3 * BLOCK) as u64);
    decoder
        .init(&mut payload)
        .map_err(|e| format!("SSOJFR Zstd header: {e}"))?;
    let mut packed = Vec::with_capacity(h.packed);
    while !decoder.is_finished() {
        decoder
            .decode_blocks(&mut payload, BlockDecodingStrategy::UptoBlocks(1))
            .map_err(|e| format!("SSOJFR Zstd block: {e}"))?;
        if decoder.can_collect() > h.packed - packed.len() {
            return Err("SSOJFR data exceeds declared size".into());
        }
        decoder
            .collect_to_writer(&mut packed)
            .map_err(|e| e.to_string())?;
    }
    check_frame(&decoder, packed.len() as u64)?;
    if !payload.is_empty() || packed.len() != h.packed {
        return Err("SSOJFR payload length mismatch".into());
    }
    let bytes = restore(&packed, h.raw)?;
    let mut crc = crc32fast::Hasher::new();
    crc.update(&remaining.to_be_bytes());
    crc.update(&bytes);
    if crc.finalize() != h.crc {
        return Err("SSOJFR block checksum mismatch".into());
    }
    Ok(bytes)
}

fn var(data: &mut &[u8]) -> Result<usize, String> {
    let mut value = 0;
    for shift in (0..28).step_by(7) {
        let (&b, rest) = data.split_first().ok_or("truncated SSOJFR integer")?;
        *data = rest;
        value |= usize::from(b & 127) << shift;
        if b < 128 {
            return Ok(value);
        }
    }
    Err("oversized SSOJFR integer".into())
}

fn restore(mut packed: &[u8], raw: usize) -> Result<Vec<u8>, String> {
    struct Group<'a> {
        bytes: &'a [u8],
        width: usize,
        rows: usize,
        row: usize,
    }
    let count = var(&mut packed)?;
    let order_len = var(&mut packed)?;
    if count == 0 || count > 65536 || count > order_len || order_len > packed.len() {
        return Err("invalid SSOJFR group index".into());
    }
    let (mut order, mut data) = packed.split_at(order_len);
    let mut groups = Vec::with_capacity(count);
    let mut total = 0;
    for _ in 0..count {
        let width = var(&mut data)?;
        let rows = var(&mut data)?;
        let len = width
            .checked_mul(rows)
            .ok_or("SSOJFR group length overflow")?;
        if len == 0 || len > data.len() {
            return Err("invalid SSOJFR group length".into());
        }
        let (bytes, rest) = data.split_at(len);
        data = rest;
        total += len;
        groups.push(Group {
            bytes,
            width,
            rows,
            row: 0,
        });
    }
    if !data.is_empty() || total != raw {
        return Err("SSOJFR groups do not match original size".into());
    }
    let mut result = Vec::with_capacity(raw);
    while !order.is_empty() {
        let id = var(&mut order)?;
        let group = groups.get_mut(id).ok_or("SSOJFR group ID out of range")?;
        if group.row >= group.rows {
            return Err("SSOJFR order exceeds group length".into());
        }
        if group.rows >= 32 && group.width <= 256 {
            result.extend(group.bytes[group.row..].iter().step_by(group.rows));
        } else {
            let start = group.row * group.width;
            result.extend_from_slice(&group.bytes[start..start + group.width]);
        }
        group.row += 1;
    }
    if result.len() != raw {
        return Err("incomplete SSOJFR group order".into());
    }
    Ok(result)
}

pub(crate) fn decode_compressed(
    reader: &mut impl Read,
    size: u64,
    raw_size: u64,
    label: impl Into<String>,
    budget: DecodeBudget,
) -> Result<Recording, DecodeError> {
    let mut decoder = StreamingJfrDecoder::new(label, raw_size, budget);
    let mut chunk = Vec::new();
    let mut pos = 0u64;
    let mut chunks = 0;
    let mut input_pos = 0;
    let mut zstd = ZstdStream::default();
    let mut buffer = vec![0u8; 1 << 20];
    let mut buffered = 0;
    let mut header = [0; 16];
    if raw_size > 0 {
        reader.read_exact(&mut header)?;
        input_pos = 16;
    }
    while input_pos < size {
        let corrupt = |detail: String| DecodeError::Corrupt {
            detail,
            offset: input_pos,
        };
        let bytes = if raw_size > 0 {
            let remaining = raw_size - pos - chunk.len() as u64;
            if size - input_pos < 16 {
                return Err(corrupt("truncated SSOJFR block header".into()));
            }
            reader.read_exact(&mut header)?;
            let len = archive_payload_size(&header, remaining).map_err(corrupt)?;
            if size - input_pos < 16 + len as u64 {
                return Err(corrupt("truncated SSOJFR block".into()));
            }
            buffer.resize(len, 0);
            reader.read_exact(&mut buffer)?;
            let bytes = decode_archive_block(&header, &buffer, remaining).map_err(corrupt)?;
            input_pos += 16 + len as u64;
            bytes
        } else {
            let len = (size - input_pos).min(buffer.len() as u64) as usize;
            reader.read_exact(&mut buffer[buffered..len])?;
            let bytes = zstd
                .push(&buffer[..len], input_pos + len as u64 == size)
                .map_err(corrupt)?;
            let used = zstd.consumed();
            buffer.copy_within(used..len, 0);
            buffered = len - used;
            input_pos += used as u64;
            bytes
        };
        let mut part = bytes.as_slice();
        while !part.is_empty() {
            if chunk.len() < HEADER_SIZE {
                let n = part.len().min(HEADER_SIZE - chunk.len());
                chunk.extend_from_slice(&part[..n]);
                part = &part[n..];
                if chunk.len() < HEADER_SIZE {
                    break;
                }
            }
            let length = inspect_chunk_header(&chunk[..HEADER_SIZE], pos)?;
            if length < HEADER_SIZE as u64 {
                return Err(DecodeError::Corrupt {
                    detail: "invalid compressed JFR chunk size".into(),
                    offset: pos,
                });
            }
            if length > budget.max_chunk_bytes || length > usize::MAX as u64 {
                return Err(DecodeError::ResourceLimit {
                    stage: "chunk_read",
                    detail: format!("chunk size {length} exceeds limit"),
                    processed_chunks: chunks,
                });
            }
            let n = (length as usize - chunk.len()).min(part.len());
            chunk.extend_from_slice(&part[..n]);
            part = &part[n..];
            if chunk.len() == length as usize {
                decoder.feed_chunk(std::mem::take(&mut chunk), pos)?;
                chunks += 1;
                pos += length;
            }
        }
    }
    if raw_size == 0 {
        zstd.finish().map_err(|detail| DecodeError::Corrupt {
            detail,
            offset: input_pos,
        })?;
    }
    if chunks == 0 || !chunk.is_empty() || (raw_size > 0 && raw_size != pos) {
        return Err(DecodeError::Truncated {
            what: "compressed JFR",
            offset: pos,
        });
    }
    decoder.finish()
}

#[cfg(test)]
mod tests {
    use super::*;

    // 单段 Zstd 帧，使用一个未压缩的原始块。无需测试专用压缩库。
    fn frame(bytes: &[u8]) -> Vec<u8> {
        let mut result = ZSTD_MAGIC.to_vec();
        result.extend([0x20, u8::try_from(bytes.len()).unwrap()]);
        result.extend_from_slice(&((bytes.len() as u32) * 8 + 1).to_le_bytes()[..3]);
        result.extend_from_slice(bytes);
        result
    }

    #[test]
    fn decodes_concatenated_frames_and_rejects_a_truncated_final_frame() {
        let bytes = [frame(b"FL"), frame(b"R\0")].concat();
        let mut stream = ZstdStream::default();
        assert_eq!(stream.push(&bytes, true).unwrap(), b"FLR\0");
        assert_eq!(stream.consumed(), bytes.len());
        stream.finish().unwrap();
        assert!(
            ZstdStream::default()
                .push(&bytes[..bytes.len() - 1], true)
                .is_err()
        );
        let mut partial = frame(b"FLR");
        partial[6] &= !1;
        let mut stream = ZstdStream::default();
        stream.push(&partial, true).unwrap();
        assert!(stream.finish().is_err());
    }

    #[test]
    fn restores_interleaved_transposed_rows_and_verifies_position() {
        let mut packed = vec![2, 33, 1];
        packed.extend([0; 32]);
        packed.extend([2, 32]);
        packed.extend(0..32);
        packed.extend([42; 32]);
        packed.extend([4, 1, b'F', b'L', b'R', 0]);
        let mut raw = b"FLR\0".to_vec();
        for i in 0..32 {
            raw.extend([i, 42]);
        }
        let mut crc = crc32fast::Hasher::new();
        crc.update(&68u64.to_be_bytes());
        crc.update(&raw);
        let payload = frame(&packed);
        let header: Vec<u8> = [
            68,
            packed.len() as u32,
            payload.len() as u32,
            crc.finalize(),
        ]
        .into_iter()
        .flat_map(u32::to_be_bytes)
        .collect();
        assert_eq!(decode_archive_block(&header, &payload, 68).unwrap(), raw);
        assert!(decode_archive_block(&header, &payload, 69).is_err());
        assert!(decode_archive_block(&header, &payload[..10], 68).is_err());
        assert!(archive_payload_size(&header, 67).is_err());
        assert!(archive_payload_size(&[255; 16], u64::MAX).is_err());
        let mut wrong = packed.clone();
        wrong[3] = 1;
        assert!(restore(&wrong, 68).is_err());
        assert!(restore(&packed[..packed.len() - 1], 68).is_err());
        assert!(restore(&[255; 12], 68).is_err());
    }

    #[test]
    fn compressed_input_obeys_the_same_chunk_budget() {
        let mut header = [0; HEADER_SIZE];
        header[..4].copy_from_slice(b"FLR\0");
        header[5] = 2;
        header[8..16].copy_from_slice(&1024u64.to_be_bytes());
        let budget = DecodeBudget {
            max_chunk_bytes: 512,
            ..Default::default()
        };
        assert!(matches!(
            crate::decode_bytes(&frame(&header), "fixture", budget),
            Err(DecodeError::ResourceLimit { .. })
        ));
        assert!(archive_raw_size(b"SSOJFR\0\x02").is_err());
        assert_eq!(archive_raw_size(&header).unwrap(), 0);
    }
}
