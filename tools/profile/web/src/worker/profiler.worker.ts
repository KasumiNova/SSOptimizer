import initWasm, { WasmWorkspace } from '../wasm/sso_profile_wasm.js';
import type { ErrorEnvelope, FileProgress, OpenRecordingInfo, RecordingFormat } from '../types/protocol';

import { readRecording } from './recordingFile';

type WorkerCommand =
  | { type: 'example'; reqId: number }
  | { type: 'import'; reqId: number; file: File; mappingBytes?: Uint8Array }
  | { type: 'export'; reqId: number; recordingId: string }
  | { type: 'cancel_transfer'; reqId: number }
  | { type: 'apply_mapping'; reqId: number; recordingId: string; mappingBytes?: Uint8Array }
  | { type: 'close'; reqId: number; recordingId: string }
  | { type: 'query'; reqId: number; tool: string; args: Record<string, unknown> };

const sources = new Map<string, { file: File; rawSize: number; format: RecordingFormat }>();
let transfer: { reqId: number; abort: AbortController } | null = null;
let workspace: WasmWorkspace | null = null;
let initPromise: Promise<WasmWorkspace> | null = null;

async function ensureWorkspace(): Promise<WasmWorkspace> {
  if (workspace) return workspace;
  if (!initPromise) {
    initPromise = (async () => {
      await initWasm();
      workspace = new WasmWorkspace();
      return workspace;
    })();
  }
  return initPromise;
}

function post(msg: unknown): void {
  self.postMessage(msg);
}

function parseErrorEnvelope(err: unknown, fallbackCode: string): ErrorEnvelope {
  const msg = err instanceof Error ? err.message : String(err);
  if (!msg.startsWith('{'))
    return { schemaVersion: 1, code: fallbackCode, message: msg, retryable: false };
  try {
    const parsed = JSON.parse(msg) as Partial<ErrorEnvelope>;
    if (parsed && typeof parsed.code === 'string' && typeof parsed.message === 'string') {
      return {
        schemaVersion: 1,
        code: parsed.code,
        message: parsed.message,
        retryable: Boolean(parsed.retryable),
      };
    }
  } catch (cause) {
    console.warn('Invalid WASM error envelope', cause);
  }
  return { schemaVersion: 1, code: fallbackCode, message: msg, retryable: false };
}

async function handleTransfer(cmd: Extract<WorkerCommand, { type: 'import' | 'export' }>) {
  if (transfer) throw new Error('A recording operation is already in progress');
  const { reqId } = cmd;
  const abort = new AbortController();
  transfer = { reqId, abort };
  let importId: string | undefined;
  const source = cmd.type === 'export' ? sources.get(cmd.recordingId) : undefined;
  const file = cmd.type === 'import' ? cmd.file : source?.file;
  try {
    if (!file) throw new Error('Recording source is unavailable');
    const progress = (bytesRead: number) =>
      post({
        type: 'file_progress',
        reqId,
        progress: {
          reqId,
          operation: cmd.type,
          fileName: file.name,
          bytesRead,
          totalBytes: file.size,
        } satisfies FileProgress,
      });
    progress(0);
    const ws = await ensureWorkspace();
    abort.signal.throwIfAborted();
    if (cmd.type === 'import') {
      const id = ws.begin_import(file.name, 0);
      importId = id;
      const { format, rawSize, trailing } = await readRecording(
        file,
        abort.signal,
        progress,
        (chunk, offset) => ws.feed_chunk(id, chunk, offset),
      );
      if (trailing) ws.add_trailing_bytes(id, trailing);
      // Let a cancellation message queued during the final synchronous WASM chunk run before commit.
      await new Promise((resolve) => setTimeout(resolve, 0));
      abort.signal.throwIfAborted();
      const result = JSON.parse(ws.finish_import(id, cmd.mappingBytes)) as OpenRecordingInfo;
      importId = undefined;
      sources.set(result.recordingId, { file, rawSize, format });
      post({ type: 'response', reqId, ok: true, result: { ...result, format, sourceBytes: file.size } });
    } else if (source) {
      if (source.format === 'jfr') {
        post({ type: 'response', reqId, ok: true, result: file });
        return;
      }
      // Seal each restored chunk into a Blob so JS never retains all decompressed arrays at once.
      const parts: Blob[] = [];
      const result = await readRecording(
        file,
        abort.signal,
        progress,
        (chunk) => parts.push(new Blob([chunk])),
        source.rawSize,
      );
      if (result.format !== source.format || result.rawSize !== source.rawSize)
        throw new Error('Recording changed since it was opened');
      abort.signal.throwIfAborted();
      post({
        type: 'response',
        reqId,
        ok: true,
        result: new Blob(parts, { type: 'application/octet-stream' }),
      });
    }
  } catch (err) {
    if (importId) workspace?.cancel_import(importId);
    const error = abort.signal.aborted
      ? ({
          schemaVersion: 1,
          code: 'CANCELLED',
          message: 'File operation cancelled',
          retryable: true,
        } satisfies ErrorEnvelope)
      : parseErrorEnvelope(
          err,
          !workspace ? 'INTERNAL_ERROR' : err instanceof DOMException ? 'FILE_ERROR' : 'CORRUPT_INPUT',
        );
    if (file && !abort.signal.aborted) error.message = file.name + ' · ' + error.message;
    post({ type: 'response', reqId, ok: false, error });
  } finally {
    transfer = null;
  }
}

self.onmessage = async (event: MessageEvent<WorkerCommand>) => {
  const cmd = event.data;
  if (cmd.type === 'cancel_transfer') {
    if (cmd.reqId === transfer?.reqId) transfer.abort.abort();
    return;
  }
  try {
    if (cmd.type === 'import' || cmd.type === 'export') {
      await handleTransfer(cmd);
      return;
    }
    const ws = await ensureWorkspace();
    if (cmd.type === 'example') {
      post({
        type: 'response',
        reqId: cmd.reqId,
        ok: true,
        result: { ...JSON.parse(ws.open_example()), example: true },
      });
    } else if (cmd.type === 'apply_mapping') {
      const raw = ws.apply_mapping(cmd.recordingId, cmd.mappingBytes);
      post({ type: 'response', reqId: cmd.reqId, ok: true, result: JSON.parse(raw) });
    } else if (cmd.type === 'close') {
      const removed = ws.close_recording(cmd.recordingId);
      sources.delete(cmd.recordingId);
      post({ type: 'response', reqId: cmd.reqId, ok: true, result: { removed } });
    } else if (cmd.type === 'query') {
      const raw = ws.dispatch_query(cmd.tool, JSON.stringify(cmd.args));
      const envelope = JSON.parse(raw) as { ok: boolean; result?: unknown; error?: ErrorEnvelope };
      if (envelope.ok) {
        post({ type: 'response', reqId: cmd.reqId, ok: true, result: envelope.result });
      } else {
        post({ type: 'response', reqId: cmd.reqId, ok: false, error: envelope.error });
      }
    }
  } catch (err) {
    post({
      type: 'response',
      reqId: cmd.reqId,
      ok: false,
      error: parseErrorEnvelope(err, 'INTERNAL_ERROR'),
    });
  }
};
