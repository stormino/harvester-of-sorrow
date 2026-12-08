import { describe, expect, it } from 'vitest';
import type { UploadInfo } from '../api/types';
import { reviewName, waiting } from './uploadReview';

const u = (p: Partial<UploadInfo>): UploadInfo => ({
  id: 'x', url: 'upload:x', origin: 'UPLOAD', fileName: 'a.mkv', folders: [], size: 1, received: 1, complete: true,
  createdAt: '', updatedAt: '', ...p,
});

describe('uploadReview', () => {
  it('waiting = complete and not queued', () => {
    expect(waiting([u({ id: '1' }), u({ id: '2', complete: false }), u({ id: '3', taskId: 't' })]).map((x) => x.id))
      .toEqual(['1']);
    expect(waiting(undefined)).toEqual([]);
  });

  it('names a review after the shared folder, else the first video', () => {
    expect(reviewName([u({ fileName: 'e1.mkv', folders: ['Dark', 'Season 2'] }), u({ fileName: 'e2.mkv', folders: ['Dark', 'Season 2'] })]))
      .toBe('Season 2');
    expect(reviewName([u({ fileName: 'Heat.1995.ita.srt' }), u({ fileName: 'Heat.1995.1080p.mkv' })])).toBe('Heat.1995.1080p');
    expect(reviewName([u({ fileName: 'a.mkv', folders: ['X'] }), u({ fileName: 'b.mkv' })])).toBe('a');
    expect(reviewName([])).toBeUndefined();
  });
});
