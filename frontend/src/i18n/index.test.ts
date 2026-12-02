import { afterEach, describe, expect, it } from 'vitest';
import i18n from './index';

// JOB-472: PreferencesProvider calls changeLanguage in its state initializer, before the routes
// render, and relies on it taking effect at once (no English first paint). That holds because the
// translations are bundled: i18next has nothing to load, so the switch doesn't wait for a tick.
describe('i18n language switch (JOB-472)', () => {
  afterEach(() => {
    void i18n.changeLanguage('en');
  });

  it('switches synchronously, without awaiting the promise', () => {
    void i18n.changeLanguage('sr');
    expect(i18n.language).toBe('sr');
    expect(i18n.t('earlyAccess:heading')).toBe('Prijavite se za rani pristup');
  });
});
