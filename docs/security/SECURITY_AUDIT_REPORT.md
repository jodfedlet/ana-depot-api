# Ana Dépôt: Security Audit Report

| | |
|---|---|
| Date | 2026-12-11 |
| Scope | `ana-depot-api` @ `f81971d` (Spring Boot 4.1, Java 25, PostgreSQL, Supabase Auth, Cloudflare R2, Stripe) and `ana-depot-web` @ `9e0ddd9` (Vite/React static SPA on Cloudflare Workers assets) |
| Method | Manual source review of every controller, the security filter chain, core services touching money, stock, ownership and uploads, migrations, configuration, CI and hosting. Automated scans (Gitleaks, Trivy, npm audit). Non-destructive tests against the locally running API and databases |
| Companion documents | [VULNERABILITY_REGISTER.md](VULNERABILITY_REGISTER.md) · [SECURITY_REMEDIATION_PLAN.md](SECURITY_REMEDIATION_PLAN.md) · [SECURITY_TEST_COVERAGE.md](SECURITY_TEST_COVERAGE.md) |

This audit is not a certification and does not claim compliance with OWASP ASVS, PCI DSS or any other standard. The audit itself changed no application code. A remediation followed the same day; see [section 0](#0-remediation-update-2026-12-11). Sections 1 to 10 are the original audit record, with corrections marked.

---

## 0. Remediation update (2026-12-11)

The fixes were implemented the same day in the working trees of both repositories. Nothing was committed or pushed. Per-finding root cause, change, files, tests and remaining risk: [register, remediation record](VULNERABILITY_REGISTER.md#remediation-record-2026-12-11). Test results: [coverage, remediation test run](SECURITY_TEST_COVERAGE.md#remediation-test-run-2026-12-11).

| Finding | Status |
|---|---|
| SEC-001 inventory DoS | PARTIALLY FIXED: account, cross-order and per-order caps enforced under per-account/per-phone locks. **Proposed default values need the owner's decision**. Stock is still held for 48 h before review |
| SEC-002 decompression bomb | FIXED AND VERIFIED (locally): dimensions are read from the header before decoding, subsampled decode, at most 2 concurrent decodes |
| SEC-003 reference + phone brute force | FIXED AND VERIFIED (locally): one per-reference guard on all 8 endpoints, for every caller |
| SEC-004 proxy / shared bucket | REQUIRES HOSTED ENVIRONMENT VERIFICATION. **Correction:** `ANA_RATE_LIMIT_TRUSTED_PROXIES` was never bound (the YAML hard-coded an empty list); it is now bound and validated |
| SEC-005 targeted lockout | PARTIALLY FIXED: signed-in owners are no longer affected. The first proposal ("never block a correct phone") was withdrawn because it would defeat SEC-003 |
| SEC-006 re-PUT after verification | FIXED AND VERIFIED (MinIO, not R2): the published image uses a key no presigned URL covers |
| SEC-007 stock oracle | PARTIALLY FIXED (caps answer before stock) |
| SEC-008 token revocation | NOT FIXED (hosted token TTL) |
| SEC-009 defaults without a profile | FIXED AND VERIFIED. **Correction:** `DatasourceProfileGuard` already blocked this; its host check was tightened |
| SEC-010 shared R2 token | REQUIRES HOSTED ENVIRONMENT VERIFICATION (dedicated receipt token supported; must be created and set) |
| SEC-011 CI pins | FIXED BUT NOT FULLY VERIFIED (not run on GitHub) |
| SEC-012 e-mail text | PARTIALLY FIXED (greeting hardened; no per-IP mail cap) |
| SEC-013, SEC-017, SEC-019, SEC-020 | NOT FIXED (by design, accepted, optional, owner decision) |
| SEC-014, SEC-015, SEC-016, SEC-018 | FIXED AND VERIFIED |

**Readiness after remediation:** still **not** "ready". The code blockers SEC-002 and SEC-003 are closed, but production readiness cannot be claimed from local tests. Four things remain:
1. The owner must confirm the SEC-001 limits.
2. The SEC-004 and SEC-010 configuration must be set on each hosted environment.
3. The hosted checks of section 9 item 5 must be carried out.
4. The changes must be reviewed and committed.

Backend: 880 tests, 0 failures (baseline 844). Web: 754 tests passed.

---

## 1. Executive summary

**Overall posture: good engineering, a few real gaps.** The platform has a strong security foundation. Authorization is deny-by-default and server-side. JWTs are verified properly. Prices, fees and totals are always computed on the server. Stripe money is posted only from signature-verified webhooks, with amount and currency matched and duplicate events ignored. The ledger is append-only. Uploads are re-encoded. RLS and grants lock the Data API out of the business tables. Every query is parameterized. I found **no critical vulnerability**, no authentication bypass, no IDOR on account or admin resources, no price or payment manipulation path and no committed secret.

The real risks are in **abuse resistance and availability**, not in classic injection or access control:

1. **Inventory denial of service (HIGH, SEC-001).** Stock is held the moment an order is submitted, before any staff review or payment, for up to 48 hours. **Signed-in customers have no quantity or open-order cap.** One self-registered account can hold the entire sellable stock of every product, and repeat it for as long as it wants. Guests are capped, but the cap is per phone number, which is never verified.
2. **One crafted image crashes the API (MEDIUM, SEC-002).** A ~1.1 MB PNG that declares 20 000 × 20 000 pixels makes `ImageIO.read` run out of memory *before* the dimension check runs. The production image starts the JVM with `-XX:+ExitOnOutOfMemoryError`, so the process exits. I reproduced this locally. Any Owner, Admin or Manager account can trigger it, including a stolen one.
3. **The guest-order ownership proof can be guessed at scale (MEDIUM, SEC-003).** A guest order is protected by *reference + phone number*. The only throttle against distributed phone guessing is the per-reference limiter. It is applied on `/lookup`, `/cancel` and `/payment-method` only, and only for anonymous callers. The payment-status, checkout and receipt endpoints check the same proof without it, at 60 requests/min per IP or per account. A live test confirmed this. Anyone who learns a reference (from a forwarded e-mail, a screenshot or a receipt) can recover the customer's name, phone, e-mail and delivery address. They can then cancel the order or change how it is paid.
4. **Rate limiting depends on proxy configuration (MEDIUM, Potential, SEC-004).** Behind Azure Container Apps or Cloudflare, every client shares one bucket unless `ANA_RATE_LIMIT_TRUSTED_PROXIES` is set. Ten guest checkouts per 10 minutes would then cover *all* customers, which is a trivial store-wide lockout. Start-up only warns about this.

**Production readiness: READY AFTER HIGH-PRIORITY REMEDIATIONS** (section 9). Before customers transact, SEC-001 to SEC-004 must be fixed or verified on the hosted deployment, and the hosted-environment checks in section 8 must be carried out.

**Main architectural weaknesses**
- Stock is held at submission time with no proof of intent (no verification, payment or deposit) and no per-account ceiling.
- The guest "bearer secret" (reference + phone) has low entropy in the phone part. Its brute-force control is applied per endpoint by hand instead of inside the single ownership check (`authorize`/`owns`) that all guest endpoints share.
- Expensive or untrusted work (image decoding) runs inside the API process with a fail-hard JVM flag and no admission limit.

---

## 2. System and trust boundaries (as implemented)

```
Browser (SPA, static; Supabase JS for identity)  ──Bearer JWT──►  Spring Boot API  ──JDBC (owner role)──►  PostgreSQL (RLS on, no policies)
        │                                                    │  ├─ verifies Supabase JWT via JWKS (ES256/RS256)
        │ presigned PUT (admin only)                         │  ├─ authorizes from staff_members (never token claims, except app_metadata.roles sync)
        └──────────────► Cloudflare R2 (public image bucket) │  ├─ R2: presign / inspect / re-encode / delete; private receipts bucket
                                                             │  ├─ Stripe: hosted Checkout + signed webhooks (only source of card money)
Supabase Auth ── DB webhook (shared secret) ───────────────► │  └─ SMTP (outbox-driven e-mail)
```

Trust decisions verified in code:
- **Identity**: `SupabaseJwtDecoders` checks signature (JWKS; ES256/RS256 only), issuer, audience, `exp`/`nbf` and a UUID `sub`. If no issuer is configured, every token is rejected (`SecurityConfig.jwtDecoder`).
- **Authorization**: `StaffAuthoritiesConverter` grants `STAFF`/`PERM_*` only for an active `staff_members` row. Suspended accounts lose every authority. The only claim it trusts is `app_metadata.roles` (writable only with Supabase service credentials), synced into the table first. When MFA is required, `aal2` (or a recovery session bound to `session_id`) is needed for staff authorities.
- **Admin surface**: `AdminAccessRules` gives each endpoint one permission. Anything unlisted is Owner-only, and anything outside `/api/v1/admin` and the public allow-list is `denyAll()`.
- **Guest ownership**: reference (`ANA-` + 10 chars from a 32-symbol alphabet, `SecureRandom`, about 50 bits) **and** phone, compared on digits in constant time (`Contact.phoneMatches`).
- **Money**: prices, wholesale tiers, delivery fees and totals are computed server-side (`ReservationServiceImpl.doSubmit`, `promisedDelivery`). The client's `expectedFee` is compared, never trusted. Card money is posted only from verified webhooks (`OnlinePaymentServiceImpl.settle`), with amount and currency matched and event IDs deduplicated.

### Endpoint-to-authorization matrix (summary)

| Endpoint group | Who | Enforced by | Object-level check | Verdict |
|---|---|---|---|---|
| `GET /products/**`, `/categories/**`, `/store/**` | anyone | `SecurityConfig` L44 | public data only; staff figures (`onHand`, `reserved`) excluded from DTOs | PASS |
| `POST /reservations` | anyone (token optional) | L46 | prices from catalog; `Idempotency-Key` required | PASS (abuse: SEC-001) |
| `POST /reservations/lookup`, `/cancel`, `/{ref}/payment-method` | ref + phone, or owning account | L46, L53 | `phoneMatches`; same 404 for every failure | PASS (throttle gaps: SEC-003/005) |
| `POST /reservations/{ref}/payments/checkout-session`, `/payments/status` | ref + phone, or owner | L48 | `OnlinePaymentServiceImpl.authorize` | PARTIAL: no per-reference throttle (SEC-003) |
| `POST /reservations/{ref}/manual-payment/**` | ref + phone, or owner | L50–51 | `ManualPaymentServiceImpl.authorize`; receipt bound to the payment | PARTIAL: no per-reference throttle (SEC-003) |
| `POST /webhooks/stripe` | Stripe | L54 | HMAC signature with timestamp tolerance; event dedupe | PASS |
| `POST /webhooks/supabase/auth` | Supabase DB webhook | L56 | constant-time shared secret (at least 32 chars); 404 when unset | PASS |
| `GET /me` / `/me/**` | valid token / active account | L58–59 | `sub` from the verified token; `AccountServiceImpl.reservation` filters by owner | PASS |
| `/admin/**` | staff with the listed permission | `AdminAccessRules` | role changes guarded (`protectOwner`, `protectAssignment`, last-owner rule) | PASS |
| `/actuator/health/**` | anyone (no details) | L42 | n/a | PASS |
| `/actuator/metrics/**` | any staff | L43 | n/a | PASS |
| `/actuator/prometheus` | denied on the API port | `denyAll` | n/a | PASS (confirmed 401) |
| anything else | nobody | `anyRequest().denyAll()` | n/a | PASS |

---

## 3. Security scorecard

| Area | Rating | Evidence |
|---|---|---|
| Authentication | **Strong** | Full JWT validation; HS256/`none` refused (`alg:none` token tested: 401); fail-closed with no issuer; suspended accounts checked per request; staff MFA via `aal2` with session-bound recovery codes. Gaps: no revocation before token expiry (SEC-008); unsafe defaults when no profile is active (SEC-009) |
| Authorization | **Strong** | Deny-by-default; one permission per admin route; Owner-only fallback; `AdminAccessMatrixIntegrationTest` walks every handler × role; ownership filters on `/me/reservations/{id}` and uploads. No IDOR found |
| API security | **Good** | Explicit validation with bounded sizes; page size ≤ 100; no stack traces returned; full security headers on API responses (confirmed live). Gaps: throttling inconsistencies (SEC-003, SEC-005), proxy dependence (SEC-004) |
| Database security | **Good** | 100 % parameterized (JPQL and the single native class); RLS on every app table (verified: 46/46 in the local DB); Data API roles revoked; append-only triggers on financial tables. Gap: runtime role owns the schema (SEC-013) |
| File storage | **Adequate** | Server-generated keys; signed Content-Type; size, type and magic-byte checks; re-encoding; private receipts bucket enforced distinct; receipts served with `nosniff` + `sandbox` CSP. Gaps: decompression bomb (SEC-002); re-PUT after verification (SEC-006); shared credential (SEC-010) |
| Business logic | **Weak (availability)** / **Strong (integrity)** | Integrity: prices, fees and totals server-side; one currency per order; overpayment refused; idempotency keys; pessimistic locks in a stable order; webhook amount matching. Availability: stock hoarding (SEC-001); stock oracle (SEC-007) |
| Frontend | **Strong** | No `dangerouslySetInnerHTML`/`eval`; production CSP `script-src 'self'`, `frame-ancestors 'none'`, `object-src 'none'`; `safeNextPath` origin check on every post-sign-in redirect; Stripe URL allow-check before redirect; no source maps; no secrets in `VITE_*`. Residual: non-HttpOnly auth cookies and phone in `sessionStorage` (SEC-017) |
| Infrastructure | **Good** | Non-root, pinned-major JRE image; no secrets in image (`.dockerignore`); deploy workflow SHA-pinned with least-privilege `permissions` and OIDC to Azure. Gaps: API `ci.yml` and web workflows tag-pinned and without `permissions` in API CI (SEC-011); proxy and HSTS are opt-in (SEC-004, SEC-009) |
| Dependencies | **Good** | Trivy (DB 2026-12-12): 0 known CVEs in 160 runtime jars and in `package-lock.json`; `npm audit`: 0. Dependabot configured in both repos (Maven/npm and GitHub Actions) |
| Logging & privacy | **Good** | Redacted `toString` on all PII records; access log omits query, headers and body; hashed client keys in rate-limit logs; audit entries record field names, not values. Gaps: integrity-violation stack traces may include constraint values (SEC-014); admin reads of customer PII are not audited (SEC-020) |

---

## 4. Critical and high findings

There are **no Critical findings**. One finding is **High**.

### SEC-001: Inventory denial of service: unverified orders hold stock, signed-in customers are uncapped

| Field | Value |
|---|---|
| Severity / Confidence | **HIGH** / **Confirmed** (deterministic code path; not run against shared data, to avoid holding real stock) |
| CVSS v4.0 vector | `CVSS:4.0/AV:N/AC:L/AT:N/PR:L/UI:N/VC:N/VI:L/VA:H/SC:N/SI:N/SA:N` (compute the numeric score with the FIRST calculator; the qualitative rating reflects store-wide loss of sales) |
| CWE / OWASP | CWE-770 (Allocation of Resources Without Limits), CWE-799 (Improper Control of Interaction Frequency) · OWASP API6:2023 Unrestricted Access to Sensitive Business Flows, API4:2023 |
| Component | Order submission and inventory |
| Location | `src/main/java/com/anadepot/core/reservation/serviceImpl/ReservationServiceImpl.java:158-161` (stock reserved at submit), `:200-202` (`if (!guest(cmd.actor())) return;`: every cap skipped for accounts), `:215-218` (guest cap keyed on an unverified phone); `infra/reservation/ReservationRequests.java:25-26` (50 lines × 10 000 units per order); `application.yaml:123` (10 submissions / 10 min per user or IP), `:143-145` (48 h pending hold; 5 units / 2 pending per guest phone) |
| Evidence | `doSubmit` locks each `InventoryItem` and calls `item.reserve(qty)` before the order is saved in `PENDING`. `available = onHand - reserved` drops immediately and public availability shows "out of stock". `enforceCurrencyAndGuestCaps` returns early for any `ActorKind.CUSTOMER` with a `userId`. Stock is released only when staff reject or cancel, or after `pending-review-ttl` (48 h) |
| Attack scenario | The attacker registers a Supabase account (e-mail confirmation only), then sends `POST /api/v1/reservations` with one line per product, choosing a quantity at or below the available stock (found through the `insufficient_stock` oracle, SEC-007). Ten orders per 10 minutes per account is more than enough for a small catalog. Every product shows unavailable for 48 h, and the attacker re-submits as holds expire. As a guest, the attacker rotates invented phone numbers (2 pending orders × 5 units each per phone) and IPs |
| Impact | Store-wide loss of sales, which competitors or vandals can do at almost no cost. Staff must reject hundreds of orders by hand. Notification and e-mail queues fill up. Reports are polluted |
| Remediation | (1) Apply caps to **every** customer, not just guests: units per product per order, open `PENDING` orders per account, and total held units per account, all configurable. (2) Cap held stock per product per customer **across** open orders. (3) Shorten the unreviewed hold (for example 2–6 h), or hold only after acceptance or payment for high-quantity orders. (4) Add an account-level velocity limit separate from IP (for example 3 open orders) and an anomaly alert to staff (N pending orders from one account, phone or IP). (5) Optional: CAPTCHA or Turnstile on guest checkout. |
| Regression test | Integration test: a signed-in customer submitting above the per-account unit cap gets 422 `customer_quantity_limit`; a customer with N open pending orders gets 422 `customer_pending_limit`; the caps hold under concurrent submissions (same pattern as `ConcurrencyIntegrationTest`) |

---

## 5. Medium findings

### SEC-002: Image decompression bomb terminates the API process

| Field | Value |
|---|---|
| Severity / Confidence | **MEDIUM** / **Confirmed (local PoC)** |
| CVSS v4.0 vector | `CVSS:4.0/AV:N/AC:L/AT:N/PR:H/UI:N/VC:N/VI:N/VA:H/SC:N/SI:N/SA:N` |
| CWE / OWASP | CWE-409 (Improper Handling of Highly Compressed Data), CWE-400 · OWASP A04:2021 Insecure Design, API4:2023 |
| Component | Product image upload completion |
| Location | `infra/catalog/ImageIoSanitizer.java:55` (`ImageIO.read` decodes the full raster) runs **before** `:64` (dimension and `MAX_PIXELS` check); `:56` catches `Exception` only; `Dockerfile:44` `-XX:+ExitOnOutOfMemoryError` |
| Evidence | I built a valid 1 166 428-byte PNG (8-bit RGB, 20 000 × 20 000, zero rows, deflate level 9), well under the 5 MB limit, and decoded it with the same `ImageIO.read` call on the project's JDK with `-Xmx512m`. Without the flag: `IIOException` caused by `OutOfMemoryError: Java heap space`. **With `-XX:+ExitOnOutOfMemoryError`: `Terminating due to java.lang.OutOfMemoryError`**, and the JVM exits. Magic-byte, size and Content-Type checks all pass because the file is a genuine PNG |
| Attack scenario | Someone with `CATALOG_MANAGE` (Owner, Admin, Manager), or anyone who steals one of those sessions, requests an upload ticket, PUTs the PNG to R2 and calls `/uploads/{id}/complete`. The instance dies. Repeating this across instances keeps the API down. Even without the flag, a heap-wide OOM disrupts concurrent requests |
| Impact | Full API outage (storefront, checkout, webhooks) for as long as it is repeated |
| Remediation | Read the dimensions **before** decoding: `ImageIO.getImageReaders(stream)` → `reader.setInput(...)` → `reader.getWidth(0)/getHeight(0)`, then reject if over `MAX_SOURCE_EDGE`/`MAX_PIXELS`, and only then `reader.read(0, param)` (with `param.setSourceSubsampling` for large but allowed images). Run decoding on a small bounded executor (one or two concurrent decodes). Keep `ExitOnOutOfMemoryError`, since it is correct once admission is bounded |
| Regression test | `ImageIoSanitizerTest`: a generated small PNG declaring 20 000 × 20 000 returns `upload_dimensions` without allocating the raster (run the test with a small `-Xmx` in a forked Surefire execution) |

### SEC-003: Guest-order ownership proof (reference + phone) can be brute-forced: per-reference throttle missing on payment endpoints and skipped for signed-in callers

| Field | Value |
|---|---|
| Severity / Confidence | **MEDIUM** / **Confirmed (code + live test)** |
| CVSS v4.0 vector | `CVSS:4.0/AV:N/AC:H/AT:P/PR:N/UI:N/VC:H/VI:L/VA:N/SC:N/SI:N/SA:N` (AT:P = the reference must be known) |
| CWE / OWASP | CWE-307 (Improper Restriction of Excessive Authentication Attempts), CWE-639 · OWASP API2:2023 Broken Authentication, A07:2021 |
| Component | Guest order access |
| Location | Throttle applied only here: `infra/reservation/ReservationController.java:97-104, 148-155, 198-205` and `:211-216`, and only `if (anonymous)`. Same proof **without** the per-reference throttle: `infra/payment/OnlinePaymentController.java:133-160` → `core/payment/serviceImpl/OnlinePaymentServiceImpl.java:172-186`; `infra/payment/ManualPaymentController.java:64-89` → `ManualPaymentServiceImpl.authorize`. Their only limit is `payment.status` 60/min per IP or user (`application.yaml:135`, `RateLimitFilter.java:39-42`) |
| Evidence | **Live test** against the local API with a well-formed, non-existent reference: 3 × `/lookup`, 3 × `/payments/status`, 3 × `/manual-payment/status`, all with wrong phones, all answering 404. The `rate_limit_counters` table then showed `reservation.lookup.reference\|ref:<ref> = 3`. Only the `/lookup` calls counted; the 6 payment-endpoint guesses left the per-reference bucket untouched (`payment.status\|ip = 6`). Signed-in callers also skip the per-reference bucket on `/lookup`, `/cancel` and `/payment-method` (`anonymous` guard) |
| Attack scenario | The attacker learns a reference: it is printed in every order e-mail and on confirmation screens, and customers forward or screenshot them. Haitian mobile numbers are 8 digits with a few known prefixes, so roughly 10⁷ candidates. At 60 guesses/min per IP or per free account, 100 sources cover the space in about a day. A match on `/payments/status` reveals that the phone is correct. The attacker then calls `/lookup` once to read the full order |
| Impact | Disclosure of the customer's full name, phone, e-mail, delivery address with landmarks and directions, and order contents. Unauthorized cancellation (`/cancel`), change of payment method, and receipt uploads on the victim's order |
| Remediation | Move the per-reference guard **into the shared ownership check** (`OnlinePaymentServiceImpl.owns`, `ManualPaymentServiceImpl.authorize`, `ReservationServiceImpl.lookup`), for example via a `ReferenceAttemptGuard` port. Count every failed phone match, for anonymous **and** authenticated callers, whatever the endpoint. Consider a per-reference hard lock after N failures (with staff unlock) and a longer reference-bound secret in e-mailed tracking links |
| Regression test | For each guest endpoint (`lookup`, `cancel`, `payment-method`, `payments/status`, `payments/checkout-session`, `manual-payment/status`, `manual-payment/receipt`, `receipts/{id}/content`): N wrong phones against one reference from N different IPs, and from a signed-in non-owner, then expect 429 on the next attempt from a fresh client |

### SEC-004: Rate limits collapse into one shared bucket behind an unconfigured proxy (store-wide lockout)

| Field | Value |
|---|---|
| Severity / Confidence | **MEDIUM** / **Potential** (depends on hosted configuration, which I could not inspect) |
| CVSS v4.0 vector | `CVSS:4.0/AV:N/AC:L/AT:P/PR:N/UI:N/VC:N/VI:N/VA:H/SC:N/SI:N/SA:N` |
| CWE / OWASP | CWE-770, CWE-16 (Configuration) · A05:2021 Security Misconfiguration |
| Location | `application.yaml:116-117` (default `trusted-proxies: []`, `behind-proxy: false`); `infra/ratelimit/ClientIpResolver.java:20-37`; `infra/config/ProductionConfigGuard.java:86-88` (warning only) |
| Evidence | The API is deployed behind Azure Container Apps ingress (`.github/workflows/deploy-dev.yml`) and possibly Cloudflare. With an empty trusted-proxy list, `ClientIpResolver` returns the TCP peer, which is the ingress, so every anonymous customer shares one `ip:` bucket. `reservation.submit` is 10 per 10 min |
| Attack scenario | One client sends 10 order submissions (or 20 lookups) and every guest in the country gets 429 for the rest of the window. Repeat every 10 minutes |
| Impact | Store-wide checkout and tracking outage |
| Remediation | Make it fail closed: in the `prod` profile, refuse to start unless `ANA_BEHIND_PROXY` is set explicitly to `true` (with CIDRs) or `false`. Document the exact Azure/Cloudflare egress ranges. If Cloudflare fronts the API, trust `CF-Connecting-IP` only from Cloudflare ranges. Verify with `dev/staging/probe.mjs --rate-limit` on the hosted environment |
| Regression test | `ProductionConfigGuardTest`: prod profile with an unset `behind-proxy` refuses to start. Hosted smoke: two clients from different IPs get independent buckets |

---

## 6. Low and informational findings (summary)

Full details are in the [register](VULNERABILITY_REGISTER.md).

| ID | Sev. | Title | Location |
|---|---|---|---|
| SEC-005 | Low | Per-reference throttle lets anyone who knows a reference lock the real customer out of tracking and cancel for 10 min (checked **before** the phone) | `ReservationController.java:99, 149, 198, 211-216` |
| SEC-006 | Low | Presigned PUT URL stays valid (600 s) after verification; re-PUT overwrites the sanitized public image with unsanitized bytes | `UploadServiceImpl.java:82-86`, `ImageIoSanitizer.java:86`, `application.yaml:200` |
| SEC-007 | Low | Exact-stock oracle via `insufficient_stock` (the count is meant to be private) | `InventoryItem.java:42-43` |
| SEC-008 | Low | No revocation: a customer's access token stays valid until `exp` after logout or password change | `SupabaseJwtDecoders.java:15-18` |
| SEC-009 | Low | Unsafe defaults when no Spring profile is active: MFA off, `ProductionConfigGuard` skipped, HSTS off | `application.yaml:104, 147`; `ProductionConfigGuard.java` `@Profile({"dev","prod"})` |
| SEC-010 | Low | One R2 credential serves the public image bucket and the private receipts bucket | `infra/storage/ReceiptStorageConfig.java:35` |
| SEC-011 | Low | CI supply chain: third-party actions pinned by tag; API `ci.yml` has no `permissions:` block | `ana-depot-api/.github/workflows/ci.yml`; `ana-depot-web/.github/workflows/*.yml` |
| SEC-012 | Low | Guests can make the store e-mail any address, with attacker-chosen name text in a store-branded message | `ReservationServiceImpl.java` `record()`; `NotificationContentAssembler.java:117` |
| SEC-013 | Info | The runtime DB role owns the schema (bypasses RLS, can run DDL) | ADR 0016; `V11__data_api_lockdown.sql` |
| SEC-014 | Info | `DataIntegrityViolationException` logged with its full message, which can contain constraint key values (PII) | `GlobalExceptionHandler.java:123` |
| SEC-015 | Info | Receipt upload accepts `phone` as a request parameter, so a query-string phone is possible (the web client sends it in the form body) | `ManualPaymentController.java:75-76` |
| SEC-016 | Info | Local `compose.yaml`: fixed dev passwords, ports on all interfaces, `pgadmin4:latest` | `compose.yaml:11, 14, 36, 41, 43` |
| SEC-017 | Info | Supabase auth cookies are not HttpOnly; guest phone kept in `sessionStorage`. XSS would expose both (strong CSP mitigates) | `ana-depot-web/src/lib/auth/cookie-options.ts`, `src/lib/reservations/access-store.ts` |
| SEC-018 | Info | `docs/security.md` is stale (Next.js / `NEXT_PUBLIC_*` references), so the operator checklist may mislead | `docs/security.md` |
| SEC-019 | Info | Dockerfile has no `HEALTHCHECK` (Trivy DS-0026); platform probes are used instead | `Dockerfile` |
| SEC-020 | Info | Staff reads of customer PII (customer and order detail) are not audited; only receipt views are | `CustomerAdminServiceImpl`, `AdminReservationController` |

---

## 7. Attack scenario analysis

| # | Scenario | Possible? | Evidence and mitigations | Residual action |
|---|---|---|---|---|
| 1 | Anonymous visitor reaches admin functions | **No** | All `/admin/**` return 401 without a token (live: 6 routes incl. an unmapped one). `denyAll` fallback; `AdminAccessMatrixIntegrationTest` | none |
| 2 | Customer reads another customer's orders | **No** via account (`AccountServiceImpl.reservation` filters by owner, same 404). **Yes, with a known reference** via phone guessing | SEC-003 | Fix SEC-003 |
| 3 | Customer changes prices or totals | **No** | Unknown JSON fields ignored; `product.quote()` server-side; `expectedFee` compared to the server's fee (`delivery_fee_changed`); one currency per order | none |
| 4 | Malicious file upload | **Partly.** Executable, HTML or SVG: no (allow-list + magic bytes + re-encode; receipts served with `sandbox` CSP). **DoS: yes** | SEC-002; SEC-006 (post-verify overwrite) | Fix SEC-002, SEC-006 |
| 5 | Reuse expired or stolen tokens | Expired: **no** (`exp` validated). Stolen and unexpired: **yes, until expiry** (≤ 1 h); staff removal and account suspension take effect at once | SEC-008 | Short token TTL; optional session check |
| 6 | Customer manipulates order status | **No** | Customers can only `cancel` (PENDING/CONFIRMED) and change an unpaid method; transitions in `Reservation` guard every state | none |
| 7 | Spoof payment confirmation | **No** | Only the signed webhook posts card money; a frontend redirect is never proof; amount and currency must match the attempt; MonCash/NatCash confirmed only by staff with `PAYMENTS_VERIFY` | none |
| 8 | Webhook replay | **No** | Stripe `constructEvent` enforces the timestamp tolerance; `eventSeen` dedupe under the reservation lock; tested (`simultaneousDuplicateDeliveriesPostExactlyOnePayment`) | none |
| 9 | Enumerate users or resources | **No** for accounts (uniform sign-up and recovery; same 404 for unknown reference or phone). References are about 50-bit random | SEC-007 (stock counts) | Fix SEC-007 |
| 10 | Exhaust server resources | **Yes**: stock hoarding (SEC-001); image bomb (SEC-002); shared bucket behind a proxy (SEC-004). Every rate-limited request costs a DB write (ADR 0008, accepted trade-off) | | Fix SEC-001/002/004; add edge rate limiting (Cloudflare WAF) |
| 11 | Compromised frontend calls the backend directly | **No privilege gain**: every rule is server-side; CORS is not an authorization control and is not used as one | | none |
| 12 | Race conditions on stock or reservations | **No** for integrity: `findForUpdate` in `ItemKey` order; guest phone advisory lock; idempotency keys; `ConcurrencyIntegrationTest`. Note that the guest cap counts per invented phone | SEC-001 | Fix SEC-001 |

---

## 8. Testing performed and limitations

**Performed**
- **Static review** of all 36 REST controllers (124 endpoint mappings) and the servlet filters, the security configuration, every `core` service touching stock, money, ownership or uploads, all 33 migrations, both applications' configuration, CI workflows, Dockerfile, compose and the Wrangler config.
- **Secret scanning**: Gitleaks over the **full Git history** of both repos (100 + 145 commits). 6 hits, all test fixtures (a placeholder secret, an example publishable key, idempotency keys). `.env`, `.env.local` and `dev/supabase/signing_key.json` are ignored and were never committed. No secret values are reproduced here.
- **Dependency scanning**: Trivy 0.77 (DB 2026-12-12) on the built API jar (160 jars): 0 CVEs; on `package-lock.json`: 0. `npm audit`: 0. Trivy config: one LOW (no `HEALTHCHECK`).
- **Live, non-destructive API tests** (local instance, already running): unauthenticated access to 6 admin, account and actuator routes (all 401); an `alg:none` token carrying `app_metadata.roles=["admin"]` (401); the per-reference throttle bypass (SEC-003); API response headers.
- **Database verification** (read-only): RLS enabled on 46 of 46 application tables in the local app database. The local Supabase instance hosts only Auth: no application tables, functions or storage buckets in `public`.
- **Decompression-bomb PoC** (SEC-002) in the project's JDK, in an isolated process.

**Not tested, and why**
- **Hosted Supabase project** (sign-up and confirmation settings, redirect allow-list, auth rate limits, MFA, token TTL): no credentials. The local `config.toml` has confirmations on, minimum password length 8, no complexity rules, and `secure_password_change = false`.
- **Real Cloudflare R2** (bucket CORS, token scope, public domain, presign semantics): no access. The local web build points images at an `r2.dev` URL, which Cloudflare marks as development-only and rate-limited.
- **Hosted API** (TLS, HSTS, proxy behaviour, Azure ingress, actual env values): not in scope for external testing.
- **Cross-user live tests with real accounts and orders** were not run, to avoid creating orders and stock holds in the shared local data. These findings are confirmed from code instead.
- OWASP Dependency-Check, OSV-Scanner, Semgrep and Checkov are not installed. Trivy and Gitleaks ran from their official container images. Manual review replaced SAST.

---

## 9. Production readiness decision

**Decision: READY AFTER HIGH-PRIORITY REMEDIATIONS**

The core controls an ecommerce platform cannot do without are implemented correctly: authentication, authorization, price and payment integrity, ledger immutability, data isolation and XSS defences. There is no critical flaw. The platform is not yet safe to open to the public, because SEC-001 lets one free account stop all sales, and SEC-002 and SEC-004 each give a cheap way to take the store offline.

**Outstanding blockers (P0/P1)**
1. **SEC-001**: per-account and cross-order stock caps, plus a shorter unreviewed hold.
2. **SEC-002**: check image dimensions before decoding.
3. **SEC-003**: one shared, endpoint-independent failed-attempt guard for reference + phone.
4. **SEC-004**: fail-closed proxy configuration, verified on the hosted ingress.
5. **Hosted verification** (not testable here): Supabase confirmations, redirect allow-list and auth rate limits; R2 token scoped to the named buckets, with bucket CORS limited to the admin origin; R2 public custom domain (not `r2.dev`); `ANA_HSTS_ENABLED=true`; `SPRING_PROFILES_ACTIVE=prod`; `ANA_STAFF_REQUIRE_MFA=true`; DB URL with `sslmode=verify-full`.

PCI DSS: card data never touches Ana Dépôt systems (hosted Stripe Checkout, redirect after a host allow-check). This places the merchant in the SAQ A scope pattern, but SAQ eligibility was not assessed in this audit.

## 10. OWASP mapping

**OWASP Top 10 (2021)**

| Category | Status | Evidence |
|---|---|---|
| A01 Broken Access Control | **PASS** | Deny-by-default; per-endpoint permissions; ownership checks; no IDOR found |
| A02 Cryptographic Failures | **PARTIAL** | Strong JWT algorithms, SHA-256 hashes of one-time codes, constant-time compares. DB TLS is only a warning (`ProductionConfigGuard.java:78`); HSTS is opt-in |
| A03 Injection | **PASS** | Parameterized JPQL and native SQL; Thymeleaf `th:text` only in e-mails; React escaping; no `innerHTML` |
| A04 Insecure Design | **FAIL** | SEC-001 (unbounded stock holds), SEC-003 (guard outside the shared ownership check) |
| A05 Security Misconfiguration | **PARTIAL** | Strong headers and CORS; SEC-004 and SEC-009 rely on correct environment values |
| A06 Vulnerable Components | **PASS** | 0 known CVEs (Trivy, npm audit) at scan time; Dependabot in both repos |
| A07 Identification & Authentication Failures | **PARTIAL** | Solid JWT and MFA; SEC-003 (guest proof guessing), SEC-008 (no revocation) |
| A08 Software & Data Integrity Failures | **PARTIAL** | Signed webhooks, append-only ledger, SHA-pinned deploy workflow; tag-pinned actions in CI (SEC-011) |
| A09 Logging & Monitoring Failures | **PARTIAL** | Correlated structured logs, audit of every write, rate-limit metrics; no audit of PII reads (SEC-020); no alerting on order-abuse patterns |
| A10 SSRF | **PASS** | No user-controlled outbound URLs. Stripe base URL, JWKS and R2 endpoint come from the environment only |

**OWASP API Security Top 10 (2023)**

| Category | Status | Evidence |
|---|---|---|
| API1 BOLA | **PASS** | `/me/reservations/{id}`, uploads and receipts are filtered by owner or parent |
| API2 Broken Authentication | **PARTIAL** | SEC-003 |
| API3 Broken Object Property Level Auth | **PASS** | Separate DTOs; no entity returned; `CustomerReservationView` strips staff data; unknown fields ignored |
| API4 Unrestricted Resource Consumption | **FAIL** | SEC-001, SEC-002, SEC-004 |
| API5 BFLA | **PASS** | `AdminAccessRules` plus a test over every handler × role |
| API6 Sensitive Business Flows | **FAIL** | SEC-001 |
| API7 SSRF | **PASS** | as A10 |
| API8 Security Misconfiguration | **PARTIAL** | as A05 |
| API9 Improper Inventory Management | **PASS** | Swagger and api-docs disabled; one versioned prefix; `docs/api.md` is the contract |
| API10 Unsafe Consumption of APIs | **PASS** | Stripe and Supabase payloads verified (signature or secret) and parsed defensively |

**ASVS (indicative only, not a formal assessment).** V2/V3 auth and session: PARTIAL (SEC-008). V4 access control: PASS. V5 validation: PASS. V8 data protection: PARTIAL (SEC-017). V11 business logic: FAIL (SEC-001). V12 files: PARTIAL (SEC-002, SEC-006). V13 API: PARTIAL (SEC-003). V14 configuration: PARTIAL (SEC-004, SEC-009).

**CWE Top 25 coverage.** CWE-79, 89, 78, 22, 352, 434, 862, 863, 287, 502 and 918 were all checked: no instance found. Present: CWE-770 (SEC-001, SEC-004), CWE-400/409 (SEC-002), CWE-307 (SEC-003).
