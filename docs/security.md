# Security (API + web)

What is protected, how, what was **actually verified**, and what must still be done on the hosted project. Companion documents: [auth.md](auth.md) (identity vs staff authorization),
[storage-r2.md](storage-r2.md) (uploads), [adr/0008-rate-limiting.md](adr/0008-rate-limiting.md), [supabase-database.md](supabase-database.md) (Data API lockdown), and for the web
app `ana-depot-web/docs/authentication.md`.

**Verification labels.** *Automated* = in the Maven/Vitest suites. *Local stack* = run by hand against the real Spring Boot jar, a local Supabase CLI stack (GoTrue, Postgres) and MinIO standing in for R2.
**Nothing here was verified against a hosted Supabase project, real Cloudflare R2, or over TLS.** Those are listed under "Not verified".

## 1. Controls

### API (Spring Boot, stateless bearer-token JSON API)
| Area | Control | Where | Evidence |
|---|---|---|---|
| Authentication | Supabase JWT: signature (ES256/RS256 via JWKS; `none`/HMAC refused), issuer, audience, expiry; missing issuer ⇒ every token rejected | `SupabaseJwtDecoders` | Automated (`SecurityIntegrationTest`: forged key, tampered, expired, wrong audience/issuer, `none`); local stack: 9 forged/expired/wrong-issuer/wrong-audience/HS256/`none` tokens ⇒ 401 on `/admin` and `/me` |
| Authorization | Identity ≠ staff: `STAFF` only for an active `staff_members` row; token metadata ignored; `/api/v1/admin/**` deny-by-default | `SecurityConfig`, `StaffAuthoritiesConverter` | Automated; local stack: a real customer token gets 403 on 7 admin routes (incl. upload tickets) |
| Response headers | `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Content-Security-Policy: default-src 'none'; frame-ancestors 'none'`, `Referrer-Policy: no-referrer`, `Permissions-Policy`, `Cross-Origin-Opener-Policy`, `Cache-Control: no-store` on every response (success, 401, 400, 404) | `SecurityConfig.responseHeaders` | Automated (`SecurityHeadersIntegrationTest`); local stack on real responses |
| HSTS | `ANA_HSTS_ENABLED=true` sends `Strict-Transport-Security: max-age=63072000 ; includeSubDomains` even behind a TLS-terminating proxy (the app sees plain HTTP there). Off by default | `HeaderProperties` | Automated (`HstsHeaderIntegrationTest`). **Not verified over real TLS** |
| CORS | Exact origins from `ANA_CORS_ALLOWED_ORIGINS`, no wildcard, no credentials, only the methods/headers the API uses; none configured ⇒ browsers refused | `CorsProperties`, `SecurityConfig.corsSource` | Automated (`CorsIntegrationTest`); local stack: foreign origin, `Origin: null`, suffix look-alike ⇒ no `Access-Control-Allow-Origin` |
| CSRF | Not applicable: no cookies, no sessions; authentication is the `Authorization` header (CSRF disabled for that reason) | | Reviewed |
| Rate limits | Postgres-backed fixed windows per operation and client (user id, else IP): `reservation.submit` 10/10 min, `reservation.lookup` 20/10 min, `reservation.lookup.reference` 30 failed ownership proofs/10 min **per order reference** across all 8 reference+phone endpoints (lookup, cancel, payment method, card checkout and status, manual-payment status, receipt, receipt preview), for anonymous **and** signed-in callers, whatever their address (`ReferenceAttemptGuard`, SEC-003); while full, phone proofs answer 429 and a signed-in caller can still reach an order of their own account (SEC-005), `catalog.search` 60/min, `account.write` 20/10 min, `upload.request` 30/min, `admin.write` 240/min, `admin.reindex` 3/10 min, `webhook.receive`, catalog reads 300/min. `X-Forwarded-For` is ignored unless the TCP peer is in `ana.rate-limit.trusted-proxies`. `ANA_BEHIND_PROXY=true` with an empty trusted-proxy list refuses to start; a malformed or catch-all (`/0`) entry also refuses to start, and an unset `ANA_BEHIND_PROXY` is logged as an error (SEC-004). `ANA_RATE_LIMIT_TRUSTED_PROXIES` (comma-separated) is bound since SEC-004; before, the YAML hard-coded an empty list and the variable was ignored. Storefront catalog reads send `X-Ana-Server-Token` (server-only) so they do not share the public catalog bucket | `RateLimitFilter`, `ClientIpResolver`, ADR 0008 | Automated (`RateLimitIntegrationTest`, `ClientIpResolverTest`, `ReferenceAttemptGuardIntegrationTest`, `ProductionConfigGuardTest`); local stack: real 429 with `Retry-After` and `rate_limited` problem body |
| Uploads | Staff only; type allow-list (JPEG/PNG/WebP — no SVG/GIF/HTML), size limit (default 5 MiB), server-chosen object key (never from the client), presigned URL TTL 10 min, content-length bound into the signature, **completion inspects the stored object** (size + magic bytes vs declared type), then **re-encodes a decodable image to JPEG** (long edge ≤ 1600, EXIF/GPS dropped) and deletes mismatches. Only JPEG and PNG are decoded, the dimensions are read from the header first (≤ 8000 px per edge, ≤ 24 MP, else `upload_dimensions`), large images are subsampled while decoding and at most 2 decodes run at once (`image_processing_busy`, 503, retryable) (SEC-002). The clean copy is written to a **new key no presigned URL covers** and the uploaded object is deleted, so re-using the upload URL cannot change a published image (SEC-006); other staff/products look like 404, abandoned uploads cleaned up. A WebP that the runtime cannot decode is refused (`upload_malformed`) | `ImageUploadService`, `ImageIoSanitizer`, ADR 0007 | Automated (`UploadLifecycleIntegrationTest`, `ImageIoSanitizerTest`, `AdminProductImageApiIntegrationTest` incl. re-PUT after completion on MinIO); local stack: 5 refused types, oversize, negative size, HTML bytes declared as PNG ⇒ stored by MinIO but completion `upload_signature_mismatch` and never attached, over-long body refused by the store (403), signed URL cannot be re-pointed at another key (403) or used for GET (400) |
| Injection | JPA with bound parameters. Native SQL (catalog search, the guest-phone advisory lock, the pending-guest count) is fixed text with bound values through `EntityManager`. Search text goes to `websearch_to_tsquery`. Test code uses `JdbcTemplate`; production request paths do not | | Reviewed; local stack: 8 hostile `q` values and 5 hostile filters never produce a 5xx |
| SSRF / URL fields | The server never fetches a URL supplied by a client. `imageUrl` on categories is stored only if it is a plain absolute `https://` URL (≤500 chars, a host, no credentials, no whitespace/quotes/angle brackets/backslash, no fragment) | `CategoryDraft.isSafeImageUrl` | Automated (`CategoryImageUrlTest`) |
| Enumeration | Unknown reference and wrong phone give the identical 404 (only `correlationId` differs); another person's reservation id is a plain 404 | | Automated; local stack |
| Errors | RFC 9457 problems with stable codes; no stack traces or framework names; malformed JSON ⇒ 400 | | Local stack |
| Logs | Structured JSON; request line logs method/path/status/duration only (no query string, no headers, no body); secrets masked in the storage-config line; personal-data records redact `toString()` | | Local stack: after the attack run, the captured log contained no `Authorization`/`Bearer`/JWT/password/signed-URL (`X-Amz-*`)/phone/e-mail |
| Actuator | Only `health` is public; `metrics`/`prometheus` need STAFF (and should additionally sit on a private management port, see `operations.md`); `env`, `heapdump`, `beans`, `mappings`… not reachable | | Local stack |
| API docs | `springdoc` api-docs/UI disabled in every profile; the Swagger UI bundle is not on the classpath | `pom.xml` | Dependency scan |
| Database | The Supabase Data API is locked down (migration V11); the app uses a dedicated least-privilege role; no secret in the repository | ADR 0013 | Automated (`DataApiLockdownIntegrationTest`) |

### Web (Vite single-page app on Cloudflare Workers static assets)
The storefront and administration are a static Vite build: no application server, no API route, no proxy. The browser calls the Spring Boot API directly at `VITE_API_BASE_URL`. Everything in `VITE_*` is public (inlined at build time). Headers come from a generated `_headers` file. (Rewritten for the single-page app on 2026-12-11, SEC-018; earlier local-browser evidence in §2 was gathered on the former Next.js build.)

| Area | Control | Where | Evidence |
|---|---|---|---|
| CSP | Built from the deployment config: `default-src 'self'`; **`script-src 'self'` in production** (no inline executable script, no eval; `'unsafe-inline'`/`'unsafe-eval'` only in development); `connect-src` = self + Supabase + the one API origin + asset and upload origins; `object-src 'none'`, `base-uri 'self'`, `form-action 'self'`, `frame-ancestors 'none'` (header only: a meta policy cannot express it) | `src/lib/security/{csp,headers}.ts`, `vite/plugins.ts` (writes `_headers`) | Automated (`csp.test.ts`, incl. "production script-src is 'self' only") |
| Other headers | `X-Content-Type-Options`, `Referrer-Policy: strict-origin-when-cross-origin`, `Permissions-Policy`, `X-Frame-Options: DENY`, `Cross-Origin-Opener-Policy`, HSTS when `SECURITY_HTTPS_ONLY=true` (the build warns otherwise); `Cache-Control: private, no-store` on private pages; `/embed/*` framing limited to `EMBED_ALLOWED_ORIGINS` | `src/lib/security/headers.ts` | Automated |
| XSS | Seller/customer text is rendered by React (escaped); no `dangerouslySetInnerHTML` in application components | | Reviewed (2026-12-11: no occurrence outside tests) |
| Open redirect | `next=` accepted only as a same-site relative path | `src/lib/safe-next-path.ts` | Automated |
| Cookies / session | Supabase session cookies are readable by JavaScript by design (the browser client reads the session); the guest phone used for order tracking is kept in `sessionStorage`. XSS defences (CSP above, escaping) are the control (accepted risk, SEC-017) | `src/lib/auth/cookie-options.ts` | Automated (options); not observed over TLS |
| Secrets in bundles | The build refuses a Supabase secret/service-role key in a `VITE_*` variable; `npm run check:bundle-secrets` scans the built output | `vite.config.ts`, `scripts/scan-bundle-secrets.mjs` | Automated / local |
| Dependencies | `npm audit` and Dependabot (npm + github-actions); CI actions pinned to commit SHAs (SEC-011) | `.github/` | See `docs/security/SECURITY_AUDIT_REPORT.md` for the latest run |

### Both repositories
* No secret in Git: tracked-file and full-history search (Supabase secret keys, JWTs, AWS-style ids, private keys, the local DB/MinIO passwords) found nothing in either repo (27 and 32 commits at the time); `.env`, `.env.*` (except `.env.example`) and `*.pem` are ignored.
* Java dependency scan (OWASP dependency-check 12.2.2, 102 artefacts): after removing the unused Swagger UI bundle (it shipped a DOMPurify with advisories), **0 known vulnerabilities**. **Caveat:** the NVD snapshot used was the cached database dated 2026-05-06 (no automatic update was run), so newer advisories are not covered. Re-run against a fresh database before release:
  `mvn org.owasp:dependency-check-maven:12.2.2:check` (set `NVD_API_KEY` for the update).

## 2. Verified locally vs not verified

**Verified (local stack).** Everything marked "local stack"/"local browser" above: forged/expired/wrong-issuer/wrong-audience/HS256/`none` tokens, customer token on admin routes, CORS negatives, real response headers, hostile search/filter input, enumeration, forged and oversized uploads, 429 with `Retry-After`, XSS payloads inert, CSP enforced with zero violations in normal journeys, log hygiene.

**Not verified.**
* Hosted Supabase project behaviour (JWKS rotation, token lifetime, redirect URL allow-list, e-mail templates, auth rate limits, MFA).
* Real Cloudflare R2 (presigned PUT semantics, bucket CORS, public domain, lifecycle).
* TLS: HSTS, `Secure` cookies and `upgrade-insecure-requests` were only unit/integration-tested, never seen on an HTTPS deployment.
* Behind a real reverse proxy / CDN: `trusted-proxies`, forwarded headers, header stripping.
* No external penetration test, no DAST/SAST scan, no load/DoS testing.

## 3. Hardening checklist for the hosted deployment
**Supabase project**
- [ ] Confirm e-mail confirmation is **on** for sign-up; decide whether public sign-up stays open (customers) — staff are never created by sign-up.
- [ ] Set the **Site URL** and the **redirect URL allow-list** to the exact storefront origins (no wildcards); this protects `/auth/callback?next=`.
- [ ] Short access-token lifetime (≤ 1 h); the API validates offline, so revocation = expiry. Rotate JWT signing keys only with the JWKS URL unchanged.
- [ ] Enable leaked-password protection and a sensible minimum password length; set auth rate limits; configure a real SMTP provider.
- [ ] Offer MFA to staff accounts. Roles (owner, manager, staff) are enforced from the `staff_members` table, never from token metadata. MFA itself is a hosted Supabase setting and is not verified from this repository.
- [ ] Data API / PostgREST: keep it disabled or locked down (V11); the application connects with the dedicated `ana_depot_app` role only, over the pooler with TLS (`sslmode=require`).
- [ ] The service-role/secret key must exist only in a secrets manager, never in a `VITE_*` variable, the web build or the repo.

**Cloudflare R2**
- [ ] The API token is scoped to **one bucket**, object read/write only; keep it in the API's secret store (never in the web app). Payment receipts get their **own** token limited to the receipts bucket (`R2_RECEIPTS_ACCESS_KEY_ID` / `R2_RECEIPTS_SECRET_ACCESS_KEY`, SEC-010); without it the image token is reused and a warning is logged.
- [ ] Public access only through the dedicated public domain/`R2_PUBLIC_BASE_URL`; set the same origin as `VITE_ASSET_ORIGINS` in the web build (CSP).
- [ ] Bucket CORS: allow only the **admin/storefront web origin(s)**, method `PUT`, the headers the ticket returns (`Content-Type`), no wildcard origin.
- [ ] Lifecycle rule for abandoned multipart/pending prefixes as a backstop to the API's own cleanup.

**API runtime**
- [ ] `ANA_CORS_ALLOWED_ORIGINS` = exact production origin(s); `ANA_HSTS_ENABLED=true`; TLS terminated in front, plain HTTP not reachable.
- [ ] `ANA_RATE_LIMIT_TRUSTED_PROXIES` = your proxy addresses/CIDRs **only** (comma-separated, never `/0`). Set `ANA_BEHIND_PROXY=true` together with that list (an empty list then refuses to start), or `ANA_BEHIND_PROXY=false` when clients connect directly; leaving it unset is logged as an error. `ANA_SERVER_RATE_LIMIT_TOKEN` is a server-side secret (never a `VITE_*` variable). Remember the relaxed local limits are not production values.
- [ ] Management endpoints (`/actuator/prometheus`, `/actuator/metrics`) on a private port/network, not the public listener.
- [ ] No default accounts; administrators are users whose Supabase `app_metadata.roles` says so (no bootstrap variable exists).
- [ ] Run dependency-check with a fresh NVD database and `npm audit` in CI; Dependabot/Renovate for both repos.

**Web runtime**
- [ ] Build with `VITE_ASSET_ORIGINS` / `VITE_UPLOAD_ORIGINS` and `SECURITY_HTTPS_ONLY=true` (HSTS, `upgrade-insecure-requests`); these are build-time switches of the static site, so a change needs a rebuild.
- [ ] Optional first rollout: `SECURITY_CSP_REPORT_ONLY=true` to watch for violations on real traffic, then enforce.
- [ ] Add HSTS preload only after the domain is permanently HTTPS.

## 4. Known limitations and open items
* **Auth cookies are not HttpOnly** and the guest phone sits in `sessionStorage` (single-page app design; SEC-017, accepted).
* **No token revocation** before expiry (SEC-008: `jti`/session deny-list not built); keep the hosted access-token lifetime short. Staff removal and account suspension are immediate because they are read per request.
* **Staff roles exist** (owner, manager, staff) and are read from `staff_members` on each request. MFA enrollment is a hosted Supabase setting and was not verified here.
* **All API responses are `no-store`**, public catalog reads included (safe default). If a CDN is added in front of the public catalog, set explicit `Cache-Control` on those GET endpoints deliberately.
* `GET /api/v1/admin/**` reads are not rate-limited (authenticated staff only); writes are.
* The service worker re-fetches cross-origin images only for the configured asset origins; if the asset origins are not configured in production the CSP fallback (`img-src https:`) lets pages show images, but `connect-src` stays closed, so the worker cannot cache them (configure `VITE_ASSET_ORIGINS`).
* Security audit and remediation of 2026-12-11: findings, status and remaining risks are tracked in [security/VULNERABILITY_REGISTER.md](security/VULNERABILITY_REGISTER.md).
