import { afterEach, beforeEach, describe, expect, it, vi, type Mock } from 'vitest';
import { defaults, type Preferences } from './usePreferences';
import { readSignupLinkParams } from '../features/earlyAccess/emailSignup';
import {
  ANONYMOUS_CACHE_KEY,
  MIGRATED_BY_KEY,
  PreferenceSaveQueue,
  applyUrlLocale,
  decideInitialPreferences,
  mergeLoadedPreferences,
  mergeUploadPatch,
  readFirstPaint,
  readUrlLocale,
  urlWithoutLang,
  readUnsaved,
  unsavedKey,
  userCacheKey,
  writeUnsaved,
} from './preferencesSync';

const ALICE = 'alice-id';
const BOB = 'bob-id';

// Vitest runs in node: a minimal in-memory localStorage.
function stubLocalStorage(initial: Record<string, string> = {}): Map<string, string> {
  const store = new Map(Object.entries(initial));
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => store.get(key) ?? null,
    setItem: (key: string, value: string) => void store.set(key, value),
    removeItem: (key: string) => void store.delete(key),
  });
  return store;
}

describe('readFirstPaint', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('uses the anonymous cache before login', () => {
    stubLocalStorage({ [ANONYMOUS_CACHE_KEY]: JSON.stringify({ theme: 'dark' }) });
    expect(readFirstPaint(null).theme).toBe('dark');
  });

  it("uses the user's own cache when there is one", () => {
    stubLocalStorage({
      [ANONYMOUS_CACHE_KEY]: JSON.stringify({ theme: 'dark' }),
      [userCacheKey(ALICE)]: JSON.stringify({ theme: 'light' }),
    });
    expect(readFirstPaint(ALICE).theme).toBe('light');
  });

  it('uses the legacy values when they may still become this user', () => {
    stubLocalStorage({ [ANONYMOUS_CACHE_KEY]: JSON.stringify({ theme: 'dark' }) });
    expect(readFirstPaint(ALICE).theme).toBe('dark');
  });

  it("never shows another user's legacy values", () => {
    stubLocalStorage({ [ANONYMOUS_CACHE_KEY]: JSON.stringify({ theme: 'dark' }), [MIGRATED_BY_KEY]: ALICE });
    expect(readFirstPaint(BOB)).toEqual(defaults);
  });

  it('gives the defaults for an unreadable cache', () => {
    stubLocalStorage({ [userCacheKey(ALICE)]: '{not json' });
    expect(readFirstPaint(ALICE)).toEqual(defaults);
  });
});

describe('readUrlLocale (JOB-472)', () => {
  it('reads lang=sr and lang=en', () => {
    expect(readUrlLocale('?lang=sr')).toBe('sr');
    expect(readUrlLocale('?lang=en')).toBe('en');
  });

  it('ignores the case and surrounding spaces', () => {
    expect(readUrlLocale('?lang=SR')).toBe('sr');
    expect(readUrlLocale('?lang=En')).toBe('en');
    expect(readUrlLocale('?lang=%20sr%20')).toBe('sr');
  });

  it('ignores an unknown, empty or missing lang', () => {
    expect(readUrlLocale('?lang=xx')).toBeNull();
    expect(readUrlLocale('?lang=sr-Latn')).toBeNull();
    expect(readUrlLocale('?lang=')).toBeNull();
    expect(readUrlLocale('?utm_campaign=x')).toBeNull();
    expect(readUrlLocale('')).toBeNull();
  });

  it('finds lang among other parameters, which still reach the sign-up', () => {
    const search = '?utm_source=meta&lang=sr&utm_campaign=dec-carousel-sr&code=trial';
    expect(readUrlLocale(search)).toBe('sr');
    expect(readSignupLinkParams(new URLSearchParams(search))).toEqual({
      code: 'trial',
      utmSource: 'meta',
      utmMedium: undefined,
      utmCampaign: 'dec-carousel-sr',
    });
  });
});

describe('urlWithoutLang (JOB-472)', () => {
  it('removes lang and keeps every other parameter, in order, and the hash', () => {
    const href = 'https://opsclear.app/early-access?utm_source=meta&lang=sr&utm_campaign=dec-carousel-sr&code=trial#form';
    const stripped = urlWithoutLang(href);
    expect(stripped).toBe('/early-access?utm_source=meta&utm_campaign=dec-carousel-sr&code=trial#form');
    expect(readSignupLinkParams(new URL(stripped!, href).searchParams)).toEqual({
      code: 'trial',
      utmSource: 'meta',
      utmMedium: undefined,
      utmCampaign: 'dec-carousel-sr',
    });
  });

  it('leaves no "?" when lang was the only parameter', () => {
    expect(urlWithoutLang('https://opsclear.app/features?lang=SR')).toBe('/features');
  });

  it('removes an unknown lang too', () => {
    expect(urlWithoutLang('https://opsclear.app/?lang=xx&utm_campaign=x')).toBe('/?utm_campaign=x');
  });

  it('gives null when there is no lang to remove', () => {
    expect(urlWithoutLang('https://opsclear.app/early-access?utm_campaign=x')).toBeNull();
    expect(urlWithoutLang('https://opsclear.app/')).toBeNull();
  });
});

describe('applyUrlLocale (JOB-472)', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("sets an anonymous visitor's locale and keeps their other values", () => {
    const store = stubLocalStorage({ [ANONYMOUS_CACHE_KEY]: JSON.stringify({ theme: 'dark', locale: 'en' }) });
    applyUrlLocale(null, '?lang=sr&utm_campaign=x');
    expect(JSON.parse(store.get(ANONYMOUS_CACHE_KEY)!)).toMatchObject({ theme: 'dark', locale: 'sr' });
    expect(readFirstPaint(null).locale).toBe('sr');
  });

  it('starts from the defaults for a first visit', () => {
    stubLocalStorage();
    applyUrlLocale(null, '?lang=sr');
    expect(readFirstPaint(null)).toEqual({ ...defaults, locale: 'sr' });
  });

  it('leaves the anonymous cache alone for an unknown lang', () => {
    const store = stubLocalStorage({ [ANONYMOUS_CACHE_KEY]: JSON.stringify({ locale: 'sr' }) });
    applyUrlLocale(null, '?lang=xx');
    expect(store.get(ANONYMOUS_CACHE_KEY)).toBe(JSON.stringify({ locale: 'sr' }));
  });

  it("never changes a logged-in user's saved language", () => {
    const store = stubLocalStorage({ [userCacheKey(ALICE)]: JSON.stringify({ locale: 'en' }) });
    applyUrlLocale(ALICE, '?lang=sr');
    expect(store.has(ANONYMOUS_CACHE_KEY)).toBe(false);
    expect(store.get(userCacheKey(ALICE))).toBe(JSON.stringify({ locale: 'en' }));
    expect(readFirstPaint(ALICE).locale).toBe('en');
  });
});

describe('unsaved changes', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('are stored per user, sanitized when read, and removed once empty', () => {
    const store = stubLocalStorage();
    writeUnsaved(ALICE, { theme: 'dark' });
    expect(store.get(unsavedKey(ALICE))).toBe('{"theme":"dark"}');
    expect(readUnsaved(BOB)).toEqual({});

    store.set(unsavedKey(ALICE), JSON.stringify({ theme: 'dark', locale: 'de' }));
    expect(readUnsaved(ALICE)).toEqual({ theme: 'dark' });

    writeUnsaved(ALICE, {});
    expect(store.has(unsavedKey(ALICE))).toBe(false);
  });
});

describe('cache keys', () => {
  it('uses a per-user key next to the anonymous (legacy) one', () => {
    expect(ANONYMOUS_CACHE_KEY).toBe('opsclear:preferences');
    expect(userCacheKey(ALICE)).toBe('opsclear:preferences:alice-id');
    expect(MIGRATED_BY_KEY).toBe('opsclear:preferences:migratedBy');
  });
});

describe('decideInitialPreferences', () => {
  const legacy = JSON.stringify({ theme: 'dark', locale: 'sr' });

  it('uses the server values, sanitized over the defaults, when the server has any', () => {
    const result = decideInitialPreferences({
      serverUi: { theme: 'light', dueSoonDays: 99, unknown: 'x' },
      legacyRaw: legacy,
      migratedBy: null,
      userId: ALICE,
    });
    expect(result).toEqual({ kind: 'server', prefs: { ...defaults, theme: 'light' } });
  });

  it('uploads the legacy key when the server is empty and it was never uploaded', () => {
    const result = decideInitialPreferences({ serverUi: {}, legacyRaw: legacy, migratedBy: null, userId: ALICE });
    expect(result).toEqual({
      kind: 'upload',
      prefs: { ...defaults, theme: 'dark', locale: 'sr' },
      patch: { theme: 'dark', locale: 'sr' },
    });
  });

  it('uploads again for the user the marker names', () => {
    const result = decideInitialPreferences({ serverUi: {}, legacyRaw: legacy, migratedBy: ALICE, userId: ALICE });
    expect(result.kind).toBe('upload');
  });

  it('does not upload for a different user than the marker names', () => {
    const result = decideInitialPreferences({ serverUi: {}, legacyRaw: legacy, migratedBy: ALICE, userId: BOB });
    expect(result).toEqual({ kind: 'defaults', prefs: defaults });
  });

  it('uses the defaults when the server is empty and there is no legacy key', () => {
    const result = decideInitialPreferences({ serverUi: {}, legacyRaw: null, migratedBy: null, userId: ALICE });
    expect(result).toEqual({ kind: 'defaults', prefs: defaults });
  });

  it.each(['{not json', '"dark"', '[]', JSON.stringify({ theme: 'purple', other: 1 })])(
    'uses the defaults when the legacy key %s has nothing valid',
    (legacyRaw) => {
      const result = decideInitialPreferences({ serverUi: {}, legacyRaw, migratedBy: null, userId: ALICE });
      expect(result).toEqual({ kind: 'defaults', prefs: defaults });
    },
  );

  it('uploads only the valid legacy values', () => {
    const result = decideInitialPreferences({
      serverUi: {},
      legacyRaw: JSON.stringify({ theme: 'dark', locale: 'de', stray: true }),
      migratedBy: null,
      userId: ALICE,
    });
    expect(result).toMatchObject({ kind: 'upload', patch: { theme: 'dark' } });
  });
});

describe('PreferenceSaveQueue', () => {
  let saves: Partial<Preferences>[];
  let failNext: boolean;
  let onFailure: Mock<(error: unknown) => void>;
  let queue: PreferenceSaveQueue;

  beforeEach(() => {
    vi.useFakeTimers();
    saves = [];
    failNext = false;
    onFailure = vi.fn<(error: unknown) => void>();
    queue = new PreferenceSaveQueue({
      save: async (patch) => {
        saves.push(patch);
        if (failNext) {
          failNext = false;
          throw new Error('offline');
        }
      },
      onFailure,
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('saves the changed keys together 500 ms after the last change', async () => {
    queue.queue({ theme: 'dark' });
    await vi.advanceTimersByTimeAsync(400);
    queue.queue({ locale: 'sr' });
    await vi.advanceTimersByTimeAsync(400);
    expect(saves).toEqual([]);

    await vi.advanceTimersByTimeAsync(100);
    expect(saves).toEqual([{ theme: 'dark', locale: 'sr' }]);
  });

  it('keeps a failed change and retries it with the next one, reporting the failure once', async () => {
    failNext = true;
    queue.queue({ theme: 'dark' });
    await vi.advanceTimersByTimeAsync(500);
    expect(onFailure).toHaveBeenCalledTimes(1);
    expect(queue.unsaved).toEqual({ theme: 'dark' });

    queue.queue({ locale: 'sr' });
    await vi.advanceTimersByTimeAsync(500);
    expect(saves[1]).toEqual({ theme: 'dark', locale: 'sr' });
    expect(queue.unsaved).toEqual({});
  });

  it('reports one failure per run of failures', async () => {
    queue = new PreferenceSaveQueue({ save: () => Promise.reject(new Error('down')), onFailure });
    queue.queue({ theme: 'dark' });
    await vi.advanceTimersByTimeAsync(500);
    queue.queue({ theme: 'light' });
    await vi.advanceTimersByTimeAsync(500);
    expect(onFailure).toHaveBeenCalledTimes(1);
    expect(queue.unsaved).toEqual({ theme: 'light' });
  });

  it('reports again after a success followed by a new failure', async () => {
    failNext = true;
    queue.queue({ theme: 'dark' });
    await vi.advanceTimersByTimeAsync(500);
    queue.queue({ locale: 'sr' });
    await vi.advanceTimersByTimeAsync(500);
    failNext = true;
    queue.queue({ rowDensity: 'COMPACT' });
    await vi.advanceTimersByTimeAsync(500);
    expect(onFailure).toHaveBeenCalledTimes(2);
  });

  it('flush saves right away and says whether it worked', async () => {
    queue.queue({ theme: 'dark' });
    await expect(queue.flush()).resolves.toBe(true);
    expect(saves).toEqual([{ theme: 'dark' }]);

    failNext = true;
    queue.queue({ theme: 'light' });
    await expect(queue.flush()).resolves.toBe(false);
  });

  it('flush with nothing queued saves nothing', async () => {
    await expect(queue.flush()).resolves.toBe(true);
    expect(saves).toEqual([]);
  });

  it('reports everything not saved yet, including a save in flight, and saves leftovers from an earlier load', async () => {
    const reported: Partial<Preferences>[] = [];
    let resolve: () => void = () => {};
    queue = new PreferenceSaveQueue({
      save: () => new Promise<void>((r) => { resolve = r; }),
      onFailure,
      initial: { locale: 'sr' },
      onUnsavedChange: (unsaved) => reported.push(unsaved),
    });
    expect(queue.unsaved).toEqual({ locale: 'sr' });

    queue.queue({ theme: 'dark' });
    expect(reported.at(-1)).toEqual({ locale: 'sr', theme: 'dark' });

    const flushing = queue.flush();
    expect(queue.unsaved).toEqual({ locale: 'sr', theme: 'dark' });
    resolve();
    await flushing;
    expect(reported.at(-1)).toEqual({});
  });

  it('runs one save at a time', async () => {
    const resolvers: (() => void)[] = [];
    const sent: Partial<Preferences>[] = [];
    queue = new PreferenceSaveQueue({
      save: (patch) => {
        sent.push(patch);
        return new Promise<void>((r) => resolvers.push(r));
      },
      onFailure,
    });
    queue.queue({ theme: 'dark' });
    const first = queue.flush();
    queue.queue({ locale: 'sr' });
    const second = queue.flush();
    await Promise.resolve();
    expect(sent).toEqual([{ theme: 'dark' }]);

    resolvers[0]();
    await first;
    await vi.waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]).toEqual({ locale: 'sr' });
    resolvers[1]();
    await expect(second).resolves.toBe(true);
  });

  it('a change made while a save is in flight wins over the failed one', async () => {
    let reject: (e: Error) => void = () => {};
    queue = new PreferenceSaveQueue({
      save: () => new Promise((_, r) => { reject = r; }),
      onFailure,
    });
    queue.queue({ theme: 'dark' });
    const flushing = queue.flush();
    queue.queue({ theme: 'light' });
    reject(new Error('down'));
    await flushing;
    expect(queue.unsaved).toEqual({ theme: 'light' });
    queue.cancel();
  });
});

describe('mergeLoadedPreferences', () => {
  const server: Preferences = { ...defaults, theme: 'light', hideCompletedFromAll: false };

  it('keeps a change that was already saved while the GET was in flight (the response is older)', () => {
    // The user chose Dark, the save finished (nothing unsaved), then the older GET answered.
    const current: Preferences = { ...server, theme: 'dark' };
    const merged = mergeLoadedPreferences(server, current, new Set(['theme']), {});
    expect(merged.theme).toBe('dark');
  });

  it('keeps unsaved changes, and takes the server value for everything the user did not touch', () => {
    const current: Preferences = { ...server, hideCompletedFromAll: true };
    const merged = mergeLoadedPreferences(server, current, new Set(), { hideCompletedFromAll: true });
    expect(merged).toEqual({ ...server, hideCompletedFromAll: true });
  });

  it('uses the server values when the user changed nothing', () => {
    expect(mergeLoadedPreferences(server, defaults, new Set(), {})).toEqual(server);
  });
});

describe('merge precedence', () => {
  const server: Preferences = { ...defaults, theme: 'light' };

  it('an unsaved value beats a changed one for the same key (it is the newer change)', () => {
    // Saved Dark, then chose System, which is not saved yet.
    const current: Preferences = { ...server, theme: 'dark' };
    const merged = mergeLoadedPreferences(server, current, new Set(['theme']), { theme: 'system' });
    expect(merged.theme).toBe('system');
  });

  it('the first-login upload does not overwrite a change saved while the load was in flight', () => {
    // Legacy key says Light + compact rows. The user chose Dark meanwhile and it was saved.
    const current: Preferences = { ...defaults, theme: 'dark', rowDensity: 'COMPACT' };
    const patch = mergeUploadPatch({ theme: 'light', rowDensity: 'COMPACT' }, current, new Set(['theme']), {});
    expect(patch).toEqual({ theme: 'dark', rowDensity: 'COMPACT' });
  });

  it('the upload also keeps unsaved values over changed and legacy ones', () => {
    const current: Preferences = { ...defaults, theme: 'dark' };
    const patch = mergeUploadPatch({ theme: 'light' }, current, new Set(['theme']), { theme: 'system' });
    expect(patch).toEqual({ theme: 'system' });
  });
});
