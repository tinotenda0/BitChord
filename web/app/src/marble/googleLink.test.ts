import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { YtAuthState } from '@bitchord/shared/bridge';

const store = new Map<string, string>();
vi.stubGlobal('localStorage', {
  getItem: (k: string) => store.get(k) ?? null,
  setItem: (k: string, v: string) => void store.set(k, String(v)),
  removeItem: (k: string) => void store.delete(k),
});
let auth: YtAuthState;
const createPlaylist = vi.fn(async (..._args: unknown[]) => 'PLproof00001');
const deletePlaylist = vi.fn(async (_id: string) => undefined);
vi.mock('@/data/music/api', () => ({ createPlaylist: (...a: unknown[]) => createPlaylist(...a), deletePlaylist: (id: string) => deletePlaylist(id) }));
vi.mock('@/extension/useYtAuth', () => ({ ytAuthSnapshot: () => auth, useYtAuth: () => ({ state: 'checking' }) }));
vi.mock('@/party/listenTogether', () => ({ webDeviceName: () => 'Test PC' }));
vi.mock('@/state/toast', () => ({ toast: vi.fn() }));

const { followGoogle, googleIdentity, signInWithGoogle, useGoogleLink } = await import('./googleLink');
const account = await import('./account');

function person(email: string, authUser = '0'): YtAuthState {
  // As YouTube answers for a real account: a handle, and no email.
  const handle = `@${email.split('@')[0]!}`;
  const channel = { id: `${authUser}:own`, name: handle, handle, avatarUrl: null, brand: false };
  return {
    browserSignedIn: true, connected: true, signedIn: true, problem: null,
    accounts: [{ authUser, name: handle, email: null, avatarUrl: null, channels: [channel] }],
    active: { ...channel, authUser },
  };
}

/** Marble, answering the link call with [reply]. */
function marble(reply: { status?: number; body: unknown }) {
  const calls: { url: string; body: Record<string, unknown> | null }[] = [];
  vi.stubGlobal('fetch', vi.fn(async (url: string, init?: { body?: string }) => {
    calls.push({ url, body: init?.body ? (JSON.parse(init.body) as Record<string, unknown>) : null });
    if (url.endsWith('/google-link/code')) return new Response(JSON.stringify({ code: 'BitChord sign-in abc' }));
    if (url.includes('/rest/')) return new Response(JSON.stringify({ 'subsonic-response': { status: 'ok' } }));
    return new Response(JSON.stringify(reply.body), { status: reply.status ?? 200 });
  }));
  return calls;
}

beforeEach(() => {
  store.clear();
  createPlaylist.mockClear();
  deletePlaylist.mockClear();
  account.useMarbleAccount.setState({ account: null });
  useGoogleLink.setState({ busy: false, problem: null });
  auth = person('tino@example.com');
});

describe('marble following Google', () => {
  it('signs a new device in from Google alone, and cleans up', async () => {
    const calls = marble({ body: { username: 'tino', password: 'dk_1' } });
    await followGoogle(auth);
    expect(account.marbleAccount()).toEqual({ username: 'tino', password: 'dk_1', google: '@tino' });
    expect(createPlaylist).toHaveBeenCalledWith('BitChord sign-in abc', [], expect.any(String), 'UNLISTED');
    await vi.waitFor(() => expect(deletePlaylist).toHaveBeenCalledWith('PLproof00001'));
    expect(calls.at(-1)?.body?.login).toBeNull();
  });

  it('links with a typed password, never sending it, and swaps it for a key', async () => {
    marble({ body: {} });
    await account.signInToMarble('tino', 'hunter2');
    const calls = marble({ body: { username: 'tino', password: 'dk_1' } });
    await followGoogle(auth);
    expect(calls.at(-1)?.body?.login).toMatchObject({ user: 'tino' });
    expect(JSON.stringify(calls)).not.toContain('hunter2');
    expect(JSON.stringify([...store.values()])).not.toContain('hunter2');
    expect(account.marbleAccount()?.password).toBe('dk_1');
  });

  it('keeps the password sign-in when linking is refused, and does not keep asking', async () => {
    marble({ body: {} });
    await account.signInToMarble('tino', 'hunter2');
    marble({ status: 409, body: { error: 'confirm_link' } });
    await followGoogle(auth);
    await followGoogle(auth);
    expect(account.marbleAccount()?.password).toBe('hunter2');
    expect(useGoogleLink.getState().problem).toBe('confirm_link');
    expect(createPlaylist).toHaveBeenCalledTimes(1);
  });

  it('switches between two people without proving anything twice', async () => {
    marble({ body: { username: 'tino', password: 'dk_t' } });
    await followGoogle(auth);
    marble({ body: { username: 'sam', password: 'dk_s' } });
    auth = person('sam@example.com', '1');
    await followGoogle(auth);
    expect(account.marbleAccount()?.username).toBe('sam');
    auth = person('tino@example.com');
    await followGoogle(auth);
    expect(account.marbleAccount()?.username).toBe('tino');
    expect(createPlaylist).toHaveBeenCalledTimes(2);
  });

  it('never leaves one person signed in as another', async () => {
    marble({ body: { username: 'tino', password: 'dk_t' } });
    await followGoogle(auth);
    marble({ status: 404, body: { error: 'not_linked' } });
    // Same position in the cookie jar, different person.
    auth = person('stranger@example.com');
    await followGoogle(auth);
    expect(account.marbleAccount()).toBeNull();
    expect(useGoogleLink.getState().problem).toBe('not_linked');
  });

  it('drops a key when the person changes while marble is answering', async () => {
    marble({ body: { username: 'tino', password: 'dk_t' } });
    createPlaylist.mockImplementationOnce(async () => {
      auth = person('sam@example.com', '1');
      return 'PLproof00001';
    });
    await followGoogle(person('tino@example.com'));
    expect(account.marbleAccount()).toBeNull();
  });

  it('deletes the playlist as whoever ended up making it, and may try again at once', async () => {
    marble({ body: { username: 'tino', password: 'dk_t' } });
    createPlaylist.mockImplementationOnce(async () => {
      auth = person('sam@example.com', '1');
      return 'PLsams000001';
    });
    await followGoogle(person('tino@example.com'));
    expect(deletePlaylist).toHaveBeenCalledWith('PLsams000001');
    auth = person('tino@example.com');
    await followGoogle(auth);
    expect(account.marbleAccount()?.username).toBe('tino');
  });

  it('gives up on a playlist that will never delete', async () => {
    marble({ body: { username: 'tino', password: 'dk_1' } });
    deletePlaylist.mockRejectedValue(new Error('gone'));
    for (let i = 0; i < 8; i++) await followGoogle(auth);
    deletePlaylist.mockResolvedValue(undefined);
    expect(deletePlaylist).toHaveBeenCalledTimes(5);
  });

  it('steps out when the new person cannot be told apart', async () => {
    marble({ body: { username: 'tino', password: 'dk_1' } });
    await followGoogle(auth);
    auth = person('x@example.com');
    auth.active!.handle = 'No channel';
    await followGoogle(auth);
    expect(account.marbleAccount()).toBeNull();
  });

  it('stays signed out after signing out by hand, until asked', async () => {
    marble({ body: { username: 'tino', password: 'dk_1' } });
    await followGoogle(auth);
    account.signOutOfMarble();
    await followGoogle(auth);
    expect(account.marbleAccount()).toBeNull();
    await signInWithGoogle();
    expect(account.marbleAccount()?.username).toBe('tino');
  });

  it('forgets every key when Google is signed out, but not a password sign-in', async () => {
    marble({ body: { username: 'tino', password: 'dk_1' } });
    await followGoogle(auth);
    const out: YtAuthState = { ...auth, browserSignedIn: false, signedIn: false, accounts: [], active: null };
    await followGoogle(out);
    expect(account.marbleAccount()).toBeNull();
    expect(JSON.stringify([...store.values()])).not.toContain('dk_1');
    await account.signInToMarble('tino', 'hunter2');
    await followGoogle(out);
    expect(account.marbleAccount()?.password).toBe('hunter2');
  });

  it('retries a playlist it could not delete', async () => {
    marble({ body: { username: 'tino', password: 'dk_1' } });
    deletePlaylist.mockRejectedValueOnce(new Error('offline'));
    await followGoogle(auth);
    await vi.waitFor(() => expect(deletePlaylist).toHaveBeenCalledTimes(1));
    await followGoogle(auth);
    await vi.waitFor(() => expect(deletePlaylist).toHaveBeenCalledTimes(2));
    await vi.waitFor(() => expect(store.get('bitchord:marble-google-playlists')).toBe('{}'));
  });

  it('goes by the handle, then the email, and will not guess without either', () => {
    const someone = person('x@example.com');
    expect(googleIdentity(someone)).toBe('@x');
    // What YouTube puts there for an account with no handle.
    someone.active!.handle = 'No channel';
    expect(googleIdentity(someone)).toBeNull();
    someone.accounts[0]!.email = 'X@example.com';
    expect(googleIdentity(someone)).toBe('x@example.com|own');
  });
});
