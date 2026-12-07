# Production deployment

Production is one DigitalOcean droplet running `docker-compose.prod.yml` from a checkout at
`~/OpsClear`, with settings in `~/OpsClear/.env.prod` (copied from `.env.prod.example`, never
committed). The app is served at **https://opsclear.app**.

## Deploys

`.github/workflows/deploy.yml` runs on every push to `main`: over SSH it does `git pull` and
rebuilds the backend and/or frontend service, depending on which paths changed. Each SSH step has a
30 minute command timeout (the action's 10 minute default cut off slow builds). The frontend deploy
runs `build frontend`, then `up -d frontend` (no `--build`, no `--no-deps`), so a running backend is
left alone and a stopped one is started. It then waits up to about 2 minutes for the frontend
container to be healthy and fails the job, printing `docker compose ps` and the frontend logs, if
it isn't. If the frontend keeps restarting with `host not found in upstream` (nginx resolves
`backend` and `keycloak` at startup), run `up -d backend keycloak` and then `up -d frontend`.
It doesn't restart
Keycloak and doesn't re-read changed `.env.prod` values for services it doesn't rebuild. After
changing `.env.prod` or `docker-compose.prod.yml`, run on the droplet:

```sh
cd ~/OpsClear
echo "SENTRY_RELEASE=$(git rev-parse --short HEAD)" > .env.release   # Sentry release of the backend (ADR-0065)
export SENTRY_RELEASE=$(git rev-parse --short HEAD)                  # Sentry release of the frontend build
docker compose -f docker-compose.prod.yml --env-file .env.prod up -d --build
```

`.env.release` (git-ignored) holds the commit the backend reports to Sentry as its release. The backend deploy job
writes it the same way; the frontend job leaves it alone, so a frontend deploy doesn't change the backend's config
and doesn't recreate it. Write it whenever the backend is rebuilt from a new commit. Other compose commands don't
need it, and without the file the backend reports no release. `env_file` with `required: false` needs Docker
Compose 2.24 or later (`docker compose version`).

The frontend's Sentry release (ADR-0065) is baked into its build as `VITE_SENTRY_RELEASE`, from a `SENTRY_RELEASE`
exported in the shell that runs the build. The frontend deploy job exports it; for a manual rebuild export it as
above, or the frontend ships with no release. It's only a shell variable, so the backend's config doesn't change.

- **BuildKit:** the frontend build mounts the Sentry auth token as a BuildKit secret
  (`RUN --mount=type=secret`), which needs Docker Engine 23 or later (`docker version`).
- **Keep `SENTRY_AUTH_TOKEN=` in `.env.prod`**, even empty: compose reads the build secret from it, and an older
  Compose may fail the build when the variable is missing. Empty means no source map upload; the build still works.
- **Changing only the token** (or `SENTRY_ORG`/`SENTRY_PROJECT`) doesn't change any file Docker caches on, so the
  build step is reused and nothing is uploaded. Re-upload the source maps with
  `docker compose -f docker-compose.prod.yml --env-file .env.prod build --no-cache frontend`, then `up -d frontend`.

## Sign-up and registration: closed until launch, open on launch day

Two switches keep people out until launch (ADR-0066). Both must be off, because Keycloak
registration alone lets anyone create an account, and `OPSCLEAR_SIGNUP_OPEN` alone only stops
organisation creation.

### Until launch (the current state, set 2026-12-02)

- `OPSCLEAR_SIGNUP_OPEN=false` in `~/OpsClear/.env.prod`. It closes organisation creation to everyone
  except super users: `POST /api/organisations` returns 403, the Sign up buttons lead to
  `/early-access`. An unset or empty value also means closed on prod (the compose default is `false`).
  Check: `curl -s https://opsclear.app/api/public/signup` returns `{"open":false}`.
- Keycloak **registration is off** in the `opsclear` realm. Check: the login page has no "Register"
  link and the registrations URL no longer serves the form.
- While registration is off, invites to people without an account don't work. To let someone in
  early, create their user in Keycloak (admin console, Users, Add user), or turn registration on
  briefly.
- The realm setting survives restarts and deploys. Prod starts Keycloak with `--import-realm`, which
  skips a realm that already exists, so `keycloak/realm-export.json` (`registrationAllowed: true`)
  only matters for a fresh realm. Keep it as is: dev, CI and the invite tests need registration on.

Turning Keycloak registration off or on, run as root on the droplet from any folder (single quotes,
so the password comes from the container's environment; `kcadm.sh` is not on the host):

```sh
docker exec opsclear-keycloak-1 sh -c '
  /opt/keycloak/bin/kcadm.sh config credentials --server http://localhost:8080 --realm master --user admin --password "$KEYCLOAK_ADMIN_PASSWORD" &&
  /opt/keycloak/bin/kcadm.sh update realms/opsclear -s registrationAllowed=false &&
  /opt/keycloak/bin/kcadm.sh get realms/opsclear --fields registrationAllowed'
```

If the container name differs: `docker ps --format '{{.Names}}' | grep keycloak`. The last line of
output shows the new value. The admin console does the same: realm `opsclear`, Realm settings,
Login, User registration.

### Launch day

In this order:

1. Turn Keycloak registration **on**: the command above with `registrationAllowed=true`.
2. Set `OPSCLEAR_SIGNUP_OPEN=true` in `~/OpsClear/.env.prod`.
3. Restart the backend so it reads the setting (the frontend asks `GET /api/public/signup`, so it
   needs no rebuild):

   ```sh
   cd ~/OpsClear
   docker compose -f docker-compose.prod.yml --env-file .env.prod up -d backend
   ```

4. Reset every trial to launch + 30 days ([Launch day: reset every trial](#launch-day-reset-every-trial-to-launch--30-days)).
5. Check:
   - `curl -s https://opsclear.app/api/public/signup` returns `{"open":true}`.
   - The landing page Sign up button goes to the Keycloak registration.
   - The login page shows "Register".
   - A test registration creates an organisation with a 30-day trial.

## Free trial (ADR-0067)

Every new organisation gets a trial (`OPSCLEAR_TRIAL_DAYS`, default 30) with every add-on, capped at
`OPSCLEAR_TRIAL_MAX_MEMBERS` members and `OPSCLEAR_TRIAL_MAX_PROJECTS` active projects. When the trial ends
without a subscription the org is `LOCKED`. **Lock-out stays off** (`OPSCLEAR_LOCKOUT_ENABLED=false`, the default)
until Paddle is live (JOB-432): while it's off a locked org keeps working and the app shows "contact us" instead of
the paywall. Turn it on (set `true`, restart the backend) only once Paddle live checkout works.

`organisations.trial_ends_at` NULL means "never had a trial", which is `LOCKED` unless the org is internal or paid.
Migration V046 gave every existing non-internal, unpaid org a trial, but orgs created after V046 deployed and before
the trial code (JOB-445) shipped have NULL. Both statements below give those orgs a trial too: they match on
"not internal, not paid", not on `trial_ends_at IS NOT NULL`.

Run them in `psql` on the droplet:

```sh
cd ~/OpsClear
docker compose -f docker-compose.prod.yml --env-file .env.prod exec postgres psql -U opsclear -d opsclear
```

### Once, right after JOB-445 deploys: trials for orgs created in the gap

```sql
UPDATE organisations o
SET trial_ends_at = now() + interval '30 days'
WHERE o.deleted_at IS NULL
  AND o.trial_ends_at IS NULL
  AND NOT EXISTS (
      SELECT 1 FROM org_subscriptions s
      WHERE s.org_id = o.id
        AND (s.is_internal
             OR (s.paddle_subscription_id IS NOT NULL
                 AND s.subscription_status IS NOT NULL
                 AND s.subscription_status <> 'CANCELED')));
```

Then check `GET /api/organisations/mine` (or the org settings page) shows `access.state` `TRIAL` for a test org and
`INTERNAL` for the OpsClear org.

### Launch day: reset every trial to launch + 30 days

Part of the "Launch day" steps above. Every non-internal, unpaid org (with or without a trial so far) gets a
fresh trial from launch day, and the trial email markers are cleared so the ending and ended emails go out again:

```sql
UPDATE organisations o
SET trial_ends_at = now() + interval '30 days',
    trial_ending_email_sent_at = NULL,
    trial_ended_email_sent_at = NULL
WHERE o.deleted_at IS NULL
  AND NOT EXISTS (
      SELECT 1 FROM org_subscriptions s
      WHERE s.org_id = o.id
        AND (s.is_internal
             OR (s.paddle_subscription_id IS NOT NULL
                 AND s.subscription_status IS NOT NULL
                 AND s.subscription_status <> 'CANCELED')));
```

Then check Paddle live (JOB-415 / JOB-432) is on track to be done before day 27 after launch, and turn
`OPSCLEAR_LOCKOUT_ENABLED=true` on only once it is. Until then, expired trials are reported `LOCKED` but not blocked.

## Backups

Daily Droplet Backups plus nightly database dumps to a private Cloudflare R2 bucket (EU)
(`scripts/backup-db.sh`). Setup, alerting, restore steps and the restore test log:
[BACKUP.md](BACKUP.md).

## Domain and TLS

- DNS (Namecheap): `A @` and `A www` point to the droplet's IP.
- nginx (`frontend/nginx.conf`, in the frontend container) serves `opsclear.app` on 443, redirects
  `www`, port 80 and the old `46-101-205-77.sslip.io` address to `https://opsclear.app`, and
  answers Let's Encrypt's HTTP-01 challenge on port 80 from `/var/www/certbot`.
- `.env.prod`: `APP_URL=https://opsclear.app`. Every URL the app builds (Keycloak hostname, token
  issuer, CORS origin, email links, the frontend's Keycloak URL) comes from it.
- Certificate: Let's Encrypt, issued and renewed by **certbot on the droplet**, in
  `/etc/letsencrypt/live/opsclear.app/`, mounted read-only into the frontend container. The old
  sslip.io certificate stays in `/etc/nginx/certs/` for the redirect.
- Renewal: certbot's systemd timer runs `certbot renew` twice a day through the webroot; the deploy
  hook `/etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh` reloads nginx after a renewal.
  Check with `sudo certbot renew --dry-run`.

### First-time setup (done once, JOB-414)

nginx won't start without the certificate, so the certificate comes first, issued with certbot's
own temporary web server while the frontend is stopped (about 30 seconds of downtime).

```sh
# 1. Firewall: ports 80 and 443 open (also check any DigitalOcean cloud firewall)
sudo ufw status
sudo ufw allow 80/tcp && sudo ufw allow 443/tcp

# 2. certbot and the webroot folder
sudo apt update && sudo apt install -y certbot
sudo mkdir -p /var/www/certbot

# 3. Issue the certificate (frontend stopped so certbot can use port 80)
cd ~/OpsClear
docker compose -f docker-compose.prod.yml --env-file .env.prod stop frontend
sudo certbot certonly --standalone -d opsclear.app -d www.opsclear.app \
  -m hello@opsclear.app --agree-tos -n
docker compose -f docker-compose.prod.yml --env-file .env.prod start frontend

# 4. .env.prod: add APP_URL=https://opsclear.app and set APP_HOST=opsclear.app

# 5. Merge the PR, wait for the deploy action, then restart everything with the new settings
git pull
docker compose -f docker-compose.prod.yml --env-file .env.prod up -d --build

# 6. Point the Keycloak client at the new URL (root URL for "Back to OpsClear", login/logout URLs)
./keycloak/apply-realm-config.sh docker-compose.prod.yml .env.prod

# 7. Switch renewals to the webroot (no downtime from now on) and reload nginx after each renewal
sudo certbot certonly --webroot -w /var/www/certbot --cert-name opsclear.app \
  -d opsclear.app -d www.opsclear.app --force-renewal -n
printf '#!/bin/sh\ncd %s && docker compose -f docker-compose.prod.yml --env-file .env.prod exec -T frontend nginx -s reload\n' \
  "$HOME/OpsClear" | sudo tee /etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh
sudo chmod +x /etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh
sudo /etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh
sudo certbot renew --dry-run
```

**Rolling back:** remove `APP_URL` from `.env.prod`, revert the PR on `main` (the deploy action
redeploys the old nginx config), and run the `up -d --build` command above.

## Search engines

What crawlers get (JOB-469): `/robots.txt`, `/sitemap.xml` and, for each public page (`/`,
`/features`, `/early-access`, every `/guide/…` page, `/terms`, `/privacy`, `/refunds`), its own
HTML file with the page's title, description, canonical URL and link preview tags. The build writes
them (`frontend/seo/`), with `https://opsclear.app` as the base unless the frontend image is built
with another `APP_URL` build arg. App routes and unknown URLs get the plain app shell with
`X-Robots-Tag: noindex`. A new guide page is in the sitemap from the next deploy. The share image is
`frontend/public/og-image.png`; to change it, edit and run `node scripts/og-image.mjs` in
`frontend/`.

Check after a deploy that changes any of it:

```bash
curl -sI https://opsclear.app/robots.txt  | grep -i content-type   # text/plain
curl -sI https://opsclear.app/sitemap.xml | grep -i content-type   # application/xml
curl -s  https://opsclear.app/features | grep og:title             # the Features title
curl -sI https://opsclear.app/projects | grep -i x-robots-tag      # noindex
```

**First-time setup (by hand, once):**

1. [Google Search Console](https://search.google.com/search-console): add a **Domain** property for
   `opsclear.app`. Google shows a TXT record: add it in Namecheap, Advanced DNS (host `@`), wait
   until `dig +short TXT opsclear.app` shows it, then verify.
2. In Search Console, Sitemaps: submit `https://opsclear.app/sitemap.xml`.
3. URL inspection: enter `https://opsclear.app/`, then "Request indexing". Same for
   `https://opsclear.app/features`.
4. [Bing Webmaster Tools](https://www.bing.com/webmasters): sign in and import the site from Google
   Search Console (it brings the verification and the sitemap along).
5. Check the link preview in [LinkedIn Post Inspector](https://www.linkedin.com/post-inspector/)
   and the `SoftwareApplication` data in the
   [Rich Results Test](https://search.google.com/test/rich-results) for `https://opsclear.app/`.
   The test should detect the item without errors, and [validator.schema.org](https://validator.schema.org/)
   should show it with no errors. "Not eligible" for the rich result is expected: Google also
   wants `aggregateRating` or `review`, and OpsClear has no real ratings to publish.

## Domain email

Set up by hand on 2026-11-25 (ADR-0064, ADR-0059). Written down here so the server and the DNS can
be rebuilt.

- **Mailbox: Namecheap Private Email.** One mailbox for `opsclear.app`. `support@opsclear.app` is
  an alias of it and is the address customers see (Reply-To, email footers, the app and the site).
  `hello@opsclear.app` is certbot's contact and receives the DMARC reports.
- **App sender: Brevo**, SMTP relay `smtp-relay.brevo.com` on port **2525** (DigitalOcean blocks
  587 and 465). Keycloak (verification, password reset) and the backend (invites) both send as
  `OpsClear <no-reply@opsclear.app>`, with `Reply-To: support@opsclear.app`.

### DNS records (Namecheap, Advanced DNS)

| Type | Host | Value |
|---|---|---|
| MX | `@` | `mx1.privateemail.com`, priority 10 |
| MX | `@` | `mx2.privateemail.com`, priority 10 |
| TXT | `@` | `v=spf1 include:spf.privateemail.com include:spf.brevo.com ~all` (the only SPF record) |
| TXT | `privateemail._domainkey` | DKIM key from Namecheap Private Email |
| CNAME | `brevo1._domainkey`, `brevo2._domainkey` | DKIM targets given by Brevo |
| TXT | `_dmarc` | `v=DMARC1; p=none; rua=mailto:hello@opsclear.app` |
| TXT | `@` | `brevo-code:...` (Brevo domain verification) |
| CNAME | `em`, `img.em`, `r.em` | Brevo tracking targets given by Brevo |

**Keep Mail Settings on Custom MX.** In Namecheap Advanced DNS, the "Mail Settings" box must stay
on **Custom MX** with the MX records above. Selecting "Private Email" makes Namecheap write its own
SPF record, which drops `include:spf.brevo.com`, and app emails start failing SPF without any error.

Check the records from outside with, for example, `dig +short MX opsclear.app`,
`dig +short TXT opsclear.app` and `dig +short TXT _dmarc.opsclear.app`.

### Settings in `.env.prod`

| Variable | Prod value | Used by |
|---|---|---|
| `SMTP_FROM` | `no-reply@opsclear.app` | backend, Keycloak |
| `SMTP_FROM_NAME` | `OpsClear` | backend, Keycloak (also the Reply-To display name) |
| `SMTP_REPLY_TO` | `support@opsclear.app` | backend (Reply-To and the invite footer), Keycloak (Reply-To) |

`SMTP_HOST`, `SMTP_PORT`, `SMTP_USER`, `SMTP_PASSWORD`, `SMTP_AUTH` and `SMTP_STARTTLS` hold the
Brevo connection, see `.env.prod.example`. `SMTP_REPLY_TO` is optional: empty means no Reply-To and
no footer in backend emails. The Keycloak footer comes from the email theme
(`keycloak/themes/opsclear/email/messages/`, key `supportFooter`), not from this variable.

### After a change

1. Restart the backend so it reads the new values:
   `docker compose -f docker-compose.prod.yml --env-file .env.prod up -d backend`.
2. Apply the settings to Keycloak: `scripts/keycloak-apply-email.sh` (Keycloak keeps its SMTP
   settings in the realm, not in the env).
3. Send an invite and a password reset, and check the sender, the Reply-To and the footer.
