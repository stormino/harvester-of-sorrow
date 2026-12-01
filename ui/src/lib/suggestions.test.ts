import { describe, expect, it } from 'vitest';
import type { SuggestionItem, Suggestions } from '../api/types';
import { asWatchlistItem, basedOnLabel, featured, findItem, largePoster, listLabel, updatedAgo, without } from './suggestions';

const item = (key: string, title = key): SuggestionItem => ({
  titleKey: key, contentType: key.startsWith('TV') ? 'TV' : 'MOVIE', tmdbId: Number(key.split(':')[1]), title,
  votes: 100, reason: 'Because', tags: [], onVixSrc: false, liked: false,
});
const s: Suggestions = {
  computedAt: '2026-11-28T10:00:00Z', basedOn: {},
  rows: [
    { id: 'top', kind: 'TOP', title: 'Top', items: [item('TV:1'), item('MOVIE:2')] },
    { id: 'b', kind: 'BECAUSE', title: 'Because', items: [item('TV:3')] },
  ],
};

describe('suggestions', () => {
  it('says what they are based on', () => {
    expect(basedOnLabel({ watched: 42, favourite: 1, watchlist: 5, dismissed: 3 }))
      .toBe('Based on 42 watched · 1 favourite · 5 on your watchlist');
    expect(basedOnLabel({})).toBe('');
  });

  it('says how old they are', () => {
    const now = new Date('2026-11-28T13:30:00Z');
    expect(updatedAgo('2026-11-28T13:29:30Z', now)).toBe('just now');
    expect(updatedAgo('2026-11-28T13:00:00Z', now)).toBe('30 min ago');
    expect(updatedAgo('2026-11-28T10:00:00Z', now)).toBe('3 h ago');
    expect(updatedAgo('2026-11-27T10:00:00Z', now)).toBe('yesterday');
  });

  it('takes a title off and drops rows left empty', () => {
    const after = without(s, 'TV:3');
    expect(after.rows.map((r) => r.id)).toEqual(['top']);
    expect(findItem(after, 'MOVIE:2')?.title).toBe('MOVIE:2');
    expect(findItem(after, 'TV:3')).toBeUndefined();
  });

  it('opens as a title to look up, with its TMDB page', () => {
    const w = asWatchlistItem({ ...item('TV:95480', 'Slow Horses'), originalTitle: 'Slow Horses UK' });
    expect(w.titleKey).toBe('TV:95480');
    expect(w.externalUrl).toBe('https://www.themoviedb.org/tv/95480');
    expect(w.names).toEqual(['Slow Horses UK']);
    expect(w.streams).toEqual([]);
  });
});

describe('featured', () => {
  it('prefers top picks with a wide image', () => {
    const wide = { ...item('MOVIE:9'), backdropUrl: 'https://img/b9.jpg' };
    const rows = { ...s, rows: [{ ...s.rows[0], items: [item('TV:1'), wide] }, s.rows[1]] };
    expect(featured(rows).map((i) => i.titleKey)).toEqual(['MOVIE:9']);
  });
  it('falls back to posters, and to nothing', () => {
    const posters = { ...s, rows: [{ ...s.rows[0], items: [{ ...item('TV:1'), posterUrl: 'p' }, item('TV:2')] }] };
    expect(featured(posters).map((i) => i.titleKey)).toEqual(['TV:1']);
    expect(featured(undefined)).toEqual([]);
  });
});

describe('largePoster', () => {
  it('asks TMDB for a bigger poster', () => {
    expect(largePoster('https://image.tmdb.org/t/p/w342/a.jpg')).toBe('https://image.tmdb.org/t/p/w780/a.jpg');
    expect(largePoster(undefined)).toBeUndefined();
  });
});

describe('MDBList lists', () => {
  it('describes a list in one line', () => {
    expect(listLabel({ id: 1, name: 'Latest TV Shows', mediatype: 'show', items: 300, likes: 4029, owner: 'gary' }))
      .toBe('Shows · 300 titles · 4K likes · by gary');
    expect(listLabel({ id: 2, name: 'Mine', items: 1, likes: 0 })).toBe('Films and shows · 1 title');
    expect(listLabel({ id: 3, name: 'Big', mediatype: 'movie', items: 26380, likes: 1 })).toBe('Films · 26K titles · 1 like');
  });
});
