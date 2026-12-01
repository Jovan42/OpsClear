import enLegal from '../../i18n/locales/en/legal.json';
import srLegal from '../../i18n/locales/sr/legal.json';

/**
 * JOB-450: set to true only after the developer has reviewed the final English and Serbian texts.
 * Filling in every [[PLACEHOLDER]] isn't enough on its own: both are needed before the pages go live.
 * The scan only spots well-formed `[[...]]`; a broken one (`[NAME]]`) left by a hand edit is for that review to catch.
 */
export const LEGAL_TEXT_REVIEWED = false;

const PLACEHOLDER = /\[\[[^\]]+\]\]/g;

/** Every distinct `[[...]]` placeholder in a nested locale value, sorted. */
export function findPlaceholders(value: unknown): string[] {
  const found = new Set<string>();
  const walk = (node: unknown) => {
    if (typeof node === 'string') {
      for (const match of node.match(PLACEHOLDER) ?? []) found.add(match);
    } else if (Array.isArray(node)) {
      node.forEach(walk);
    } else if (node !== null && typeof node === 'object') {
      Object.values(node).forEach(walk);
    }
  };
  walk(value);
  return [...found].sort((a, b) => a.localeCompare(b));
}

/** The texts are a draft while any placeholder is left in either language, or until they're reviewed. */
export function isLegalDraft(placeholders: readonly string[], reviewed: boolean): boolean {
  return placeholders.length > 0 || !reviewed;
}

/** A production build never shows draft text: the legal routes show a "being finalised" page instead. */
export function hideLegalText(draft: boolean, isProd: boolean): boolean {
  return draft && isProd;
}

export const EN_LEGAL_PLACEHOLDERS = findPlaceholders(enLegal);
export const SR_LEGAL_PLACEHOLDERS = findPlaceholders(srLegal);

export const LEGAL_DRAFT = isLegalDraft(
  [...EN_LEGAL_PLACEHOLDERS, ...SR_LEGAL_PLACEHOLDERS],
  LEGAL_TEXT_REVIEWED,
);

export const LEGAL_TEXT_HIDDEN = hideLegalText(LEGAL_DRAFT, import.meta.env.PROD);
