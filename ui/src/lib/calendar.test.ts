import { describe, expect, it } from 'vitest';
import type { CalendarEntry } from '../api/types';
import { byDay, dayLabel, entryLine, episodeCode } from './calendar';

const today = new Date(2026, 11, 2, 10, 0);
const ep = (date: string, extra: Partial<CalendarEntry> = {}): CalendarEntry => ({
  date, kind: 'EPISODE', titleKey: 'TV:1', contentType: 'TV', tmdbId: 1, title: 'Silo', season: 2, episode: 6,
  monitored: true, onWatchlist: false, inLibrary: false, ...extra,
});

describe('calendar', () => {
  it('names the days', () => {
    expect(dayLabel('2026-12-02', today)).toBe('Today');
    expect(dayLabel('2026-12-03', today)).toBe('Tomorrow');
    expect(dayLabel('2026-12-01', today)).toBe('Yesterday');
    expect(dayLabel('2026-12-04', today)).toBe('Fri 4 Dec');
    expect(dayLabel('2027-01-08', today)).toBe('Fri 8 Jan 2027');
  });
  it('groups by day', () => {
    const days = byDay([ep('2026-12-01'), ep('2026-12-02'), ep('2026-12-02', { episode: 7 }), ep('2026-12-09')], today);
    expect(days.map((d) => [d.label, d.entries.length, d.past, d.today])).toEqual([
      ['Yesterday', 1, true, false], ['Today', 2, false, true], ['Wed 9 Dec', 1, false, false]]);
  });
  it('says what it is', () => {
    expect(episodeCode(ep('2026-12-02'))).toBe('S02E06');
    expect(entryLine(ep('2026-12-02', { episodeName: 'Six' }))).toBe('S02E06 · Six');
    expect(entryLine(ep('2026-12-02', { kind: 'CINEMA', season: undefined, episode: undefined }))).toBe('In cinemas');
  });
});
