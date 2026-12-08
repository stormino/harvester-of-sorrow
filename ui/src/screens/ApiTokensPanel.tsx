import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useState, type KeyboardEvent } from 'react';
import { api } from '../api/client';
import { keys, useApiTokens, useSettings } from '../api/queries';
import type { ApiToken, CreatedApiToken } from '../api/types';
import { Button } from '../components/Button';
import { ConfirmDialog } from '../components/Dialog';
import { KeyIcon, WarningIcon } from '../components/Icons';
import { TextField } from '../components/Input';
import { useToast } from '../components/Toast';
import { formatDateTime } from '../lib/format';
import s from './SettingsScreen.module.css';
import t from './ApiTokensPanel.module.css';

/** Settings → API tokens: tokens for scripts (hos-upload) on the API host. */
export function ApiTokensPanel() {
  const tokens = useApiTokens();
  const { data: settings } = useSettings();
  const qc = useQueryClient();
  const { toast } = useToast();
  const [name, setName] = useState('');
  const [created, setCreated] = useState<CreatedApiToken | null>(null);
  const [revoking, setRevoking] = useState<ApiToken | null>(null);

  const host = settings?.apiHost;
  const refresh = () => qc.invalidateQueries({ queryKey: keys.apiTokens });

  const create = useMutation({
    mutationFn: () => api.createApiToken(name.trim()),
    onSuccess: (c) => { setCreated(c); setName(''); void refresh(); },
    onError: (e) => toast((e as Error).message, 'error'),
  });
  const revoke = useMutation({
    mutationFn: (id: string) => api.revokeApiToken(id),
    onSuccess: () => { setRevoking(null); void refresh(); toast('Token revoked', 'contrast'); },
    onError: (e) => toast((e as Error).message, 'error'),
  });

  const copy = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      toast('Copied', 'success');
    } catch {
      toast('Copy failed: select the text and copy it', 'error');
    }
  };
  const onKey = (e: KeyboardEvent) => { if (e.key === 'Enter' && name.trim()) create.mutate(); };
  const example = created
    ? `export HOS_URL=https://${host ?? '<API_HOST>'} HOS_TOKEN=${created.token}\nhos-upload --tmdb 949 Heat.1995.mkv`
    : '';

  return (
    <section className={s.panel} aria-labelledby="tokens-h" data-testid="api-tokens">
      <h3 id="tokens-h" className={`${s.h3} ${s.h3tight}`}>API Tokens</h3>
      <p className={s.desc}>
        For scripts, like <code>scripts/hos-upload</code>: a token acts as you, without the login page.
        {host ? <> Use it on <code>https://{host}</code>.</> : null}
      </p>
      {!host && (
        <div className={`${s.note} ${t.gap}`}><WarningIcon size={15} />
          No API host is set (API_HOST): tokens only work there, so scripts can't use them yet.
        </div>
      )}

      {created && (
        <div className={t.created} data-testid="api-token-created">
          <div className={t.createdHead}>Copy the token now: it is not shown again.</div>
          <div className={t.tokenRow}>
            <code className={t.token}>{created.token}</code>
            <Button size="md" onClick={() => copy(created.token)}>Copy</Button>
          </div>
          <pre className={t.example}>{example}</pre>
          <div className={t.createdActions}>
            <Button variant="outline" size="md" onClick={() => copy(example)}>Copy example</Button>
            <Button variant="ghost" size="md" onClick={() => setCreated(null)}>Done</Button>
          </div>
        </div>
      )}

      {(tokens.data ?? []).length > 0 && (
        <div className={t.list}>
          {tokens.data!.map((k) => (
            <div key={k.id} className={t.item} data-testid="api-token">
              <KeyIcon size={15} />
              <div className={t.itemText}>
                <span className={t.itemName}>{k.name} <span className={t.hint}>…{k.hint}</span></span>
                <span className={t.itemMeta}>
                  created {formatDateTime(k.createdAt)} · {k.lastUsedAt ? `last used ${formatDateTime(k.lastUsedAt)}` : 'never used'}
                </span>
              </div>
              <Button variant="danger" size="md" onClick={() => setRevoking(k)}>Revoke</Button>
            </div>
          ))}
        </div>
      )}

      <div className={t.newRow}>
        <TextField className={t.grow} value={name} maxLength={80} placeholder="What is it for? e.g. laptop"
          onChange={(e) => setName(e.target.value)} onKeyDown={onKey} aria-label="Token name" />
        <Button size="md" disabled={!name.trim()} loading={create.isPending} onClick={() => create.mutate()}>
          Create token
        </Button>
      </div>

      <ConfirmDialog open={!!revoking} title="Revoke token" danger confirmLabel="Revoke" busy={revoke.isPending}
        message={<>Scripts using <b>{revoking?.name}</b> stop working right away.</>}
        onConfirm={() => revoking && revoke.mutate(revoking.id)} onClose={() => setRevoking(null)} />
    </section>
  );
}
