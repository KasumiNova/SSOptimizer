import initWasm, { WasmWorkspace, inspect_chunk_header_len } from '../wasm/sso_profile_wasm.js';
import type { ErrorEnvelope, OpenRecordingInfo } from '../types/protocol';

const HEADER_SIZE = 68;

type WorkerCommand =
  | { type: 'example'; reqId: number }
  | { type: 'import'; reqId: number; file: File; mappingBytes?: Uint8Array }
  | { type: 'cancel_import'; importId: string }
  | { type: 'apply_mapping'; reqId: number; recordingId: string; mappingBytes?: Uint8Array }
  | { type: 'close'; reqId: number; recordingId: string }
  | { type: 'query'; reqId: number; tool: string; args: Record<string, unknown> };

let activeImport: string | null = null;
let workspace: WasmWorkspace | null = null;
let initPromise: Promise<WasmWorkspace> | null = null;
const cancelledImports = new Set<string>();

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

function postCancelled(reqId: number): void {
  post({
    type: 'response',
    reqId,
    ok: false,
    error: {
      schemaVersion: 1,
      code: 'CANCELLED',
      message: 'Import cancelled by user',
      retryable: true,
    } satisfies ErrorEnvelope,
  });
}

async function handleImport(reqId: number, file: File, mappingBytes?: Uint8Array): Promise<void> {
  const ws = await ensureWorkspace();
  const totalBytes = file.size;
  if (totalBytes < HEADER_SIZE) {
    post({
      type: 'response',
      reqId,
      ok: false,
      error: {
        schemaVersion: 1,
        code: 'CORRUPT_INPUT',
        message: `Truncated JFR file: expected at least ${HEADER_SIZE} bytes, got ${totalBytes}`,
        retryable: false,
      } satisfies ErrorEnvelope,
    });
    return;
  }

  const importId = ws.begin_import(file.name, totalBytes);
  activeImport = importId;
  post({
    type: 'import_progress',
    reqId,
    progress: { importId, fileName: file.name, bytesRead: 0, totalBytes, chunksDone: 0 },
  });

  try {
    let offset = 0;
    let chunksDone = 0;
    while (offset < totalBytes) {
      if (cancelledImports.has(importId)) {
        ws.cancel_import(importId);
        postCancelled(reqId);
        return;
      }

      const remaining = totalBytes - offset;
      if (remaining < HEADER_SIZE) {
        if (chunksDone === 0) {
          throw new Error(`Truncated JFR header at offset ${offset}`);
        }
        ws.add_trailing_bytes(importId, remaining);
        break;
      }

      const hdrBuf = await file.slice(offset, offset + HEADER_SIZE).arrayBuffer();
      if (cancelledImports.has(importId)) {
        ws.cancel_import(importId);
        postCancelled(reqId);
        return;
      }

      let declaredSize: number;
      try {
        declaredSize = inspect_chunk_header_len(new Uint8Array(hdrBuf), offset);
      } catch (err) {
        if (chunksDone === 0) {
          throw err;
        }
        ws.add_trailing_bytes(importId, remaining);
        break;
      }

      let chunkLen: number;
      if (declaredSize === 0) {
        chunkLen = remaining;
      } else if (declaredSize < HEADER_SIZE) {
        if (chunksDone === 0) {
          throw new Error(`Invalid JFR chunk size ${declaredSize} at offset ${offset}`);
        }
        ws.add_trailing_bytes(importId, remaining);
        break;
      } else {
        chunkLen = Math.min(declaredSize, remaining);
      }

      const chunkBuf = await file.slice(offset, offset + chunkLen).arrayBuffer();
      if (cancelledImports.has(importId)) {
        ws.cancel_import(importId);
        postCancelled(reqId);
        return;
      }

      ws.feed_chunk(importId, new Uint8Array(chunkBuf), offset);
      offset += chunkLen;
      chunksDone += 1;
      // Let pending cancellation messages run even after the final synchronous WASM chunk.
      await new Promise((resolve) => setTimeout(resolve, 0));

      post({
        type: 'import_progress',
        reqId,
        progress: { importId, fileName: file.name, bytesRead: offset, totalBytes, chunksDone },
      });
    }

    if (cancelledImports.has(importId)) {
      ws.cancel_import(importId);
      postCancelled(reqId);
      return;
    }

    const raw = ws.finish_import(importId, mappingBytes);
    const parsed = JSON.parse(raw) as OpenRecordingInfo;
    post({ type: 'response', reqId, ok: true, result: parsed });
  } catch (err) {
    ws.cancel_import(importId);
    post({ type: 'response', reqId, ok: false, error: parseErrorEnvelope(err, 'CORRUPT_INPUT') });
  } finally {
    cancelledImports.delete(importId);
    activeImport = null;
  }
}

self.onmessage = async (event: MessageEvent<WorkerCommand>) => {
  const cmd = event.data;
  if (cmd.type === 'cancel_import') {
    if (cmd.importId === activeImport) cancelledImports.add(cmd.importId);
    return;
  }
  try {
    if (cmd.type === 'import') {
      await handleImport(cmd.reqId, cmd.file, cmd.mappingBytes);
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
