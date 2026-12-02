import { describe, expect, it } from 'vitest';
import {
  applyHead,
  buildSitemap,
  htmlFileFor,
  normaliseBaseUrl,
  rebaseRobots,
  renderPageHead,
  renderShellHead,
} from './render';

const BASE = 'https://opsclear.app';
const INDEX = `<!doctype html>
<html lang="en">
  <head>
    <meta charset="UTF-8" />
    <title>OpsClear</title>
    <meta name="description" content="Default" />
    <script type="module" src="/assets/index.js"></script>
  </head>
  <body><div id="root"></div></body>
</html>`;

describe('renderPageHead', () => {
  const head = renderPageHead(
    { path: '/features', title: 'Features · OpsClear', description: 'All "the" <things> & more' },
    BASE,
  );

  it('writes the title, description, canonical and Open Graph tags for the page', () => {
    expect(head).toContain('<title>Features · OpsClear</title>');
    expect(head).toContain('<meta name="description" content="All &quot;the&quot; &lt;things&gt; &amp; more" />');
    expect(head).toContain('<link rel="canonical" href="https://opsclear.app/features" />');
    expect(head).toContain('<meta property="og:url" content="https://opsclear.app/features" />');
    expect(head).toContain('<meta property="og:type" content="website" />');
    expect(head).toContain('<meta property="og:site_name" content="OpsClear" />');
    expect(head).toContain('<meta property="og:image" content="https://opsclear.app/og-image.png" />');
    expect(head).toContain('<meta property="og:image:width" content="1200" />');
    expect(head).toContain('<meta name="twitter:card" content="summary_large_image" />');
    expect(head).not.toContain('noindex');
  });

  it('gives the home page a trailing-slash URL and its JSON-LD, with < escaped', () => {
    const home = renderPageHead(
      { path: '/', title: 'Home', description: 'd', jsonLd: { '@type': 'SoftwareApplication', name: '</script>' } },
      BASE,
    );
    expect(home).toContain('<link rel="canonical" href="https://opsclear.app/" />');
    expect(home).toContain('<script type="application/ld+json">{"@type":"SoftwareApplication","name":"\\u003c/script>"}</script>');
  });

  it("uses a page's own share image without the default image's size", () => {
    const own = renderPageHead({ path: '/x', title: 't', description: 'd', image: '/x.png', type: 'article' }, BASE);
    expect(own).toContain('<meta property="og:image" content="https://opsclear.app/x.png" />');
    expect(own).toContain('<meta property="og:type" content="article" />');
    expect(own).not.toContain('og:image:width');
  });
});

describe('renderShellHead', () => {
  it('is noindex, with the site preview but no canonical or og:url', () => {
    const head = renderShellHead({ title: 'OpsClear', description: 'd' }, BASE);
    expect(head).toContain('<meta name="robots" content="noindex" />');
    expect(head).toContain('<meta property="og:image" content="https://opsclear.app/og-image.png" />');
    expect(head).not.toContain('canonical');
    expect(head).not.toContain('og:url');
  });
});

describe('applyHead', () => {
  it("replaces the title and drops index.html's own description, keeping the rest", () => {
    const html = applyHead(INDEX, '<title>New</title>\n    <meta name="description" content="New" />');
    expect(html).toContain('<title>New</title>');
    expect(html).not.toContain('Default');
    expect(html.match(/name="description"/g)).toHaveLength(1);
    expect(html).toContain('<script type="module" src="/assets/index.js"></script>');
    expect(html).toContain('<div id="root"></div>');
  });

  it('fails the build when index.html has no title', () => {
    expect(() => applyHead('<html></html>', '<title>x</title>')).toThrow(/no <title>/);
  });

  it('inserts $ sequences literally', () => {
    expect(applyHead(INDEX, "<title>$& $' $1</title>")).toContain("<title>$& $' $1</title>");
  });
});

describe('buildSitemap', () => {
  it('lists every page as an absolute URL', () => {
    const xml = buildSitemap(
      [
        { path: '/', title: '', description: '' },
        { path: '/guide/sign-up', title: '', description: '' },
      ],
      BASE,
    );
    expect(xml).toMatch(/^<\?xml version="1.0" encoding="UTF-8"\?>/);
    expect(xml).toContain('<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">');
    expect(xml).toContain('<url><loc>https://opsclear.app/</loc></url>');
    expect(xml).toContain('<url><loc>https://opsclear.app/guide/sign-up</loc></url>');
  });
});

describe('base URL helpers', () => {
  it('defaults to opsclear.app and drops a trailing slash', () => {
    expect(normaliseBaseUrl(undefined)).toBe('https://opsclear.app');
    expect(normaliseBaseUrl('  ')).toBe('https://opsclear.app');
    expect(normaliseBaseUrl('https://staging.example.com/')).toBe('https://staging.example.com');
  });

  it("points robots.txt's sitemap at another base", () => {
    expect(rebaseRobots('Sitemap: https://opsclear.app/sitemap.xml\n', 'https://x.test')).toBe('Sitemap: https://x.test/sitemap.xml\n');
  });

  it('maps a route to its file in dist', () => {
    expect(htmlFileFor('/')).toBe('index.html');
    expect(htmlFileFor('/features')).toBe('features/index.html');
    expect(htmlFileFor('/guide/sign-up')).toBe('guide/sign-up/index.html');
  });
});
