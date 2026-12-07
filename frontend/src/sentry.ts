// ADR-0065: browser error reporting to Sentry. Fully off without VITE_SENTRY_DSN (dev, tests, CI, E2E).
// No PII: no emails, names, IPs, query strings, URL fragments, cookies, headers or request bodies.
// Events keep only the user ID, the org ID tag, the environment and the release.

import * as Sentry from '@sentry/react';
import type { Breadcrumb, BrowserOptions, ErrorEvent } from '@sentry/react';

export interface SentryEnv {
  readonly VITE_SENTRY_DSN?: string;
  readonly VITE_SENTRY_ENVIRONMENT?: string;
  readonly VITE_SENTRY_RELEASE?: string;
}

const EMAIL = /[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/gi;
const JWT = /\beyJ[\w-]+\.[\w-]+\.[\w-]+/g;
// A URL inside free text, up to its query string or fragment, which is dropped.
const URL_WITH_QUERY = /(\bhttps?:\/\/[^\s?#"'<>]+)[?#][^\s"'<>]*/gi;
// Invite tokens sit in the path: /invite/<token> (page) and /api/invites/<token>(/accept).
const INVITE_TOKEN = /(\/invites?\/)[^/?#\s"'<>]+/gi;
// Breadcrumb data keys whose values can hold credentials.
const SECRET_KEY = /token|authori[sz]ation|password|secret|cookie|session|^code$|^state$/i;
const URL_KEYS = new Set(['url', 'from', 'to']);

/** Masks email addresses and JWTs and drops query strings and fragments from URLs in free text. */
export function scrubText(text: string): string {
  return text
    .replace(URL_WITH_QUERY, '$1')
    .replace(INVITE_TOKEN, '$1[token]')
    .replace(JWT, '[jwt]')
    .replace(EMAIL, '[email]');
}

/** Drops the query string and fragment (Keycloak returns its code and state there) and masks tokens and emails. */
export function scrubUrl(url: string): string {
  const cut = url.search(/[?#]/);
  return scrubText(cut === -1 ? url : url.slice(0, cut));
}

/** Breadcrumb data keeps only primitives: strings are scrubbed, objects (console arguments) and secrets dropped. */
function scrubData(data: Record<string, unknown>): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [key, value] of Object.entries(data)) {
    if (SECRET_KEY.test(key)) continue;
    if (typeof value === 'string') out[key] = URL_KEYS.has(key) ? scrubUrl(value) : scrubText(value);
    else if (typeof value === 'number' || typeof value === 'boolean') out[key] = value;
  }
  return out;
}

export function scrubBreadcrumb(breadcrumb: Breadcrumb): Breadcrumb {
  return {
    ...breadcrumb,
    message: breadcrumb.message === undefined ? undefined : scrubText(breadcrumb.message),
    data: breadcrumb.data ? scrubData(breadcrumb.data) : undefined,
  };
}

/** Strips everything ADR-0065 doesn't allow from an event before it leaves the browser. */
export function scrubEvent(event: ErrorEvent): ErrorEvent {
  const userId = event.user?.id;
  const userAgent = event.request?.headers?.['User-Agent'];
  return {
    ...event,
    user: userId === undefined ? undefined : { id: userId },
    request: event.request
      ? {
          url: event.request.url ? scrubUrl(event.request.url) : undefined,
          headers: userAgent ? { 'User-Agent': userAgent } : undefined,
        }
      : undefined,
    message: event.message === undefined ? undefined : scrubText(event.message),
    logentry: event.logentry
      ? { ...event.logentry, message: event.logentry.message && scrubText(event.logentry.message), params: undefined }
      : undefined,
    exception: event.exception
      ? {
          values: event.exception.values?.map((ex) => ({
            ...ex,
            value: ex.value === undefined ? undefined : scrubText(ex.value),
            stacktrace: ex.stacktrace
              ? {
                  ...ex.stacktrace,
                  frames: ex.stacktrace.frames?.map((frame) => ({
                    ...frame,
                    filename: frame.filename && scrubUrl(frame.filename),
                    abs_path: frame.abs_path && scrubUrl(frame.abs_path),
                    vars: undefined,
                  })),
                }
              : undefined,
          })),
        }
      : undefined,
    breadcrumbs: event.breadcrumbs?.map(scrubBreadcrumb),
    extra: event.extra ? scrubData(event.extra) : undefined,
  };
}

/**
 * Caps what one page load can send, so a render loop or a broken page doesn't use up the free quota:
 * at most `perKey` events with the same type and message, and `total` events overall. The SDK's
 * default dedupe integration already drops an event identical to the one just before it.
 */
export function createThrottle(perKey = 3, total = 30): (event: ErrorEvent) => boolean {
  const counts = new Map<string, number>();
  let sent = 0;
  return (event) => {
    const ex = event.exception?.values?.[0];
    const key = ex ? `${ex.type ?? ''}:${ex.value ?? ''}` : (event.message ?? '');
    const seen = counts.get(key) ?? 0;
    if (seen >= perKey || sent >= total) return false;
    counts.set(key, seen + 1);
    sent += 1;
    return true;
  };
}

/** Browser noise that says nothing about our code. */
export const IGNORE_ERRORS: Array<string | RegExp> = [
  /ResizeObserver loop/,
  // Requests the app or the browser cancelled (unmount, navigation, axios cancel)
  /AbortError/,
  /The (user|operation) aborted/i,
  /signal is aborted/i,
  /^CanceledError/,
  /^canceled$/,
  // Offline or a dropped connection; backend outages are caught by the uptime checks
  /^Network Error$/,
  /^(TypeError: )?(Failed to fetch|NetworkError when attempting to fetch resource\.|Load failed)$/,
  // A tab open across a deploy asks for chunks that no longer exist; the guide page offers a reload
  /Failed to fetch dynamically imported module/,
  /error loading dynamically imported module/,
  /Importing a module script failed/,
  /Loading (CSS )?chunk [\w-]+ failed/,
  /Unable to preload CSS/,
];

/** Errors thrown from browser extensions' own scripts. */
export const DENY_URLS: RegExp[] = [/^(chrome|moz|safari(-web)?|ms-browser)-extension:\/\//, /^webkit-masked-url:/];

export function sentryOptions(env: SentryEnv): BrowserOptions {
  const allow = createThrottle();
  return {
    dsn: env.VITE_SENTRY_DSN,
    environment: env.VITE_SENTRY_ENVIRONMENT || 'production',
    release: env.VITE_SENTRY_RELEASE || undefined,
    // SDK v11 replaced `sendDefaultPii` with `dataCollection`; this is its `sendDefaultPii: false`, stricter.
    // `userInfo: false` also makes Sentry not infer the IP address (`infer_ip: never`).
    dataCollection: {
      userInfo: false,
      cookies: false,
      httpHeaders: false,
      httpBodies: [],
      urlQueryParams: false,
      stackFrameVariables: false,
    },
    // Keep browser messages as they are ("Failed to fetch"), so IGNORE_ERRORS matches them.
    enhanceFetchErrorMessages: false,
    // No tracing, no replay (ADR-0065): no tracesSampleRate and no browserTracing/replay integrations.
    ignoreErrors: IGNORE_ERRORS,
    denyUrls: DENY_URLS,
    beforeBreadcrumb: (breadcrumb) => scrubBreadcrumb(breadcrumb),
    beforeSend: (event) => {
      const scrubbed = scrubEvent(event);
      return allow(scrubbed) ? scrubbed : null;
    },
  };
}

/** Starts Sentry when a DSN is set; returns whether it did. Call before rendering. */
export function initSentry(env: SentryEnv): boolean {
  if (!env.VITE_SENTRY_DSN) return false;
  Sentry.init(sentryOptions(env));
  return true;
}

/** Signed-in user's ID only (no email or name); null on logout. No-op while Sentry is off. */
export function setSentryUser(userId: string | null): void {
  Sentry.setUser(userId ? { id: userId } : null);
}

export function setSentryOrg(orgId: string | null): void {
  Sentry.setTag('org_id', orgId ?? undefined);
}

/**
 * Reports an error caught by the router's errorElement. Those errors never reach ErrorBoundary.
 * A route error response (the router's 404/405, a thrown Response) isn't a code error and is skipped.
 */
export function reportRouteError(error: unknown, isRouteResponse: (error: unknown) => boolean): void {
  if (!isRouteResponse(error)) Sentry.captureException(error);
}
