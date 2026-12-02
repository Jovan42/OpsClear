import { AxiosError, type AxiosAdapter, type InternalAxiosRequestConfig } from 'axios';
import { QueryClient } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { toast } from 'sonner';
import apiClient, { isOrgLockedError, onOrgLocked } from './client';
import { invalidateMyOrg } from '../features/org/useOrganisation';

vi.mock('../auth/keycloak', () => ({ default: { authenticated: false } }));
vi.mock('../i18n', () => ({ default: { t: (key: string) => key } }));
vi.mock('sonner', () => ({ toast: { error: vi.fn() } }));

/** An adapter that answers every request with `status` and `data`, as the server would. */
function respondWith(status: number, data: unknown): AxiosAdapter {
  return (config: InternalAxiosRequestConfig) =>
    Promise.reject(
      new AxiosError('Request failed', String(status), config, null, {
        status,
        statusText: '',
        headers: {},
        config,
        data,
      }),
    );
}

const orgLocked = { error: 'OrgLocked', message: "Your organisation's trial has ended" };

// ADR-0067: a locked org's 402 reloads the org, so the paywall shows without a page reload.
describe('API client on 402 OrgLocked', () => {
  let queryClient: QueryClient;
  let removeHandler: () => void;

  beforeEach(() => {
    queryClient = new QueryClient();
    vi.spyOn(queryClient, 'invalidateQueries');
    removeHandler = onOrgLocked(() => invalidateMyOrg(queryClient));
    vi.mocked(toast.error).mockClear();
  });

  afterEach(() => removeHandler());

  it('invalidates the org query and shows no toast', async () => {
    await expect(apiClient.get('/api/projects', { adapter: respondWith(402, orgLocked) })).rejects.toBeInstanceOf(
      AxiosError,
    );
    expect(queryClient.invalidateQueries).toHaveBeenCalledWith(
      { queryKey: ['organisations', 'mine'] },
      { cancelRefetch: false },
    );
    expect(toast.error).not.toHaveBeenCalled();
  });

  it('leaves the org query alone for another error, and toasts as usual', async () => {
    await expect(
      apiClient.post('/api/projects', {}, { adapter: respondWith(403, { error: 'Forbidden', message: 'No' }) }),
    ).rejects.toBeInstanceOf(AxiosError);
    await expect(
      apiClient.post('/api/projects', {}, { adapter: respondWith(402, { error: 'Other', message: 'Pay' }) }),
    ).rejects.toBeInstanceOf(AxiosError);
    expect(queryClient.invalidateQueries).not.toHaveBeenCalled();
    expect(toast.error).toHaveBeenCalledTimes(2);
  });

  it('stops calling a removed handler', async () => {
    removeHandler();
    await expect(apiClient.get('/api/projects', { adapter: respondWith(402, orgLocked) })).rejects.toBeInstanceOf(
      AxiosError,
    );
    expect(queryClient.invalidateQueries).not.toHaveBeenCalled();
  });
});

describe('isOrgLockedError', () => {
  const config = { headers: {} } as InternalAxiosRequestConfig;
  const error = (status: number, data: unknown) =>
    new AxiosError('x', String(status), config, null, { status, statusText: '', headers: {}, config, data });

  it('matches only a 402 with the OrgLocked error', () => {
    expect(isOrgLockedError(error(402, orgLocked))).toBe(true);
    expect(isOrgLockedError(error(402, { error: 'PaymentRequired' }))).toBe(false);
    expect(isOrgLockedError(error(403, orgLocked))).toBe(false);
    expect(isOrgLockedError(new Error('network'))).toBe(false);
  });
});
