import axios from 'axios';
import { toast } from 'sonner';
import keycloak from '../auth/keycloak';
import i18n from '../i18n';

declare module 'axios' {
  interface AxiosRequestConfig {
    /**
     * Error statuses the caller handles itself, so the response interceptor shows no toast
     * for them (e.g. `[429]` when the page shows its own cooldown message). Other errors
     * still toast as usual.
     */
    skipErrorToastStatuses?: number[];
    /**
     * The caller shows its own error for every failure, including network errors, so the
     * response interceptor shows no toast at all.
     */
    skipErrorToast?: boolean;
  }
}

// Keys into the `errors` i18n namespace. Only the coarse category is translated —
// the detailed `message` text stays English (ADR-0037's deliberate scope cut).
const ERROR_CATEGORY_KEYS: Record<string, string> = {
  'Not Found': 'errors:notFound',
  'Conflict': 'errors:conflict',
  'Bad Request': 'errors:badRequest',
  'Validation Error': 'errors:validationError',
  'Forbidden': 'errors:forbidden',
  'Internal Server Error': 'errors:internalServerError',
  'Too Many Requests': 'errors:tooManyRequests',
};

export const API_BASE_URL: string = import.meta.env.VITE_API_URL ?? 'http://localhost:8080';

/**
 * A fresh access token for an API call, or null when not logged in. Refreshes the token
 * if it expires within 30s; if that fails, the session is gone and Keycloak's login page
 * takes over. Also used by fetch-based calls that can't go through axios (the
 * notification stream).
 */
export async function getAccessToken(): Promise<string | null> {
  if (!keycloak.authenticated) return null;
  try {
    await keycloak.updateToken(30);
  } catch {
    keycloak.login();
  }
  return keycloak.token ?? null;
}

/**
 * ADR-0067: a locked org's calls get 402 `OrgLocked` (outside the lock-out allowlist) once the lock-out switch is on.
 * The org may have locked while the app was open, so the caller reloads the org (`onOrgLocked`) and the paywall takes
 * over without a page reload. No toast: the paywall is the message.
 */
export function isOrgLockedError(error: unknown): boolean {
  if (!axios.isAxiosError(error) || error.response?.status !== 402) return false;
  return (error.response.data as { error?: string } | undefined)?.error === 'OrgLocked';
}

const orgLockedHandlers = new Set<() => void>();

/** Runs `handler` on every 402 `OrgLocked` response. Returns a function that removes it. */
export function onOrgLocked(handler: () => void): () => void {
  orgLockedHandlers.add(handler);
  return () => {
    orgLockedHandlers.delete(handler);
  };
}

const apiClient = axios.create({
  baseURL: API_BASE_URL,
});

apiClient.interceptors.request.use(async (config) => {
  const token = await getAccessToken();
  if (token) {
    config.headers['Authorization'] = `Bearer ${token}`;
  }
  return config;
});

apiClient.interceptors.response.use(
  (response) => response,
  (error) => {
    // A request aborted on purpose (e.g. TanStack Query cancelling a fetch) isn't an error
    // to show the user.
    if (axios.isCancel(error)) return Promise.reject(error);
    if (axios.isAxiosError(error)) {
      const status = error.response?.status;
      const method = error.config?.method?.toLowerCase();
      const url = error.config?.url ?? '';
      // 401 — keycloak handles auth redirects
      // 404 on GET — components handle missing state silently (e.g. deleted schedule)
      // 403 on /super-admin/** — the route redirects as if it doesn't exist, so a
      // toast revealing "Forbidden" would defeat that (see SuperAdminPricingPage)
      if (isOrgLockedError(error)) {
        orgLockedHandlers.forEach((handler) => handler());
        return Promise.reject(error);
      }
      if (error.config?.skipErrorToast) return Promise.reject(error);
      if (status === 401) return Promise.reject(error);
      if (status === 404 && method === 'get') return Promise.reject(error);
      if (status === 403 && url.includes('/super-admin/')) return Promise.reject(error);
      if (status !== undefined && error.config?.skipErrorToastStatuses?.includes(status)) {
        return Promise.reject(error);
      }

      const data = error.response?.data as { error?: string; message?: string } | undefined;
      const message: string = data?.message ?? error.message ?? i18n.t('errors:somethingWentWrong');
      const categoryKey = data?.error ? ERROR_CATEGORY_KEYS[data.error] : undefined;

      if (categoryKey) {
        toast.error(i18n.t(categoryKey), { description: message });
      } else {
        toast.error(message);
      }
    } else {
      toast.error(i18n.t('errors:networkError'));
    }
    return Promise.reject(error);
  },
);

export default apiClient;
