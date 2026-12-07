import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as Sentry from '@sentry/react';
import type { ErrorEvent } from '@sentry/react';
import { isRouteErrorResponse } from 'react-router-dom';
import {
  createThrottle,
  initSentry,
  reportRouteError,
  scrubBreadcrumb,
  scrubEvent,
  scrubUrl,
  sentryOptions,
  setSentryUser,
} from './sentry';

vi.mock('@sentry/react', () => ({
  init: vi.fn(),
  setUser: vi.fn(),
  setTag: vi.fn(),
  captureException: vi.fn(),
}));

const DSN = 'https://public@o0.ingest.de.sentry.io/0';

function errorEvent(value: string, extra: Partial<ErrorEvent> = {}): ErrorEvent {
  return { type: undefined, exception: { values: [{ type: 'Error', value }] }, ...extra };
}

describe('initSentry', () => {
  beforeEach(() => vi.clearAllMocks());

  it('does nothing without a DSN', () => {
    expect(initSentry({})).toBe(false);
    expect(initSentry({ VITE_SENTRY_DSN: '' })).toBe(false);
    expect(Sentry.init).not.toHaveBeenCalled();
  });

  it('starts Sentry with the DSN, environment and release, and no tracing or replay', () => {
    expect(initSentry({ VITE_SENTRY_DSN: DSN, VITE_SENTRY_ENVIRONMENT: 'staging', VITE_SENTRY_RELEASE: 'abc1234' })).toBe(true);
    const options = vi.mocked(Sentry.init).mock.calls[0][0]!;
    expect(options).toMatchObject({ dsn: DSN, environment: 'staging', release: 'abc1234' });
    expect(options.dataCollection?.userInfo).toBe(false);
    expect(options.tracesSampleRate).toBeUndefined();
    expect(options.integrations).toBeUndefined();
  });

  it('defaults the environment to production and leaves an empty release unset', () => {
    const options = sentryOptions({ VITE_SENTRY_DSN: DSN, VITE_SENTRY_RELEASE: '' });
    expect(options.environment).toBe('production');
    expect(options.release).toBeUndefined();
  });
});

describe('setSentryUser', () => {
  it('sends the user ID only, and clears it on logout', () => {
    setSentryUser('user-1');
    expect(Sentry.setUser).toHaveBeenLastCalledWith({ id: 'user-1' });
    setSentryUser(null);
    expect(Sentry.setUser).toHaveBeenLastCalledWith(null);
  });
});

describe('scrubUrl', () => {
  it('drops the query string and the fragment', () => {
    expect(scrubUrl('https://opsclear.app/projects?search=x&email=a%40b.com')).toBe('https://opsclear.app/projects');
    expect(scrubUrl('https://opsclear.app/projects#state=s&code=c')).toBe('https://opsclear.app/projects');
  });

  it('masks invite tokens in the path', () => {
    expect(scrubUrl('https://opsclear.app/invite/abc123')).toBe('https://opsclear.app/invite/[token]');
    expect(scrubUrl('/api/invites/abc123/accept')).toBe('/api/invites/[token]/accept');
    expect(scrubUrl('/org/invites')).toBe('/org/invites');
  });
});

describe('scrubEvent', () => {
  it('strips query strings, emails, headers, cookies and everything but the user ID', () => {
    const event = scrubEvent(
      errorEvent('No member ana@example.com at https://opsclear.app/x?token=t', {
        message: 'Failed for bob@example.com',
        user: { id: 'user-1', email: 'ana@example.com', ip_address: '1.2.3.4', username: 'ana' },
        request: {
          url: 'https://opsclear.app/projects?q=secret',
          query_string: 'q=secret',
          cookies: { session: 'x' },
          headers: { 'User-Agent': 'UA', Referer: 'https://opsclear.app/?q=1', Authorization: 'Bearer t' },
          data: { password: 'p' },
        },
        breadcrumbs: [{ category: 'navigation', data: { from: '/a?x=1', to: '/b#code=2' } }],
      }),
    );
    expect(event.exception?.values?.[0].value).toBe('No member [email] at https://opsclear.app/x');
    expect(event.message).toBe('Failed for [email]');
    expect(event.user).toEqual({ id: 'user-1' });
    expect(event.request).toEqual({ url: 'https://opsclear.app/projects', headers: { 'User-Agent': 'UA' } });
    expect(event.breadcrumbs?.[0].data).toEqual({ from: '/a', to: '/b' });
  });
});

describe('scrubBreadcrumb', () => {
  it('masks emails, drops console arguments and token-like data', () => {
    const crumb = scrubBreadcrumb({
      category: 'console',
      message: 'invite sent to ana@example.com',
      data: { arguments: [{ email: 'ana@example.com' }], logger: 'console' },
    });
    expect(crumb.message).toBe('invite sent to [email]');
    expect(crumb.data).toEqual({ logger: 'console' });

    const xhr = scrubBreadcrumb({
      category: 'xhr',
      data: { method: 'POST', url: 'https://opsclear.app/realms/opsclear/token?code=c', status_code: 200, access_token: 't' },
    });
    expect(xhr.data).toEqual({ method: 'POST', url: 'https://opsclear.app/realms/opsclear/token', status_code: 200 });
  });

  it('masks JWTs in messages', () => {
    expect(scrubBreadcrumb({ message: 'token eyJhbGc.eyJzdWI.sig' }).message).toBe('token [jwt]');
  });
});

describe('createThrottle', () => {
  it('limits identical errors per page load and caps the total', () => {
    const allow = createThrottle(2, 3);
    expect(allow(errorEvent('a'))).toBe(true);
    expect(allow(errorEvent('a'))).toBe(true);
    expect(allow(errorEvent('a'))).toBe(false);
    expect(allow(errorEvent('b'))).toBe(true);
    expect(allow(errorEvent('c'))).toBe(false);
  });

  it('drops a throttled event in beforeSend', () => {
    const { beforeSend } = sentryOptions({ VITE_SENTRY_DSN: DSN });
    const results = Array.from({ length: 5 }, () => beforeSend!(errorEvent('same'), {}));
    expect(results.filter(Boolean)).toHaveLength(3);
  });
});

describe('ignoreErrors', () => {
  const patterns = sentryOptions({ VITE_SENTRY_DSN: DSN }).ignoreErrors!;
  const ignored = (message: string) => patterns.some((p) => (typeof p === 'string' ? message.includes(p) : p.test(message)));

  it('ignores browser noise', () => {
    expect(ignored('ResizeObserver loop completed with undelivered notifications.')).toBe(true);
    expect(ignored('AbortError: The user aborted a request.')).toBe(true);
    expect(ignored('TypeError: Failed to fetch dynamically imported module: https://opsclear.app/assets/x.js')).toBe(true);
    expect(ignored('Network Error')).toBe(true);
  });

  it('keeps real errors', () => {
    expect(ignored("TypeError: Cannot read properties of undefined (reading 'name')")).toBe(false);
  });
});

describe('reportRouteError', () => {
  beforeEach(() => vi.clearAllMocks());

  it('reports an error thrown while rendering a route', () => {
    const error = new Error('render failed');
    reportRouteError(error, isRouteErrorResponse);
    expect(Sentry.captureException).toHaveBeenCalledWith(error);
  });

  it("skips the router's own error responses, such as a 404", () => {
    reportRouteError({ status: 404, statusText: 'Not Found', internal: true, data: 'no route' }, isRouteErrorResponse);
    expect(Sentry.captureException).not.toHaveBeenCalled();
  });
});
