import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router';
import { api } from '../api/client';
import { RatingsProvider, useTitleRating } from '../api/ratings';
import type { SuggestionItem, SuggestionRow, SuggestionsView, SuggestionVerdict } from '../api/types';
import { Button } from '../components/Button';
import { ChevronIcon, CloseIcon, DownloadIcon, EyeIcon, InfoIcon, MenuIcon, RetryIcon, SparkleIcon, StarIcon, ThumbDownIcon, ThumbUpIcon } from '../components/Icons';
import { Tomato } from '../components/Tomato';
import { useToast } from '../components/Toast';
import { asWatchlistItem, basedOnLabel, featured, findItem, largePoster, updatedAgo, without } from '../lib/suggestions';
import { useWatchlist } from '../lib/useWatchlist';
import { groupFromItem } from '../lib/watchlist';
import { whereSaved, whereSuggested } from '../lib/where';
import { LIST_ROWS_KEY, LISTS_KEY, ListsDialog } from './ListsDialog';
import { InfoPanel } from './InfoPanel';
import { SaveButton } from './TitleActions';
import base from './Screen.module.css';
import s from './DiscoverScreen.module.css';

const KEY = ['suggestions'] as const;
const JELLYFIN_HINT = 'hos-jellyfin-hint';
/** How long each featured title stays up. */
const ROTATE_MS = 9000;
/** The ranked row shows a top ten, like the charts. */
const RANKED = 10;

type Verdict = (i: SuggestionItem, v: SuggestionVerdict) => void;

/** "For you": a featured title, then rows of titles picked from what the user watches, loves and saves. */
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

  const lists = useQuery({ queryKey: LISTS_KEY, queryFn: api.lists, staleTime: 10 * 60_000 });
  const listRows = useQuery({
    queryKey: LIST_ROWS_KEY, queryFn: api.listRows, staleTime: 10 * 60_000,
    enabled: (lists.data?.lists.length ?? 0) > 0,
  });
  const [editLists, setEditLists] = useState(false);

  const data = view.data;
  const sug = data?.suggestions;
  const extra = useMemo(() => (lists.data?.lists.length ? listRows.data ?? [] : []), [lists.data, listRows.data]);
  const titleKeys = useMemo(() => [...(sug?.rows ?? []), ...extra].flatMap((r) => r.items.map((i) => i.titleKey)), [sug, extra]);
  const computing = data?.status === 'COMPUTING';
  const open = findItem(sug, openKey) ?? findItem({ rows: extra }, openKey);
  const based = basedOnLabel(sug?.basedOn);
  const hero = featured(sug);

  const set = (v: SuggestionsView) => qc.setQueryData(KEY, v);
  const refresh = async () => {
    try {
      set(await api.refreshSuggestions());
    } catch (e) {
      toast(`Could not refresh: ${(e as Error).message}`, 'error');
    }
  };
  const close = () => {
    const next = new URLSearchParams(params);
    next.delete('open');
    setParams(next);
  };
  const verdict: Verdict = async (i, v) => {
    const before = qc.getQueryData<SuggestionsView>(KEY);
    // Off the list at once; the server agrees a moment later
    const beforeRows = qc.getQueryData<SuggestionRow[]>(LIST_ROWS_KEY);
    if (before?.suggestions && v !== 'LIKE') set({ ...before, suggestions: without(before.suggestions, i.titleKey) });
    if (beforeRows && v !== 'LIKE') qc.setQueryData(LIST_ROWS_KEY, without({ rows: beforeRows }, i.titleKey).rows);
    if (v !== 'LIKE' && openKey === i.titleKey) close();
    try {
      set(await api.suggestionFeedback(i.contentType, i.tmdbId, v, i.title));
      const msg = v === 'LIKE' ? `More like ${i.title}, from the next refresh`
        : v === 'DISLIKE' ? `Less like ${i.title}, from the next refresh`
          : v === 'SEEN' ? `${i.title}: marked as seen` : `${i.title}: not interested`;
      toast(msg, 'contrast', {
        action: {
          label: 'Undo', onClick: async () => {
            try {
              await api.undoSuggestionFeedback(i.contentType, i.tmdbId);
              if (before) set(before); // what it looked like before, with the title back
              if (beforeRows) qc.setQueryData(LIST_ROWS_KEY, beforeRows);
            } catch (e) {
              toast((e as Error).message, 'error');
            }
          },
        },
      });
    } catch (e) {
      if (before) set(before);
      if (beforeRows) qc.setQueryData(LIST_ROWS_KEY, beforeRows);
      toast(`Could not save that: ${(e as Error).message}`, 'error');
    }
  };
  const openItem = (i: SuggestionItem) => {
    const next = new URLSearchParams(params);
    next.set('open', i.titleKey);
    setParams(next);
    void api.recordOpen(i.contentType, i.tmdbId, i.title).catch(() => undefined);
  };

  const head = (
    <div className={s.bar}>
      <div className={s.barText}>
        <h2 className={s.pageTitle}>For you</h2>
        {based && <p className={s.based}>{based}</p>}
      </div>
      <span className={s.spacer} />
      {sug && !computing && <span className={s.updated}>Updated {updatedAgo(sug.computedAt)}</span>}
      {lists.data?.available && (
        <button type="button" className={s.glassBtn} title="Add MDBList lists as rows here" onClick={() => setEditLists(true)}
          data-testid="lists-button">
          <MenuIcon size={14} />
          <span>Lists</span>
        </button>
      )}
      {data?.status !== 'UNAVAILABLE' && (
        <button type="button" className={s.glassBtn} disabled={computing || view.isLoading}
          title="Works your suggestions out again (they also refresh every night)" onClick={() => void refresh()}>
          <RetryIcon size={14} className={computing ? s.spin : undefined} />
          <span>{computing ? 'Thinking…' : 'Refresh'}</span>
        </button>
      )}
    </div>
  );

  return (
    <RatingsProvider keys={titleKeys}>
    <div className={s.page}>
      {hero.length > 0
        ? <Hero items={hero} head={head} onOpen={openItem} onVerdict={verdict} />
        : <div className={s.plainHead}>{head}</div>}

      <div className={s.notes}>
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
        {view.error && <div className={base.empty}><span className={base.error}>Could not load suggestions: {view.error.message}</span></div>}
        {data?.status === 'UNAVAILABLE' && <div className={base.empty}>{data.message}</div>}
        {computing && !sug && (
          <p className={s.thinking}><SparkleIcon size={16} /> Getting to know your taste… the first time takes a minute.</p>
        )}
        {data?.status === 'EMPTY' && (
          <div className={`${base.empty} ${s.empty}`}>
            <SparkleIcon size={28} />
            <p>Nothing to go on yet.</p>
            <p className={s.emptyDim}>Save titles to your watchlist, open a few from Search{data.jellyfin ? '' : ', or connect Jellyfin'}, then refresh.</p>
          </div>
        )}
      </div>

      {(view.isLoading || (computing && !sug)) && <Skeleton />}

      <div className={s.rows}>
        {sug?.rows.map((r) => <Row key={r.id} row={r} onOpen={openItem} onVerdict={verdict} />)}
        {extra.map((r) => <Row key={r.id} row={r} onOpen={openItem} onVerdict={verdict} />)}
      </div>

      {editLists && <ListsDialog onClose={() => setEditLists(false)} />}

      {open && <SuggestionPanel key={open.titleKey} item={open} onClose={close}
        extraActions={<Feedback item={open} onVerdict={verdict} labelled />} />}
    </div>
    </RatingsProvider>
  );
}

/** The big title at the top: a backdrop, why it is here, and the main actions. Turns to the next one now and then. */
function Hero({ items, head, onOpen, onVerdict }: {
  items: SuggestionItem[]; head: React.ReactNode; onOpen: (i: SuggestionItem) => void; onVerdict: Verdict;
}) {
  const [at, setAt] = useState(0);
  const [paused, setPaused] = useState(false);
  const index = at % items.length;
  const item = items[index];
  const watchlist = useWatchlist();

  useEffect(() => {
    const still = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    if (paused || still || items.length < 2) return;
    const t = window.setTimeout(() => setAt((n) => n + 1), ROTATE_MS);
    return () => window.clearTimeout(t);
  }, [at, paused, items.length]);

  const tomato = useTitleRating(item.titleKey);
  const isTV = item.contentType === 'TV';
  return (
    <section className={s.hero} data-testid="suggestion-hero" aria-roledescription="carousel" aria-label="Featured for you"
      onMouseEnter={() => setPaused(true)} onMouseLeave={() => setPaused(false)}
      onFocus={() => setPaused(true)} onBlur={() => setPaused(false)}>
      {head}

      <div className={s.heroCard}>
        <div className={s.heroArt} aria-hidden="true">
          {items.map((i, n) => (
            <picture key={i.titleKey} className={`${s.heroImg} ${n === index ? s.heroOn : ''}`}>
              {i.posterUrl && <source media="(max-width: 767px)" srcSet={largePoster(i.posterUrl)} />}
              <img src={i.backdropUrl ?? largePoster(i.posterUrl)} alt="" referrerPolicy="no-referrer"
                loading={n === 0 ? 'eager' : 'lazy'} />
            </picture>
          ))}
          <div className={s.heroShade} />
        </div>
        <div className={s.heroBody} key={item.titleKey}>
          <div className={s.kicker}><SparkleIcon size={13} /> {isTV ? 'Series' : 'Film'} picked for you</div>
          <h3 className={s.heroTitle}>
            <button type="button" className={s.heroTitleBtn} onClick={() => onOpen(item)}>{item.title}</button>
          </h3>
          <div className={s.heroMeta}>
            {item.rating != null && <span className={s.heroRating}><StarIcon size={13} />{item.rating.toFixed(1)}</span>}
            <Tomato rating={tomato} size={14} onDark />
            {item.year && <span>{item.year}</span>}
            {item.tags.slice(0, 2).map((t) => <span key={t} className={s.heroTag}>{t}</span>)}
            {item.onVixSrc && <span className={s.readyPill}>Ready</span>}
          </div>
          <p className={s.heroReason}>{item.reason}</p>
          {item.overview && <p className={s.heroOverview}>{item.overview}</p>}
          <div className={s.heroActions}>
            <button type="button" className={s.primary} onClick={() => onOpen(item)}>
              <DownloadIcon size={18} /> Get it
            </button>
            <SaveButton labelled saved={!!watchlist.saved(item.titleKey)} title={item.title} className={s.secondary}
              onToggle={() => void watchlist.toggle(saveable(item), false)} />
            <Feedback item={item} onVerdict={onVerdict} round />
          </div>
        </div>

        {items.length > 1 && (
          <div className={s.dots} role="tablist" aria-label="Featured titles">
            {items.map((i, n) => (
              <button key={i.titleKey} type="button" role="tab" aria-selected={n === index} aria-label={i.title}
                className={`${s.dot} ${n === index ? s.dotOn : ''}`} onClick={() => setAt(n)}>
                {n === index && !paused && <span className={s.dotFill} style={{ animationDuration: `${ROTATE_MS}ms` }} />}
              </button>
            ))}
          </div>
        )}
      </div>
    </section>
  );
}

/** A row of posters that slides sideways: swipe, trackpad, or the arrows at its edges. No scrollbar. */
function Row({ row, onOpen, onVerdict }: { row: SuggestionRow; onOpen: (i: SuggestionItem) => void; onVerdict: Verdict }) {
  const strip = useRef<HTMLDivElement>(null);
  const [edges, setEdges] = useState({ left: false, right: false });
  const ranked = row.kind === 'TOP';
  const items = ranked ? row.items.slice(0, RANKED) : row.items;

  const measure = useCallback(() => {
    const el = strip.current;
    if (!el) return;
    setEdges({ left: el.scrollLeft > 4, right: el.scrollLeft + el.clientWidth < el.scrollWidth - 4 });
  }, []);
  useLayoutEffect(() => {
    measure();
    const el = strip.current;
    if (!el || typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver(measure);
    ro.observe(el);
    return () => ro.disconnect();
  }, [measure, items.length]);
  const scroll = (dir: number) => {
    const el = strip.current;
    el?.scrollBy({ left: dir * (el.clientWidth - 120), behavior: 'smooth' });
  };

  return (
    <section className={s.row} data-testid="suggestion-row" data-kind={row.kind}>
      <h3 className={s.rowTitle}>
        {ranked ? `Top ${Math.min(RANKED, items.length)} for you` : row.title}
        {row.subtitle && <span className={s.rowSub}>{row.subtitle}</span>}
      </h3>
      <div className={s.rail}>
        <button type="button" className={`${s.edge} ${s.edgeLeft}`} hidden={!edges.left} tabIndex={-1}
          aria-label="Scroll left" onClick={() => scroll(-1)}>
          <ChevronIcon size={28} style={{ transform: 'rotate(180deg)' }} />
        </button>
        <div className={`${s.strip} ${ranked ? s.rankedStrip : ''}`} ref={strip} onScroll={measure}>
          {items.map((i, n) => ranked
            ? (
              <div key={i.titleKey} className={s.rankSlot}>
                <span className={s.rank} aria-hidden="true">{n + 1}</span>
                <Card item={i} onOpen={() => onOpen(i)} onVerdict={(v) => onVerdict(i, v)} />
              </div>
            )
            : <Card key={i.titleKey} item={i} onOpen={() => onOpen(i)} onVerdict={(v) => onVerdict(i, v)} />)}
        </div>
        <button type="button" className={`${s.edge} ${s.edgeRight}`} hidden={!edges.right} tabIndex={-1}
          aria-label="Scroll right" onClick={() => scroll(1)}>
          <ChevronIcon size={28} />
        </button>
      </div>
    </section>
  );
}

/** A poster. Pointing at it (or focusing it) grows it and shows the details and buttons; tapping opens the title. */
function Card({ item, onOpen, onVerdict }: { item: SuggestionItem; onOpen: () => void; onVerdict: (v: SuggestionVerdict) => void }) {
  const watchlist = useWatchlist();
  const tomato = useTitleRating(item.titleKey);
  const saved = !!watchlist.saved(item.titleKey);
  const isTV = item.contentType === 'TV';
  return (
    <article className={`${s.card} ${isTV ? s.tv : ''}`} data-testid="suggestion-card" data-title={item.title}>
      <div className={s.poster}>
        {item.posterUrl
          ? <img src={item.posterUrl} alt="" loading="lazy" referrerPolicy="no-referrer"
              onError={(e) => { e.currentTarget.style.display = 'none'; }} />
          : <span className={s.posterLabel}>{item.title}</span>}
        {item.onVixSrc && <span className={s.ready} title="VixSrc has it: ready to download">Ready</span>}
        {item.liked && <span className={s.likedMark} title="You asked for more like this"><ThumbUpIcon size={12} filled /></span>}
      </div>
      <button type="button" className={s.hit} onClick={onOpen} aria-label={`${item.title}${item.year ? ` (${item.year})` : ''}`} />
      <div className={s.peek}>
        <div className={s.peekActions}>
          <SaveButton saved={saved} title={item.title} className={s.circle} size={13}
            onToggle={() => void watchlist.toggle(saveable(item), false)} />
          <Feedback item={item} onVerdict={(_, v) => onVerdict(v)} round small />
        </div>
        <h4 className={s.peekTitle}>{item.title}</h4>
        <div className={s.peekMeta}>
          {item.rating != null && <span className={s.rating}><StarIcon size={10} />{item.rating.toFixed(1)}</span>}
          <Tomato rating={tomato} size={11} onDark />
          {item.year && <span>{item.year}</span>}
          <span className={s.kindText}>{isTV ? 'TV' : 'Film'}</span>
        </div>
        <p className={s.peekReason}>{item.reason}</p>
      </div>
    </article>
  );
}

/** "More like this", "Less like this", "Seen it" and "Not interested". */
function Feedback({ item, onVerdict, round, small, labelled }: {
  item: SuggestionItem; onVerdict: Verdict; round?: boolean; small?: boolean; labelled?: boolean;
}) {
  const cls = `${round ? s.circle : s.chip} ${small ? s.circleSm : ''}`;
  const size = small ? 13 : 16;
  const act = (v: SuggestionVerdict) => (e: React.MouseEvent) => { e.stopPropagation(); onVerdict(item, v); };
  return (
    <>
      <button type="button" className={`${cls} ${item.liked ? s.on : ''}`} aria-pressed={item.liked}
        title="More like this" aria-label={`More like ${item.title}`} onClick={act('LIKE')}>
        <ThumbUpIcon size={size} filled={item.liked} />{labelled && <span>More like this</span>}
      </button>
      <button type="button" className={cls} title="Less like this" aria-label={`Less like ${item.title}`} onClick={act('DISLIKE')}>
        <ThumbDownIcon size={size} />{labelled && <span>Less like this</span>}
      </button>
      <button type="button" className={cls} title="Seen it" aria-label={`Seen ${item.title}`} onClick={act('SEEN')}>
        <EyeIcon size={size} />{labelled && <span>Seen it</span>}
      </button>
      <button type="button" className={cls} title="Not interested" aria-label={`Not interested in ${item.title}`} onClick={act('DISMISS')}>
        <CloseIcon size={size} />{labelled && <span>Not interested</span>}
      </button>
    </>
  );
}

/** A suggestion's panel: what HoS knows (VixSrc, or the watchlist when saved), the details, and a search button. */
function SuggestionPanel({ item, onClose, extraActions }: { item: SuggestionItem; onClose: () => void; extraActions: React.ReactNode }) {
  const watchlist = useWatchlist();
  const navigate = useNavigate();
  const saved = watchlist.saved(item.titleKey);
  return (
    <InfoPanel group={groupFromItem(asWatchlistItem(item))} onClose={onClose} extraActions={extraActions}
      availabilityKnown={false}
      where={saved ? whereSaved(saved) : whereSuggested(item.onVixSrc, item.releaseDate)}
      onFind={() => navigate(`/?q=${encodeURIComponent(item.title)}`)} />
  );
}

/** What the watchlist keeps for a suggested title. */
function saveable(item: SuggestionItem) {
  const isTV = item.contentType === 'TV';
  return {
    key: item.titleKey, title: item.title, year: item.year, contentType: item.contentType, tmdbId: item.tmdbId,
    posterUrl: item.posterUrl, overview: item.overview, rating: item.rating, streams: [], xdcc: [],
    xdccRelevance: -1, names: [item.title, ...(item.originalTitle ? [item.originalTitle] : [])], relevance: 0,
    releaseDate: item.releaseDate,
    externalUrl: `https://www.themoviedb.org/${isTV ? 'tv' : 'movie'}/${item.tmdbId}`,
  };
}

function Skeleton() {
  return (
    <div aria-hidden="true" className={s.rows}>
      {[0, 1, 2].map((r) => (
        <section key={r} className={s.row}>
          <div className={`${s.skel} ${s.skelTitle}`} />
          <div className={s.strip}>
            {Array.from({ length: 9 }, (_, i) => <div key={i} className={`${s.card} ${s.skel}`}><div className={s.poster} /></div>)}
          </div>
        </section>
      ))}
    </div>
  );
}
