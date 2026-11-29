# Authentication and authorization boundary

**Supabase Auth is the identity provider** (confirmed). The backend verifies Supabase access tokens; it never sees passwords, never creates sessions and never holds the
Supabase service-role key. Supabase-specific code lives only in `infra.security` (`SupabaseJwtDecoders`); `core` knows nothing about Supabase — it receives an `Actor(kind, userId)`.

## Separate things (do not conflate them)
| Concept | Where it lives | Meaning |
|---|---|---|
| **Supabase user identity** | Supabase `auth.users`; the token `sub` (UUID) | *Who* is calling. Proven by a signed token. |
| **Ana Dépôt customer profile** | `customers` (`auth_user_id` links it to the identity) | Contact details and reservation history. Optional: guests have no identity and no account. |
| **Account settings** | `user_accounts` (`auth_user_id` is the primary key, no foreign key to the identity provider) | Status (`ACTIVE` or `SUSPENDED`) and preferred currency/locale. A missing row means ACTIVE with no preferences. |
| **Staff membership** | `staff_members(user_id, active, …)` | *Whether* this identity works for the store. Only this table makes someone staff. |
| **Store permissions** | `staff_members.role` | `OWNER`, `MANAGER` or `STAFF`, read on every request. See "Roles". |

Authentication ≠ authorization: a valid token says who you are, not what you may do. **Not every authenticated user is staff.**

## Token validation (every request with a bearer token)
`SupabaseJwtDecoders.fromIssuer(issuer, audience)` — Spring Security resource server + Nimbus:
* signature verified against the project's published keys at `<issuer>/.well-known/jwks.json` (algorithms **ES256, RS256** only; `none`/HMAC refused);
* `iss` must equal `ana.security.jwt-issuer` (`https://<project-ref>.supabase.co/auth/v1`); `aud` must contain `ana.security.jwt-audience` (default `authenticated`);
* `exp`/`nbf` checked (default 60 s skew); `sub` must be a UUID;
* any failure → **401** with a generic problem body (the reason is never disclosed). With **no issuer configured the decoder rejects every token** (fail closed); public catalog reads still work.
Then `StaffAuthoritiesConverter` builds the authentication. A row in `user_accounts` with status `SUSPENDED` gets **only** `ACCOUNT_SUSPENDED` (no `AUTHENTICATED`, no staff). Everyone else with a valid token gets `AUTHENTICATED`; `STAFF` is added **only if an active `staff_members` row exists for `sub`**
(a primary-key lookup per request). `role`, `app_metadata`, `user_metadata`, `roles`, `is_admin`… in the token are **ignored** (user-editable metadata can never grant access — tested).

## Access rules (`SecurityConfig`, deny by default)
| Path | Rule |
|---|---|
| `/actuator/health/**`, `GET /api/v1/products/**`, `GET /api/v1/categories/**` | public (browsing needs no account) |
| `GET /api/v1/me` | authenticated, **including a suspended account** (so the interface can explain; the answer grants nothing) |
| `/api/v1/me/**` (everything else) | `AUTHENTICATED` (a suspended token is **403** `account_suspended`) |
| `/api/v1/admin/**`, `/actuator/metrics/**` | `STAFF` (403 for a customer, 401 without token) |
| anything else | denied (401 anonymous / 403 authenticated) |
Guest reservation submit/tracking will be added as **public** endpoints with their own rate limits (guest reservations stay possible); they are never gated on authentication.
Sessions: stateless, no cookies on the API, CSRF disabled for that reason.

## What the backend needs from an authenticated request
`Authorization: Bearer <access_token>`; from the verified token: `sub` (user id), `email` (informational). Recorded wherever a person acts: payments, ledger entries, stock
movements, status history, audit events (`recorded_by`/`actor_user_id` = `sub`), plus the correlation id.

## `GET /api/v1/me` (the application context)
`200` with `userId`, `email`, `emailVerified`, `staff`, `mfaRequired`, `mfaRecovered`, `role`, `permissions`, `customerProfileId`, `accountStatus` (`ACTIVE` or `SUSPENDED`),
`profile` (`displayName`, `firstName`, `lastName`, `avatarUrl`, `complete`), `preferences` (`currency` `HTG`|`USD`|null, `locale` `fr`|`ht`|null) and `capabilities`. `401` without a valid token.

Identity (`userId`, `email`) comes from the verified token. Staff, role and permissions come from `staff_members`. Status and preferences come from `user_accounts` (no row = `ACTIVE`, both preferences null).
`profile.complete` is true only when a customer record exists; the display name is then that record's name. Before a profile exists, `displayName` and `avatarUrl` may be taken from the token's `user_metadata` **for display only**.
An avatar is returned only as `https` with no user-info and no port, and only when the host is in `ana.account.avatar-hosts` (default `lh3.googleusercontent.com`, `avatars.githubusercontent.com`, `cdn.discordapp.com`).

`capabilities` is what the interface may offer, derived from the same facts the endpoints check: `RESERVE`, `OWN_RESERVATIONS`, `EDIT_PROFILE`, `EDIT_PREFERENCES` for an active account; `ADMINISTRATION` when staff; `COMPLETE_STAFF_MFA` when the second factor is still required; **empty when suspended** (and `staff` is false). Offering a capability is not permission.

The frontend must treat this as **display guidance only**: every protected endpoint re-checks on the server. A failed or unreadable context must not be treated as access. `emailVerified` is informational; it never grants anything.

`PUT /api/v1/me/preferences` body `{ "currency": "HTG"|"USD"|null, "locale": "fr"|"ht"|null }` stores those two fields and returns `{ currency, locale }`. Any other field in the body (including a status) is ignored. An unsupported value is `422` with a field error `unsupported`. A suspended account gets `403 account_suspended`.

A suspended token is also refused on `POST /api/v1/reservations` (`403 account_suspended`). A request **with no token** is still a guest reservation. An owner sets the status with `PUT /api/v1/admin/customers/{id}/account-status` (see [api.md](api.md)).

## Store Owner Setup
The owner-facing, step-by-step version (create the account, copy the account ID, provision, sign in, second factor, invite staff, troubleshooting) is [README, section 6](../../ana-depot-web/README.md#6-store-owner-setup) in `ana-depot-web`. This section is the operator's reference for what the API does.

* **What provisions the first administrator.** `StaffBootstrap` (an `ApplicationRunner`). At start-up, if `ANA_BOOTSTRAP_ADMIN_SUBJECT` holds a UUID **and `staff_members` has no row at all** (active or not), it inserts that user as an **active OWNER** (`granted_by` null, note `bootstrap administrator`) and writes the audit event `STAFF_BOOTSTRAPPED` (actor SYSTEM). Nothing else grants staff: not registration, not a token claim, not user metadata.
* **It switches itself off.** As soon as one `staff_members` row exists the value is ignored, whoever it names and whether or not that member is still active; the log says `ANA_BOOTSTRAP_ADMIN_SUBJECT is set but IGNORED…` on each start while the variable remains. There is no endpoint, page or console to call it (an unauthenticated bootstrap endpoint would be a privilege-escalation path). Tested: `StaffBootstrapTest` (rules and log messages) and `StaffBootstrapIntegrationTest` (real PostgreSQL and the real security chain: customer gets 403, bootstrapped owner gets `/me` `staff:true` + `OWNER` + 200 on `/admin`, a second start naming someone else grants nothing, even after the owner is deactivated).
* **Log lines to look for** (`docker logs` / `az containerapp logs show`): `Initial store administrator provisioned from configuration (user id …)` (done); `…is set but IGNORED: the store already has team members` (nothing to do); `…is not a user id` (the value must be the **User UID** UUID, not an e-mail); `The store has NO administrator yet and ANA_BOOTSTRAP_ADMIN_SUBJECT is not set` (nobody can open the administration until it is provisioned).
* **The ID must be a real user's.** The API does not look the value up in Supabase (identity stays outside `core`; ADR 0016). A valid but wrong UUID therefore *uses up* the one-time bootstrap. Recovery, only while no real colleague depends on the administration: `delete from <schema>.staff_members where user_id = '<wrong id>';` (find `<schema>` with `select table_schema from information_schema.tables where table_name = 'staff_members';`), then provision again.
* **Fallback without redeploying the API** (the operator can reach the database): `insert into <schema>.staff_members (user_id, active, granted_at, note) values ('<user id>', true, now(), 'first administrator (manual)');` (`role` defaults to `OWNER`; checked against the schema, rolled back). Unlike the variable it writes **no audit event**.
* **Production profile** requires a second factor for staff (`ANA_STAFF_REQUIRE_MFA` defaults to true): the first administrator enrols TOTP at first sign-in, so the hosted Supabase project needs TOTP enabled first (see below).
* **Showing the user their id.** `/admin` for a signed-in non-member shows that person's own `userId` (from `GET /me`) so the owner does not need the dashboard to find it. It exposes no one else's data.

### Provisioning the first administrator (no hardcoded credentials, no public staff sign-up)
1. The future administrator registers normally through the storefront (customer sign-up) and confirms their e-mail. This creates **no** privileges.
2. Read their **user id** (UUID) in the Supabase dashboard (Authentication → Users).
3. Deploy once with `ANA_BOOTSTRAP_ADMIN_SUBJECT=<that UUID>`. On startup `StaffBootstrap` inserts the row **only if `staff_members` is empty**, and writes an audit event.
   The variable is ignored once any staff exists (a stale value cannot re-grant) and can be removed afterwards.
4. Further staff: a team member opens **Administration > Équipe**, creates an **invitation code** (shown once, stored only as a SHA-256 hash, valid `ana.staff.invitation-days`, default 7) and gives it to the colleague, who creates an account (or signs in) and redeems it at `/{locale}/account/join-team` (`POST /api/v1/me/staff-invitation`). The grant goes to the redeemer's own verified token subject: no e-mail address typed by anyone is trusted, and the backend never needs the identity provider's service-role key.
   Members can be deactivated and reactivated (`PUT /api/v1/admin/staff/{userId}`; effective on the next request). Nobody can change their own access and the last active member cannot be removed. Every step is audited. All members have the same rights (roles: decision D14).
No default admin account exists anywhere, and there is no way to become staff without a code from a current member (or the one-time bootstrap above).

## Roles (D14, approved)
Membership carries one of three fixed roles in `staff_members.role` (`OWNER`, `MANAGER`, `STAFF`; V17: every pre-existing member became OWNER). The role is read from OUR table on every request (never from a token claim) and turned into `STAFF_ROLE_<role>` plus one `PERM_<permission>` authority per permission; `AdminAccessRules` is the single table of endpoint -> permission (unlisted admin endpoints are owner-only) and `docs/api.md` ("Roles and permissions") shows it. Invitations carry the role to grant. The last active OWNER cannot be removed or demoted; nobody changes their own access or role. `/api/v1/me` returns `role` and `permissions` so the web only decides what to show.

## Staff second factor (MFA)
`ana.staff.require-mfa` (env `ANA_STAFF_REQUIRE_MFA`, default **false**; recommended **true** in production, decision D15). When on, an active staff member whose access token does not carry the signed claim `aal=aal2` (Supabase sets it after a TOTP code was verified) is **not** staff for that session: `/me` answers `staff:false, mfaRequired:true` and `/admin/**` answers `403 mfa_required`. The web then shows only the TOTP enrol/verify step (Supabase Auth MFA, browser side with the public key). The claim is part of the signed token, so `user_metadata`/`app_metadata` can never fake it (tested). Customers are never asked. The hosted Supabase project must have TOTP enabled (Authentication > Multi-factor); the local stack has it on (`dev/supabase/config.toml`).
Verified: `StaffMfaApiIntegrationTest` (claim handling with locally signed tokens) and the real-stack browser suite `npm run e2e:team` in `ana-depot-web` (real GoTrue enrolment, real `aal2` tokens). NOT verified: a hosted Supabase project.

## Staff invitations and second factor: lifecycle, concurrency, recovery
* **Invitation lifecycle:** PENDING -> ACCEPTED (one redeemer) | REVOKED (by a member) | EXPIRED (`ana.staff.invitation-days`, default 7; expiry is evaluated at redemption, tested with a controllable clock in `StaffServiceImplTest`). Every unusable code answers the same `404 invitation_invalid` (no oracle for "used" vs "expired" vs "never existed").
* **One-time code security:** 24 characters from a 30-symbol unambiguous alphabet (about 117 bits), `SecureRandom`, shown once, stored only as SHA-256, never logged or audited, redeemed over `POST /me/staff-invitation` rate-limited to 5 per 10 minutes per account; the web carries it in the URL fragment and removes it from the address bar on use.
* **Concurrent redemption:** the invitation row is locked (`SELECT ... FOR UPDATE`) while it is redeemed, so two people redeeming the same code at the same instant produce exactly one success (`StaffManagementApiIntegrationTest.simultaneousRedemptionsOfOneCodeGrantExactlyOneMember`); concurrent removals lock all active members, so the last active member can never be removed (`lockActiveMembers`).
* **Removal and restoration:** immediate on the next request (membership is read from our table each time); restoring needs no new code; an audit event records who and when.
* **MFA enrolment and enforcement:** see "Staff second factor"; enforcement is explicit configuration (`ANA_STAFF_REQUIRE_MFA`), tested at the API (`StaffMfaApiIntegrationTest`) and in a real browser (`e2e:team`).
* **Recovery codes (D15, approved) - read this before enforcing MFA in production:** each member makes 10 one-time codes while signed in with the second factor (administration > account menu > account security). They are shown once, stored only as member-bound SHA-256 hashes (about 78 bits each), consumed once, rate limited (5 attempts per 15 min per account) and every use is audited without the code. Redeeming one on the verification screen ("I lost my authenticator") lets THAT sign-in session use the administration for `ANA_STAFF_RECOVERY_SESSION_TTL` (default 4 h, never longer than the session; a banner says so); it does not remove the lost factor. Supabase will not let a member enrol a new factor while a verified one exists without `aal2`, and the application deliberately has no service-role key, so the operator step below is still needed to restore a normal sign-in. The Team page shows how many codes each member has, so you can see who is not ready before enforcing. **Production:** `ANA_STAFF_REQUIRE_MFA` defaults to true in the `prod` profile (start-up logs an error if it is turned off); the hosted Supabase project must have TOTP enabled; enrol at least two members and make their codes before the first production sign-in.
* **Lost device without a code (operator path):** Supabase TOTP has no recovery codes of its own. A member who loses the device is locked out of the administration until an operator removes their factor in the Supabase dashboard (or the Admin API with the service-role key, which this application never holds) and they enrol again. If every member is locked out, only that operator path helps, and the bootstrap variable cannot re-grant once staff exist. Operational rules: enrol at least two people before enforcing; never remove the last Owner; keep the operator procedure written down. **Not verified on a hosted Supabase project** (the hosted dashboard's factor-removal screen and MFA rate limits must be checked on the staging project).

## Session behavior and revocation
Access tokens are verified **offline** (no call to Supabase per request). A revoked/signed-out session therefore stops working when its access token expires (Supabase default lifetime
is short, typically 1 hour; keep it short). Staff removal is **immediate** because membership is read from our table each request. If instant token revocation is ever required, add a token
deny-list keyed by `jti`/session id — not built.

## Environment
| Variable | Where | Notes |
|---|---|---|
| `SUPABASE_URL` | backend | project URL; when `SUPABASE_JWT_ISSUER` is empty the issuer is `<SUPABASE_URL>/auth/v1` |
| `SUPABASE_JWT_ISSUER` | backend | `https://<project-ref>.supabase.co/auth/v1` (wins over `SUPABASE_URL`) |
| `SUPABASE_JWKS_URL` | backend, optional | where the signing keys are fetched from; default `<issuer>/.well-known/jwks.json`. The `iss` claim is still checked against the issuer, whatever the key URL (tested) |
| `SUPABASE_JWT_AUDIENCE` | backend | default `authenticated` |
| `ANA_BOOTSTRAP_ADMIN_SUBJECT` | backend, one-time | user id of the first admin (a UUID: Supabase dashboard > Authentication > Users > User UID). Ignored once any `staff_members` row exists; see "Store Owner Setup" |
| `ANA_STAFF_REQUIRE_MFA` | backend | `true` = staff need a session with a verified second factor (default `false`; D15) |
| `ANA_STAFF_INVITATION_DAYS` | backend | validity of a team invitation code (default 7) |
| `NEXT_PUBLIC_SUPABASE_URL`, `NEXT_PUBLIC_SUPABASE_ANON_KEY` | frontend (public) | the anon key is public by design |
| `API_BASE_URL` | frontend server only | the frontend's server calls `/me` and the API with the user's access token |
The **service-role key is not used by the backend and must never reach a browser**; if a server-side admin operation ever needs it, it is a server-only secret in the deployment secret store.
Legacy Supabase projects that sign tokens with a shared HS256 secret are **not supported** (they would put a symmetric secret in the backend); use asymmetric signing keys.
Never commit real values: `.env.example` has placeholders only.

## Local development
Run the backend with `SUPABASE_URL` (or `SUPABASE_JWT_ISSUER`) of a Supabase project (a free project is enough), or of the local stack ([local-supabase.md](local-supabase.md); then `SUPABASE_JWKS_URL` may point to the stack's JWKS), or leave both empty to work only with public endpoints.
The database connection is provider-neutral ([database-providers.md](database-providers.md)): Supabase Auth works with any standard PostgreSQL host; Supabase-hosted PostgreSQL specifics are in [supabase-database.md](supabase-database.md).

## Testing honesty
* `SecurityIntegrationTest` exercises the **real filter chain and real validation rules** with tokens signed by a **locally generated RSA key** (`SupabaseJwtDecoders.fromPublicKey`).
  It proves: missing/garbage/expired/wrong-issuer/wrong-audience/forged-signature/`alg=none`/non-UUID-subject tokens are rejected; customers are not staff; staff comes only from the table; metadata claims grant nothing; deactivation is immediate; deny-by-default; the fail-closed decoder.
* **No test talks to a real Supabase project**, so these are *not* Supabase integration tests: JWKS fetching/caching and Supabase's real token shape are verified only by code review and by running against a real project (the first thing to do when a project exists).
* `StaffBootstrapTest` (mocked collaborators) covers the provisioning rules.
