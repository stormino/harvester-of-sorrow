import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../api/client';
import type { NotificationSettings } from '../api/types';
import { Button } from '../components/Button';
import { BellIcon } from '../components/Icons';
import { Switch } from '../components/Switch';
import { useToast } from '../components/Toast';
import s from './NotificationsPanel.module.css';

type Kind = NotificationSettings['events'][number];

const EVENTS: [Kind, string][] = [
  ['DOWNLOADED', 'A download finished'],
  ['FAILED', 'A download failed'],
  ['AVAILABLE', 'A title on your watchlist can be downloaded'],
  ['DUB', 'An episode got its dubbed audio'],
  ['LISTS', 'Your lists added to the watchlist'],
];

/** Push notifications through ntfy: on/off, the topic to subscribe to, what to hear about, quiet hours. */
export function NotificationsPanel() {
  const qc = useQueryClient();
  const { toast } = useToast();
  const q = useQuery({ queryKey: ['notifications'], queryFn: api.notifications });
  const [busy, setBusy] = useState(false);
  const n = q.data;
  if (!n) return null;

  const run = async (what: () => Promise<NotificationSettings | void>, done?: string) => {
    setBusy(true);
    try {
      const next = await what();
      if (next) qc.setQueryData(['notifications'], next);
      if (done) toast(done, 'contrast');
    } catch (e) {
      toast((e as Error).message, 'error');
    } finally {
      setBusy(false);
    }
  };
  const save = (patch: Partial<NotificationSettings>) => {
    const v = { ...n, ...patch };
    void run(() => api.updateNotifications({ enabled: v.enabled, events: v.events, quietFrom: v.quietFrom || undefined, quietTo: v.quietTo || undefined }));
  };
  const toggle = (k: Kind, on: boolean) => save({ events: on ? [...n.events, k] : n.events.filter((x) => x !== k) });
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(n.topic);
      toast('Topic copied', 'contrast');
    } catch {
      toast('Could not copy: select the topic and copy it', 'error');
    }
  };

  return (
    <section className={s.panel} aria-labelledby="notify-h" data-testid="notifications-panel">
      <h3 id="notify-h" className={s.h3}><BellIcon size={16} /> Notifications</h3>
      <p className={s.desc}>
        HoS sends them through <a href="https://ntfy.sh" target="_blank" rel="noreferrer">ntfy</a>, a free app for{' '}
        <a href="https://play.google.com/store/apps/details?id=io.heckel.ntfy" target="_blank" rel="noreferrer">Android</a> and{' '}
        <a href="https://apps.apple.com/app/ntfy/id1625396347" target="_blank" rel="noreferrer">iPhone</a>. They're just for you.
      </p>

      <Switch checked={n.enabled} onChange={(on) => save({ enabled: on })}>Send me notifications</Switch>

      {n.enabled && (
        <>
          <ol className={s.steps}>
            <li>In the ntfy app, tap <strong>+</strong> and subscribe to this topic:</li>
          </ol>
          <div className={s.topic}>
            <code data-testid="notify-topic">{n.topic}</code>
            <Button variant="outline" size="sm" onClick={() => void copy()}>Copy</Button>
            <a className={s.open} href={n.subscribeUrl} target="_blank" rel="noreferrer">Open</a>
          </div>
          <p className={s.hint}>
            Server: {n.server.replace(/^https?:\/\//, '')}. Anyone who knows the topic can read it, so keep it to yourself.
          </p>
          <div className={s.row}>
            <Button variant="secondary" size="sm" loading={busy} onClick={() => void run(api.testNotification, 'Test sent: check your phone')}>
              Send a test
            </Button>
          </div>

          <h4 className={s.h4}>Tell me when</h4>
          <div className={s.events}>
            {EVENTS.map(([k, label]) => (
              <Switch key={k} checked={n.events.includes(k)} onChange={(on) => toggle(k, on)}>{label}</Switch>
            ))}
          </div>

          <h4 className={s.h4}>Quiet hours</h4>
          <div className={s.quiet}>
            <label>From <input type="time" value={n.quietFrom ?? ''} aria-label="Quiet hours from"
              onChange={(e) => { const v = e.target.value; if (v && n.quietTo) save({ quietFrom: v }); else qc.setQueryData(['notifications'], { ...n, quietFrom: v }); }} /></label>
            <label>to <input type="time" value={n.quietTo ?? ''} aria-label="Quiet hours to"
              onChange={(e) => { const v = e.target.value; if (v && n.quietFrom) save({ quietTo: v }); else qc.setQueryData(['notifications'], { ...n, quietTo: v }); }} /></label>
            {(n.quietFrom || n.quietTo) && (
              <Button variant="ghost" size="sm" onClick={() => save({ quietFrom: undefined, quietTo: undefined })}>Clear</Button>
            )}
          </div>
          <p className={s.hint}>Nothing is sent in between: it all comes as one message when they end.</p>

          <div className={s.row}>
            <Button variant="ghost" size="sm" loading={busy}
              onClick={() => void run(api.newNotificationTopic, 'New topic: subscribe to it in the app')}>
              Get a new topic
            </Button>
            <span className={s.hint}>If someone else got hold of yours. The old one stops receiving.</span>
          </div>
        </>
      )}
    </section>
  );
}
