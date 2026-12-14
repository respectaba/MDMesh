# Security audit follow-ups (2026-12-14)

Follows `2026-12-14-security-audit-fixes.md` (PR #13). Fixes the open items it listed, except the three left for a
decision (end of this note).

## What changed

1. **`/files/*` refuses anonymous downloads by default** (Medium). New setting `files.protected`
   (`FILES_PROTECTED` in `.env`; unset means on unless `LEGACY_DEVICE_API=1`). A download is served when it carries one of:
   - a signed URL: the server appends `?mdmesh_sig=<expiresAt>.<HMAC-SHA256(hash.secret, path, expiresAt)>` to every
     `<base.url>/files/...` URL in a command payload as it is delivered at check-in (`HostedFileSigner`, called from
     `AgentResource.toWire`). Valid 7 days, bound to one file. The agent fetches the URL as given, so no agent change
     is needed and `/agent/v1` is unchanged (the payload `url` was always an opaque string; ADR-0009). The stored
     command keeps its plain URL, and each delivery gets a fresh token;
   - a signed-in console session or API JWT, with the same checks as `AuthFilter`/`JWTFilter` (`FilesConsoleAuth`);
   - the Headwind launcher's `X-Request-Signature` (now compared in constant time; before, an exception while
     checking it let the request through).

   `/files/agent.apk` (QR provisioning: Android's setup wizard downloads it with no credentials) and configurations'
   main apps stay public. Unset `files.protected` is on, except while `legacy.device.api` is on, because Headwind
   launchers without secure enrollment download unsigned. `files.protected=0` restores the old behaviour.
   `SECURE_ENROLLMENT` is left at 0: it only concerns the Headwind launcher's own signature, which the MDMesh agent
   never sends, so turning it on would protect nothing for agent fleets and break their downloads with protection off.

2. **Password storage** (Medium). New hashes are `$pbkdf2-sha256$310000$<salt>$<hash>` (per-user 16-byte salt, JDK
   PBKDF2WithHmacSHA256, no new dependency) over the MD5 hex the clients send (wire format unchanged). Legacy
   `SHA1(MD5 + global salt)` hashes still verify; on a successful login (`LocalAuth`, JWT login) they are rewritten
   with `UPDATE ... WHERE id=? AND password=<old hash>`. Liquibase changeset `26.12.14-users-password-width` widens
   `users.password` from varchar(40) to varchar(255).

3. **Login throttling** (Medium). `LoginThrottle` (common, in memory) is used by both `/rest/public/auth/login` and
   `/rest/public/jwt/login`. Per account: 5 failures lock it for 30 s, doubling to 15 min, cleared on success.
   Per public client address: 30 failures in 10 min block it for the rest of the window. Both answer HTTP 429 with
   `Retry-After`, without sleeping. The `Thread.sleep(1000)` calls are gone. A login naming no user is counted the
   same way and runs a dummy PBKDF2 check, so neither the lockout nor the timing shows which logins exist. Private
   and loopback peers are not counted per address: in tunnel mode every client arrives from cloudflared, and blocking
   that address would block everyone. The console shows "Too many sign-in attempts" on 429.

4. **Password reset rotates `authToken`** (Low), so existing sessions and JWTs stop working. An empty new password is
   refused.

5. **`/rest/private/users/{id}` and `/current`** (Low). Not reproducible: `User.authToken`, `twoFactorSecret`,
   `passwordResetToken`, `authData` and `password` are already `@JsonProperty(access = WRITE_ONLY)`, and a test with
   the real `JacksonJaxbJsonProvider` shows they are not serialized. As defence in depth both endpoints now clear
   them before returning (`UserResource.withoutSecrets`). The web client reads none of them.

6. **Session cookie and fixation** (Low). Login invalidates any existing session and creates a new one.
   `CookieProcessor sameSiteCookies="lax"` is set in the Docker ROOT.xml, the native ROOT.xml and
   `server/conf/context.xml`. The Docker image adds `RemoteIpValve` (X-Forwarded-For / X-Forwarded-Proto, default
   private/loopback internal proxies) so Tomcat marks the cookie `Secure` when Caddy received HTTPS, and sees the real
   client address. The server container publishes no port, so only Caddy can set those headers. The native installer
   gets SameSite only (no proxy is known there, and a LAN client could otherwise forge the headers).

7. **Impersonation is POST** (Low): `/rest/private/users/impersonate/{id}` and `/rest/private/customers/impersonate/{id}`.
   No web client code calls either, so nothing else changed.

8. **Release manifests sign image digests** (Low). `release/build-manifest.sh` takes optional `SERVER_DIGEST
   WEB_DIGEST` and writes `serverImageDigest`/`webImageDigest`; `release.yml` reads them with `docker buildx imagetools
   inspect` after the push. The supervisor passes them to `apply.sh` (`EXPECT_SERVER_DIGEST`/`EXPECT_WEB_DIGEST`),
   which, after `compose pull`, checks the image's `RepoDigests` and rolls back `.env` (no container changed) on a
   mismatch. Manifests without digests (all past releases) update as before; a malformed digest refuses the update.

## Validation (local; GitHub Actions is billing-blocked)

- `mvn -B install` with `server/build.properties` copied from the example: BUILD SUCCESS, 426 tests (common 156,
  server 270), 0 failures (384 before this change).
- New tests, each confirmed to fail with its fix reverted: `PasswordHashFormatTest`, `HostedFileTokensTest`,
  `LoginThrottleTest` (common); `SecurityAuditFixesTest`, `DownloadFilesAccessTest`, `AgentDeliverySignedUrlTest`
  (server); four digest tests in `supervisor/test.js`.
- `supervisor`: `node --test` with minisign installed: 53 pass, 0 skipped.
- `web`: `npx tsc -b --noEmit` and `npm run build` OK.
- Tomcat 9.0.125 with the image's `server.xml` edit and the ROOT.xml `CookieProcessor`: `server.xml` is well formed;
  `Set-Cookie: JSESSIONID=...; Path=/; HttpOnly; SameSite=Lax` on plain HTTP, and `...; Secure; HttpOnly;
  SameSite=Lax` with `getRemoteAddr()` = the forwarded client when `X-Forwarded-Proto: https` /
  `X-Forwarded-For` come from loopback.
- `release/build-manifest.sh` run with and without digests, and with a malformed one (refused).

Not run: the Docker images and the full stack (no Docker daemon here), the Android agent build, and an end-to-end
enrollment plus `app.install` on a device. Worth doing on staging before release: enroll a device by QR, push an app
hosted under `/files`, and confirm the download in the server log.

## Review follow-ups (Codex, PR #14)

- `FILES_PROTECTED` defaults to empty in both Compose files, the entrypoint, the native installer and
  `build.properties.example`, so the server's own rule decides: on, unless `legacy.device.api` is on. Before, the
  layers wrote 1 and the legacy fallback could never apply.
- A failed check against a legacy SHA1 hash now runs a dummy PBKDF2, so its timing matches an unknown login's.
- `/files/*` refuses an API JWT of an account in a forced password reset, as `AuthFilter` does.
- `LoginThrottle` ignores logins longer than 256 characters, sweeps at most once a second, and evicts the oldest
  entries when either map reaches 20,000, so a spray of distinct logins from a private peer stays bounded.

## Rollout

- Ship as a normal release (server + web images). The Liquibase changeset runs on start.
- No `.env` change is required. Optional `FILES_PROTECTED=0` turns protection off.
- Caddy needs no change: it already sends X-Forwarded-For/-Proto.
- `docs/UPGRADING.md` ("Next release") has the operator-facing notes.

## Rollback

- Previous image: works with the widened column. Accounts that logged in after the update hold PBKDF2 hashes the old
  server cannot verify: restore the pre-update database backup (the supervisor takes one) or reset those passwords.
- `FILES_PROTECTED=0` alone restores public downloads without a rollback.

## Still open (not changed)

- `ui.allowed.address` is not set (needs Ezi's egress IPs).
- Swagger and the supervisor's `/update/status` are public.
- `isMainApp("%" + path)` is a SQL LIKE, so a hosted file whose name is a suffix of a main app's URL (or contains
  `_`/`%`) is also exempt from protection. Pre-existing; low risk.
- Login throttling is in memory, per server process.
- Two-factor completion does not rotate the session id again (login already does).
