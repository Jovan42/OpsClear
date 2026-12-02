// JOB-469: after `vite build` writes dist/, give every public route its own HTML file with its
// own head (dist/features/index.html, …), write sitemap.xml, and keep the plain shell as
// dist/app.html for nginx's SPA fallback. Each file is the built index.html with only the head
// changed, so the SPA boots from any of them as before.

import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import type { Plugin } from 'vite';
import { loadSeoPages, loadShellHead } from './pages';
import {
  applyHead,
  buildSitemap,
  htmlFileFor,
  normaliseBaseUrl,
  rebaseRobots,
  renderPageHead,
  renderShellHead,
} from './render';

/** The shell nginx serves for app routes and unknown URLs (with X-Robots-Tag: noindex). */
export const SHELL_FILE = 'app.html';

export function seoPages(): Plugin {
  let root = '';
  let outDir = '';
  return {
    name: 'opsclear-seo-pages',
    apply: 'build',
    configResolved(config) {
      root = config.root;
      outDir = resolve(config.root, config.build.outDir);
    },
    closeBundle() {
      const base = normaliseBaseUrl(process.env.APP_URL);
      const indexFile = join(outDir, 'index.html');
      if (!existsSync(indexFile)) return; // the build failed before writing index.html
      const shell = readFileSync(indexFile, 'utf8');
      const write = (file: string, content: string) => {
        const target = join(outDir, file);
        mkdirSync(dirname(target), { recursive: true });
        writeFileSync(target, content);
      };

      write(SHELL_FILE, applyHead(shell, renderShellHead(loadShellHead(root), base)));
      const pages = loadSeoPages(root, base);
      for (const page of pages) write(htmlFileFor(page.path), applyHead(shell, renderPageHead(page, base)));
      write('sitemap.xml', buildSitemap(pages, base));

      const robotsFile = join(outDir, 'robots.txt');
      if (existsSync(robotsFile)) write('robots.txt', rebaseRobots(readFileSync(robotsFile, 'utf8'), base));
    },
  };
}
