import { readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { loadSeoPages, loadShellHead, pageTitle, parseGuideFrontmatter } from './pages';

const ROOT = fileURLToPath(new URL('..', import.meta.url));
const BASE = 'https://opsclear.app';

describe('parseGuideFrontmatter', () => {
  it('reads single- or double-quoted values with escaped quotes', () => {
    const source = `export const frontmatter = {
  title: 'What if it doesn\\'t arrive',
  description: "Say \\"hi\\" to the team",
};

# Heading`;
    expect(parseGuideFrontmatter(source)).toEqual({
      title: "What if it doesn't arrive",
      description: 'Say "hi" to the team',
    });
  });

  it('is null without a frontmatter block or a description', () => {
    expect(parseGuideFrontmatter('# Just a heading')).toBeNull();
    expect(parseGuideFrontmatter("export const frontmatter = {\n  title: 'Only a title',\n};")).toBeNull();
  });
});

describe('loadSeoPages', () => {
  const pages = loadSeoPages(ROOT, BASE);
  const byPath = new Map(pages.map((page) => [page.path, page]));

  it('has the public routes and one page per en guide file', () => {
    const guideSlugs = readdirSync(`${ROOT}/src/guide/en`)
      .filter((file) => file.endsWith('.mdx'))
      .map((file) => file.replace(/^\d+-|\.mdx$/g, ''));
    const guidePaths = guideSlugs.map((slug) => (slug === 'index' ? '/guide' : `/guide/${slug}`));
    expect(pages.map((page) => page.path)).toEqual([
      '/',
      '/features',
      '/early-access',
      ...guidePaths,
      '/terms',
      '/privacy',
      '/refunds',
    ]);
  });

  it('uses the titles the pages set at runtime (usePageTitle)', () => {
    expect(byPath.get('/')?.title).toBe('Job status tracking for small teams · OpsClear');
    expect(byPath.get('/features')?.title).toBe('Features · OpsClear');
    expect(byPath.get('/early-access')?.title).toBe('Join early access · OpsClear');
    expect(byPath.get('/guide')?.title).toBe('Getting started with OpsClear · Guide · OpsClear');
    expect(byPath.get('/terms')?.title).toBe('Terms of Service · OpsClear');
  });

  it('gives every page a description and the guide pages the article type', () => {
    for (const page of pages) expect(page.description.length, page.path).toBeGreaterThan(20);
    expect(byPath.get('/guide/sign-up')?.type).toBe('article');
  });

  it('puts the SoftwareApplication data, with the offer named and limited as a trial, on the home page only', () => {
    expect(byPath.get('/')?.jsonLd).toMatchObject({
      '@type': 'SoftwareApplication',
      applicationCategory: 'BusinessApplication',
      url: 'https://opsclear.app/',
      offers: {
        '@type': 'Offer',
        name: '30-day free trial',
        price: '0',
        eligibleDuration: { value: 30, unitCode: 'DAY' },
      },
    });
    expect(pages.filter((page) => page.jsonLd)).toHaveLength(1);
  });

  it('matches pageTitle to the usePageTitle format', () => {
    expect(pageTitle('A', 'B')).toBe('A · B · OpsClear');
    expect(loadShellHead(ROOT).title).toBe('OpsClear');
  });
});
