import {
  archive_payload_size,
  archive_raw_size,
  decode_archive_block,
  inspect_chunk_header_len,
  is_zstd,
  ZstdStream,
} from '../wasm/sso_profile_wasm.js';
import type { RecordingFormat } from '../types/protocol';

const JFR_HEADER = 68;
const ARCHIVE_HEADER = 16;
const MAX_CHUNK = 256 * 1024 * 1024; // DecodeBudget::max_chunk_bytes, checked before allocating in JS.

type ChunkConsumer = (chunk: Uint8Array<ArrayBuffer>, offset: number) => void;

function checkChunkSize(length: number, offset: number) {
  if (length < JFR_HEADER || length > MAX_CHUNK)
    throw new Error(`Invalid JFR chunk size ${length} at offset ${offset} (limit 256 MiB)`);
}

/** File offsets are compressed bytes for progress. WASM only receives offsets in the original JFR. */
export async function readRecording(
  file: File,
  signal: AbortSignal,
  progress: (offset: number) => void,
  consume: ChunkConsumer,
  expectedSize?: number,
): Promise<{ format: RecordingFormat; rawSize: number; trailing: number }> {
  async function read(at: number, length: number) {
    signal.throwIfAborted();
    if (at + length > file.size) throw new Error(`Truncated recording at offset ${at}`);
    const bytes = new Uint8Array(await file.slice(at, at + length).arrayBuffer());
    signal.throwIfAborted();
    if (bytes.length !== length) throw new Error(`Short read at offset ${at}`);
    return bytes;
  }

  const header = await read(0, ARCHIVE_HEADER);
  const zstd = is_zstd(header);
  const declared = zstd ? 0 : archive_raw_size(header);
  let offset = 0;
  if (!zstd && !declared) {
    // A raw recording may still be in flight. Preserve partial chunks and report trailing bytes.
    while (offset < file.size) {
      const remaining = file.size - offset;
      if (remaining < JFR_HEADER && offset) break;
      const head = await read(offset, JFR_HEADER);
      let size: number;
      try {
        size = inspect_chunk_header_len(head, offset);
      } catch (err) {
        if (!offset) throw err;
        console.warn('[Profiler] Trailing data after JFR chunks', err);
        break;
      }
      if (offset && size > 0 && size < JFR_HEADER) break;
      const length = Math.min(size || remaining, remaining);
      checkChunkSize(length, offset);
      consume(await read(offset, length), offset);
      offset += length;
      progress(offset);
    }
    return { format: 'jfr', rawSize: file.size, trailing: file.size - offset };
  }

  // Zstd frames can split headers or contain several JFR chunks. Assemble one validated chunk at a time.
  const head = new Uint8Array(JFR_HEADER);
  let chunk = head;
  let filled = 0;
  let rawSize = 0;
  const limit = expectedSize ?? (declared || Number.MAX_SAFE_INTEGER);
  function append(bytes: Uint8Array) {
    if (bytes.length > limit - rawSize - filled)
      throw new Error('Decompressed recording exceeds expected size');
    for (let i = 0; i < bytes.length;) {
      const n = Math.min(chunk.length - filled, bytes.length - i);
      chunk.set(bytes.subarray(i, i + n), filled);
      i += n;
      filled += n;
      if (filled !== chunk.length) continue;
      if (chunk === head) {
        const size = inspect_chunk_header_len(head, rawSize);
        checkChunkSize(size, rawSize);
        if (size > limit - rawSize) throw new Error(`Truncated JFR chunk at offset ${rawSize}`);
        chunk = new Uint8Array(size);
        chunk.set(head);
        if (filled !== size) continue;
      }
      consume(chunk, rawSize);
      rawSize += chunk.length;
      chunk = head;
      filled = 0;
    }
  }

  if (zstd) {
    const input = new Uint8Array(1024 * 1024);
    const stream = new ZstdStream();
    try {
      let start = 0;
      let available = 0;
      while (offset < file.size) {
        if (available < 256 * 1024 && offset + available < file.size) {
          input.copyWithin(0, start, start + available);
          start = 0;
          const size = Math.min(input.length, file.size - offset);
          input.set(await read(offset + available, size - available), available);
          available = size;
        }
        const bytes = stream.push(
          input.subarray(start, start + available),
          offset + available === file.size,
        );
        const used = stream.consumed;
        if (used > available || (!used && !bytes.length))
          throw new Error(`Invalid Zstd stream at offset ${offset}`);
        append(bytes);
        offset += used;
        available -= used;
        start += used;
        progress(offset);
        // When a highly compressed stream drains from the same input, allow cancellation between pushes.
        if (available >= 256 * 1024 || offset + available === file.size) {
          await new Promise((resolve) => setTimeout(resolve, 0));
          signal.throwIfAborted();
        }
      }
      stream.finish();
    } finally {
      stream.free();
    }
  } else {
    offset = ARCHIVE_HEADER;
    while (rawSize + filled < declared) {
      const remaining = declared - rawSize - filled;
      const block = await read(offset, ARCHIVE_HEADER);
      offset += ARCHIVE_HEADER;
      const size = archive_payload_size(block, remaining);
      const bytes = decode_archive_block(block, await read(offset, size), remaining);
      if (!bytes.length) throw new Error(`Empty archive block at offset ${offset}`);
      append(bytes);
      offset += size;
      progress(offset);
    }
    if (offset !== file.size) throw new Error(`Trailing archive data at offset ${offset}`);
  }
  if (
    filled ||
    !rawSize ||
    (declared && rawSize !== declared) ||
    (expectedSize != null && rawSize !== expectedSize)
  )
    throw new Error(`Incomplete recording at JFR offset ${rawSize}`);
  return { format: zstd ? 'zstd' : 'ssojfr', rawSize, trailing: 0 };
}
