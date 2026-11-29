import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useRef, useState } from 'react';
import { useSearchParams } from 'react-router';
import { api } from '../api/client';
import type { SuggestionItem, SuggestionRow, SuggestionsView, SuggestionVerdict } from '../api/types';
import { Button } from '../components/Button';
import { ChevronIcon, CloseIcon, EyeIcon, InfoIcon, RetryIcon, SparkleIcon, StarIcon, ThumbUpIcon } from '../components/Icons';
import { useToast } from '../components/Toast';
import { asWatchlistItem, basedOnLabel, findItem, updatedAgo, without } from '../lib/suggestions';
import { useWatchlist } from '../lib/useWatchlist';
import { LookupPanel } from './LookupPanel';
import { SaveButton } from './TitleActions';
import base from './Screen.module.css';
import s from './DiscoverScreen.module.css';

const KEY = ['suggestions'] as const;
const JELLYFIN_HINT = 'hos-jellyfin-hint';

/** "For you": rows of titles picked from what the user watches, loves, saves and looks at. */
export function DiscoverScreen() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [params, setParams] = useSearchParams();
  const openKey = params.get('open');
  const view = useQuery({
    queryKey: KEY,
    queryFn: api.suggestions,
    staleTime: 5 * 60_000,
    // While a run is going, ask again until it is done
    refetchInterval: (q) => (q.state.data?.status === 'COMPUTING' ? 4000 : false),
  });
  const [hint, setHint] = useState(() => {
    try {
      return localStorage.getItem(JELLYFIN_HINT) !== 'off';
    } catch {
      return true;
    }
  });

  const data = view.data;
  const sug = data?.suggestions;
  const computing = data?.status === 'COMPUTING';
  const open = findItem(sug, openKey);
  const based = basedOnLabel(sug?.basedOn);

  const set = (v: SuggestionsView) => qc.setQueryData(KEY, v);
  const refresh = async () => {
    try {
      set(await api.refreshSuggestions());
    } catch (e) {
      toast(`Could not refresh: ${(e as Error).message}`, 'error');
    }
  };
  const verdict = async (i: SuggestionItem, v: SuggestionVerdict) => {
    const before = qc.getQueryData<SuggestionsView>(KEY);
    // Off the list at once; the server agrees a moment later
    if (before?.suggestions && v !== 'LIKE') set({ ...before, suggestions: without(before.suggestions, i.titleKey) });
    try {
      set(await api.suggestionFeedback(i.contentType, i.tmdbId, v, i.title));
      const msg = v === 'LIKE' ? `More like ${i.title}, from the next refresh`
        : v === 'SEEN' ? `${i.title}: marked as seen` : `${i.title}: not for you`;
      toast(msg, 'contrast', {
        action: {
          label: 'Undo', onClick: async () => {
            try {
              await api.undoSuggestionFeedback(i.contentType, i.tmdbId);
              if (before) set(before); // what it looked like before, with the title back
            } catch (e) {
              toast((e as Error).message, 'error');
            }
          },
        },
      });
    } catch (e) {
      if (before) set(before);
      toast(`Could not save that: ${(e as Error).message}`, 'error');
    }
  };
  const openItem = (i: SuggestionItem) => {
    const next = new URLSearchParams(params);
    next.set('open', i.titleKey);
    setParams(next);
    void api.recordOpen(i.contentType, i.tmdbId, i.title).catch(() => undefined);
  };
  const close = () => {
    const next = new URLSearchParams(params);
    next.delete('open');
    setParams(next);
  };

  return (
    <div className={base.screen}>
      <div className={s.head}>
        <div className={s.headText}>
          <h2 className={base.title}>For you</h2>
          {based && <p className={s.based}>{based}</p>}
        </div>
        <span className={s.spacer} />
        {sug && !computing && <span className={s.updated}>Updated {updatedAgo(sug.computedAt)}</span>}
        {data?.status !== 'UNAVAILABLE' && (
          <Button variant="ghost" size="sm" icon={<RetryIcon size={14} />} disabled={computing || view.isLoading}
            title="Works your suggestions out again (they also refresh every night)" onClick={() => void refresh()}>
            {computing ? 'Thinking…' : 'Refresh'}
          </Button>
        )}
      </div>

      {data && !data.jellyfin && hint && data.status !== 'UNAVAILABLE' && (
        <div className={s.hint} role="note">
          <InfoIcon size={16} />
          <span>
            Connect Jellyfin for much better picks: HoS then learns from what you actually watch and love.
            Set <code>JELLYFIN_URL</code> and <code>JELLYFIN_API_KEY</code>.
          </span>
          <Button variant="ghost" size="sm" iconOnly icon={<CloseIcon size={14} />} aria-label="Hide"
            onClick={() => {
              setHint(false);
              try { localStorage.setItem(JELLYFIN_HINT, 'off'); } catch { /* ignore */ }
            }} />
        </div>
      )}
      {data?.message && data.status !== 'UNAVAILABLE' && <p className={s.warn}>{data.message}</p>}

      {view.isLoading && <Skeleton />}
      {view.error && <div className={base.empty}><span className={base.error}>Could not load suggestions: {view.error.message}</span></div>}
      {data?.status === 'UNAVAILABLE' && <div className={base.empty}>{data.message}</div>}
      {computing && !sug && (
        <>
          <p className={s.thinking}><SparkleIcon size={16} /> Getting to know your taste… the first time takes a minute.</p>
          <Skeleton />
        </>
      )}
      {data?.status === 'EMPTY' && (
        <div className={`${base.empty} ${s.empty}`}>
          <SparkleIcon size={28} />
          <p>Nothing to go on yet.</p>
          <p className={s.emptyDim}>Save titles to your watchlist, open a few from Search{data.jellyfin ? '' : ', or connect Jellyfin'}, then refresh.</p>
        </div>
      )}

      {sug?.rows.map((r) => <Row key={r.id} row={r} onOpen={openItem} onVerdict={verdict} />)}

      {open && <LookupPanel key={open.titleKey} item={asWatchlistItem(open)} onClose={close} />}
    </div>
  );
}

function Row({ row, onOpen, onVerdict }: {
  row: SuggestionRow; onOpen: (i: SuggestionItem) => void; onVerdict: (i: SuggestionItem, v: SuggestionVerdict) => void;
}) {
  const strip = useRef<HTMLDivElement>(null);
  const scroll = (dir: number) => strip.current?.scrollBy({ left: dir * strip.current.clientWidth * 0.85, behavior: 'smooth' });
  return (
    <section className={s.row} data-testid="suggestion-row" data-kind={row.kind}>
      <div className={s.rowHead}>
        <div className={s.rowText}>
          <h3 className={s.rowTitle}>{row.title}</h3>
          {row.subtitle && <p className={s.rowSub}>{row.subtitle}</p>}
        </div>
        <div className={s.arrows}>
          <Button variant="ghost" size="sm" iconOnly icon={<ChevronIcon size={16} style={{ transform: 'rotate(180deg)' }} />}
            aria-label="Scroll left" onClick={() => scroll(-1)} />
          <Button variant="ghost" size="sm" iconOnly icon={<ChevronIcon size={16} />}
            aria-label="Scroll right" onClick={() => scroll(1)} />
        </div>
      </div>
      <div className={s.strip} ref={strip}>
        {row.items.map((i) => <Card key={i.titleKey} item={i} onOpen={() => onOpen(i)} onVerdict={(v) => onVerdict(i, v)} />)}
      </div>
    </section>
  );
}

function Card({ item, onOpen, onVerdict }: {
  item: SuggestionItem; onOpen: () => void; onVerdict: (v: SuggestionVerdict) => void;
}) {
  const watchlist = useWatchlist();
  const saved = watchlist.saved(item.titleKey);
  const isTV = item.contentType === 'TV';
  const stop = (f: () => void) => (e: React.MouseEvent) => { e.stopPropagation(); f(); };
  return (
    // The whole card opens the title; the buttons inside do their own thing
    <article className={`${s.card} ${isTV ? s.tv : ''}`} onClick={onOpen} data-testid="suggestion-card" data-title={item.title}>
      <div className={s.poster}>
        {item.posterUrl
          ? <img src={item.posterUrl} alt="" loading="lazy" referrerPolicy="no-referrer"
              onError={(e) => { e.currentTarget.style.display = 'none'; }} />
          : <span className={s.posterLabel}>{isTV ? 'tv' : 'film'}</span>}
        <span className={s.kind}>{isTV ? 'TV' : 'Film'}</span>
        {item.onVixSrc && <span className={s.ready} title="VixSrc has it: ready to download">Ready</span>}
        <SaveButton saved={!!saved} title={item.title} className={s.save} size={16}
          onToggle={() => {
            void watchlist.toggle({
              key: item.titleKey, title: item.title, year: item.year, contentType: item.contentType, tmdbId: item.tmdbId,
              posterUrl: item.posterUrl, overview: item.overview, rating: item.rating, streams: [], xdcc: [],
              xdccRelevance: -1, names: [item.title, ...(item.originalTitle ? [item.originalTitle] : [])], relevance: 0,
              releaseDate: item.releaseDate,
              externalUrl: `https://www.themoviedb.org/${isTV ? 'tv' : 'movie'}/${item.tmdbId}`,
            });
          }} />
      </div>
      <div className={s.info}>
        <h4 className={s.title}>
          <button type="button" className={s.titleBtn} onClick={stop(onOpen)}>{item.title}</button>
        </h4>
        <div className={s.meta}>
          {item.year && <span>{item.year}</span>}
          {item.rating != null && <span className={s.rating}><StarIcon size={11} />{item.rating.toFixed(1)}</span>}
          {item.tags[0] && <span className={s.tag}>{item.tags[0]}</span>}
        </div>
        <p className={s.reason}>{item.reason}</p>
        <div className={s.fill} />
        <div className={s.actions}>
          <button type="button" className={`${s.act} ${item.liked ? s.on : ''}`} aria-pressed={item.liked}
            title="More like this" aria-label={`More like ${item.title}`} onClick={stop(() => onVerdict('LIKE'))}>
            <ThumbUpIcon size={15} filled={item.liked} />
          </button>
          <button type="button" className={s.act} title="Seen it" aria-label={`Seen ${item.title}`}
            onClick={stop(() => onVerdict('SEEN'))}>
            <EyeIcon size={15} />
          </button>
          <button type="button" className={s.act} title="Not interested" aria-label={`Not interested in ${item.title}`}
            onClick={stop(() => onVerdict('DISMISS'))}>
            <CloseIcon size={15} />
          </button>
        </div>
      </div>
    </article>
  );
}

function Skeleton() {
  return (
    <div aria-hidden="true">
      {[0, 1].map((r) => (
        <section key={r} className={s.row}>
          <div className={`${s.skel} ${s.skelTitle}`} />
          <div className={s.strip}>
            {Array.from({ length: 7 }, (_, i) => <div key={i} className={`${s.card} ${s.skelCard}`}><div className={`${s.poster} ${s.skel}`} /></div>)}
          </div>
        </section>
      ))}
    </div>
  );
}
