import { create } from 'zustand';
import { config } from '@/config';
import { md5 } from './md5';

/**
 * Fork: the marble account, used for two things only: Connect (this account's
 * own devices, on the party server) and listening stats. The library, search
 * and everything else come from YouTube Music through the extension.
 *
 * The login is kept in this browser, as the phone keeps it, because both of
 * marble's checks want a fresh md5(password + salt) each time. The password
 * itself never goes into a URL: every call carries the salted token.
 */

export interface MarbleAccount {
  username: string;
  /** The account's password, or this device's own key when [google] signed it in. */
  password: string;
  /** The Google identity that signed in (googleLink.ts); absent for a typed password. */
  google?: string;
}

interface AccountState {
  account: MarbleAccount | null;
}

const KEY = 'bitchord:marble-account';
/** Each Google identity's key on this device, so switching between people is instant. */
const GOOGLE_KEYS = 'bitchord:marble-google-keys';
/** Set when marble was signed out by hand: being signed in to Google doesn't undo that. */
const GOOGLE_OFF = 'bitchord:marble-google-off';
const DEVICE_ID = 'bitchord:marble-device-id';

function load(): MarbleAccount | null {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) ?? 'null') as Partial<MarbleAccount> | null;
    if (!raw?.username || !raw.password) return null;
    return { username: raw.username, password: raw.password, ...(raw.google && { google: raw.google }) };
  } catch {
    return null;
  }
}

export const useMarbleAccount = create<AccountState>()(() => ({ account: load() }));

export const marbleAccount = (): MarbleAccount | null => useMarbleAccount.getState().account;

/** Puts [account] in use (null for nobody), here and in this browser's storage. */
function putInUse(account: MarbleAccount | null): void {
  if (account) localStorage.setItem(KEY, JSON.stringify(account));
  else localStorage.removeItem(KEY);
  useMarbleAccount.setState({ account });
}

// Another tab signed in, out, or over to somebody else.
if (typeof window !== 'undefined') {
  window.addEventListener('storage', (event) => {
    if (event.key === KEY) useMarbleAccount.setState({ account: load() });
  });
}

// ---- Signed in with Google (googleLink.ts) ------------------------------------------------

function savedKeys(): Record<string, MarbleAccount> {
  try {
    return (JSON.parse(localStorage.getItem(GOOGLE_KEYS) ?? '{}') as Record<string, MarbleAccount> | null) ?? {};
  } catch {
    return {};
  }
}

function forgetKey(google: string): void {
  const { [google]: _gone, ...rest } = savedKeys();
  localStorage.setItem(GOOGLE_KEYS, JSON.stringify(rest));
}

export const googleSignInOff = (): boolean => localStorage.getItem(GOOGLE_OFF) !== null;
export const allowGoogleSignIn = (): void => localStorage.removeItem(GOOGLE_OFF);

/** Which device this is, to marble: its key is replaced, not added to, when it signs in again. */
export function marbleDeviceId(): string {
  let id = localStorage.getItem(DEVICE_ID);
  if (!id) {
    id = randomSalt() + randomSalt();
    localStorage.setItem(DEVICE_ID, id);
  }
  return id;
}

/** Signs in with the key marble gave this device for [google]. */
export function adoptGoogleKey(google: string, login: { username: string; password: string }): void {
  const account = { username: login.username, password: login.password, google };
  localStorage.setItem(GOOGLE_KEYS, JSON.stringify({ ...savedKeys(), [google]: account }));
  putInUse(account);
}

/** Switches to the account [google] signed in to before, if it did. */
export function switchToSavedKey(google: string): boolean {
  const saved = savedKeys()[google];
  if (saved) putInUse(saved);
  return !!saved;
}

/** Steps out of an account Google signed in to; one signed in with a password stays. */
export function leaveGoogleAccount(forgetEveryone = false): void {
  if (forgetEveryone) localStorage.removeItem(GOOGLE_KEYS);
  if (marbleAccount()?.google) putInUse(null);
}

/** Marble refused [account]. A device key that stopped working is dropped, so Google can fetch another. */
export function loginRejected(account: MarbleAccount): void {
  if (!account.google) return;
  if (savedKeys()[account.google]?.password === account.password) forgetKey(account.google);
  if (marbleAccount()?.password === account.password) putInUse(null);
}

export function randomSalt(): string {
  return Array.from(crypto.getRandomValues(new Uint8Array(8)), (b) => b.toString(16).padStart(2, '0')).join('');
}

/** The salted Subsonic login: what marble's gateway and the party server's Connect both check. */
export function tokenLogin(account: MarbleAccount): { user: string; token: string; salt: string } {
  const salt = randomSalt();
  return { user: account.username, token: md5(account.password + salt), salt };
}

export class MarbleError extends Error {}

/**
 * Calls a gateway endpoint (`/rest/<endpoint>.view`) as [account]. [body], when
 * given, is POSTed as JSON; the login always stays in the query, as a token.
 */
export async function gatewayCall<T = Record<string, unknown>>(
  endpoint: string,
  params: Record<string, string> = {},
  options: { account?: MarbleAccount; body?: unknown } = {},
): Promise<T> {
  const account = options.account ?? marbleAccount();
  if (!account) throw new MarbleError('Not signed in to marble.');
  const { user, token, salt } = tokenLogin(account);
  const query = new URLSearchParams({ u: user, t: token, s: salt, v: '1.16.1', c: 'BitChord-web', f: 'json', ...params });
  let response: Response;
  try {
    response = await fetch(`${config.marbleGatewayUrl}/rest/${endpoint}.view?${query}`, {
      method: options.body === undefined ? 'GET' : 'POST',
      // A simple request (no preflight) for the GETs; the JSON body needs its type.
      ...(options.body !== undefined && { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(options.body) }),
    });
  } catch {
    throw new MarbleError('Couldn’t reach marble.');
  }
  const json = (await response.json().catch(() => null)) as { 'subsonic-response'?: { status?: string; error?: { code?: number; message?: string } } } | null;
  const root = json?.['subsonic-response'];
  if (!response.ok || !root || root.status !== 'ok') {
    if (root?.error?.code === 40) loginRejected(account);
    throw new MarbleError(root?.error?.message || `Marble said ${response.status}.`);
  }
  return root as T;
}

/** Checks the login against marble, and keeps it only if marble accepts it. */
export async function signInToMarble(username: string, password: string): Promise<void> {
  const account = { username: username.trim(), password };
  if (!account.username || !account.password) throw new MarbleError('Enter your marble username and password.');
  await gatewayCall('ping', {}, { account });
  allowGoogleSignIn();
  putInUse(account);
}

export function signOutOfMarble(): void {
  const account = marbleAccount();
  localStorage.setItem(GOOGLE_OFF, '1');
  if (account?.google) {
    forgetKey(account.google);
    // Best effort: marble forgets the key too.
    void gatewayCall('removeDeviceKey', { deviceId: marbleDeviceId(), self: 'true' }, { account }).catch(() => undefined);
  }
  putInUse(null);
}
