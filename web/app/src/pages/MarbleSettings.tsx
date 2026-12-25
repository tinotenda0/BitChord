import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { X } from 'lucide-react';
import { useEffect, useState, type FormEvent } from 'react';
import { createPortal } from 'react-dom';
import { useSignedIn } from '@/data/music/queries';
import { gatewayCall, MarbleError, marbleDeviceId, signInToMarble, signOutOfMarble, useMarbleAccount } from '@/marble/account';
import { signInWithGoogle, useGoogleLink, type LinkProblem } from '@/marble/googleLink';
import { defaultWebDeviceName, setWebDeviceName, useParty, webDeviceName } from '@/party/listenTogether';
import { settingsUi } from './settingsStyles';

/**
 * Fork: marble in Settings › Account & Integrations, a row like Spotify's. The
 * login is for Connect (play on, and from, the account's own devices) and
 * listening stats only; music comes from YouTube Music through the extension.
 * A linked Google account signs in by itself (googleLink.ts); the password is the fallback.
 */
const PROBLEM: Record<LinkProblem, string> = {
  not_linked: 'This Google account isn’t linked yet. Sign in with your password once to link it.',
  confirm_link: 'Another Google account already signs in to this marble account.',
  linked_elsewhere: 'This Google account signs in to a different marble account.',
  device_removed: 'This device was removed. Sign in with your password to use it again.',
  failed: 'Google sign-in didn’t work. Try again, or use your password.',
};

export function MarbleIntegration() {
  const account = useMarbleAccount((s) => s.account);
  const connection = useParty((s) => (s.kind === 'connect' && s.code ? s.connection : null));
  const connectError = useParty((s) => s.connectError);
  const inJam = useParty((s) => s.kind === 'jam' && !!s.code);
  const [signingIn, setSigningIn] = useState(false);
  const google = useSignedIn();
  const { busy, problem } = useGoogleLink();

  if (!account) {
    return (
      <span className={settingsUi.value}>
        <span title={problem ? PROBLEM[problem] : undefined}>{busy ? 'Signing in…' : 'Not signed in'}</span>
        {google && (
          <button className={settingsUi.inlineButton} disabled={busy} title={problem ? PROBLEM[problem] : undefined} onClick={() => void signInWithGoogle()}>
            Use Google
          </button>
        )}
        <button className={settingsUi.inlineButton} onClick={() => setSigningIn(true)}>
          Use Password
        </button>
        {signingIn && <MarbleSignIn onClose={() => setSigningIn(false)} />}
      </span>
    );
  }

  const live = connection === 'live' && !inJam;
  const detail = inJam ? 'Connect paused during the jam' : live ? 'Connected' : connection === 'connecting' || !connectError ? 'Connecting…' : connectError;
  return (
    <span className={settingsUi.value}>
      <span title={detail}>Signed in as {account.username}</span>
      {live && <span className={settingsUi.dot} aria-label="Connected" />}
      {google && !account.google && (
        <button
          className={settingsUi.inlineButton}
          disabled={busy || problem === 'linked_elsewhere'}
          title={problem ? PROBLEM[problem] : 'Your Google account then signs you in to marble on every device'}
          onClick={() => void signInWithGoogle(true)}
        >
          {busy ? 'Linking…' : 'Link Google'}
        </button>
      )}
      <button className={settingsUi.inlineButton} onClick={signOutOfMarble}>
        Sign Out
      </button>
    </span>
  );
}

/**
 * Fork: what this browser is called in the device list on the phone and elsewhere. A browser
 * can't read the computer's own name, so it starts as "Brave on Windows" until it's given one.
 */
export function MarbleDeviceName() {
  const account = useMarbleAccount((s) => s.account);
  const [name, setName] = useState(webDeviceName);
  if (!account) return null;
  const save = () => {
    setWebDeviceName(name);
    setName(webDeviceName());
  };
  return (
    <label className={settingsUi.controlRow}>
      <span className={settingsUi.integrationName}>This computer’s name</span>
      <input
        className={settingsUi.input}
        value={name}
        maxLength={40}
        placeholder={defaultWebDeviceName()}
        aria-label="This computer’s name in your device list"
        onChange={(e) => setName(e.target.value)}
        onBlur={save}
        onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()}
      />
    </label>
  );
}

interface MarbleLinks {
  googleLinks: {
    links: { channelId: string; name: string }[];
    devices: { deviceId: string; name: string; lastSeen: number }[];
  };
}

/** Fork: the Google accounts that sign in to this marble account, and the devices that did. */
export function MarbleAccess() {
  const account = useMarbleAccount((s) => s.account);
  const client = useQueryClient();
  const key = ['marble', 'google-links', account?.username, account?.google ?? null];
  const query = useQuery({ queryKey: key, queryFn: () => gatewayCall<MarbleLinks>('getGoogleLinks'), enabled: !!account, staleTime: 30_000, retry: false });
  const change = useMutation({
    mutationFn: ({ endpoint, params }: { endpoint: string; params: Record<string, string> }) => gatewayCall(endpoint, params),
    onSettled: () => client.invalidateQueries({ queryKey: ['marble', 'google-links'] }),
  });
  if (!account || !query.data) return null;
  const { links, devices } = query.data.googleLinks;
  return (
    <>
      {links.map((link) => (
        <div key={link.channelId} className={settingsUi.integrationPlain}>
          <span className={settingsUi.integrationName}>{link.name || 'Google account'}</span>
          <span className={settingsUi.value}>
            Signs in to marble
            <button
              className={settingsUi.inlineButton}
              disabled={change.isPending}
              onClick={() => {
                if (window.confirm(`Stop ${link.name || 'this Google account'} signing in to marble? Devices it signed in will be signed out.`))
                  change.mutate({ endpoint: 'unlinkGoogle', params: { channelId: link.channelId } });
              }}
            >
              Unlink
            </button>
          </span>
        </div>
      ))}
      {devices.map((device) => (
        <div key={device.deviceId} className={settingsUi.integrationPlain}>
          <span className={settingsUi.integrationName}>{device.name || 'Unnamed device'}</span>
          <span className={settingsUi.value}>
            {device.deviceId === marbleDeviceId() ? 'This device' : `Last used ${new Date(device.lastSeen).toLocaleDateString()}`}
            {device.deviceId !== marbleDeviceId() && (
              <button
                className={settingsUi.inlineButton}
                disabled={change.isPending}
                onClick={() => {
                  if (window.confirm(`Sign ${device.name || 'this device'} out of marble? It will need your marble password to come back.`))
                    change.mutate({ endpoint: 'removeDeviceKey', params: { deviceId: device.deviceId } });
                }}
              >
                Remove
              </button>
            )}
          </span>
        </div>
      ))}
    </>
  );
}

const field = 'w-full rounded-[8px] border-0 bg-quaternary px-2.5 py-[7px] type-body text-primary';
const label = 'mb-1.5 block type-subhead-emphasized text-secondary';

/** The sign-in popup, in the app's modal style (LyricsSettings). */
function MarbleSignIn({ onClose }: { onClose: () => void }) {
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => e.key === 'Escape' && onClose();
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    try {
      await signInToMarble(username, password);
      onClose();
    } catch (e) {
      setError(e instanceof MarbleError ? e.message : 'Couldn’t sign in.');
      setBusy(false);
    }
  };

  return createPortal(
    <div
      className="fixed inset-0 z-(--z-modal) grid animate-fade place-items-center bg-scrim"
      onPointerDown={(e) => e.target === e.currentTarget && onClose()}
    >
      <form
        className="w-[min(400px,calc(100vw-32px))] animate-zoom rounded-[14px] bg-page shadow-glass"
        role="dialog"
        aria-modal="true"
        aria-label="Sign in to marble"
        onSubmit={submit}
      >
        <header className="flex items-center justify-between px-5 pt-[18px] pb-2">
          <h2 className="type-title-2-emphasized">Sign in to marble</h2>
          <button type="button" className="grid size-[30px] place-items-center rounded-full bg-[#333336] text-secondary" aria-label="Close" onClick={onClose}>
            <X size={16} />
          </button>
        </header>
        <div className="px-5 pb-5">
          <p className="mb-4 type-callout text-secondary">
            For Connect (playing on and from your phone, tablet and TV) and your listening stats. It stays in this browser.
          </p>
          <label className={label} htmlFor="marble-username">
            Username
          </label>
          <input
            id="marble-username"
            className={`${field} mb-3`}
            value={username}
            onChange={(e) => setUsername(e.target.value)}
            autoComplete="username"
            autoCapitalize="none"
            spellCheck={false}
            autoFocus
          />
          <label className={label} htmlFor="marble-password">
            Password
          </label>
          <input
            id="marble-password"
            className={`${field} mb-4`}
            type="password"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
            autoComplete="current-password"
          />
          {error && <p className="mb-3 type-callout text-destructive">{error}</p>}
          <button
            type="submit"
            className="w-full rounded-[8px] bg-key py-2 type-body-emphasized text-white disabled:opacity-50"
            disabled={busy || !username || !password}
          >
            {busy ? 'Signing In…' : 'Sign In'}
          </button>
        </div>
      </form>
    </div>,
    document.body,
  );
}
