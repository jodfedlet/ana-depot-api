# Quality engineering audit (2026-12-04)

Scope: `ana-depot-api` and `ana-depot-web`. Measured on commits `65930f6` (API) and `a8a0c5d` (web).

**How this was established:** test runs and coverage tools, searches of the code and workflows, and test names. Not every assertion was re-read, so the journey matrix shows where a test *exists*, not that it is sufficient. It is not a claim of complete coverage.

## 1. Current testing architecture

| Layer | Tooling | Size | State |
|---|---|---|---|
| API unit and integration | JUnit 5, Spring MockMvc, Testcontainers (PostgreSQL, MinIO); no H2, no mocks of business logic | 101 test classes (66 integration), 784 tests at audit time | 1 failure (stale), 10 opt-in skips |
| Web unit | Vitest, `environment: node` | 69 files, 584 tests | green; 1 `.tsx` component test |
| Browser | Custom Node scripts on `playwright-core`; not the Playwright test runner | about 25 suites | about 128 failing checks in the 8 main suites, more in the others |
| Accessibility | `axe-core` inside a script suite | 136 checks | 80 failing |
| Load and latency | `measure-latency.mjs`, `measure-concurrency.mjs` | local, sequential | not in CI |
| Deployment checks | `verify-deployment.mjs`, static suite (125 checks) | | not in CI |
| Contract, visual, load (k6), security scan (ZAP) | none | | missing |

### Coverage (measured)

API (JaCoCo run from the command line, `pom.xml` unchanged): **92.2 % lines, 75.7 % branches**. Weakest branches: persistence 69 %, payment adapters 69 %, web layer 70 %, catalog domain 70 % (1 134 branches). One method of the controller classes never ran: category reorder (fixed in this increment).

Web unit tests (`@vitest/coverage-v8` on a scratch copy): **29.9 % lines, 28.5 % branches**.

| Area | Lines | Note |
|---|---|---|
| `lib/admin`, `lib/catalog`, `lib/observability`, `lib/security`, `lib/auth`, `lib/payments` | 91–100 % | pure logic is well tested |
| `lib/api` | 56 % | 18 of 41 files never run |
| `components` | 13 % | 41 of 51 files never run |
| `features` (every screen) | **0 %** | 70 files, only browser scripts reach them |
| `app`, `lib/stores` (cart store), `lib/currency` | 0 % | |

### CI

| Workflow | Runs | Missing |
|---|---|---|
| Web `ci.yml` | lint, typecheck, unit, build, `npm audit` | every browser suite; deployment verification |
| API `ci.yml` | `mvn test` | coverage, dependency and image scanning |
| `deploy-dev.yml`, `publish-image-dev.yml` | `mvn verify` before the image/deploy | post-deployment smoke beyond readiness was not reviewed |

Nothing in either repository makes a failed **browser** test block a deployment. How the web deployment is triggered (Cloudflare Pages) is not defined in the repository.

### Reliability and trustworthiness

| Problem | Evidence | State |
|---|---|---|
| The admin browser suite **exited 0 with failures** and recorded no results | `e2e/admin/run.mjs` ended without `process.exit` | **fixed** |
| The combined runner then reported **another suite's numbers** for it (three suites are `run.mjs`) | admin row showed the customer journey's counts | **fixed** |
| Order journey lost a notification at random | mailer skips a message the order has moved past | **fixed** (each step waits for its mail) |
| Stripe mocked failed on a random error case | test continued on any alert, including another panel's | **fixed** (waits for the expected message) |
| Reservation rate-limit test fails if it straddles a 10-minute boundary | failed once at 14:10:00; passes on rerun | open |
| `R2AbandonedUploadCleanupIntegrationTest` depends on wall-clock seconds | one error in an earlier run | open |
| Stale test keeps `mvn test` red | `anActiveProductMustHaveASku`: SKU optional since V27 | open: needs approval |
| Fixed waits in browser scripts | about 337 `settle()` calls (network idle + 700 ms) and further explicit sleeps | open |
| Browser suites share one seeded database and run in order | no isolation, no parallelism, rate limits reset between suites | open |
| Many failing checks are tolerated | a red suite cannot gate anything | open: triage first |
| Test duplication | `storefront/run.mjs`, `public-surface.mjs` and `order-journey.mjs` overlap on discovery, cart and reservation | to consolidate while migrating |

## 2. Journey inventory and coverage matrix

Columns: **H** happy path, **V** validation, **A** authorization, **N** network failure, **P** persistence or dependency failure, **C** concurrency, **R** retry/idempotency, **DB** stored state asserted, **UI** screen asserted.
`Y` automated test exists; `~` partial, or only a browser script with open failures; `-` none found; blank = not applicable.

| # | Journey | H | V | A | N | P | C | R | DB | UI | Main evidence |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | Storefront navigation, discovery | Y | | Y | Y | - | | | | Y | static, public-surface, unavailable |
| 2 | Search, filter, sort, pagination | Y | Y | Y | - | - | | | | ~ | `CatalogFullTextSearch…`, `PublicCatalogApi…` |
| 3 | Product details, availability | Y | Y | Y | Y | - | | | Y | ~ | static, public API tests; storefront assertions outdated |
| 4 | HTG and USD pricing | Y | Y | | | | Y | | Y | ~ | `ProductPricingTest`, `MoneyTest`, flow tests |
| 5 | Retail, sale, wholesale | Y | Y | | | | | | Y | ~ | wholesale snapshot test, `product-form.test` |
| 6 | Cart | Y | Y | | Y | - | | | | ~ | `cart.test`, `cart-check.test`; cart store untested |
| 7 | Reservation submission and validation | Y | Y | Y | ~ | ~ | Y | Y | Y | ~ | `GuestReservationApi…`, `ConcurrencyIntegrationTest` |
| 8 | Duplicate submission, idempotency | Y | Y | | ~ | Y | Y | Y | Y | ~ | `IdempotencyIntegrationTest` |
| 9 | Accept and reject | Y | Y | Y | - | - | Y | Y | Y | ~ | `AdminReservationApi…`; **the admin UI section of the browser suite crashes** |
| 10 | Status transitions | Y | Y | Y | | | Y | Y | Y | ~ | `ReservationTest`, flow tests |
| 11 | Ready, payment, collection | Y | Y | Y | - | - | Y | Y | Y | ~ | flow and ledger tests, order journey |
| 12 | Inventory consistency | Y | Y | Y | | - | Y | Y | Y | ~ | constraints, concurrency |
| 13 | Product administration | Y | Y | Y | - | - | Y | Y | Y | ~ | `AdminProductApi…` |
| 14 | Category administration | Y | Y | Y | - | - | Y | Y | Y | ~ | `AdminCategoryApi…`; no browser test reorders |
| 15 | Authentication, session, recovery | Y | Y | Y | Y | - | | | Y | Y | auth suites against **local** Supabase |
| 16 | Customer/staff boundaries | Y | | Y | | | | | Y | Y | `AdminAccessMatrix…`, security, role matrix |
| 17 | Uploads: images and receipts | Y | Y | Y | ~ | Y | Y | Y | Y | Y | MinIO only; **real R2 never run** |
| 18 | Pickup settings | Y | Y | Y | - | - | Y | | Y | ~ | `PickupSettingsApi…`; admin UI section crashes |
| 19 | MonCash/NatCash configuration and receipts | Y | Y | Y | ~ | Y | Y | Y | Y | Y | API tests, receipt suite (62/0) |
| 20 | Card payments (Stripe) | Y | Y | Y | Y | Y | Y | Y | Y | ~ | fake and mocked only |
| 21 | Customer notifications | Y | Y | Y | Y | Y | Y | Y | Y | ~ | flow tests; admin screen suite failing |
| 22 | French and Haitian Creole | Y | | | | | | | | ~ | key and placeholder parity; native review pending |
| 23 | Mobile and desktop | ~ | | | | | | | | ~ | overflow at 390 px fails |
| 24 | Error handling and recovery | Y | Y | | Y | - | | Y | | ~ | **no test removes the database or storage mid-operation at API level** (storage faults are faked) |
| 25 | Customer account and cancellation | Y | Y | Y | - | - | Y | Y | Y | ~ | account tests, cancellation suite 17/0 |
| 26 | Team and second factor | Y | Y | Y | | | Y | Y | Y | ~ | staff tests, team suite 39/2 |
| 27 | Reports | Y | Y | Y | | | | | Y | - | `AdminReportApi…` |
| 28 | Installable app and offline | Y | | Y | Y | | | | | ~ | `policy.test`, PWA suites |

All browser evidence is **Chromium only**. Firefox and WebKit have never run these journeys.

## 3. Gaps and risk

| Risk | Gap | Consequence |
|---|---|---|
| Critical | No browser journey gates a release | a broken checkout or admin action can ship |
| Critical | About 128+ failing browser checks accepted as normal | new regressions hide among them |
| High | Admin reservation, customer and settings UI sections crash before testing | the staff's daily work has no working browser test |
| High | CI is red on a stale API test | people learn to ignore red; deploy workflows stop |
| High | Real R2, hosted Supabase, real SMTP and Stripe test mode never exercised | failures first appear after release |
| High | One browser engine | WebKit (iPhone) defects go unnoticed |
| Medium | Screens have no component tests | UI states are only covered by slow scripts |
| Medium | Web DTOs are hand-written, with no contract check | this already happened: suites expected a field the API removed |
| Medium | No dependency, image or dynamic security scan for the API | known vulnerabilities go unseen |
| Medium | No load baseline in CI, no visual baseline | slowdowns and layout breaks go unseen |

## 4. Recommended architecture

| Need | Recommendation | Why |
|---|---|---|
| API integration | **Keep** JUnit 5, Testcontainers, MockMvc | real security chain and database already |
| REST Assured | Add **only** for black-box tests of a running jar (post-deploy smoke, contract provider) | rewriting MockMvc tests buys nothing |
| Mockito | Already on the test classpath through Spring; use only at real boundaries | never mock the logic under test |
| WireMock | Not now | `fake-stripe.mjs`, Mailpit and the Supabase stub already cover the external calls; use it if a Java-side fake is needed |
| Browser | **Add `@playwright/test`**; move suites journey by journey; Chromium, Firefox, WebKit projects; HTML report, trace on failure | isolation, parallelism, retries and artifacts the scripts lack |
| Fixtures | Each test creates its own products and reservations through the staff API; assertions on stored state through the API and, where needed, the test database | removes the shared mutable seed |
| Components | Vitest with a DOM environment for the screens with real state (cart, reservation form, receipt panel, admin actions) | faster than browser scripts |
| Contract | Pact for the public catalog, reservation, receipt and admin reservation calls | catches the drift already seen |
| Accessibility, visual | axe and `toHaveScreenshot` inside Playwright | one runner |
| Performance | k6 with thresholds from a recorded baseline | |
| Security | ZAP baseline scan on the local stack; dependency scanning for both repositories | |
| Coverage | JaCoCo and `@vitest/coverage-v8` with thresholds that only go up | start from the numbers above |

## 5. Quality gates and acceptance criteria

| Workflow | Trigger | Blocks |
|---|---|---|
| Fast validation | every push | lint, types, unit tests, build |
| Pull request | pull request | API suite, static suite, critical journeys in Chromium |
| Full regression | `main`, nightly | all journeys, accessibility, PWA |
| Cross-browser | nightly, release | critical journeys in Firefox and WebKit |
| Security | pull request (dependencies), weekly (ZAP) | new high findings |
| Performance | weekly, release | threshold breaches |
| Post-deployment smoke | after deploy | marks the release failed |

**Critical journeys** (must pass to deploy): 7, 8, 9, 11, 12, 15, 16, 17, 19.

Acceptance: no skipped critical journey; zero tolerated failures in a blocking suite (known defects are tracked with an owner and an expiry, outside the gate, never silently); no fixed waits in Playwright tests; reports, traces, screenshots and logs kept as artifacts; coverage not below the recorded baseline. "Production deployment blocked" needs one change outside these repositories' code: required status checks or a deployment step that depends on them.

## 6. Order of work

1. **Make results trustworthy** (started): gate defects and two timing failures fixed; next the stale test, the two clock-dependent API tests, and triage of every failing browser check into *outdated test* or *product defect*.
2. Fast and pull-request workflows with what is already green.
3. Playwright foundation with isolated fixtures; the reservation lifecycle first (UI, API and stored state), then the other critical journeys; three engines.
4. Contract tests, component tests, coverage thresholds.
5. k6, ZAP, visual baselines, post-deployment smoke.

## 7. How to run today

```bash
# API (needs Docker; JAVA_HOME on Java 25)
mvn test
# API coverage without changing the build
mvn org.jacoco:jacoco-maven-plugin:0.8.14:prepare-agent test org.jacoco:jacoco-maven-plugin:0.8.14:report   # target/site/jacoco
# Web
npm run lint && npm run typecheck && npm test && npm run build
npm run e2e:static                       # see docs/cloudflare-deployment.md for its variables
npm run test:e2e:chromium:stack          # local stack; needs the local Supabase variables in e2e/stack/up.sh
```
