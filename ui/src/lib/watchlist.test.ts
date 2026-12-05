import { describe, expect, it } from 'vitest';
import type { SearchResult, WatchlistItem, XdccTitle } from '../api/types';
import { savedAgo } from '../screens/WatchlistScreen';
import { mergeTitles } from './titles';
import { groupFromItem, isPending, placeholderItem, requestFromGroup, searchHref, sortWatchlist, whereAvailable } from './watchlist';

const vixsrc: SearchResult = {
  source: 'VIXSRC', contentType: 'MOVIE', title: 'Perfect Days', year: 2023, tmdbId: 976893,
  overview: 'Hirayama is content with his life.', rating: 7.8, posterUrl: 'p.jpg', seasons: [],
  sourceRef: '{"type":"VIXSRC","tmdbId":976893}', externalUrl: 'https://www.themoviedb.org/movie/976893',
};

const xdccTitle = (title: string, year: number, tmdbId?: number): XdccTitle => ({
  title, year, tmdbId, contentType: 'MOVIE', relevance: 3,
  releases: [{ label: `${title}.${year}.iTA.1080p.mkv`, packs: [] }],
} as unknown as XdccTitle);

describe('watchlist', () => {
  it('saves what the search page shows and reopens it with the same key', () => {
    const [group] = mergeTitles([vixsrc], [], 'perfect days');
    const req = requestFromGroup(group);
    expect(req).toMatchObject({ titleKey: 'MOVIE:976893', title: 'Perfect Days', tmdbId: 976893, streams: [vixsrc] });

    const item = { ...req, id: '1', createdAt: '2026-11-20T10:00:00' } as WatchlistItem;
    const reopened = groupFromItem(item);
    expect(reopened.key).toBe(group.key);
    expect(reopened.streams).toEqual([vixsrc]);
    expect(reopened.xdcc).toEqual([]);
  });

  it('adds the XDCC releases found now, and only those of the same title', () => {
    const item = { ...requestFromGroup(mergeTitles([vixsrc], [], '')[0]), id: '1', createdAt: '' } as WatchlistItem;
    const g = groupFromItem(item, [xdccTitle('Perfect Days', 2023, 976893), xdccTitle('Perfect Days', 1996)]);
    expect(g.xdcc).toHaveLength(1);
    expect(g.xdcc[0].label).toContain('2023');
    expect(g.title).toBe('Perfect Days');
  });

  it('shows where a title saved without streams can be downloaded now', () => {
    // Saved from search before the VixSrc results had arrived: XDCC only, no plot
    const item = { titleKey: 'MOVIE:976893', contentType: 'MOVIE', tmdbId: 976893, title: 'Perfect Days', year: 2023,
      streams: [], id: '1', createdAt: '' } as unknown as WatchlistItem;
    expect(groupFromItem(item).streams).toEqual([]);
    const now = groupFromItem(item, [], [vixsrc]);
    expect(now.streams).toEqual([vixsrc]);
    expect(now.overview).toBe(vixsrc.overview);
    expect(requestFromGroup(now)).toMatchObject({ titleKey: 'MOVIE:976893', streams: [vixsrc] });
  });

  it('says how long ago a title was saved', () => {
    const now = new Date('2026-11-20T12:00:00');
    expect(savedAgo('2026-11-20T08:00:00', now)).toBe('today');
    expect(savedAgo('2026-11-19T08:00:00', now)).toBe('yesterday');
    expect(savedAgo('2026-11-15T12:00:00', now)).toBe('5 days ago');
    expect(savedAgo('2026-10-30T12:00:00', now)).toBe('3 weeks ago');
    expect(savedAgo('2026-06-20T12:00:00', now)).toBe('5 months ago');
  });

  it('saves a title no source has as waiting, with its other names', () => {
    const pending = { ...vixsrc, title: "If I Don't Come Back", originalTitle: 'Se domani non torno', localTitle: 'Se domani non torno',
      tmdbId: 7, available: false, releaseDate: '2026-12-12' };
    const req = requestFromGroup(mergeTitles([pending], [], 'se domani')[0]);
    expect(req).toMatchObject({ available: false, releaseDate: '2026-12-12', names: ['Se domani non torno'], streams: [] });
    expect(requestFromGroup(mergeTitles([vixsrc], [], '')[0]).available).toBe(true);
  });

  it('sends a newly available title to the search page, by the name that found it', () => {
    const item = { title: "If I Don't Come Back", availableQuery: 'Se domani non torno' } as WatchlistItem;
    expect(searchHref(item)).toBe('/?q=Se+domani+non+torno');
    expect(searchHref({ ...item, availableQuery: undefined })).toBe("/?q=If+I+Don%27t+Come+Back");
    const a = { id: 'a', newlyAvailable: false } as WatchlistItem;
    const b = { id: 'b', newlyAvailable: true } as WatchlistItem;
    expect(sortWatchlist([a, b]).map((i) => i.id)).toEqual(['b', 'a']);
  });
  it('says a For you title with no source found is unknown, so the server looks it up', () => {
    const [found] = mergeTitles([vixsrc], [], '');
    const bare = { ...found, streams: [], xdcc: [] };
    expect(requestFromGroup(found, false).available).toBe(true);
    expect(requestFromGroup(bare).available).toBe(false); // the search page saw every source
    expect(requestFromGroup(bare, false).available).toBeUndefined();
  });

  it('shows a saved title straight away, before the server answers', () => {
    const req = requestFromGroup(mergeTitles([vixsrc], [], '')[0]);
    const p = placeholderItem(req, new Date('2026-12-05T10:00:00Z'));
    expect(isPending(p)).toBe(true);
    expect(p).toMatchObject({ titleKey: 'MOVIE:976893', waiting: false, createdAt: '2026-12-05T10:00:00.000Z' });
    expect(placeholderItem({ ...req, available: undefined })).toMatchObject({ waiting: true, checking: true });
  });

  it('lists where a saved title is: the saved search results, then what the checks found', () => {
    const item = { streams: [vixsrc], availableSources: ['VIXSRC', 'XDCC'] } as unknown as WatchlistItem;
    expect(whereAvailable(item)).toEqual(['VIXSRC', 'XDCC']);
    expect(whereAvailable({ ...item, streams: [], availableSources: [] })).toEqual([]);
  });
});
