import { describe, expect, it, vi } from 'vitest';
import type { UploadOptions } from 'tus-js-client';
import { nextSpeed, overall, uploadIdFromUrl, UploadManager, type TusLike, type UploadItem } from './uploads';

/** A tus upload driven by the test. */
class FakeTus implements TusLike {
  url: string | null = null;
  started = 0;
  aborted: boolean[] = [];
  resumedFrom: unknown = null;
  constructor(readonly file: File, readonly options: UploadOptions, readonly previous: { uploadUrl: string | null }[] = []) {}
  start() { this.started++; }
  abort(terminate?: boolean) { this.aborted.push(!!terminate); return Promise.resolve(); }
  findPreviousUploads() { return Promise.resolve(this.previous); }
  resumeFromPreviousUpload(prev: never) { this.resumedFrom = prev; }
  created(id: string) { this.url = `/api/v1/uploads/${id}`; this.options.onUploadUrlAvailable?.(); }
  progress(sent: number) { this.options.onProgress?.(sent, this.file.size); }
  succeed() { this.options.onSuccess?.({ lastResponse: {} as never }); }
  fail(message: string) { this.options.onError?.(new Error(message)); }
}

function setup(previous: { uploadUrl: string | null }[] = []) {
  const made: FakeTus[] = [];
  let now = 0;
  const m = new UploadManager((file, options) => {
    const t = new FakeTus(file, options, previous);
    made.push(t);
    return Promise.resolve(t);
  }, () => now);
  return { m, made, tick: (ms: number) => { now += ms; } };
}

const file = (name: string, size: number) => new File([new Uint8Array(size)], name, { type: 'video/x-matroska' });
const flush = () => new Promise((r) => setTimeout(r, 0));
const item = (m: UploadManager, i = 0): UploadItem => m.snapshot()[i];

describe('uploadIdFromUrl', () => {
  it('takes the last path segment', () => {
    expect(uploadIdFromUrl('https://h/api/v1/uploads/abc-1')).toBe('abc-1');
    expect(uploadIdFromUrl('/api/v1/uploads/abc-1/')).toBe('abc-1');
    expect(uploadIdFromUrl('/api/v1/uploads/abc?x=1')).toBe('abc');
    expect(uploadIdFromUrl(null)).toBeUndefined();
  });
});

describe('nextSpeed and overall', () => {
  it('smooths the speed', () => {
    expect(nextSpeed(0, 1000, 1000)).toBe(1000);
    expect(nextSpeed(1000, 2000, 1000)).toBeCloseTo(1300);
    expect(nextSpeed(500, 10, 0)).toBe(500);
  });
  it('weighs progress by size', () => {
    const base = { batch: 'b', name: 'x', status: 'uploading', speed: 0 } as const;
    expect(overall([{ ...base, key: '1', size: 100, sent: 100 }, { ...base, key: '2', size: 300, sent: 0 }])).toBe(0.25);
    expect(overall([])).toBe(0);
  });
});

describe('UploadManager', () => {
  it('uploads in 50 MB chunks with the file name, tracks progress and reports the finished batch', async () => {
    const { m, made, tick } = setup();
    const done = vi.fn();
    m.onBatchDone(done);
    m.add([file('Heat.1995.mkv', 1000), file('Heat.1995.ita.srt', 10)]);
    await flush();
    expect(made).toHaveLength(2);
    expect(made[0].options.chunkSize).toBe(50 * 1024 * 1024);
    expect(made[0].options.endpoint).toBe('/api/v1/uploads');
    expect(made[0].options.metadata?.filename).toBe('Heat.1995.mkv');
    expect(made.every((t) => t.started === 1)).toBe(true);

    made[0].created('id-1');
    expect(item(m).uploadId).toBe('id-1');
    made[0].progress(0);
    tick(1000);
    made[0].progress(500);
    expect(item(m).sent).toBe(500);
    expect(item(m).speed).toBe(500);

    made[0].succeed();
    expect(item(m).status).toBe('done');
    expect(done).not.toHaveBeenCalled();
    made[1].created('id-2');
    made[1].succeed();
    expect(done).toHaveBeenCalledWith(item(m).batch, ['id-1', 'id-2']);
  });

  it('a failed file does not hold up the rest of its batch', async () => {
    const { m, made } = setup();
    const done = vi.fn();
    m.onBatchDone(done);
    m.add([file('a.mkv', 10), file('b.mkv', 10)]);
    await flush();
    made[0].created('a');
    made[0].succeed();
    made[1].fail('tus: unexpected response while creating upload, originated from request (method: POST, url: /api/v1/uploads, response code: 507, response text: Not enough free space, request id: n/a)');
    expect(item(m, 1).status).toBe('error');
    expect(item(m, 1).error).toBe('Not enough free space on the server');
    expect(done).toHaveBeenCalledWith(expect.any(String), ['a']);
  });

  it('pause keeps the upload on the server, cancel deletes it', async () => {
    const { m, made } = setup();
    m.add([file('a.mkv', 10)]);
    await flush();
    const key = item(m).key;
    m.pause(key);
    expect(made[0].aborted).toEqual([false]);
    expect(item(m).status).toBe('paused');
    m.resume(key);
    await flush();
    expect(made[0].started).toBe(2);
    expect(item(m).status).toBe('uploading');
    m.cancel(key);
    expect(made[0].aborted).toEqual([false, true]);
    expect(m.snapshot()).toHaveLength(0);
  });

  it('picks up an upload this browser started before', async () => {
    const { m, made } = setup([{ uploadUrl: '/api/v1/uploads/old' }]);
    m.add([file('a.mkv', 10)]);
    await flush();
    expect(made[0].resumedFrom).toEqual({ uploadUrl: '/api/v1/uploads/old' });
    expect(item(m).resumed).toBe(true);
    expect(made[0].started).toBe(1);
  });

  it('clearFinished leaves the others', async () => {
    const { m, made } = setup();
    m.add([file('a.mkv', 10), file('b.mkv', 10)]);
    await flush();
    made[0].created('a');
    made[0].succeed();
    m.clearFinished();
    expect(m.snapshot().map((i) => i.name)).toEqual(['b.mkv']);
  });
});
