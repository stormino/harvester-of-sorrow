import { describe, expect, it } from 'vitest';
import type { TitleAbout } from '../api/types';
import { aboutFacts, duration } from './about';

const base: TitleAbout = { genres: [], networks: [], countries: [], directors: [], writers: [], cast: [] };

describe('about', () => {
  it('writes lengths the way people say them', () => {
    expect(duration(136)).toBe('2 h 16 min');
    expect(duration(120)).toBe('2 h');
    expect(duration(59)).toBe('59 min');
  });

  it('lists a film\'s facts, leaving out what TMDB does not know', () => {
    const facts = aboutFacts({
      ...base, releaseDate: '1999-03-31', runtime: 136, status: 'Released', genres: ['Action', 'Science Fiction'],
      directors: ['Lana Wachowski', 'Lilly Wachowski'], countries: ['United States of America'],
      originalTitle: 'The Matrix', originalLanguage: 'English',
    }, 'MOVIE', 'The Matrix');
    expect(facts).toEqual([
      { label: 'Released', value: '31 Mar 1999' },
      { label: 'Runtime', value: '2 h 16 min' },
      { label: 'Genres', value: 'Action, Science Fiction' },
      { label: 'Directors', value: 'Lana Wachowski, Lilly Wachowski' },
      { label: 'Country', value: 'United States of America' },
      { label: 'Original', value: 'English' },
    ]);
  });

  it('gives a show its years, seasons and creators', () => {
    const facts = aboutFacts({
      ...base, releaseDate: '2014-10-28', lastAirDate: '2016-11-30', status: 'Ended', seasons: 2, episodes: 16, runtime: 59,
      directors: ['Harry Williams'], networks: ['BBC One'], originalTitle: 'La Missione', originalLanguage: 'Italian',
    }, 'TV', 'The Missing');
    expect(facts).toContainEqual({ label: 'Aired', value: '2014–2016 · Ended' });
    expect(facts).toContainEqual({ label: 'Length', value: '2 seasons · 16 episodes · 59 min each' });
    expect(facts).toContainEqual({ label: 'Created by', value: 'Harry Williams' });
    expect(facts).toContainEqual({ label: 'Original', value: '“La Missione” · Italian' });
    expect(aboutFacts({ ...base, releaseDate: '2022-04-01', status: 'Returning Series' }, 'TV', 'x')[0])
      .toEqual({ label: 'Aired', value: '2022– · Returning Series' });
  });
});
