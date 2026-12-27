import type {
  ErrorEnvelope,
  FileProgress,
  OpenRecordingInfo,
  RecordingRevision,
} from '../types/protocol';

interface PendingCall {
  resolve: (value: unknown) => void;
  reject: (err: ErrorEnvelope) => void;
  onProgress?: (p: FileProgress) => void;
}

export class ProfilerWorkerClient {
  private worker: Worker;
  private nextReqId = 1;
  private pending = new Map<number, PendingCall>();

  constructor() {
    this.worker = new Worker(new URL('./profiler.worker.ts', import.meta.url), {
      type: 'module',
    });
    this.worker.onmessage = (event: MessageEvent) => {
      const msg = event.data;
      if (msg.type === 'file_progress') {
        const entry = this.pending.get(msg.reqId);
        entry?.onProgress?.(msg.progress as FileProgress);
        return;
      }
      if (msg.type === 'response') {
        const entry = this.pending.get(msg.reqId);
        if (!entry) return;
        this.pending.delete(msg.reqId);
        if (msg.ok) {
          entry.resolve(msg.result);
        } else {
          entry.reject(
            (msg.error as ErrorEnvelope) || {
              schemaVersion: 1,
              code: 'INTERNAL_ERROR',
              message: 'Unknown worker error',
              retryable: false,
            },
          );
        }
      }
    };
    this.worker.onerror = (ev) => {
      const err: ErrorEnvelope = {
        schemaVersion: 1,
        code: 'WORKER_CRASH',
        message: ev.message || 'Profiler Web Worker error',
        retryable: true,
      };
      for (const entry of this.pending.values()) {
        entry.reject(err);
      }
      this.pending.clear();
    };
  }

  example(): Promise<OpenRecordingInfo> {
    const reqId = this.nextReqId++;
    return new Promise((resolve, reject) => {
      this.pending.set(reqId, { resolve: (value) => resolve(value as OpenRecordingInfo), reject });
      this.worker.postMessage({ type: 'example', reqId });
    });
  }

  importFile(
    file: File,
    mappingBytes?: Uint8Array,
    onProgress?: (p: FileProgress) => void,
  ): Promise<OpenRecordingInfo> {
    const reqId = this.nextReqId++;
    return new Promise((resolve, reject) => {
      this.pending.set(reqId, {
        resolve: (v) => resolve(v as OpenRecordingInfo),
        reject,
        onProgress,
      });
      this.worker.postMessage({ type: 'import', reqId, file, mappingBytes });
    });
  }

  exportFile(recordingId: string, onProgress: (p: FileProgress) => void): Promise<Blob> {
    const reqId = this.nextReqId++;
    return new Promise((resolve, reject) => {
      this.pending.set(reqId, {
        resolve: (v) => resolve(v as Blob),
        reject,
        onProgress,
      });
      this.worker.postMessage({ type: 'export', reqId, recordingId });
    });
  }

  cancelTransfer(reqId: number): void {
    this.worker.postMessage({ type: 'cancel_transfer', reqId });
  }

  applyMapping(recordingId: string, mappingBytes?: Uint8Array): Promise<RecordingRevision> {
    const reqId = this.nextReqId++;
    return new Promise((resolve, reject) => {
      this.pending.set(reqId, {
        resolve: (v) => resolve(v as RecordingRevision),
        reject,
      });
      this.worker.postMessage({ type: 'apply_mapping', reqId, recordingId, mappingBytes });
    });
  }

  closeRecording(recordingId: string): Promise<{ removed: boolean }> {
    const reqId = this.nextReqId++;
    return new Promise((resolve, reject) => {
      this.pending.set(reqId, {
        resolve: (v) => resolve(v as { removed: boolean }),
        reject,
      });
      this.worker.postMessage({ type: 'close', reqId, recordingId });
    });
  }

  query<T>(tool: string, args: Record<string, unknown>): Promise<T> {
    const reqId = this.nextReqId++;
    return new Promise((resolve, reject) => {
      this.pending.set(reqId, {
        resolve: (v) => resolve(v as T),
        reject,
      });
      this.worker.postMessage({ type: 'query', reqId, tool, args });
    });
  }

  dispose(): void {
    this.worker.terminate();
    this.pending.clear();
  }
}
