# Repository Instructions

## Objective

Make the smallest correct, production-quality change required by the task.

Prioritize:

1. Correctness
2. Security and data integrity
3. Simplicity
4. Maintainability
5. Consistency with the existing codebase
6. Performance when relevant

Existing repository conventions take precedence over generic preferences unless they are clearly unsafe or incorrect.

Avoid overengineering.

---

## Persistence

Persistence must use Spring Data JPA / JPA / Hibernate. Do not use JdbcTemplate, JdbcClient, NamedParameterJdbcTemplate, direct JDBC, ResultSet mapping, or raw SQL execution in application code. Prefer entity relationships, JPQL/HQL, typed projections, Specifications, Criteria API, and repository abstractions. Native SQL is an exceptional last resort requiring a documented technical justification.

Narrow infrastructure exceptions (for example PostgreSQL advisory locks, ShedLock, or `FOR UPDATE SKIP LOCKED` retention deletes) must live outside ordinary application persistence paths and remain explicitly documented. Flyway migrations are not application persistence and are not rewritten as JPA.

---

## Working Method

Before editing:

1. Locate the relevant entry point.
2. Trace the directly affected code path.
3. Inspect the closest relevant tests.
4. Identify the root cause or correct extension point.
5. Search for an existing repository pattern before creating something new.

Use targeted searches.

Do not recursively inspect the repository for a localized task.

Stop investigating once enough evidence exists to implement safely.

---

## Scope

Make only changes required by the task and directly affected invariants.

Do not perform unrelated:

- refactoring
- renaming
- formatting
- dependency upgrades
- package restructuring
- architecture changes
- cleanup

If an unrelated issue is discovered, report it instead of expanding scope unless it directly blocks the requested change.

---

## Implementation

Prefer:

- clear code
- explicit behavior
- cohesive responsibilities
- existing abstractions
- existing patterns
- straightforward control flow

Avoid:

- speculative abstractions
- unnecessary interfaces
- premature optimization
- hidden behavior
- unnecessary dependencies
- unrelated rewrites

Fix root causes rather than suppressing downstream symptoms.

Do not weaken validation, security, typing, tests, or error handling merely to make the implementation pass.

---

## Context and Token Efficiency

Use the minimum repository context necessary to complete the task safely.

Prefer:

- targeted symbol searches
- targeted filename searches
- reading relevant portions of large files
- direct callers and consumers
- relevant tests
- reusing information already discovered

Avoid:

- repository-wide scans without a concrete reason
- reopening unchanged files
- reading generated/build output
- inspecting unrelated tests
- repeatedly searching for information already established
- verbose planning for straightforward tasks

For broad tasks:

1. search globally;
2. classify matches;
3. inspect representative implementations;
4. expand only where behavior materially differs.

---

## Validation

Run the narrowest relevant validation first.

Typical order:

1. affected test
2. affected package/module tests
3. compile/static validation
4. broader tests when warranted
5. full verification when required

Do not repeatedly run expensive validation when relevant code has not changed.

Do not fix unrelated warnings or test failures.

Use repository-provided scripts and commands.

---

## Security and Data Integrity

Preserve:

- authentication
- authorization
- tenant/data isolation where applicable
- validation
- transaction integrity
- sensitive-data protection

Never:

- hardcode secrets
- expose credentials or tokens
- trust client-side authorization
- bypass authorization for convenience
- suppress integrity failures
- log sensitive data

---

## Database Migrations

Released Flyway versioned migrations are immutable.

Never edit, rename, delete, renumber, replace, repurpose, reformat, or merge an already protected `V<number>__*.sql`.

For schema changes:

1. inspect existing migration versions;
2. create the next valid migration;
3. use a new corrective migration for already-released schema;
4. preserve existing production data;
5. run repository migration validation.

Never use `flyway repair`, validation disabling, checksum manipulation, or automatic history-table modification to hide migration problems.

---

## Output

Keep completion responses concise.

Report:

- what changed;
- root cause when relevant;
- validation performed;
- remaining blocker only if one exists.

Do not provide a long walkthrough unless requested.

---

---

## Regression Safety and Protected Behavior

The test suite is not the sole source of truth for product behavior. Tests must validate established business requirements and invariants; they must not redefine them merely to match a changed implementation.

### Protected regression tests

Critical business behavior must be covered by protected regression tests. For Ana Dépôt these are, at least:

- authentication, staff authorization and "deny by default";
- catalog, categories and category-defined attributes;
- per-currency product pricing (one product, independent HTG and USD prices, wholesale tiers per currency);
- money and currency rules (no cross-currency arithmetic, no conversion, no floating point);
- inventory and stock behavior (shared stock across currencies, `available = onHand - reserved`, no overselling);
- reservation lifecycle, price/currency snapshots and per-currency totals;
- payments, per-currency settlement, the payment ledger and reconciliation;
- idempotency, the transactional outbox, deduplication, rate limiting and the audit trail.

Do not modify a protected regression test merely because the current implementation no longer satisfies it.

When a protected regression test fails after an implementation change:

1. Treat the failure as evidence that the implementation may be incorrect.
2. Investigate the requirement and existing behavior.
3. Fix the implementation first when the requirement has not intentionally changed.
4. Do not weaken, remove, or rewrite the assertion simply to make the test pass.
5. If the intended business behavior has genuinely changed, explicitly identify that behavioral change and obtain human approval before modifying the protected regression test.

### Agent test modification rule

An agent may add tests required by a task.

An agent must not silently change established expected behavior by modifying existing regression tests.

In particular, never:

- change an expected value solely because the implementation now returns that value;
- remove an assertion because it prevents the new implementation from passing;
- weaken authorization or validation assertions;
- replace a specific business assertion with a generic success assertion;
- delete a regression test because the underlying behavior is inconvenient;
- update an E2E test to encode an accidental UI or API behavior as the new requirement.

When implementation and an existing regression test disagree, assume the implementation is wrong until the intended behavior is explicitly established otherwise.

### Business invariants

For behavior that must remain stable across implementations, preserve explicit business invariants. Ana Dépôt's:

- One product has ONE identity, ONE category, ONE set of attributes, ONE stock position and independent prices per supported currency (HTG, USD). Currency is never an intrinsic property of the product and never inferred from a user's location.
- Amounts of different currencies are never added, compared or converted. There is no exchange rate anywhere.
- Stock is shared by every currency: `available = onHand - reserved`, open reservations hold stock, collection deducts it.
- A reservation snapshots product name, variant, unit, quantity, currency, applied unit price, pricing kind and wholesale tier; later catalog changes never alter it.
- A reservation uses exactly one currency, HTG or USD (a mixed submission is refused with `mixed_currency`; decided 2026-12-09). Its total is in that currency. A payment settles only its own currency. The reservation is paid only when its balance is settled, and collection requires it.
- Financial history is append-only: corrections are reversal or adjustment entries, never edits.
- Authorization is determined by server-side staff membership, not by token claims, metadata or UI visibility. Users without explicit staff membership never receive staff access.
- Guests can browse, add to a cart and reserve without an account.
- Changing one product's price must not silently alter another product's price or any existing reservation.

Tests should assert these invariants rather than implementation details whenever practical.

### Requirement before test changes

Before changing an existing regression test, identify:

1. the business requirement or invariant being changed;
2. why the existing behavior is no longer correct;
3. which application behavior is intentionally changing;
4. which other workflows may be affected.

Do not infer a requirement change from a failing test alone.

### Regression preservation

Every confirmed production regression must result in a regression test when automation is reasonably possible. The regression test must reproduce the original incorrect behavior and verify the intended behavior, and must remain in the suite after the bug is fixed.

### Impact analysis

For changes affecting shared behavior, identify directly dependent workflows before modifying tests or implementation. Examples:

- pricing -> reservation snapshots, totals, payments;
- currency -> pricing, totals, payments, ledger, reports;
- inventory -> reservations, collection, adjustments;
- reservation lifecycle -> stock, payments, outbox events, audit trail;
- authentication/authorization -> every protected API and the frontend routing that mirrors it.

Do not assume that a test passing in the directly modified module proves that dependent workflows remain correct.

### Test updates must preserve intent

When implementation details change without changing business behavior, update tests only as necessary to follow the implementation boundary, preserve assertions about business outcomes, and never make tests pass by removing the behavior they were designed to protect.
