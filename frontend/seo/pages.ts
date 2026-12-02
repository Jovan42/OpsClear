// JOB-469: the public pages that get their own HTML file and a sitemap entry. Titles come from
// the en locale files and the guide's frontmatter, joined the way usePageTitle joins them, so the
// static title matches what the page sets once the app has loaded.

import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { SITE_NAME, type SeoPage, type ShellHead } from './render';

type Messages = Record<string, unknown>;

/** Same format as usePageTitle: the segments, then "OpsClear", joined with " · ". */
export function pageTitle(...segments: string[]): string {
  return [...segments, SITE_NAME].join(' · ');
}

function message(messages: Messages, key: string): string {
  const value = key.split('.').reduce<unknown>((node, part) => (node as Messages | undefined)?.[part], messages);
  if (typeof value !== 'string') throw new Error(`seo: missing en message "${key}"`);
  return value;
}

function readMessages(frontendRoot: string, namespace: string): Messages {
  return JSON.parse(readFileSync(join(frontendRoot, 'src/i18n/locales/en', `${namespace}.json`), 'utf8')) as Messages;
}

function frontmatterValue(source: string, key: string): string | undefined {
  const match = new RegExp(`\\b${key}:\\s*(['"])((?:\\\\.|(?!\\1).)*)\\1`).exec(source);
  return match ? match[2].replace(/\\(.)/g, '$1') : undefined;
}

export interface GuideFrontmatterText {
  title: string;
  description: string;
}

/** The title and description from a guide page's `export const frontmatter = { … }`. */
export function parseGuideFrontmatter(source: string): GuideFrontmatterText | null {
  const block = /export\s+const\s+frontmatter\s*=\s*\{([\s\S]*?)\n\}/.exec(source)?.[1];
  if (!block) return null;
  const title = frontmatterValue(block, 'title');
  const description = frontmatterValue(block, 'description');
  return title && description ? { title, description } : null;
}

const GUIDE_FILE = /^\d+-(.+)\.mdx$/;
const GUIDE_INDEX_SLUG = 'index';

/** One page per en guide file (src/guide/en/NN-<slug>.mdx); the index lives at `/guide`. */
export function loadGuidePages(frontendRoot: string, guideTitle: string): SeoPage[] {
  const dir = join(frontendRoot, 'src/guide/en');
  return readdirSync(dir)
    .filter((file) => GUIDE_FILE.test(file))
    .sort()
    .map((file) => {
      const slug = GUIDE_FILE.exec(file)![1];
      const frontmatter = parseGuideFrontmatter(readFileSync(join(dir, file), 'utf8'));
      if (!frontmatter) throw new Error(`seo: ${file} needs a frontmatter title and description`);
      return {
        path: slug === GUIDE_INDEX_SLUG ? '/guide' : `/guide/${slug}`,
        title: pageTitle(frontmatter.title, guideTitle),
        description: frontmatter.description,
        type: 'article',
      };
    });
}

export function loadSeoPages(frontendRoot: string, baseUrl: string): SeoPage[] {
  const landing = readMessages(frontendRoot, 'approvalsDashboardSettingsLanding');
  const earlyAccess = readMessages(frontendRoot, 'earlyAccess');
  const legal = readMessages(frontendRoot, 'legal');
  const guide = readMessages(frontendRoot, 'guide');
  const homeDescription = message(landing, 'landing.hero.subtitle');

  return [
    {
      path: '/',
      title: pageTitle(message(landing, 'landing.pageTitle')),
      description: homeDescription,
      jsonLd: {
        '@context': 'https://schema.org',
        '@type': 'SoftwareApplication',
        name: SITE_NAME,
        description: homeDescription,
        applicationCategory: 'BusinessApplication',
        operatingSystem: 'Web',
        url: `${baseUrl}/`,
        // The free trial, stated as a trial: named, limited to 30 days, and described as leading
        // to a paid plan, so price 0 isn't read as OpsClear being free. Plan prices aren't listed
        // here because they live in the backend's catalog and change without a frontend build.
        offers: {
          '@type': 'Offer',
          name: '30-day free trial',
          description: '30 days free, no credit card needed. A paid subscription is needed after the trial.',
          price: '0',
          priceCurrency: 'EUR',
          eligibleDuration: { '@type': 'QuantitativeValue', value: 30, unitCode: 'DAY' },
        },
      },
    },
    {
      path: '/features',
      title: pageTitle(message(landing, 'featuresPage.pageTitle')),
      description:
        'Everything OpsClear can do: job status tracking, blockers, approvals, notes, a project dashboard, ' +
        'milestones, templates, recurring jobs and more. Try each feature in a live demo.',
    },
    {
      path: '/early-access',
      title: pageTitle(message(earlyAccess, 'pageTitle')),
      description: message(earlyAccess, 'intro'),
    },
    ...loadGuidePages(frontendRoot, message(guide, 'title')),
    {
      path: '/terms',
      title: pageTitle(message(legal, 'terms.title')),
      description: 'The terms of service for using OpsClear, the job tracking app for small teams.',
    },
    {
      path: '/privacy',
      title: pageTitle(message(legal, 'privacy.title')),
      description: 'How OpsClear collects, uses and protects your personal data, and the rights you have over it.',
    },
    {
      path: '/refunds',
      title: pageTitle(message(legal, 'refunds.title')),
      description: 'How cancelling an OpsClear subscription works and when you can get a refund.',
    },
  ];
}

/** The SPA shell's head: the site name and the landing description, as index.html has today. */
export function loadShellHead(frontendRoot: string): ShellHead {
  const landing = readMessages(frontendRoot, 'approvalsDashboardSettingsLanding');
  return { title: SITE_NAME, description: message(landing, 'landing.hero.subtitle') };
}
