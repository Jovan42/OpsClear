import { describe, expect, it, vi } from 'vitest';
import * as Sentry from '@sentry/react';
import ErrorBoundary from './ErrorBoundary';

vi.mock('@sentry/react', () => ({ captureException: vi.fn() }));
vi.mock('../i18n', () => ({ default: { t: (key: string) => key } }));

// ADR-0065: render errors caught by the boundary go to Sentry with the component stack.
describe('ErrorBoundary', () => {
  it('reports the caught error to Sentry with the component stack', () => {
    const boundary = new ErrorBoundary({ children: null });
    const error = new Error('boom');

    boundary.componentDidCatch(error, { componentStack: '\n    at JobList' });

    expect(Sentry.captureException).toHaveBeenCalledWith(error, { extra: { componentStack: '\n    at JobList' } });
  });

  it('still shows the fallback with the error message', () => {
    expect(ErrorBoundary.getDerivedStateFromError(new Error('boom'))).toEqual({ hasError: true, message: 'boom' });
  });
});
