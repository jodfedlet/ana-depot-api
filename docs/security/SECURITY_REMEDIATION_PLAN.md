# Ana Dépôt: Security Remediation Plan

This plan follows the audit of 2026-12-11 ([report](SECURITY_AUDIT_REPORT.md), [register](VULNERABILITY_REGISTER.md)). Priorities: **P0** = do now, **P1** = before production, **P2** = short term, **P3** = hardening.
There are no Critical findings, so P0 contains the work that blocks opening the store to the public. Every item names the regression test that proves the fix.
Changes to business limits (caps, hold durations) are **owner decisions** (CLAUDE.md, "never invent defaults"). The values below are proposals to confirm.

## Status after the remediation of 2026-12-11

The code work below was carried out the same day (uncommitted). Per-finding detail: [register, remediation record](VULNERABILITY_REGISTER.md#remediation-record-2026-12-11). **What remains** is listed here; the original plan follows unchanged for reference, with notes where it was superseded.

| Item | Status | What remains |
|---|---|---|
| 1. SEC-001 caps | PARTIALLY FIXED | **Owner decision:** confirm or change the defaults. The implemented defaults are 100 units of one product across an account's pending orders, 5 pending orders per account and 1 000 units per order. They are deliberately more permissive than this plan's earlier proposal (20 / 3 / 100 held) so as not to block wholesale buyers; either set is a proposal. Also open: a shorter `ANA_RESERVATION_PENDING_TTL`, staff alerts, a bot challenge |
| 2. SEC-002 bomb | FIXED AND VERIFIED | Optional: re-run the audit PoC against the fixed jar. The forked low-memory Surefire run was replaced by a header-level test; the decision is taken before decoding |
| 3. SEC-004 proxy | REQUIRES HOSTED ENVIRONMENT VERIFICATION | Set `ANA_BEHIND_PROXY` and `ANA_RATE_LIMIT_TRUSTED_PROXIES` on every hosted environment (the variable was never bound before this fix); probe from two networks. An unset `ANA_BEHIND_PROXY` is an ERROR log, not fatal (it would have broken a protected start-up test and existing deployments). `CF-Connecting-IP` not implemented |
| 4. SEC-003 shared guard | FIXED AND VERIFIED | Optional second lock tier with a staff alert and unlock. The guard lives in `infra` (it is a rate-limit concern), called by the 8 controllers, rather than as a core port |
| 5. SEC-005 | PARTIALLY FIXED | The plan's "compare the phone first" is **withdrawn**: it would let a locked reference keep answering guesses, and the protected `ReservationRateLimitIntegrationTest` pins the lockout. Signed-in owners are no longer affected; anonymous guests can still be locked out for one window |
| 6. Hosted configuration | NOT VERIFIED | Unchanged: every row of the table below must be checked on the hosted project |
| 7. SEC-006 | FIXED AND VERIFIED (MinIO) | Real R2 not exercised. Staging keys keep the existing `product-images/<product>/` prefix (no new R2 lifecycle prefix needed); the TTL stays 600 s |
| 8. SEC-007 | PARTIALLY FIXED | Exact stock below the cap is still inferable |
| 9. SEC-010 | REQUIRES HOSTED ENVIRONMENT VERIFICATION | Create a receipts-only R2 token, set `R2_RECEIPTS_ACCESS_KEY_ID`/`R2_RECEIPTS_SECRET_ACCESS_KEY`, then remove the image token's access to the receipts bucket |
| 10. SEC-009 | FIXED AND VERIFIED | The secure-defaults rewrite of `application.yaml` was not needed: `DatasourceProfileGuard` already blocked the scenario; its host check was tightened and tested |
| 11. SEC-011 | FIXED BUT NOT FULLY VERIFIED | Run the workflows on GitHub; optional pin-lint step |
| 12. SEC-012 | PARTIALLY FIXED | Per-IP cap on guest-triggered mail |
| 13. SEC-020 | NOT FIXED | Owner decision (audit trail is a protected area) |
| SEC-014, 015, 016, 018 | FIXED AND VERIFIED | none |
| SEC-008, 013, 017, 019 | NOT FIXED | as described under P3 |

## P0: Immediate (blocks public launch)

### 1. SEC-001: Bound the stock any one customer can hold
*Dependency:* owner decision on the values. Do this before SEC-007, because the per-order cap closes the oracle too.
1. Extend `ReservationLimits` (core) with `customerMaxUnitsPerItem`, `customerMaxPending` and `customerMaxHeldUnits`, bound from `ana.reservation.*` in `ReservationPolicyProperties`. Proposed values: 20 units per item, 3 pending orders, 100 held units.
2. In `ReservationServiceImpl.enforceCurrencyAndGuestCaps`, remove the early `return` for signed-in customers. Apply the customer caps under a per-customer advisory lock, using the existing `lockGuestPhone` pattern keyed on `customer:<authUserId>`. Count open `PENDING` orders and held units with new repository port methods (JPQL).
3. Shorten `ANA_RESERVATION_PENDING_TTL` (owner decision; for example 6 h) so that abandoned holds come back quickly.
4. Alert staff (`StaffAlertService`) when one account, phone or IP exceeds N orders per hour.
5. Optional: Cloudflare Turnstile on guest checkout (needs a CSP `frame-src`/`script-src` change in the web app).

*Proof:* new `CustomerReservationLimitsIntegrationTest`, covering the per-item cap, the pending cap, the held-units cap, and concurrent submissions that cannot exceed the cap (pattern: `ConcurrencyIntegrationTest`). Keep `GuestReservationApiIntegrationTest` unchanged; it is a protected test.

### 2. SEC-002: Check image dimensions before decoding
*No dependency.*
1. In `ImageIoSanitizer.sanitize`, replace `ImageIO.read` with an `ImageInputStream` + `ImageReader`. Read `getWidth(0)`/`getHeight(0)` first and return `upload_dimensions` above `MAX_SOURCE_EDGE`/`MAX_PIXELS` without decoding.
2. Decode with an `ImageReadParam` that subsamples to about `MAX_STORED_EDGE`, so a 24 MP source never becomes a full-size raster.
3. Run sanitization on a dedicated bounded executor (1–2 threads, small queue); answer 503 `storage_busy` when it is full.
4. Also catch `OutOfMemoryError` around the decode as a last resort. `ExitOnOutOfMemoryError` would still fire, so step 1 is the real fix.

*Proof:* `ImageIoSanitizerTest.declaredHugeDimensionsAreRejectedWithoutDecoding`, with the PNG generated in the test (8-bit RGB, 20 000 × 20 000, IDAT of zero rows), run in a forked Surefire execution with `-Xmx256m -XX:+ExitOnOutOfMemoryError`. The fork must survive and return `upload_dimensions`.

### 3. SEC-004: Fail closed on proxy configuration
*Dependency:* knowing the hosted ingress addresses (Azure Container Apps environment subnet, plus Cloudflare ranges if it fronts the API).
1. In `ProductionConfigGuard` (prod profile), refuse to start unless `ANA_BEHIND_PROXY` is set explicitly. If it is `true`, the existing check already requires CIDRs.
2. If Cloudflare proxies the API, resolve the client from `CF-Connecting-IP`, but only when the peer is in Cloudflare's published ranges (configurable), and otherwise fall back as today.
3. On the hosted environment, run `node dev/staging/probe.mjs --rate-limit` from two networks and confirm independent buckets.

*Proof:* `ProductionConfigGuardTest`: `prod` with `behind-proxy` unset fails to start. `ClientIpResolverTest`: the right-most untrusted hop is used behind the Azure CIDR. Keep the hosted probe output with the release.

## P1: Before production

### 4. SEC-003: One failed-attempt guard for reference + phone
*Dependency:* best done after SEC-005 (same code path).
1. Add a core port `ReferenceAttemptGuard { void beforeAttempt(ref); void failed(ref); }`, implemented in `infra.ratelimit` on top of `RateLimiter`.
2. Call it inside the shared ownership checks: `ReservationServiceImpl.lookup`/`cancelByCustomer`, `OnlinePaymentServiceImpl.authorize`, `ManualPaymentServiceImpl.authorize` and `PaymentChoiceServiceImpl`. Do this for **every** caller, anonymous or authenticated. Remove the controller-level `guardReference` copies.
3. After a second threshold (for example 100 failures in 24 h), lock the reference for anonymous access, alert staff, and let staff unlock it.

*Proof:* a parameterised integration test over all 8 guest endpoints (listed in the report). Wrong phones sent from rotating `X-Forwarded-For` values through a trusted test proxy, and from a signed-in non-owner, exhaust the same per-reference budget, and the next attempt gets 429.

### 5. SEC-005: Never block a correct proof
1. Compare the phone first (constant time). If it matches, return the result without consulting the limiter. If it does not, check and count the failure.
2. Keep failure responses uniform (same status, body and code path) so that "throttled" does not reveal "wrong phone" in a way that helps an attacker.

*Proof:* `ReservationLookupApiIntegrationTest`: fill the window with wrong phones; the correct phone still returns 200, and a wrong phone returns 429.

### 6. Hosted configuration (cannot be tested from the repo)
| Item | Expected | How to verify |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` | start-up log shows `ProductionConfigGuard` checks |
| `ANA_STAFF_REQUIRE_MFA` | `true` | `StaffMfaApiIntegrationTest` scenario by hand on staging |
| `ANA_HSTS_ENABLED` | `true` | `curl -sI https://api…` shows `Strict-Transport-Security` |
| DB URL | `sslmode=verify-full` with the provider CA | start-up has no sslmode warning |
| Supabase Auth | e-mail confirmation on; redirect allow-list = exact web origins; auth rate limits set; leaked-password protection on; minimum password length ≥ 10; `secure_password_change` on; access-token TTL ≤ 1 h | dashboard review, screenshot in the release record |
| R2 | public **custom domain** (not `r2.dev`); bucket CORS = admin origin, `PUT`, `Content-Type` only; token per bucket | `docs/storage-r2.md` §4–5 checklist |
| Stripe | live webhook endpoint secret set; only the 7 handled event types subscribed | Stripe dashboard |
| Management port | `/actuator/prometheus` not reachable publicly | external `curl` returns 401/404 |

## P2: Short term

| # | Finding | Action | Proof |
|---|---|---|---|
| 7 | SEC-006 | Stage uploads under `uploads/<intent>`; write the sanitized image to `product-images/<product>/<uuid>.jpg`; delete the staging object; `url-ttl` about 120 s; R2 lifecycle on `uploads/` | MinIO test: re-PUT with the old ticket after `complete` does not change the public object |
| 8 | SEC-007 | Covered by the SEC-001 per-order cap; answer `quantity_limit` above the cap; optional separate bucket for `insufficient_stock` | Integration test: quantity above the cap returns `quantity_limit` whatever the stock |
| 9 | SEC-010 | Separate receipt-bucket credentials; guard refuses identical key IDs | `ReceiptStorageConfig` unit test |
| 10 | SEC-009 | Secure defaults in `application.yaml`; relax them in `application-local.yaml` / `application-test.yaml` | context test without a profile has `require-mfa=true` |
| 11 | SEC-011 | SHA-pin all actions; `permissions: contents: read` in API `ci.yml` | CI step with `zizmor`/pin check |
| 12 | SEC-012 | Generic greeting or a stricter name charset in guest e-mails; global per-IP cap on guest-triggered mail | `EmailRenderingTest` with a URL in `firstName` |
| 13 | SEC-020 | Audit `CUSTOMER_VIEWED` / `RESERVATION_VIEWED` (IDs only) | `AdminCustomerApiIntegrationTest` asserts the audit row without PII |

## P3: Hardening and defence in depth

- **SEC-008:** shorter staff token TTL; optional `session_id` deny list fed by the Supabase webhook.
- **SEC-013:** separate migration and runtime roles (runtime: DML only), or at least a dedicated owner role rather than `postgres`.
- **SEC-014:** log constraint names only on integrity violations.
- **SEC-015:** refuse `phone` in a query string.
- **SEC-016:** compose binds to `127.0.0.1`, pinned pgAdmin, passwords from `.env`.
- **SEC-017:** keep CSP tests mandatory; consider Trusted Types (`require-trusted-types-for 'script'`) in the web CSP.
- **SEC-018:** rewrite `docs/security.md` for the SPA.
- **SEC-019:** optional image `HEALTHCHECK`.
- Edge protection: a Cloudflare WAF rate-limiting rule in front of `POST /api/v1/reservations*` and `/payments/*` as a second layer to the DB-backed limiter.
- Add SAST (Semgrep `p/java`, `p/react`) and Gitleaks to CI. Run OWASP Dependency-Check with a fresh NVD feed before each release.

## Dependency graph

```
SEC-001 (caps) ──► SEC-007 (oracle closed by the cap)
SEC-005 (correct proof first) ──► SEC-003 (shared guard)
SEC-004 (proxy) ──► SEC-001/003/005 limits are only meaningful per real client
SEC-002, SEC-006, SEC-010: independent (storage)
```
