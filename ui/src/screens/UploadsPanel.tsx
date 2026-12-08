import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState, useSyncExternalStore, type DragEvent, type ReactNode } from 'react';
import { api } from '../api/client';
import { keys, useUploadList } from '../api/queries';
import type { LinkResolution, UploadInfo } from '../api/types';
import { Button } from '../components/Button';
import { CloseIcon, FolderIcon, PauseIcon, PlayIcon, TrashIcon, UploadIcon } from '../components/Icons';
import { ProgressBar } from '../components/ProgressBar';
import { useToast } from '../components/Toast';
import { formatBytes, formatSpeed } from '../lib/format';
import { originLabel, reviewName, waiting } from '../lib/uploadReview';
import { uploads, type UploadItem } from '../lib/uploads';
import { LinkDialog } from './LinkDialog';
import s from './UploadsPanel.module.css';

/** Videos, subtitles and archives: what HoS can place. The picker still allows any file. */
const ACCEPT = 'video/*,.mkv,.mp4,.m4v,.avi,.mov,.ts,.m2ts,.webm,.srt,.ass,.ssa,.sub,.vtt,.rar,.7z,.zip,.001';

export const useUploads = () => useSyncExternalStore(uploads.subscribe, uploads.snapshot);

/** "Upload" button: opens the file picker and starts uploading what is picked. */
export function UploadButton() {
  const input = useRef<HTMLInputElement>(null);
  return (
    <>
      <input ref={input} type="file" multiple accept={ACCEPT} hidden data-testid="upload-input"
        onChange={(e) => {
          const files = Array.from(e.target.files ?? []);
          if (files.length) uploads.add(files);
          e.target.value = '';
        }} />
      <Button id="upload-button" variant="outline" size="md" icon={<UploadIcon size={15} />}
        onClick={() => input.current?.click()}>Upload</Button>
    </>
  );
}

/** Wraps a screen: files dropped anywhere on it are uploaded. */
export function FileDropZone({ children, className }: { children: ReactNode; className?: string }) {
  const [over, setOver] = useState(false);
  const depth = useRef(0);
  const hasFiles = (e: DragEvent) => Array.from(e.dataTransfer.types).includes('Files');
  return (
    <div className={`${s.drop} ${className ?? ''}`}
      onDragEnter={(e) => { if (hasFiles(e)) { depth.current++; setOver(true); } }}
      onDragLeave={() => { depth.current = Math.max(0, depth.current - 1); if (depth.current === 0) setOver(false); }}
      onDragOver={(e) => { if (hasFiles(e)) e.preventDefault(); }}
      onDrop={(e) => {
        if (!hasFiles(e)) return;
        e.preventDefault();
        depth.current = 0;
        setOver(false);
        const files = Array.from(e.dataTransfer.files);
        if (files.length) uploads.add(files);
      }}>
      {children}
      {over && <div className={s.overlay} data-testid="upload-drop-overlay"><UploadIcon size={28} />Drop to upload</div>}
    </div>
  );
}

/**
 * Uploads on the Downloads screen: files going up from this browser, then the files waiting to be
 * placed (uploads and the drop folder). When a batch finishes, its review opens by itself.
 */
export function UploadsPanel() {
  const items = useUploads();
  const list = useUploadList();
  const qc = useQueryClient();
  const { toast } = useToast();
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [review, setReview] = useState<LinkResolution | null>(null);
  const [opening, setOpening] = useState(false);

  const ready = waiting(list.data);

  const openReview = async (files: Pick<UploadInfo, 'url' | 'fileName' | 'folders'>[]) => {
    setOpening(true);
    try {
      setReview(await api.resolveLinks(files.map((f) => f.url), reviewName(files)));
    } catch (e) {
      toast(`Cannot open the files: ${(e as Error).message}`, 'error');
    } finally {
      setOpening(false);
    }
  };

  // A batch is up: refresh the list and review it right away.
  useEffect(() => uploads.onBatchDone(async (_batch, ids) => {
    const fresh = await qc.fetchQuery({ queryKey: keys.uploads, queryFn: api.uploads });
    uploads.clearFinished();
    const files = fresh.filter((u) => ids.includes(u.id) && u.complete && !u.taskId);
    if (files.length) await openReview(files);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }), []);

  const remove = async (u: UploadInfo) => {
    try {
      await api.deleteUpload(u.id);
      await qc.invalidateQueries({ queryKey: keys.uploads });
    } catch (e) {
      toast((e as Error).message, 'error');
    }
  };

  const toggle = (url: string) => setSelected((x) => {
    const n = new Set(x);
    if (n.has(url)) n.delete(url); else n.add(url);
    return n;
  });
  const picked = ready.filter((u) => selected.has(u.url));

  if (items.length === 0 && ready.length === 0 && !review) return null;

  return (
    <section className={s.panel} aria-label="Uploads" data-testid="uploads-panel">
      {items.length > 0 && (
        <div className={s.block}>
          <h3 className={s.h3}>Uploading</h3>
          {items.map((i) => <UploadRow key={i.key} i={i} />)}
        </div>
      )}

      {ready.length > 0 && (
        <div className={s.block}>
          <div className={s.readyHead}>
            <h3 className={s.h3}>Ready to place <span className={s.count}>{ready.length}</span></h3>
            <Button size="sm" disabled={picked.length === 0} loading={opening} onClick={() => openReview(picked)}
              data-testid="uploads-place">
              {picked.length > 1 ? `Place ${picked.length} files` : 'Place'}
            </Button>
          </div>
          {ready.map((u) => (
            <div key={u.url} className={s.row} data-testid="upload-ready">
              <input type="checkbox" checked={selected.has(u.url)} onChange={() => toggle(u.url)}
                aria-label={`Select ${u.fileName}`} className={s.check} />
              <div className={s.name}>
                <span className={s.file} title={u.fileName}>{u.fileName}</span>
                <span className={s.meta}>
                  {u.origin === 'INBOX' && <FolderIcon size={12} />}
                  {originLabel(u)}{u.folders.length ? ` · ${u.folders.join(' / ')}` : ''} · {formatBytes(u.size)}
                </span>
                {u.error && <span className={s.error}>Not placed: {u.error}</span>}
              </div>
              {u.origin === 'UPLOAD' && (
                <Button variant="ghost" size="md" iconOnly icon={<TrashIcon size={15} />} title="Delete" aria-label={`Delete ${u.fileName}`}
                  onClick={() => remove(u)} />
              )}
            </div>
          ))}
        </div>
      )}

      {review && (
        <LinkDialog resolved={review} onClose={(queued) => {
          setReview(null);
          setSelected(new Set());
          void qc.invalidateQueries({ queryKey: keys.uploads });
          if (!queued) toast('The files stay under "Ready to place" until you place them', 'contrast');
        }} />
      )}
    </section>
  );
}

function UploadRow({ i }: { i: UploadItem }) {
  const pct = i.size > 0 ? Math.floor((i.sent * 100) / i.size) : 100;
  return (
    <div className={s.row} data-testid="upload-progress" data-status={i.status}>
      <div className={s.name}>
        <span className={s.file} title={i.name}>{i.name}</span>
        <ProgressBar value={pct} color={i.status === 'error' ? 'var(--error)' : 'var(--brand)'} />
        <span className={s.meta}>
          {i.status === 'error' ? <span className={s.error}>{i.error}</span>
            : i.status === 'paused' ? `Paused at ${pct}%`
              : i.status === 'done' ? 'Uploaded'
                : `${pct}% of ${formatBytes(i.size)}${i.speed > 0 ? ` · ${formatSpeed(i.speed)}` : ''}${i.resumed ? ' · resumed' : ''}`}
        </span>
      </div>
      <div className={s.actions}>
        {i.status === 'uploading' && (
          <Button variant="ghost" size="md" iconOnly icon={<PauseIcon size={15} />} title="Pause" aria-label={`Pause ${i.name}`}
            onClick={() => uploads.pause(i.key)} />
        )}
        {(i.status === 'paused' || i.status === 'error') && (
          <Button variant="ghost" size="md" iconOnly icon={<PlayIcon size={15} />} title="Resume" aria-label={`Resume ${i.name}`}
            onClick={() => uploads.resume(i.key)} />
        )}
        {i.status !== 'done' && (
          <Button variant="ghost" size="md" iconOnly icon={<CloseIcon size={15} />} title="Cancel" aria-label={`Cancel ${i.name}`}
            onClick={() => uploads.cancel(i.key)} />
        )}
      </div>
    </div>
  );
}
