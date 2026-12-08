import type { UploadOptions } from 'tus-js-client';

/**
 * Files being uploaded from this browser (tus, through tus-js-client). Lives outside React so uploads
 * keep going while you switch tabs; components read it with `useUploads` (useSyncExternalStore).
 *
 * tus-js-client remembers unfinished uploads in localStorage (by file name, size and date), so
 * picking the same file again after a reload resumes it instead of starting over.
 */

export const UPLOAD_ENDPOINT = '/api/v1/uploads';
/** Under Cloudflare's 100 MB request limit, with room to spare. */
export const CHUNK_SIZE = 50 * 1024 * 1024;
const RETRY_DELAYS = [0, 1000, 3000, 5000, 10_000, 20_000, 30_000];

export type UploadStatus = 'uploading' | 'paused' | 'done' | 'error';

export interface UploadItem {
  key: string;
  /** Files picked together: reviewed together once all of them are up. */
  batch: string;
  name: string;
  size: number;
  sent: number;
  status: UploadStatus;
  /** Bytes per second, smoothed. */
  speed: number;
  /** Server id once the upload exists there. */
  uploadId?: string;
  error?: string;
  resumed?: boolean;
}

/** The part of a tus upload the manager uses (a fake in tests). */
export interface TusLike {
  url: string | null;
  start(): void;
  abort(terminate?: boolean): Promise<void>;
  findPreviousUploads(): Promise<{ uploadUrl: string | null }[]>;
  resumeFromPreviousUpload(prev: never): void;
}

export type TusFactory = (file: File, options: UploadOptions) => Promise<TusLike>;

/** tus-js-client is loaded with the first upload, not with the app. */
const defaultFactory: TusFactory = async (file, options) => {
  const { Upload } = await import('tus-js-client');
  return new Upload(file, options) as unknown as TusLike;
};

/** Upload id from its URL (".../api/v1/uploads/<id>"). */
export function uploadIdFromUrl(url: string | null | undefined): string | undefined {
  if (!url) return undefined;
  const id = url.replace(/[?#].*$/, '').replace(/\/+$/, '').split('/').pop();
  return id || undefined;
}

/** Exponential smoothing of the transfer speed (bytes/s); restarts after a pause. */
export function nextSpeed(prev: number, bytes: number, ms: number): number {
  if (ms <= 0 || bytes < 0) return prev;
  const now = (bytes * 1000) / ms;
  return prev > 0 ? prev * 0.7 + now * 0.3 : now;
}

/** Overall progress of a list of uploads, 0..1. */
export function overall(items: UploadItem[]): number {
  const size = items.reduce((n, i) => n + i.size, 0);
  return size > 0 ? items.reduce((n, i) => n + Math.min(i.sent, i.size), 0) / size : items.length ? 1 : 0;
}

type Listener = () => void;
type BatchListener = (batch: string, uploadIds: string[]) => void;

export class UploadManager {
  private items: UploadItem[] = [];
  private tus = new Map<string, TusLike>();
  private last = new Map<string, { at: number; sent: number }>();
  private listeners = new Set<Listener>();
  private batchListeners = new Set<BatchListener>();
  private seq = 0;

  constructor(private readonly factory: TusFactory = defaultFactory, private readonly now = () => Date.now()) {}

  subscribe = (l: Listener) => {
    this.listeners.add(l);
    return () => { this.listeners.delete(l); };
  };

  snapshot = () => this.items;

  /** Called once every file of a batch is up (with their server ids; failed ones are left out). */
  onBatchDone(l: BatchListener) {
    this.batchListeners.add(l);
    return () => { this.batchListeners.delete(l); };
  }

  /** Starts uploading `files` as one batch; returns its id. */
  add(files: File[]): string {
    const batch = `b${++this.seq}`;
    for (const file of files) {
      const key = `${batch}-${++this.seq}`;
      this.items = [...this.items, { key, batch, name: file.name, size: file.size, sent: 0, status: 'uploading', speed: 0 }];
      let upload: TusLike | undefined;
      const options: UploadOptions = {
        endpoint: UPLOAD_ENDPOINT,
        chunkSize: CHUNK_SIZE,
        retryDelays: RETRY_DELAYS,
        metadata: { filename: file.name, filetype: file.type },
        storeFingerprintForResuming: true,
        removeFingerprintOnSuccess: true,
        onUploadUrlAvailable: () => this.patch(key, { uploadId: uploadIdFromUrl(upload?.url) }),
        onProgress: (sent) => this.progress(key, sent),
        onSuccess: () => {
          this.patch(key, { status: 'done', sent: file.size, speed: 0, uploadId: uploadIdFromUrl(upload?.url) });
          this.checkBatch(batch);
        },
        onError: (e) => {
          this.patch(key, { status: 'error', speed: 0, error: shortError(e) });
          this.checkBatch(batch);
        },
      };
      void this.factory(file, options).then((u) => {
        upload = u;
        if (!this.find(key)) return; // cancelled while loading
        this.tus.set(key, u);
        return this.begin(key, u);
      }, (e: Error) => this.patch(key, { status: 'error', error: `Cannot start the upload: ${e.message}` }));
    }
    this.emit();
    return batch;
  }

  pause(key: string) {
    const u = this.tus.get(key);
    if (!u || this.find(key)?.status !== 'uploading') return;
    void u.abort(false);
    this.patch(key, { status: 'paused', speed: 0 });
  }

  resume(key: string) {
    const u = this.tus.get(key);
    const item = this.find(key);
    if (!u || !item || (item.status !== 'paused' && item.status !== 'error')) return;
    this.patch(key, { status: 'uploading', error: undefined });
    this.last.delete(key);
    void this.begin(key, u);
  }

  /** Stops and deletes the upload on the server (unless it finished: then it only leaves the list). */
  cancel(key: string) {
    const u = this.tus.get(key);
    const item = this.find(key);
    if (!item) return;
    if (u && item.status !== 'done') void u.abort(true).catch(() => undefined);
    this.tus.delete(key);
    this.last.delete(key);
    this.items = this.items.filter((i) => i.key !== key);
    this.emit();
    this.checkBatch(item.batch);
  }

  /** Removes finished (or failed) uploads from the list. */
  clearFinished() {
    const gone = this.items.filter((i) => i.status === 'done');
    gone.forEach((i) => this.tus.delete(i.key));
    this.items = this.items.filter((i) => i.status !== 'done');
    this.emit();
  }

  private async begin(key: string, upload: TusLike) {
    try {
      const previous = await upload.findPreviousUploads();
      if (previous.length > 0) {
        upload.resumeFromPreviousUpload(previous[0] as never);
        this.patch(key, { resumed: true });
      }
    } catch {
      // no stored uploads: start over
    }
    if (this.find(key)?.status === 'uploading') upload.start();
  }

  private progress(key: string, sent: number) {
    const now = this.now();
    const prev = this.last.get(key);
    const item = this.find(key);
    if (!item) return;
    const speed = prev ? nextSpeed(item.speed, sent - prev.sent, now - prev.at) : item.speed;
    this.last.set(key, { at: now, sent });
    this.patch(key, { sent, speed });
  }

  private checkBatch(batch: string) {
    const items = this.items.filter((i) => i.batch === batch);
    if (items.length === 0 || items.some((i) => i.status === 'uploading' || i.status === 'paused')) return;
    const ids = items.filter((i) => i.status === 'done' && i.uploadId).map((i) => i.uploadId!);
    if (ids.length > 0) this.batchListeners.forEach((l) => l(batch, ids));
  }

  private find(key: string) {
    return this.items.find((i) => i.key === key);
  }

  private patch(key: string, p: Partial<UploadItem>) {
    this.items = this.items.map((i) => (i.key === key ? { ...i, ...p } : i));
    this.emit();
  }

  private emit() {
    this.listeners.forEach((l) => l());
  }
}

function shortError(e: Error): string {
  const m = e.message ?? String(e);
  const detail = /response text: (.*?)(?:, request id|$)/.exec(m)?.[1];
  const status = /response code: (\d+)/.exec(m)?.[1];
  if (status === '507') return 'Not enough free space on the server';
  if (status === '413') return 'The file is too large';
  if (status === '401' || status === '403') return 'Not allowed: log in again';
  if (/failed to upload chunk|network|xhr/i.test(m) && !status) return 'Connection lost: press resume to continue';
  return detail?.trim() || m;
}

/** The one manager of this browser tab. */
export const uploads = new UploadManager();
