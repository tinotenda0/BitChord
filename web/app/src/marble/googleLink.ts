import { useEffect } from 'react';
import { create } from 'zustand';
import type { YtAuthState } from '@bitchord/shared/bridge';
import { config } from '@/config';
import { useYtAuth, ytAuthSnapshot } from '@/extension/useYtAuth';
import { webDeviceName } from '@/party/listenTogether';
import { toast } from '@/state/toast';
import {
  allowGoogleSignIn,
  googleSignInOff,
  leaveGoogleAccount,
  marbleAccount,
  marbleDeviceId,
  switchToSavedKey,
  tokenLogin,
  adoptGoogleKey,
  useMarbleAccount,
  type MarbleAccount,
} from './account';

/**
 * Fork: one sign-in. Marble follows the Google account YouTube Music is using.
 *
 * To show marble which account that is, without handing it a cookie or a
 * password, this makes an empty unlisted playlist titled with a one-time code
 * from marble. Marble reads who owns it, and answers with a key for this device;
 * the playlist is deleted straight after. An account nobody has linked is linked
 * by a device already signed in to marble. The username and password remain the
 * fallback for everything (Settings > Account & Integrations).
 */

/** What stands in the way of the Google sign-in, for Settings; null when nothing does. */
export type LinkProblem = 'not_linked' | 'confirm_link' | 'linked_elsewhere' | 'device_removed' | 'failed';

interface LinkState {
  busy: boolean;
  problem: LinkProblem | null;
}

export const useGoogleLink = create<LinkState>()(() => ({ busy: false, problem: null }));

const TRIED_KEY = 'bitchord:marble-google-tried';
const LEFTOVERS_KEY = 'bitchord:marble-google-playlists';
/** Between tries nobody asked for: each one makes a playlist on the user's account. */
const RETRY_MS: Record<LinkProblem | 'ok', number> = {
  ok: 10 * 60_000,
  failed: 10 * 60_000,
  not_linked: 60 * 60_000,
  // Only the user can settle these.
  confirm_link: Infinity,
  linked_elsewhere: Infinity,
  device_removed: Infinity,
};

class LinkRefused extends Error {
  constructor(readonly problem: LinkProblem) {
    super(problem);
  }
}

/** The person changed, or signed out, half way: nobody's failure, so it may be tried again at once. */
class Interrupted extends Error {}

function readJson<T>(key: string, fallback: T): T {
  try {
    return (JSON.parse(localStorage.getItem(key) ?? 'null') as T | null) ?? fallback;
  } catch {
    return fallback;
  }
}

/**
 * Who YouTube requests act as, by something that stays theirs: the extension's
 * own channel ids count positions in the cookie jar, which another person can
 * move into. That is the channel's @handle, which YouTube gives only one channel;
 * the email isn't always in its answer. Null when there's no telling who.
 */
export function googleIdentity(state: YtAuthState): string | null {
  const { active } = state;
  if (!state.signedIn || !active) return null;
  if (active.handle?.startsWith('@')) return active.handle.toLowerCase();
  const email = state.accounts.find((a) => a.authUser === active.authUser)?.email;
  return email ? `${email.toLowerCase()}|${active.id.slice(active.id.indexOf(':') + 1)}` : null;
}

// ---- When to try ---------------------------------------------------------------------------

type Tried = Record<string, { at: number; as: string; result: LinkProblem | 'ok' }>;

/** A different marble login is a different question, so it's asked again. */
const askedAs = (account: MarbleAccount | null) => (account && !account.google ? account.username.toLowerCase() : '');

function mayTry(identity: string, account: MarbleAccount | null): boolean {
  const last = readJson<Tried>(TRIED_KEY, {})[identity];
  if (!last || last.as !== askedAs(account)) return true;
  return Date.now() - last.at >= RETRY_MS[last.result];
}

function noteTry(identity: string, as: string, result: LinkProblem | 'ok'): void {
  localStorage.setItem(TRIED_KEY, JSON.stringify({ ...readJson<Tried>(TRIED_KEY, {}), [identity]: { at: Date.now(), as, result } }));
}

// ---- The proof -----------------------------------------------------------------------------

/** Who made each playlist still to be deleted, and how often deleting it has failed. */
type Leftovers = Record<string, { by: string; tries: number }>;
/** Past this it's gone already, or never will be. */
const MAX_DELETES = 5;

const leftoversOf = (identity: string) =>
  Object.entries(readJson<Leftovers>(LEFTOVERS_KEY, {})).filter(([, left]) => left.by === identity).map(([id]) => id);

function noteLeftover(playlistId: string, change: (left: Leftovers[string] | undefined) => Leftovers[string] | null): void {
  const { [playlistId]: left, ...rest } = readJson<Leftovers>(LEFTOVERS_KEY, {});
  const next = change(left);
  localStorage.setItem(LEFTOVERS_KEY, JSON.stringify(next && next.tries < MAX_DELETES ? { ...rest, [playlistId]: next } : rest));
}

/** Deletes a sign-in playlist; one that won't go now is remembered and tried again next time. */
async function discard(identity: string, playlistId: string): Promise<void> {
  const { deletePlaylist } = await import('@/data/music/api');
  // Only as the account that made it.
  if (googleIdentity(ytAuthSnapshot()) !== identity) return;
  await deletePlaylist(playlistId).then(
    () => noteLeftover(playlistId, () => null),
    () => noteLeftover(playlistId, (left) => ({ by: identity, tries: (left?.tries ?? 0) + 1 })),
  );
}

async function post<T>(path: string, body: unknown): Promise<T> {
  const response = await fetch(`${config.marbleGatewayUrl}/api/v1/music/${path}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
  const json = (await response.json().catch(() => null)) as (T & { error?: string }) | null;
  if (response.ok && json) return json;
  const known: LinkProblem[] = ['not_linked', 'confirm_link', 'linked_elsewhere', 'device_removed'];
  throw new LinkRefused(known.find((k) => k === json?.error) ?? 'failed');
}

async function prove(identity: string, account: MarbleAccount | null, confirmed: boolean): Promise<{ username: string; password: string }> {
  const { code } = await post<{ code: string }>('google-link/code', {});
  const { createPlaylist } = await import('@/data/music/api');
  const playlistId = await createPlaylist(code, [], 'Made by BitChord to sign in. Safe to delete.', 'UNLISTED');
  const auth = ytAuthSnapshot();
  const maker = googleIdentity(auth) ?? identity;
  noteLeftover(playlistId, () => ({ by: maker, tries: 0 }));
  try {
    // Switched to somebody else meanwhile: whose playlist that is can't be said.
    if (maker !== identity) throw new Interrupted();
    return await post('google-link', {
      code,
      playlistId,
      deviceId: marbleDeviceId(),
      deviceName: webDeviceName(),
      channelName: auth.active?.name ?? '',
      login: account && !account.google ? tokenLogin(account) : null,
      confirmed,
    });
  } finally {
    await discard(maker, playlistId).catch(() => undefined);
  }
}

let running = false;

async function signIn(identity: string, confirmed = false): Promise<void> {
  if (running) return;
  running = true;
  useGoogleLink.setState({ busy: true, problem: null });
  const account = marbleAccount();
  const as = askedAs(account);
  try {
    const login = await prove(identity, account, confirmed);
    // Not theirs to use now.
    if (googleSignInOff() || googleIdentity(ytAuthSnapshot()) !== identity || marbleAccount()?.password !== account?.password) return;
    noteTry(identity, as, 'ok');
    adoptGoogleKey(identity, login);
    if (as) toast(`${ytAuthSnapshot().active?.name ?? 'Google'} now signs in to marble as ${login.username}`);
  } catch (error) {
    if (error instanceof Interrupted) return;
    const problem = error instanceof LinkRefused ? error.problem : 'failed';
    noteTry(identity, as, problem);
    useGoogleLink.setState({ problem });
  } finally {
    running = false;
    useGoogleLink.setState({ busy: false });
  }
}

/** One tab at a time: each would make a playlist of its own. [wait] takes its turn; otherwise a busy tab is left to it. */
async function alone(work: () => Promise<void>, wait = false): Promise<void> {
  if (!('locks' in navigator)) return work();
  await navigator.locks.request('bitchord:marble-google', { ifAvailable: !wait }, (lock) => (lock ? work() : undefined));
}

/** Brings marble in line with who YouTube Music is signed in as. */
export async function followGoogle(state: YtAuthState): Promise<void> {
  if (!state.connected || !state.browserSignedIn) {
    // Signed out of Google altogether: this device keeps nobody's key.
    leaveGoogleAccount(!state.browserSignedIn);
    if (!state.browserSignedIn) localStorage.removeItem(TRIED_KEY);
    return;
  }
  const identity = googleIdentity(state);
  if (!identity) {
    // Somebody marble can't tell apart: not the last person, for all it knows.
    if (state.active) leaveGoogleAccount();
    return;
  }
  if (leftoversOf(identity).length) {
    // Under the lock: a playlist another tab is signing in with isn't a leftover yet.
    await alone(async () => {
      if (running) return;
      await Promise.all(leftoversOf(identity).map((left) => discard(identity, left)));
    });
  }
  if (googleSignInOff()) return;
  const account = marbleAccount();
  if (account?.google === identity) return;
  if (account?.google) leaveGoogleAccount();
  // A typed password goes on to be linked; otherwise a key from last time will do.
  if (!askedAs(account) && switchToSavedKey(identity)) return;
  if (mayTry(identity, marbleAccount())) await alone(() => signIn(identity));
}

/** Settings' own button: tries now whatever happened before. [confirmed] also links a second Google account. */
export async function signInWithGoogle(confirmed = false): Promise<void> {
  const identity = googleIdentity(ytAuthSnapshot());
  if (!identity) return;
  allowGoogleSignIn();
  await alone(async () => {
    // Another tab may have done it while this one waited.
    if (marbleAccount()?.google !== identity) await signIn(identity, confirmed);
  }, true);
}

/** Mounted once, in the shell. */
export function useFollowGoogle(): void {
  const status = useYtAuth();
  const auth = status.state === 'ready' ? status.auth : null;
  const account = useMarbleAccount((s) => s.account);
  const busy = useGoogleLink((s) => s.busy);
  useEffect(() => {
    if (!auth || busy) return;
    void followGoogle(auth);
    // A try that was put off, or failed, comes round again.
    const again = setInterval(() => void followGoogle(auth), 15 * 60_000);
    return () => clearInterval(again);
  }, [auth, account, busy]);
}
