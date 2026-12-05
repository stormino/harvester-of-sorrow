import { useMemo, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { RatingsProvider, useTitleRating } from '../api/ratings';
import type { WatchlistItem } from '../api/types';
import { Button } from '../components/Button';
import { BookmarkIcon, RetryIcon, SearchIcon, StarIcon } from '../components/Icons';
import { Tomato } from '../components/Tomato';
import { useWatchlist } from '../lib/useWatchlist';
import { notYetLabel } from '../lib/titles';
import { groupFromItem, searchHref, sortWatchlist } from '../lib/watchlist';
import { sourceName, whereSaved } from '../lib/where';
import { SaveButton, TrailerLink } from './TitleActions';
import { InfoPanel } from './InfoPanel';
import base from './Screen.module.css';
import s from './WatchlistScreen.module.css';

type TypeFilter = 'ALL' | 'MOVIE' | 'TV';

/** Titles saved for later: decide with the plot and the trailer, then find it on the search page to download. */
export function WatchlistScreen() {
  const [params, setParams] = useSearchParams();
  const type: TypeFilter = params.get('type') === 'MOVIE' || params.get('type') === 'TV' ? params.get('type') as TypeFilter : 'ALL';
  const openId = params.get('open');
  const watchlist = useWatchlist();
  const navigate = useNavigate();
  const items = useMemo(() => sortWatchlist(watchlist.items), [watchlist.items]);
  const waiting = items.filter((i) => i.waiting).length;
  const titleKeys = useMemo(() => items.map((i) => i.titleKey), [items]);
  const [checking, setChecking] = useState(false);

  const movies = items.filter((i) => i.contentType === 'MOVIE').length;
  const shows = items.length - movies;
  const shown = type === 'ALL' ? items : items.filter((i) => i.contentType === type);
  const open = openId ? items.find((i) => i.id === openId) : undefined;

  const update = (patch: Record<string, string | null>) => {
    const next = new URLSearchParams(params);
    for (const [k, v] of Object.entries(patch)) {
      if (v == null) next.delete(k);
      else next.set(k, v);
    }
    setParams(next);
  };

  return (
    <RatingsProvider keys={titleKeys}>
    <div className={base.screen}>
      <div className={s.head}>
        <h2 className={base.title}>Watchlist</h2>
        {items.length > 0 && (
          <span className={s.count}>{items.length} title{items.length > 1 ? 's' : ''} saved for later</span>
        )}
        <span className={s.spacer} />
        {waiting > 0 && (
          <Button variant="ghost" size="sm" icon={<RetryIcon size={14} />} disabled={checking}
            title="HoS looks for the titles no source had yet every morning; this looks now (can take a minute)"
            onClick={async () => { setChecking(true); await watchlist.check(); setChecking(false); }}>
            {checking ? 'Checking…' : `Check ${waiting} waiting now`}
          </Button>
        )}
        {movies > 0 && shows > 0 && (
          <div className={s.filter} role="radiogroup" aria-label="Show">
            {([['ALL', 'All', items.length], ['MOVIE', 'Films', movies], ['TV', 'Shows', shows]] as const).map(([v, label, n]) => (
              <button key={v} type="button" role="radio" aria-checked={type === v}
                className={`${s.filterOpt} ${type === v ? s.filterOn : ''}`}
                onClick={() => update({ type: v === 'ALL' ? null : v })}>
                {label} <span className={s.filterCount}>{n}</span>
              </button>
            ))}
          </div>
        )}
      </div>

      {watchlist.isLoading && <div className={base.empty}>Loading...</div>}
      {watchlist.error && <div className={base.empty}><span className={base.error}>Could not load the watchlist: {watchlist.error.message}</span></div>}
      {!watchlist.isLoading && !watchlist.error && items.length === 0 && (
        <div className={`${base.empty} ${s.empty}`}>
          <BookmarkIcon size={28} />
          <p>Nothing saved yet.</p>
          <p className={s.emptyDim}>Use the bookmark on a search result to save a title for later.</p>
        </div>
      )}

      <div className={s.grid} data-testid="watchlist">
        {shown.map((i) => (
          <Card key={i.id} item={i} onRemove={() => void watchlist.remove(i)}
            onOpen={() => {
              void watchlist.markSeen(i);
              update({ open: i.id });
            }}
            onFind={() => {
              void watchlist.markSeen(i);
              navigate(searchHref(i));
            }} />
        ))}
      </div>

      {open && <InfoPanel key={open.id} group={groupFromItem(open)} where={whereSaved(open)}
        onClose={() => update({ open: null })} onFind={() => navigate(searchHref(open))} />}
    </div>
    </RatingsProvider>
  );
}

function Card({ item, onOpen, onFind, onRemove }: {
  item: WatchlistItem; onOpen: () => void; onFind: () => void; onRemove: () => void;
}) {
  const isTV = item.contentType === 'TV';
  const tomato = useTitleRating(item.titleKey);
  return (
    // The whole card opens the title; the buttons inside do their own thing (they stop the click).
    <article className={`${s.card} ${isTV ? s.tv : ''}`} onClick={onOpen} data-testid="watchlist-card" data-title={item.title}>
      <div className={s.poster}>
        {item.posterUrl
          ? <img src={item.posterUrl} alt="" loading="lazy" referrerPolicy="no-referrer"
              onError={(e) => { e.currentTarget.style.display = 'none'; }} />
          : <span className={s.posterLabel}>{isTV ? 'tv' : 'film'}</span>}
      </div>
      <div className={s.info}>
        <div className={s.titleRow}>
          <h3 className={s.title}>
            <button type="button" className={s.titleBtn} onClick={(e) => { e.stopPropagation(); onOpen(); }}>{item.title}</button>
          </h3>
          <SaveButton saved title={item.title} onToggle={onRemove} className={s.remove} />
        </div>
        <div className={s.meta}>
          <span className={s.kind}>{isTV ? 'TV' : 'Film'}</span>
          {item.year && <span>{item.year}</span>}
          {item.rating != null && item.rating > 0 && <span className={s.rating}><StarIcon size={12} />{item.rating.toFixed(1)}</span>}
          <Tomato rating={tomato} />
          <span>saved {savedAgo(item.createdAt)}</span>
        </div>
        {item.newlyAvailable && (
          <div className={s.status}>
            <span className={s.available} data-testid="available-badge">Available for download</span>
            {item.availableSources.length > 0 && <span className={s.statusNote}>on {item.availableSources.map(sourceName).join(' · ')}</span>}
          </div>
        )}
        {item.waiting && (
          <div className={s.status}>
            <span className={s.waiting} data-testid="waiting-badge">{notYetLabel(item.releaseDate)}</span>
            <span className={s.statusNote}>checked daily</span>
          </div>
        )}
        {item.overview && <p className={s.overview}>{item.overview}</p>}
        <div className={s.fill} />
        <div className={s.actions}>
          <TrailerLink contentType={item.contentType} tmdbId={item.tmdbId} />
          {item.waiting
            ? <button type="button" className={`${s.download} ${s.secondary}`}
                onClick={(e) => { e.stopPropagation(); onOpen(); }}>Details</button>
            : <button type="button" className={s.download} onClick={(e) => { e.stopPropagation(); onFind(); }}>
                <SearchIcon size={14} />Find it</button>}
        </div>
      </div>
    </article>
  );
}

/** "today", "yesterday", "3 days ago", "2 weeks ago", "5 months ago". */
export function savedAgo(iso: string, now = new Date()): string {
  const days = Math.floor((now.getTime() - new Date(iso).getTime()) / 86_400_000);
  if (days <= 0) return 'today';
  if (days === 1) return 'yesterday';
  if (days < 14) return `${days} days ago`;
  if (days < 60) return `${Math.floor(days / 7)} weeks ago`;
  if (days < 730) return `${Math.floor(days / 30)} months ago`;
  return `${Math.floor(days / 365)} years ago`;
}
