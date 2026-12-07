# ── Build stage ──────────────────────────────────────────────────────────────
FROM node:22-alpine AS build
WORKDIR /app

COPY package*.json ./
RUN npm ci

COPY . .

ARG VITE_API_URL=""
ARG VITE_KEYCLOAK_URL=http://localhost:8180
ARG VITE_KEYCLOAK_REALM=opsclear
ARG VITE_KEYCLOAK_CLIENT_ID=opsclear-frontend
ARG VITE_PADDLE_CLIENT_TOKEN=""
# JOB-469: base of the canonical URLs, preview tags and sitemap the build writes (seo/plugin.ts).
ARG APP_URL=https://opsclear.app
# Error reporting (ADR-0065). Empty DSN: Sentry off in the built app. The release is the deployed
# commit, passed in by the frontend deploy (the build has no .git). SENTRY_ORG/SENTRY_PROJECT are
# only used for the source map upload, which also needs the sentry_auth_token secret below.
ARG VITE_SENTRY_DSN=""
ARG VITE_SENTRY_ENVIRONMENT=production
ARG VITE_SENTRY_RELEASE=""
ARG SENTRY_ORG=""
ARG SENTRY_PROJECT=""

ENV VITE_API_URL=$VITE_API_URL
ENV VITE_KEYCLOAK_URL=$VITE_KEYCLOAK_URL
ENV VITE_KEYCLOAK_REALM=$VITE_KEYCLOAK_REALM
ENV VITE_KEYCLOAK_CLIENT_ID=$VITE_KEYCLOAK_CLIENT_ID
ENV VITE_PADDLE_CLIENT_TOKEN=$VITE_PADDLE_CLIENT_TOKEN
ENV VITE_SENTRY_DSN=$VITE_SENTRY_DSN
ENV VITE_SENTRY_ENVIRONMENT=$VITE_SENTRY_ENVIRONMENT
ENV VITE_SENTRY_RELEASE=$VITE_SENTRY_RELEASE
ENV SENTRY_ORG=$SENTRY_ORG
ENV SENTRY_PROJECT=$SENTRY_PROJECT

# The deploy host is a 1GB-RAM VPS; Node's default heap-size heuristic under-detects
# headroom there and V8 hits its own heap ceiling mid-build well before the OS would
# actually run out of memory (with swap backing it). Raise the ceiling explicitly.
ENV NODE_OPTIONS=--max-old-space-size=3072

# The Sentry auth token is a BuildKit secret, so it's in no layer, build arg or `docker history`.
# Without it (an empty or missing secret) the build uploads nothing and makes no source maps.
# vite.config.ts keeps every .map file out of dist, so nginx never serves them.
RUN --mount=type=secret,id=sentry_auth_token \
    SENTRY_AUTH_TOKEN="$(cat /run/secrets/sentry_auth_token 2>/dev/null || true)" npm run build

# ── Serve stage ───────────────────────────────────────────────────────────────
FROM nginx:alpine

COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf

EXPOSE 80

HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
    CMD wget -qO- --no-check-certificate https://127.0.0.1/ || exit 1
