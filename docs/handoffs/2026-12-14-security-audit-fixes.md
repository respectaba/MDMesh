# Security audit fixes (2026-12-14)

Fixes from a security-checklist audit of the repository and of the live
console at mdmesh.eziaba.com.

## What changed

- **Self-signup honours `customer.signup`.** `verifyEmail`, `verifyToken` and
  `complete` under `/rest/public/signup` now refuse unless signup is enabled and
  email is configured. Before, only the deprecated `canSignup` probe checked the
  flag. Any install with SMTP configured would then let anyone create a new
  customer with an org-admin account, which holds the `settings` permission that
  the updater supervisor trusts. The live console answers `canSignup` with
  ERROR, so the setting was off there.
- **Password reset no longer returns the user record.**
  `POST /rest/public/passwordReset/reset` returned the whole `User`, including
  `authToken` and `twoFactorSecret`, to anyone holding a reset token. It now
  returns a bare OK. The web client never read that body.
- **Malformed JSON gets a fixed 400.** `MalformedJsonExceptionMapper` replaces
  Jackson's mappers, which echoed parser messages and internal class names. The
  test shows it wins in either registration order, and that `@Priority(1)` is
  what makes it win.
- **Console headers (Caddy).** X-Frame-Options SAMEORIGIN,
  `frame-ancestors 'self'`, nosniff and Referrer-Policy are now set on every
  response. Ezi's device-management app does not iframe the console.
- **Tomcat error pages** stop printing the version and report
  (`ErrorReportValve showReport=false showServerInfo=false`, added in
  `docker/server.Dockerfile`). The build fails if the edit does not apply.
- **Dependencies.** react-router 8.4.0 → 8.5.4 (GHSA-2rq8-3rm6-2w8f,
  GHSA-qhgm-jj2j-75wj). commons-lang3 is pinned to 3.22.0 over liquibase's 3.17.0
  (GHSA-j288-q9x7-2f5v).

## Validation

- `mvn -B install` (with `build.properties` copied from the example):
  384 tests, 0 failures. The WAR bundles commons-lang3-3.22.0.
- `web`: `npm run build` OK; `npm audit --omit=dev`: 0 vulnerabilities.
- Caddyfile: `caddy validate` (v2.10.2) OK; a live run showed all four headers
  on the SPA and on a proxied `/rest` response.
- The Tomcat sed was run against the stock Tomcat 9.0.125 `server.xml`; the
  result is well-formed XML with the valve inside `<Host>`.

## Rollout notes

- Server and web changes ship as a normal release/image update.
- Caddy: as in `2026-10-22-provider-hsts.md`, patch the live Caddyfile in
  place, not from this repository. The live file carries an extra
  `/ezi/commercial/sync` bridge that must stay. Validate, keep the original
  bytes for rollback, reload only Caddy, then check the headers on `/` and on a
  `/rest/public` route.
- The native installer's Tomcat (`install/install-native.sh`) does not get the
  valve change. Its error pages still show the version.

## Not changed (open)

- `/files/*` is public unless `secure.enrollment=1`. Installers default it to
  0, and the signature is static per path.
- Password storage is `SHA1(MD5(pw) + global salt)`. Login throttling is one
  attempt per second per user, with no IP limit or lockout.
- `ui.allowed.address` is not set, so `/rest/private/*` is reachable from the
  internet (it still requires authentication).
- A password reset does not rotate `authToken`, so existing sessions survive it.
- `/rest/private/users/{id}` and `/current` still return `twoFactorSecret` and
  `authToken` to self or to a `settings` holder.
- The session cookie lacks Secure/SameSite. Login does not rotate the session
  id. Impersonation is a GET.
- Release manifests pin image tags, not digests.
- Swagger and supervisor `/update/status` are public.
