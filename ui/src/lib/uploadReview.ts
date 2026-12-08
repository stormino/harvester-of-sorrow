import type { UploadInfo } from '../api/types';

const VIDEO = /\.(mkv|mp4|m4v|avi|mov|wmv|ts|m2ts|mts|webm|mpg|mpeg|flv|ogv|3gp|vob|divx)$/i;

/** Files still waiting to be placed: complete, not taken by a task yet. */
export function waiting(list: UploadInfo[] | undefined): UploadInfo[] {
  return (list ?? []).filter((u) => u.complete && !u.taskId);
}

/**
 * Name for reviewing several files together; HoS guesses the title from it. Files from one folder of
 * the drop folder: that folder. Otherwise the first video's name without its extension.
 */
export function reviewName(files: Pick<UploadInfo, 'fileName' | 'folders'>[]): string | undefined {
  if (files.length === 0) return undefined;
  const folder = files[0].folders.join('/');
  if (folder && files.every((f) => f.folders.join('/') === folder)) return files[0].folders[files[0].folders.length - 1];
  const video = files.find((f) => VIDEO.test(f.fileName)) ?? files[0];
  return video.fileName.replace(/\.[^.]+$/, '');
}

/** "upload" for HoS uploads, "drop folder" for files that were copied into INBOX_PATH. */
export const originLabel = (u: Pick<UploadInfo, 'origin'>) => (u.origin === 'INBOX' ? 'drop folder' : 'upload');
