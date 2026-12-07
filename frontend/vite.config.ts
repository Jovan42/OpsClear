/// <reference types="vitest/config" />
import { defineConfig, type PluginOption } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'
import istanbul from 'vite-plugin-istanbul'
import mdx from '@mdx-js/rollup'
import remarkGfm from 'remark-gfm'
import rehypeSlug from 'rehype-slug'
import rehypeAutolinkHeadings from 'rehype-autolink-headings'
import { sentryVitePlugin } from '@sentry/vite-plugin'
import { existsSync, readdirSync, rmSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { seoPages } from './seo/plugin'

// ADR-0057: Istanbul instrumentation for E2E coverage, opt-in via `npm run dev:coverage`.
// With `requireEnv: true`, vite-plugin-istanbul 9.x instruments only when `VITE_COVERAGE=true`
// (Vite's env prefix + `COVERAGE`), and `forceBuildInstrument: false` keeps it out of
// `vite build`, so production is never instrumented. The plugin is also only registered when
// `VITE_COVERAGE=true`: its `config` hook otherwise still prints a sourcemap warning on every
// plain `npm run dev`, even though it then leaves the code uninstrumented.
// `src/main.tsx` is excluded here as well as in `.nycrc.json`: @cypress/code-coverage's
// built-in report doesn't apply nyc's `exclude` to files that were instrumented, so a file
// excluded only in `.nycrc.json` would still show up in the local report.
const coverage = process.env.VITE_COVERAGE === 'true'

// ADR-0062: the user guide's MDX pages (src/guide/). `enforce: 'pre'` so MDX compiles to JSX
// before the React plugin sees it; `providerImportSource` lets GuidePage pass the guide
// components through an MDXProvider. Heading ids (rehype-slug) feed "On this page" and the
// search anchors; autolink wraps each heading in a link to itself.
// @mdx-js/rollup strips the query before matching, so it would also compile the
// `?raw` imports the guide search reads as plain text: skip those.
function guideMdx(): PluginOption {
  const plugin = mdx({
    providerImportSource: '@mdx-js/react',
    remarkPlugins: [remarkGfm],
    rehypePlugins: [rehypeSlug, [rehypeAutolinkHeadings, { behavior: 'wrap' }]],
  })
  const transform = plugin.transform as (this: unknown, code: string, id: string) => unknown
  return {
    ...plugin,
    enforce: 'pre',
    transform(code: string, id: string) {
      if (/[?&]raw\b/.test(id)) return null
      return transform.call(this, code, id)
    },
  } as PluginOption
}

// ADR-0065: source maps for Sentry. Only with SENTRY_AUTH_TOKEN (the prod Docker build mounts it as a
// BuildKit secret) does the build make hidden source maps and upload them for the release; the
// plugin keeps them out of dist (`delete: true`), so nginx never serves them. Without a token
// there's no plugin, no source maps and no request to Sentry, so dev, CI and forks need no account.
// An upload error only warns: a Sentry outage mustn't block a deploy.
const sentryAuthToken = process.env.SENTRY_AUTH_TOKEN?.trim() || undefined
const sentryRelease = process.env.VITE_SENTRY_RELEASE?.trim() || undefined

function sentrySourceMaps(): PluginOption[] {
  if (!sentryAuthToken) return []
  return sentryVitePlugin({
    authToken: sentryAuthToken,
    org: process.env.SENTRY_ORG,
    project: process.env.SENTRY_PROJECT,
    telemetry: false,
    sourcemaps: { delete: true },
    // Sentry.init sets the release from VITE_SENTRY_RELEASE; the Docker build has no .git for commits.
    release: { name: sentryRelease, inject: false, setCommits: false, deploy: false },
    errorHandler: (err) => console.warn('[sentry] source map upload failed:', err.message),
  }) as PluginOption[]
}

// Safety net: whatever happened above, no .map file stays in dist. Runs after every other closeBundle.
function removeSourceMaps(): PluginOption {
  let outDir = ''
  const remove = (dir: string) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const path = join(dir, entry.name)
      if (entry.isDirectory()) remove(path)
      else if (entry.name.endsWith('.map')) rmSync(path)
    }
  }
  return {
    name: 'opsclear-remove-source-maps',
    apply: 'build',
    configResolved(config) {
      outDir = resolve(config.root, config.build.outDir)
    },
    closeBundle: {
      order: 'post',
      sequential: true,
      handler() {
        if (existsSync(outDir)) remove(outDir)
      },
    },
  }
}

// https://vite.dev/config/
export default defineConfig({
  plugins: [
    guideMdx(),
    react({ include: /\.(mdx|js|jsx|ts|tsx)$/ }),
    tailwindcss(),
    // JOB-469: per-route HTML with its own head, the app shell and sitemap.xml (build only).
    seoPages(),
    ...sentrySourceMaps(),
    removeSourceMaps(),
    ...(coverage
      ? [
          istanbul({
            include: 'src/*',
            exclude: ['node_modules', 'cypress', 'src/main.tsx'],
            extension: ['.ts', '.tsx'],
            requireEnv: true,
            forceBuildInstrument: false,
          }),
        ]
      : []),
  ],
  build: {
    sourcemap: sentryAuthToken ? 'hidden' : false,
  },
  server: {
    port: 5173,
  },
  test: {
    // Unit tests only; Cypress specs live in cypress/ and run with `npm run e2e:run`.
    include: ['src/**/*.test.ts', 'seo/**/*.test.ts'],
    environment: 'node',
  },
})
