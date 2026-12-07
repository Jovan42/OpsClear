import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { RouterProvider } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ReactQueryDevtools } from '@tanstack/react-query-devtools';
import { AuthProvider } from './auth/AuthContext';
import ErrorBoundary from './components/ErrorBoundary';
import PreferencesProvider from './hooks/PreferencesProvider';
import { OrgProvider } from './features/org/OrgContext';
import { invalidateMyOrg } from './features/org/useOrganisation';
import { isOrgLockedError, onOrgLocked } from './api/client';
import { router } from './router';
import { initSentry } from './sentry';
import './i18n';
import './index.css';

// ADR-0065: error reporting, only when VITE_SENTRY_DSN is set at build time. Before rendering.
initSentry({
  VITE_SENTRY_DSN: import.meta.env.VITE_SENTRY_DSN as string | undefined,
  VITE_SENTRY_ENVIRONMENT: import.meta.env.VITE_SENTRY_ENVIRONMENT as string | undefined,
  VITE_SENTRY_RELEASE: import.meta.env.VITE_SENTRY_RELEASE as string | undefined,
});

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 30_000,
      // A locked org's 402 (ADR-0067) won't change on a retry
      retry: (failureCount, error) => !isOrgLockedError(error) && failureCount < 1,
      refetchOnWindowFocus: false,
    },
  },
});

// ADR-0067: a 402 OrgLocked reloads the org, so the paywall shows without a page reload.
onOrgLocked(() => invalidateMyOrg(queryClient));

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <ErrorBoundary>
      <AuthProvider>
        {/* Inside AuthProvider: preferences sync per user (ADR-0061). */}
        <PreferencesProvider>
          <OrgProvider>
            <QueryClientProvider client={queryClient}>
              <RouterProvider router={router} />
              <ReactQueryDevtools initialIsOpen={false} />
            </QueryClientProvider>
          </OrgProvider>
        </PreferencesProvider>
      </AuthProvider>
    </ErrorBoundary>
  </StrictMode>,
);
