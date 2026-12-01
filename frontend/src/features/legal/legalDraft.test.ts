import { describe, expect, it } from 'vitest';
import {
  EN_LEGAL_PLACEHOLDERS,
  SR_LEGAL_PLACEHOLDERS,
  findPlaceholders,
  hideLegalText,
  isLegalDraft,
} from './legalDraft';

describe('findPlaceholders', () => {
  it('finds placeholders in nested objects and arrays, once each, sorted', () => {
    const value = {
      common: { contactBody: '[[LEGAL_ENTITY_NAME]], [[TAX_NUMBER]].' },
      terms: { sections: [{ paragraphs: ['Run by [[LEGAL_ENTITY_NAME]].'], items: ['[[HOSTING_REGION]]'] }] },
    };
    expect(findPlaceholders(value)).toEqual(['[[HOSTING_REGION]]', '[[LEGAL_ENTITY_NAME]]', '[[TAX_NUMBER]]']);
  });

  it('finds a placeholder whatever its spelling', () => {
    expect(findPlaceholders(['[[todo: fill in]]'])).toEqual(['[[todo: fill in]]']);
  });

  it('finds nothing in text without placeholders, including single brackets', () => {
    expect(findPlaceholders({ a: 'Support: support@opsclear.app [note]', b: [1, null, true] })).toEqual([]);
  });
});

describe('isLegalDraft', () => {
  it('is a draft while any placeholder is left, even when reviewed', () => {
    expect(isLegalDraft(['[[TAX_NUMBER]]'], true)).toBe(true);
  });

  it('is a draft until the texts are reviewed, even with no placeholder left', () => {
    expect(isLegalDraft([], false)).toBe(true);
  });

  it('is final only with no placeholder left and the texts reviewed', () => {
    expect(isLegalDraft([], true)).toBe(false);
  });
});

describe('hideLegalText', () => {
  it('hides draft text in a production build', () => {
    expect(hideLegalText(true, true)).toBe(true);
  });

  it('shows draft text in development, with the banner', () => {
    expect(hideLegalText(true, false)).toBe(false);
  });

  it('shows final text in production', () => {
    expect(hideLegalText(false, true)).toBe(false);
  });
});

describe('the legal locale files', () => {
  it('have the same placeholders in English and Serbian', () => {
    expect(SR_LEGAL_PLACEHOLDERS).toEqual(EN_LEGAL_PLACEHOLDERS);
  });

  it('no longer use placeholders the job already filled in', () => {
    expect(EN_LEGAL_PLACEHOLDERS).not.toContain('[[SUPPORT_EMAIL]]');
    expect(EN_LEGAL_PLACEHOLDERS).not.toContain('[[SMTP_PROVIDER]]');
  });
});
