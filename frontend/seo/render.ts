// JOB-469: what search engines and link previews read from the HTML before any JavaScript runs.
// Pure string functions, so they can be unit tested; seo/plugin.ts does the file work at build.

export const DEFAULT_BASE_URL = 'https://opsclear.app';
export const SITE_NAME = 'OpsClear';
export const OG_IMAGE = { path: '/og-image.png', width: 1200, height: 630, alt: "OpsClear: what's actually happening with your work today?" };

export interface SeoPage {
  /** Route path, e.g. `/` or `/guide/sign-up`. */
  path: string;
  title: string;
  description: string;
  /** Open Graph type: `website` by default, `article` for guide pages. */
  type?: 'website' | 'article';
  /** Share image path when the page has its own, otherwise the default og-image.png. */
  image?: string;
  /** Structured data, written as one JSON-LD script. */
  jsonLd?: Record<string, unknown>;
}

/** The head of the SPA shell nginx serves for app routes and unknown URLs. */
export interface ShellHead {
  title: string;
  description: string;
}

export function escapeHtml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

/** `APP_URL` (or the default) without a trailing slash. */
export function normaliseBaseUrl(value: string | undefined): string {
  const base = value?.trim() ? value.trim() : DEFAULT_BASE_URL;
  return base.replace(/\/+$/, '');
}

export function absoluteUrl(base: string, path: string): string {
  return path === '/' ? `${base}/` : `${base}${path}`;
}

function meta(attr: 'name' | 'property', key: string, content: string): string {
  return `<meta ${attr}="${key}" content="${escapeHtml(content)}" />`;
}

/** Share image tags, shared by the public pages and the app shell. */
function imageTags(base: string, image: string): string[] {
  const url = absoluteUrl(base, image);
  const tags = [meta('property', 'og:image', url)];
  if (image === OG_IMAGE.path) {
    tags.push(
      meta('property', 'og:image:width', String(OG_IMAGE.width)),
      meta('property', 'og:image:height', String(OG_IMAGE.height)),
      meta('property', 'og:image:alt', OG_IMAGE.alt),
    );
  }
  tags.push(meta('name', 'twitter:image', url));
  return tags;
}

/** JSON for a script tag: `<` escaped so the content can't close the tag. */
function jsonForScript(data: Record<string, unknown>): string {
  return JSON.stringify(data).replace(/</g, '\\u003c');
}

export function renderPageHead(page: SeoPage, base: string): string {
  const url = absoluteUrl(base, page.path);
  const tags = [
    `<title>${escapeHtml(page.title)}</title>`,
    meta('name', 'description', page.description),
    `<link rel="canonical" href="${escapeHtml(url)}" />`,
    meta('property', 'og:site_name', SITE_NAME),
    meta('property', 'og:type', page.type ?? 'website'),
    meta('property', 'og:title', page.title),
    meta('property', 'og:description', page.description),
    meta('property', 'og:url', url),
    ...imageTags(base, page.image ?? OG_IMAGE.path),
    meta('name', 'twitter:card', 'summary_large_image'),
    meta('name', 'twitter:title', page.title),
    meta('name', 'twitter:description', page.description),
  ];
  if (page.jsonLd) tags.push(`<script type="application/ld+json">${jsonForScript(page.jsonLd)}</script>`);
  return tags.join('\n    ');
}

/**
 * The shell's head: `noindex` (nginx also sends it as X-Robots-Tag), no canonical or og:url, and
 * the site-wide preview, so a shared app link (an invite, a job) still shows a title and image.
 */
export function renderShellHead(shell: ShellHead, base: string): string {
  const tags = [
    `<title>${escapeHtml(shell.title)}</title>`,
    meta('name', 'description', shell.description),
    meta('name', 'robots', 'noindex'),
    meta('property', 'og:site_name', SITE_NAME),
    meta('property', 'og:type', 'website'),
    meta('property', 'og:title', shell.title),
    meta('property', 'og:description', shell.description),
    ...imageTags(base, OG_IMAGE.path),
    meta('name', 'twitter:card', 'summary_large_image'),
    meta('name', 'twitter:title', shell.title),
    meta('name', 'twitter:description', shell.description),
  ];
  return tags.join('\n    ');
}

const TITLE_PATTERN = /<title>[\s\S]*?<\/title>/;
const DESCRIPTION_PATTERN = /\s*<meta\s+name="description"[^>]*>/;

/** Replaces the built index.html's title and description with `head`. */
export function applyHead(html: string, head: string): string {
  if (!TITLE_PATTERN.test(html)) throw new Error('seo: index.html has no <title> to replace');
  return html.replace(DESCRIPTION_PATTERN, '').replace(TITLE_PATTERN, () => head);
}

export function buildSitemap(pages: readonly SeoPage[], base: string): string {
  const urls = pages.map((page) => `  <url><loc>${escapeHtml(absoluteUrl(base, page.path))}</loc></url>`);
  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">',
    ...urls,
    '</urlset>',
    '',
  ].join('\n');
}

/** Points robots.txt's absolute URLs at `base` when the build isn't for opsclear.app. */
export function rebaseRobots(robots: string, base: string): string {
  return robots.split(DEFAULT_BASE_URL).join(base);
}

/** Where a route's HTML goes in dist: `/` is index.html, `/features` is features/index.html. */
export function htmlFileFor(path: string): string {
  return path === '/' ? 'index.html' : `${path.replace(/^\/+|\/+$/g, '')}/index.html`;
}
