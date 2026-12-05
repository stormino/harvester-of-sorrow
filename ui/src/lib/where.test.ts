import { describe, expect, it } from 'vitest';
import type { WatchlistItem } from '../api/types';
import { whereSaved, whereSuggested } from './where';

const saved = { streams: [], availableSources: [], waiting: false, checking: false } as unknown as WatchlistItem;

describe('where', () => {
  it('says what HoS knows about a saved title', () => {
    expect(whereSaved({ ...saved, checking: true, waiting: true })).toEqual({ kind: 'checking' });
    expect(whereSaved({ ...saved, waiting: true })).toEqual({ kind: 'waiting', label: 'Not available yet' });
    expect(whereSaved({ ...saved, availableSources: ['RAIPLAY'] })).toEqual({ kind: 'found', sources: ['RAIPLAY'] });
  });

  it('knows only VixSrc for a suggestion', () => {
    const today = new Date('2026-12-05T12:00:00');
    expect(whereSuggested(true)).toEqual({ kind: 'found', sources: ['VIXSRC'] });
    expect(whereSuggested(false, '2020-01-01', today)).toEqual({ kind: 'unknown', label: 'Not on VixSrc' });
    expect(whereSuggested(false, '2026-12-25', today)).toEqual({ kind: 'unknown', label: 'Out 25 Dec 2026' });
  });
});
