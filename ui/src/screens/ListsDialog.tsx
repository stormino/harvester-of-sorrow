import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { FollowedLists } from '../api/types';
import { Button } from '../components/Button';
import { Dialog } from '../components/Dialog';
import { SearchIcon, TrashIcon } from '../components/Icons';
import { SearchField } from '../components/Input';
import { Switch } from '../components/Switch';
import { useToast } from '../components/Toast';
import { listLabel } from '../lib/suggestions';
import s from './ListsDialog.module.css';

export const LISTS_KEY = ['lists'] as const;
export const LIST_ROWS_KEY = ['lists', 'rows'] as const;

/** Follow MDBList lists: each becomes a row in For you, and can send the titles that join it to the watchlist. */
export function ListsDialog({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient();
  const { toast } = useToast();
  const [text, setText] = useState('');
  const [query, setQuery] = useState('');
  const [busy, setBusy] = useState<number | null>(null);
  useEffect(() => {
    const t = window.setTimeout(() => setQuery(text.trim()), 350);
    return () => window.clearTimeout(t);
  }, [text]);

  const followed = useQuery({ queryKey: LISTS_KEY, queryFn: api.lists });
  const found = useQuery({
    queryKey: ['lists', 'search', query],
    queryFn: () => api.searchLists(query),
    staleTime: 10 * 60_000,
    enabled: followed.data?.available === true,
  });
  const mine = new Set(followed.data?.lists.map((f) => f.list.id) ?? []);

  const change = async (id: number, what: () => Promise<FollowedLists>, done?: string) => {
    setBusy(id);
    try {
      qc.setQueryData(LISTS_KEY, await what());
      await qc.invalidateQueries({ queryKey: LIST_ROWS_KEY });
      if (done) toast(done, 'contrast');
    } catch (e) {
      toast((e as Error).message, 'error');
    } finally {
      setBusy(null);
    }
  };

  return (
    <Dialog open title="Lists in For you" onClose={onClose} width={600} testId="lists-dialog">
      {followed.data && !followed.data.available && (
        <p className={s.note}>Lists come from MDBList: set <code>MDBLIST_API_KEY</code> to use them.</p>
      )}
      {followed.data?.available && (
        <>
          <section className={s.section}>
            <h4 className={s.heading}>Your lists</h4>
            {followed.data.lists.length === 0 && <p className={s.dim}>None yet: find one below and add it.</p>}
            <ul className={s.list}>
              {followed.data.lists.map((f) => (
                <li key={f.list.id} className={s.item} data-testid="followed-list">
                  <div className={s.text}>
                    <span className={s.name}>{f.list.name}</span>
                    <span className={s.meta}>{listLabel(f.list)}</span>
                    <Switch checked={f.autoWatchlist}
                      onChange={(on) => void change(f.list.id, () => api.setListAutoWatchlist(f.list.id, on),
                        on ? `New titles on ${f.list.name} will join your watchlist` : undefined)}>
                      Add new titles to my watchlist
                    </Switch>
                  </div>
                  <Button variant="ghost" size="sm" iconOnly icon={<TrashIcon size={16} />} aria-label={`Remove ${f.list.name}`}
                    title="Remove" loading={busy === f.list.id}
                    onClick={() => void change(f.list.id, () => api.unfollowList(f.list.id), `${f.list.name} removed`)} />
                </li>
              ))}
            </ul>
          </section>

          <section className={s.section}>
            <SearchField size="md" prefix={<SearchIcon size={16} />} placeholder="Search lists: Italian, Oscar, horror…"
              value={text} onChange={(e) => setText(e.target.value)} onClear={() => setText('')} aria-label="Search lists" />
            <h4 className={s.heading}>{query ? 'Lists found' : 'Your MDBList lists and the most liked'}</h4>
            {found.isLoading && <p className={s.dim}>Looking…</p>}
            {found.error && <p className={s.error}>{found.error.message}</p>}
            {found.data?.length === 0 && <p className={s.dim}>No list called that. Try another word.</p>}
            <ul className={s.list}>
              {found.data?.map((l) => (
                <li key={l.id} className={s.item} data-testid="found-list">
                  <div className={s.text}>
                    <span className={s.name}>{l.name}</span>
                    <span className={s.meta}>{listLabel(l)}</span>
                    {l.description && <span className={s.desc}>{l.description}</span>}
                  </div>
                  {mine.has(l.id)
                    ? <span className={s.following}>Added</span>
                    : <Button variant="outline" size="sm" loading={busy === l.id}
                        onClick={() => void change(l.id, () => api.followList(l.id, false), `${l.name} added to For you`)}>
                        Add
                      </Button>}
                </li>
              ))}
            </ul>
          </section>
          <p className={s.note}>
            Each list shows as a row in For you. With the switch on, titles that join the list later are saved to your
            watchlist every morning (up to 10 a day per list), and HoS tells you when they can be downloaded.
          </p>
        </>
      )}
    </Dialog>
  );
}
