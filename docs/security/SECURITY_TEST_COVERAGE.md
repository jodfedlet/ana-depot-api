# Ana Dépôt: Security Test Coverage

This document maps the security controls to the automated tests that exist (audit of 2026-12-11, based on reading the test sources), lists the gaps, and specifies the regression scenarios to add.
The tests were **not run** during the audit itself. "Covered" means a test exists whose assertions target the control. The remediation of the same day added the tests and ran the suites: see [the remediation test run](#remediation-test-run-2026-12-11) at the end, and the "Status" column in §2.

## 1. Covered by automated tests

### API (`ana-depot-api/src/test`)
| Control | Test(s) |
|---|---|
| JWT validation: forged key, tampered, expired, wrong issuer/audience, `none` | `SecurityIntegrationTest`, `SupabaseJwksConfigurationTest` (local keys, **not** a Supabase integration) |
| Deny-by-default and every admin handler × role | `AdminAccessMatrixIntegrationTest` |
| Staff roles, owner protection, last-owner rule | `StaffRoleTest`, `StaffServiceImplTest`, `StaffManagementApiIntegrationTest` |
| Staff MFA (`aal2`) and recovery codes | `StaffMfaApiIntegrationTest`, `StaffRecoveryApiIntegrationTest`, `StaffRecoveryServiceImplTest` |
| `app_metadata.roles` sync and webhook secret | `IdentityRolesTest`, `IdentityRoleSyncIntegrationTest`, `IdentityRoleSyncDefaultIntegrationTest` |
| Customer account isolation | `AccountApiIntegrationTest`, `ApplicationContextApiIntegrationTest` |
| Guest lookup: same 404 for every failure; per-reference throttle (`/lookup`) | `ReservationLookupApiIntegrationTest`, `ReservationRateLimitIntegrationTest` |
| Guest caps (per item, pending per phone) | `GuestReservationApiIntegrationTest` |
| Prices never from the client; one currency per order; snapshots | `ReservationFlowIntegrationTest`, `ProductPricingTest`, `ReservationTest` |
| Delivery fee computed server-side | `OrderDeliveryApiIntegrationTest`, `DeliveryQuoteTest` |
| Stripe webhook signature, duplicates, amount mismatch, concurrent deliveries | `OnlinePaymentIntegrationTest`, `StripeGatewayConfigTest` |
| Manual payments (receipts, staff decisions) | `ManualPaymentApiIntegrationTest`, `ManualPaymentTest`, `ReceiptFileTest` |
| Ledger append-only, overpayment refused | `PaymentLedgerIntegrationTest`, `AdminPaymentApiIntegrationTest` |
| Idempotency, outbox, deduplication | `IdempotencyIntegrationTest`, `OutboxIntegrationTest`, `DeduplicationIntegrationTest` |
| Stock concurrency / no overselling | `ConcurrencyIntegrationTest`, `InventoryItemTest`, `InventoryConstraintsIntegrationTest` |
| Upload lifecycle, signature mismatch, cleanup, presign | `UploadLifecycleIntegrationTest`, `AdminProductImageApiIntegrationTest`, `R2PresignTest`, `R2StorageMinioIntegrationTest`, `UploadCleanupIntegrationTest` |
| Image re-encoding | `ImageIoSanitizerTest` |
| Rate limiting, client IP resolution | `RateLimitIntegrationTest`, `RateLimiterFirstRequestRaceIntegrationTest`, `ClientIpResolverTest`, `CatalogSearchRateLimitIntegrationTest` |
| Security headers, HSTS, CORS | `SecurityHeadersIntegrationTest`, `HstsHeaderIntegrationTest`, `CorsIntegrationTest` |
| RLS on every table, Data API lockdown | `MigrationRlsConventionTest`, `DataApiLockdownIntegrationTest` |
| PII never in `toString` / logs; error contract | `PersonalDataToStringTest`, `RequestLoggingAndErrorContractTest` |
| Actuator exposure | `ManagementPortIntegrationTest`, `ObservabilityIntegrationTest` |
| Production start-up guard | `ProductionConfigGuardTest` |

### Web (`ana-depot-web`)
| Control | Test(s) |
|---|---|
| CSP content, no `'unsafe-inline'` script in production | `src/lib/security/csp.test.ts`, `npm run check:architecture` |
| Open redirect after sign-in | `src/lib/auth/callback.test.ts` (uses `safeNextPath`) |
| Admin gate fails closed | `src/lib/auth/admin-gate-state.test.ts`, `authorization.test.ts`, `e2e:roles`, `test:regression` |
| No secrets in the bundle | `npm run check:bundle-secrets` |
| Service worker never caches private data | `src/pwa/policy` tests, `e2e/pwa` |
| Uniform auth messages (no account enumeration) | auth-block tests, `e2e:stub` |

## 2. Missing coverage (gaps found by this audit)

| Gap | Finding | Why the existing tests missed it | Status (2026-12-11) |
|---|---|---|---|
| Caps for **signed-in** customers | SEC-001 | `GuestReservationApiIntegrationTest` exercises guests only; no test submits large or repeated orders as an account | Closed: `ReservationHoldLimitsIntegrationTest` |
| Huge declared dimensions in a small file | SEC-002 | `ImageIoSanitizerTest` has no high-dimension or decompression case; nothing runs with `ExitOnOutOfMemoryError` | Closed: `ImageIoSanitizerTest` (header-level; no forked low-memory JVM) |
| Per-reference throttle on **every** guest endpoint and for authenticated callers | SEC-003 | `ReservationRateLimitIntegrationTest` covers `/lookup` (anonymous) only; `ManualPaymentApiIntegrationTest:473` asserts the uniform 404 for a wrong phone but nothing throttles repeated guesses, and `OnlinePaymentIntegrationTest:45-46` raises the payment limits to 100 000; `application-test.yaml:24` raises the per-reference limit to 100 000 for the other suites | Closed: `ReferenceAttemptGuardIntegrationTest` (8 endpoints) |
| Correct phone allowed while the window is full | SEC-005 | Not asserted anywhere | Superseded: the lockout is intended (protected test); signed-in owner access during a lockout is tested |
| Proxy config fail-closed in `prod` | SEC-004 | `ProductionConfigGuardTest` only covers `behind-proxy=true` with an empty list | Closed for invalid values, CIDRs and `/0` (`ProductionConfigGuardTest`); unset is logged, not fatal |
| Re-PUT after `complete` | SEC-006 | Upload tests stop at `complete` | Closed: `AdminProductImageApiIntegrationTest` (MinIO) |
| Stock count not inferable | SEC-007 | No test on what `insufficient_stock` reveals | Partly: caps answer before stock (`ReservationHoldLimitsIntegrationTest`) |
| Secure defaults with no profile | SEC-009 | No context test without a profile | Closed: `DatasourceProfileGuardTest` |
| Distinct receipt credentials | SEC-010 | Only distinct bucket names are enforced | Closed in code: `ReceiptStorageCredentialsTest` |
| Hosted configuration (Supabase, R2, TLS, proxy) | §8 of the report | By nature outside the test suites; `e2e/hosted` and `dev/staging/probe.mjs` exist but their results on the real hosts were not available | Open (hosted) |

## 3. Security regression scenarios to add

Each scenario below is written as **given / when / then** so it can become a test directly. Per `AGENTS.md`, these are new protected regression tests. Do not weaken existing ones.

1. **Customer stock cap (SEC-001):** *Given* a signed-in customer and a product with 1 000 available, *when* they submit one order of `customerMaxUnitsPerItem + 1`, *then* 422 `customer_quantity_limit` and `available` is unchanged.
2. **Customer pending cap (SEC-001):** *Given* `customerMaxPending` open orders, *when* the customer submits another (also 5 concurrently), *then* exactly the cap succeeds and the rest return 422 `customer_pending_limit`.
3. **Held-units cap across orders (SEC-001):** small orders that together exceed `customerMaxHeldUnits` are refused.
4. **Decompression bomb (SEC-002):** *given* a generated 20 000 × 20 000 PNG under 2 MB, *when* `/uploads/{id}/complete`, *then* 422 `upload_dimensions`, the object is deleted, and the JVM (forked, `-Xmx256m -XX:+ExitOnOutOfMemoryError`) is still alive.
5. **Shared reference guard (SEC-003):** for each of the 8 guest endpoints, wrong phones from different client IPs (through a trusted test proxy) and from a signed-in non-owner consume one budget. Then the next wrong attempt on *any* endpoint returns 429.
6. **No self-lockout (SEC-005):** window full of wrong phones, then the correct phone returns 200 on `/lookup` and `/cancel`.
7. **Proxy guard (SEC-004):** `prod` profile with `ANA_BEHIND_PROXY` unset fails to start with a message naming the variable.
8. **Upload URL single use (SEC-006):** after `complete`, a PUT with the original ticket does not change the bytes served at the image URL (MinIO).
9. **No stock oracle (SEC-007):** quantity above the per-order cap returns `quantity_limit` whether stock is 0 or 10 000.
10. **Secure defaults (SEC-009):** application context with no profile and a non-loopback datasource has `ana.staff.require-mfa=true`, or refuses to start.
11. **Receipt credentials (SEC-010):** identical key IDs for both buckets make the receipts configuration fail.
12. **CI pins (SEC-011):** a workflow lint step fails on any `uses:` not pinned to a 40-character SHA.
13. **Web, regression for existing controls:** keep a test that every `window.location.assign` target passes `safeNextPath` or the Stripe host allow-check (`lib/payments/online.ts`), so a future redirect cannot skip validation.

## 4. Coverage of hosted controls (manual, per release)

Record the output of these checks with every release, since no automated suite reaches them:
- `node dev/staging/probe.mjs --web https://<web> --api https://<api> --rate-limit` (headers, CORS, rate-limit isolation).
- Supabase dashboard checklist (`SECURITY_REMEDIATION_PLAN.md` §6).
- R2 bucket CORS, token scope and public domain (`docs/storage-r2.md` §4–6).
- `testssl.sh` against the API and web origins.
- `npm audit`, Trivy on the built jar and image, and Gitleaks over the history, all with fresh databases.

## Remediation test run (2026-12-11)

All runs were local, inside the `ana-stack` container (JDK 25, Node), with Testcontainers PostgreSQL and MinIO. JWTs were generated locally; **this is not a Supabase, R2, Stripe or TLS integration test.**

| Run | Command | Result |
|---|---|---|
| Backend baseline (before any change) | `./mvnw -B -ntp test` | 844 tests, 0 failures, 0 errors, 7 skipped |
| Backend after remediation | `./mvnw -B -ntp test` | **880 tests, 0 failures, 0 errors, 7 skipped, BUILD SUCCESS** (the skips are `R2RealIntegrationTest` (needs a real bucket) and `CatalogSearchPerformanceTest`, as before) |
| Web | `npm run check:all` (typecheck, lint, Vitest, architecture) | **88 files, 754 tests passed**; includes the owner's own uncommitted storefront changes |
| Web build | `vite build` into a temporary directory with an `https://` placeholder API origin (the local `.env` uses `http://`, which the production build guard refuses by design) | passed; production `_headers` has `script-src 'self'` |
| Bundle secrets | `scripts/scan-bundle-secrets.mjs` on that build | 362 files, nothing found |
| npm audit | `npm audit --omit=dev` | 0 vulnerabilities |
| Trivy | `trivy fs --scanners vuln,misconfig` on the API | `pom.xml`: 0 vulnerabilities; Dockerfile: DS-0026 only (SEC-019) |
| Gitleaks | history of both repos; working tree of the API | history: 1 API and 5 web hits, all test fixtures (as in the audit). Working tree: additionally the git-ignored local `.env` and git-ignored `target/` test reports (locally signed test JWTs); nothing in the changed sources |
| Workflows and compose | YAML parse; every `uses:` checked | all parse; every action pinned to a 40-hex SHA; `permissions: contents: read` everywhere; compose renders `127.0.0.1` ports and refuses to start without passwords |

**New tests (36):**

| Test | Count | Findings |
|---|---|---|
| `infra/reservation/ReservationHoldLimitsIntegrationTest` | 6 | SEC-001, SEC-007 |
| `infra/catalog/ImageIoSanitizerTest` (new cases) | 4 | SEC-002, SEC-006 |
| `infra/storage/AdminProductImageApiIntegrationTest.reusingThePresignedUrlAfterCompletionCannotChangeThePublishedImage` | 1 | SEC-006 |
| `infra/payment/ReferenceAttemptGuardIntegrationTest` | 7 | SEC-003, SEC-005, SEC-015 |
| `infra/config/ProductionConfigGuardTest` (new cases) | 4 | SEC-004 |
| `infra/config/DatasourceProfileGuardTest` | 4 | SEC-009 |
| `infra/storage/ReceiptStorageCredentialsTest` | 4 | SEC-010 |
| `infra/notification/GreetingNameTest` | 2 | SEC-012 |
| `infra/web/IntegrityViolationLoggingTest` | 2 | SEC-014 |
| `infra/payment/ReceiptPhoneQueryTest` | 2 | SEC-015 |
| Web `src/lib/api/errors.test.ts` (new cases) | 5 | new error codes have their own message |

**Existing assertions changed (need the owner's review; AGENTS.md "regression safety"):**
- `UploadLifecycleIntegrationTest:170`: the image URL was asserted to be the presigned upload key. That is the SEC-006 vulnerability itself, so it now asserts a distinct published key under the same product prefix and the deletion of the uploaded object.
- `NotificationFlowIntegrationTest.customerTextIsEscapedEndToEnd`: an HTML payload as first name no longer reaches the mail (SEC-012). The `doesNotContain` assertions are unchanged, and the `contains(escaped payload)` assertion now checks the generic greeting. Template escaping of the same payload is still asserted for every template by `EmailRenderingTest.untrustedTextIsEscapedAndNeverBecomesMarkup`.

No protected regression test was modified. `GuestReservationApiIntegrationTest`, `ReservationRateLimitIntegrationTest`, `RequiredDatasourceConfigTest`, `AdminAccessMatrixIntegrationTest` and `ArchitectureTest` pass unchanged.
